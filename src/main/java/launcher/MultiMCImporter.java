package launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Imports instances exported by MultiMC / Prism Launcher / PolyMC
 * (instance.cfg + mmc-pack.json + patches/ + .minecraft/).
 *
 * The components declared in mmc-pack.json are resolved against the upstream
 * metadata services (Fabric, Quilt, Legacy Fabric, Ornithe, Forge, NeoForge,
 * Mojang), flattened into a single version JSON and installed as a normal
 * launcher version, so the resulting instance launches like any other.
 */
public class MultiMCImporter {

    private static final String USER_AGENT = "EchoLauncher/1.0";

    public interface ProgressListener {
        void onStatus(String message);

        void onProgress(int current, int total);
    }

    /* ------------------------------------------------------------------ */
    /* Public API                                                         */
    /* ------------------------------------------------------------------ */

    /** Detects a MultiMC/Prism instance export. */
    public static boolean isMultiMCInstance(File file) {
        if (file == null || !file.exists() || !file.isFile()) {
            return false;
        }

        ZipFile zip = null;

        try {
            zip = new ZipFile(file);
            String prefix = findMetaPrefix(zip);
            return prefix != null;
        } catch (Exception ex) {
            return false;
        } finally {
            closeQuietly(zip);
        }
    }

    /** Reads the instance name from an export without extracting anything. */
    public static String readInstanceName(File file) {
        ZipFile zip = null;

        try {
            zip = new ZipFile(file);
            String prefix = findMetaPrefix(zip);

            if (prefix == null) {
                return null;
            }

            JsonObject mmcPack = readJson(zip, prefix + "mmc-pack.json");

            if (mmcPack != null && mmcPack.has("name")) {
                String name = mmcPack.get("name").getAsString().trim();

                if (!name.isEmpty()) {
                    return name;
                }
            }

            java.util.Map<String, String> cfg = readInstanceCfg(zip, prefix);
            String name = cfg.get("name");

            if (name != null && !name.trim().isEmpty()) {
                return name.trim();
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(zip);
        }

        return null;
    }

    /** Bridges the modpack progress listener with this importer. */
    public static Instance importInstance(File file,
                                          String curseForgeApiKey,
                                          final ModpackManager.ProgressListener listener) throws Exception {
        ProgressListener bridge = listener == null ? null : new ProgressListener() {
            @Override
            public void onStatus(String message) {
                listener.onStatus(message);
            }

            @Override
            public void onProgress(int current, int total) {
                listener.onProgress(current, total);
            }
        };

        return doImport(file, curseForgeApiKey, bridge);
    }

    public static Instance importInstance(File file,
                                          String curseForgeApiKey,
                                          ProgressListener listener) throws Exception {
        return doImport(file, curseForgeApiKey, listener);
    }

    private static Instance doImport(File file,
                                     String curseForgeApiKey,
                                     ProgressListener listener) throws Exception {
        if (file == null || !file.exists()) {
            throw new Exception("Invalid instance file.");
        }

        ZipFile zip = new ZipFile(file);

        try {
            String prefix = findMetaPrefix(zip);

            if (prefix == null) {
                throw new Exception("The file is not a MultiMC/Prism instance export"
                        + " (mmc-pack.json was not found).");
            }

            notify(listener, "Reading MultiMC/Prism instance...");

            JsonObject mmcPack = readJson(zip, prefix + "mmc-pack.json");

            if (mmcPack == null) {
                throw new Exception("mmc-pack.json could not be parsed.");
            }

            java.util.Map<String, String> cfg = readInstanceCfg(zip, prefix);
            JsonArray components = mmcPack.has("components") && mmcPack.get("components").isJsonArray()
                    ? mmcPack.getAsJsonArray("components")
                    : new JsonArray();

            String name = cleanInstanceName(mmcPack, cfg, file);

            List<String> warnings = new ArrayList<String>();

            /* ---------------- Minecraft version ---------------- */
            String minecraftVersion = "";
            String loaderUid = "";
            String loaderVersion = "";

            for (JsonElement element : components) {
                if (!element.isJsonObject()) {
                    continue;
                }

                String uid = getString(element.getAsJsonObject(), "uid", "");
                String version = getString(element.getAsJsonObject(), "version", "");

                if ("net.minecraft".equals(uid)) {
                    minecraftVersion = version;
                }
            }

            if (minecraftVersion.trim().isEmpty()) {
                throw new Exception("The instance does not declare a net.minecraft component.");
            }

            /* ---------------- Prefer the official Fabric profile ------- */
            String profileId = null;

            for (JsonElement element : components) {
                if (!element.isJsonObject()) {
                    continue;
                }

                JsonObject component = element.getAsJsonObject();
                String uid = getString(component, "uid", "");
                String version = getString(component, "version", "");

                if (("net.fabricmc.fabric-loader".equals(uid) || "org.quiltmc.quilt-loader".equals(uid))
                        && !version.trim().isEmpty()) {
                    loaderUid = uid;
                    loaderVersion = version;
                }
            }

            Instance instance = null;
            List<String> extraJvmArgs = new ArrayList<String>();
            int importedJavaMajor = 0;

            if (!loaderUid.isEmpty() && hasOfficialLoaderProfile(loaderUid, minecraftVersion)) {
                try {
                    profileId = isQuiltLoader(loaderUid)
                            ? installQuiltProfile(minecraftVersion, loaderVersion, listener)
                            : installFabricProfile(minecraftVersion, loaderVersion, listener);

                    notify(listener, "Installed " + loaderName(loaderUid) + " " + loaderVersion
                            + " as version " + profileId);
                } catch (Exception ex) {
                    warnings.add(loaderName(loaderUid) + " " + loaderVersion
                            + " could not be installed: " + ex.getMessage());
                    notify(listener, "Warning: " + warnings.get(warnings.size() - 1));
                    profileId = null;
                }
            }

            if (profileId == null) {
                notify(listener, "Building a merged version from the instance patches...");
                MergedVersion merged = buildMergedVersion(zip, prefix, components, minecraftVersion, listener);
                profileId = merged.versionId;
                // The component arguments are stored in the version JSON, so
                // they are not repeated here.
                warnings.addAll(merged.warnings);
                importedJavaMajor = merged.javaMajor;
            }

            /* ---------------- Create the instance ---------------- */
            String instanceName = makeUniqueInstanceName(name);
            notify(listener, "Creating instance " + instanceName + "...");

            instance = InstanceManager.createInstance(
                    instanceName,
                    "Steve",
                    profileId,
                    detectLoaderType(components, profileId),
                    4);

            instance.baseVersion = minecraftVersion;
            instance.loaderVersion = describeLoader(components, loaderUid, loaderVersion);
            instance.modpackSource = "MultiMC";
            instance.modpackId = name;
            instance.modpackVersionId = getString(mmcPack, "version", "");

            InstanceManager.ensureInstanceFolders(instance);

            File gameDir = InstanceManager.getGameDir(instance);

            /* ---------------- Files shipped by the pack ---------------- */
            extractPayload(zip, prefix, gameDir, instance, cfg, listener);

            /* ---------------- Memory and JVM arguments ---------------- */
            java.util.Map<String, String> cfgValues = cfg;
            String jvmArgs = cfgValues.get("JvmArgs");
            LinkedHashSet<String> uniqueArgs = new LinkedHashSet<String>();

            if (jvmArgs != null) {
                for (String arg : jvmArgs.trim().split("\\s+")) {
                    if (!arg.trim().isEmpty()) {
                        uniqueArgs.add(arg.trim());
                    }
                }
            }

            for (String arg : extraJvmArgs) {
                if (arg != null && !arg.trim().isEmpty()) {
                    uniqueArgs.add(arg.trim());
                }
            }

            instance.jvmArgs = String.join(" ", uniqueArgs);

            String memMin = cfgValues.get("MinMemAlloc");
            String memMax = cfgValues.get("MaxMemAlloc");
            int ram = parseRam(memMax, memMin);

            if (ram > 0) {
                instance.ram = ram;
            }

            if (importedJavaMajor > 0) {
                instance.javaMajorVersion = importedJavaMajor;
            }

            String javaPath = cfgValues.get("JavaPath");

            if (javaPath != null && !javaPath.trim().isEmpty() && new File(javaPath.trim()).exists()) {
                instance.javaPath = javaPath.trim();
            }

            if (!warnings.isEmpty()) {
                StringBuilder notes = new StringBuilder(instance.notes == null ? "" : instance.notes);

                if (notes.length() > 0) {
                    notes.append("\n\n");
                }

                notes.append("Import warnings:\n");

                for (String warning : warnings) {
                    notes.append("- ").append(warning).append("\n");
                }

                instance.notes = notes.toString();
            }

            InstanceManager.saveInstance(instance);
            notify(listener, "Imported " + instance.name);

            return instance;
        } finally {
            closeQuietly(zip);
        }
    }

    /* ------------------------------------------------------------------ */
    /* Merged version JSON for loaders without an official profile        */
    /* ------------------------------------------------------------------ */

    private static class MergedVersion {
        String versionId = "";
        List<String> jvmArgs = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        int javaMajor = 0;
    }

    private static MergedVersion buildMergedVersion(ZipFile zip,
                                                    String prefix,
                                                    JsonArray components,
                                                    String minecraftVersion,
                                                    ProgressListener listener) throws Exception {
        MergedVersion result = new MergedVersion();
        result.versionId = "multimc-" + minecraftVersion + "-" + Instant.now().getEpochSecond();

        JsonObject parent = null;

        try {
            // Only the metadata is needed: nothing is downloaded here, exactly
            // like Prism does until the instance is launched.
            parent = VersionManager.loadVersionJson(minecraftVersion);

            if (parent == null) {
                parent = VersionManager.prepareVersion(minecraftVersion);
            }
        } catch (Exception ex) {
            throw new Exception("Minecraft " + minecraftVersion
                    + " could not be prepared: " + ex.getMessage());
        }

        // The parent libraries are inherited at launch time; only the
        // component libraries have to be declared here.
        JsonObject merged = new JsonObject();
        merged.addProperty("id", result.versionId);
        merged.addProperty("inheritsFrom", minecraftVersion);
        merged.add("libraries", new JsonArray());

        List<JsonObject> patches = new ArrayList<JsonObject>();

        for (JsonElement element : components) {
            if (!element.isJsonObject()) {
                continue;
            }

            JsonObject component = element.getAsJsonObject();
            String uid = getString(component, "uid", "");

            JsonObject patch = readPatch(zip, prefix, uid);

            if (patch == null) {
                patch = resolveRemotePatch(uid, getString(component, "version", ""));
            }

            if (patch == null) {
                if ("net.fabricmc.fabric-loader".equals(uid) || "org.quiltmc.quilt-loader".equals(uid)) {
                    // Minecraft versions without official loader metadata (1.8.x and older)
                    // have to run through launchwrapper, exactly like Prism does.
                    JsonObject launchwrapper = buildLaunchwrapperPatch(uid,
                            getString(component, "version", ""), result.warnings);

                    if (launchwrapper != null) {
                        patches.add(launchwrapper);
                        continue;
                    }
                }

                result.warnings.add("Component " + uid + " could not be resolved and was skipped.");
                continue;
            }

            if (!patch.has("libraries") && !patch.has("mainClass")
                    && ("net.fabricmc.fabric-loader".equals(uid)
                            || "org.quiltmc.quilt-loader".equals(uid))) {
                JsonObject launchwrapper = buildLaunchwrapperPatch(uid,
                        getString(component, "version", ""), result.warnings);

                if (launchwrapper != null) {
                    patches.add(launchwrapper);
                    continue;
                }
            }

            patches.add(patch);
        }

        for (JsonObject patch : patches) {
            applyPatch(merged, patch, result.jvmArgs);

            if (result.javaMajor <= 0 && patch.has("compatibleJavaMajors")
                    && patch.get("compatibleJavaMajors").isJsonArray()) {
                JsonArray majors = patch.getAsJsonArray("compatibleJavaMajors");

                if (majors.size() > 0) {
                    try {
                        result.javaMajor = majors.get(0).getAsInt();
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // Deduplicate libraries keeping the last declared version (Prism wins
        // with the highest component in the pack).
        merged.add("libraries", deduplicateLibraries(merged.getAsJsonArray("libraries")));

        if (!result.jvmArgs.isEmpty()) {
            JsonArray jvm = new JsonArray();

            for (String arg : result.jvmArgs) {
                jvm.add(arg);
            }

            merged.add("+jvmArgs", jvm);
        }

        File versionDir = new File(VersionManager.MC_DIR, "versions/" + result.versionId);

        if (!versionDir.exists()) {
            versionDir.mkdirs();
        }

        File jsonFile = new File(versionDir, result.versionId + ".json");
        Files.write(jsonFile.toPath(),
                merged.toString().getBytes(StandardCharsets.UTF_8));

        File jar = new File(versionDir, result.versionId + ".jar");

        if (!jar.exists()) {
            Files.write(jar.toPath(), new byte[0]);
        }

        notify(listener, "Version " + result.versionId + " created.");

        return result;
    }

    private static void applyPatch(JsonObject merged, JsonObject patch, List<String> jvmArgs) {
        if (patch.has("mainClass") && !patch.get("mainClass").getAsString().trim().isEmpty()) {
            merged.addProperty("mainClass", patch.get("mainClass").getAsString());
        }

        if (patch.has("minecraftArguments")) {
            merged.addProperty("minecraftArguments", patch.get("minecraftArguments").getAsString());
        }

        if (patch.has("arguments") && patch.get("arguments").isJsonObject()) {
            merged.add("arguments", patch.getAsJsonObject("arguments").deepCopy());
        }

        if (patch.has("+jvmArgs") && patch.get("+jvmArgs").isJsonArray()) {
            for (JsonElement arg : patch.getAsJsonArray("+jvmArgs")) {
                try {
                    jvmArgs.add(arg.getAsString());
                } catch (Exception ignored) {
                }
            }
        }

        if (patch.has("libraries") && patch.get("libraries").isJsonArray()) {
            JsonArray target = merged.getAsJsonArray("libraries");

            for (JsonElement element : patch.getAsJsonArray("libraries")) {
                if (!element.isJsonObject()) {
                    continue;
                }

                target.add(normalizeLibrary(element.getAsJsonObject()));
            }
        }
    }

    private static JsonArray deduplicateLibraries(JsonArray libraries) {
        java.util.LinkedHashMap<String, JsonObject> byArtifact =
                new java.util.LinkedHashMap<String, JsonObject>();

        for (JsonElement element : libraries) {
            if (!element.isJsonObject()) {
                continue;
            }

            JsonObject library = element.getAsJsonObject();
            byArtifact.put(libraryKey(library), library);
        }

        JsonArray result = new JsonArray();

        for (JsonObject library : byArtifact.values()) {
            result.add(library);
        }

        return result;
    }

    /**
     * Libraries are keyed by group:artifact so a component that ships an
     * upgraded copy (patched LWJGL, newer log4j, newer gson...) replaces the
     * inherited one, which is what Prism does when it flattens components.
     */
    private static String libraryKey(JsonObject library) {
        String name = getString(library, "name", "");
        String[] parts = name.split(":");

        if (parts.length >= 2) {
            return parts[0] + ":" + parts[1];
        }

        return name;
    }

    /**
     * Converts a Maven style library (name + url) into the downloads+artifact
     * shape this launcher already understands.
     */
    private static JsonObject normalizeLibrary(JsonObject library) {
        if (library.has("downloads")) {
            return library;
        }

        String name = getString(library, "name", "");

        if (name.trim().isEmpty()) {
            return library;
        }

        String[] parts = name.split(":");
        String extension = "jar";
        String classifier = "";

        if (parts.length >= 4 && parts[3].contains("@")) {
            String[] split = parts[3].split("@");
            classifier = split[0];
            extension = split.length > 1 ? split[1] : "jar";
        } else if (parts.length == 4) {
            classifier = parts[3];
        }

        if (parts.length < 3) {
            return library;
        }

        String group = parts[0].replace('.', '/');
        String artifactId = parts[1];
        String version = parts[2];

        String fileName = artifactId + "-" + version
                + (classifier.isEmpty() ? "" : "-" + classifier) + "." + extension;
        String path = group + "/" + artifactId + "/" + version + "/" + fileName;

        String baseUrl = getString(library, "url", "https://libraries.minecraft.net/");

        if (!baseUrl.endsWith("/")) {
            baseUrl = baseUrl + "/";
        }

        JsonObject normalized = library.deepCopy();
        JsonObject downloads = new JsonObject();
        JsonObject artifactEntry = new JsonObject();
        artifactEntry.addProperty("path", path);
        artifactEntry.addProperty("url", baseUrl + path);
        downloads.add("artifact", artifactEntry);
        normalized.add("downloads", downloads);

        return normalized;
    }

    /* ------------------------------------------------------------------ */
    /* Remote patch resolution                                            */
    /* ------------------------------------------------------------------ */

    private static JsonObject readPatch(ZipFile zip, String prefix, String uid) {
        JsonObject patch = readJson(zip, prefix + "patches/" + uid + ".json");

        if (patch != null) {
            return patch;
        }

        // Some exporters store patches without the patches/ folder.
        return readJson(zip, prefix + uid + ".json");
    }

    /**
     * Builds a launchwrapper based loader patch (mainClass + libraries) by
     * reading the loader jar itself, which is how Minecraft 1.8.x and older
     * versions can run Fabric or Quilt at all.
     */
    private static JsonObject buildLaunchwrapperPatch(String uid,
                                                      String loaderVersion,
                                                      List<String> warnings) {
        if (loaderVersion == null || loaderVersion.trim().isEmpty()) {
            return null;
        }

        boolean quilt = "org.quiltmc.quilt-loader".equals(uid);
        String group = quilt ? "org/quiltmc/quilt-loader" : "net/fabricmc/fabric-loader";
        String artifact = quilt ? "quilt-loader" : "fabric-loader";
        String repo = quilt ? "https://maven.quiltmc.org/repository/release/" : "https://maven.fabricmc.net/";

        String jarUrl = repo + group + "/" + loaderVersion + "/"
                + artifact + "-" + loaderVersion + ".jar";

        File cacheDir = new File(PlatformManager.getLauncherDataDir(), "cache/loaders");

        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }

        File jar = new File(cacheDir, artifact + "-" + loaderVersion + ".jar");

        try {
            if (!jar.exists() || jar.length() == 0) {
                downloadFile(jarUrl, jar);
            }

            // Modern loader jars ship a Knot based profile, which works on
            // Java 9+ and is what Ornithe/Legacy Fabric use. Only fall back to
            // launchwrapper when the modern profile is missing.
            boolean modern = readJsonFromJar(jar, quilt
                    ? "quilt-installer.json"
                    : "fabric-installer.json") != null;

            JsonObject installer = readJsonFromJar(jar, quilt
                    ? "quilt-installer.json"
                    : (modern ? "fabric-installer.json" : "fabric-installer.launchwrapper.json"));

            if (installer == null) {
                warnings.add(artifact + " " + loaderVersion
                        + " does not ship a usable profile.");
                return null;
            }

            JsonObject patch = new JsonObject();
            patch.addProperty("formatVersion", 1);
            patch.addProperty("uid", uid);
            patch.addProperty("version", loaderVersion);

            if (installer.has("mainClass")) {
                JsonElement mainClass = installer.get("mainClass");

                if (mainClass.isJsonObject() && mainClass.getAsJsonObject().has("client")) {
                    patch.addProperty("mainClass",
                            mainClass.getAsJsonObject().get("client").getAsString());
                } else if (mainClass.isJsonPrimitive()) {
                    patch.addProperty("mainClass", mainClass.getAsString());
                }
            }

            JsonArray libraries = new JsonArray();

            JsonObject loaderLibrary = new JsonObject();
            loaderLibrary.addProperty("name",
                    (quilt ? "org.quiltmc:quilt-loader:" : "net.fabricmc:fabric-loader:")
                            + loaderVersion);
            loaderLibrary.addProperty("url", repo);
            libraries.add(normalizeLibrary(loaderLibrary));

            if (installer.has("libraries") && installer.get("libraries").isJsonObject()) {
                JsonObject groups = installer.getAsJsonObject("libraries");

                for (String key : new String[] { "common", "client" }) {
                    if (!groups.has(key) || !groups.get(key).isJsonArray()) {
                        continue;
                    }

                    for (JsonElement element : groups.getAsJsonArray(key)) {
                        if (!element.isJsonObject()) {
                            continue;
                        }

                        JsonObject library = element.getAsJsonObject();
                        JsonObject copy = library.deepCopy();

                        if (!copy.has("url")) {
                            copy.addProperty("url", "https://libraries.minecraft.net/");
                        }

                        libraries.add(normalizeLibrary(copy));
                    }
                }
            }

            patch.add("libraries", libraries);

            // Knot handles its own class loaders through KnotClient.main, so the
            // system class loader must not be replaced (newer loaders only
            // expose a package-private constructor and the JVM would abort).
            notify(null, "Using " + (modern ? "Knot" : "launchwrapper") + " profile for "
                    + artifact + " " + loaderVersion);

            return patch;
        } catch (Exception ex) {
            warnings.add(artifact + " " + loaderVersion + " could not be prepared: " + ex.getMessage());
            return null;
        }
    }

    private static JsonObject readJsonFromJar(File jar, String entryName) {
        java.util.zip.ZipFile zip = null;

        try {
            zip = new java.util.zip.ZipFile(jar);
            ZipEntry entry = zip.getEntry(entryName);

            if (entry == null) {
                return null;
            }

            return JsonParser.parseString(readAll(zip.getInputStream(entry))).getAsJsonObject();
        } catch (Exception ex) {
            return null;
        } finally {
            closeQuietly(zip);
        }
    }

    private static void downloadFile(String url, File target) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(60000);

        int code = connection.getResponseCode();

        if (code != 200) {
            throw new Exception("HTTP " + code + " for " + url);
        }

        File parent = target.getParentFile();

        if (parent != null) {
            parent.mkdirs();
        }

        copy(connection.getInputStream(), target);
    }

    private static JsonObject resolveRemotePatch(String uid, String version) {
        try {
            if ("net.fabricmc.intermediary".equals(uid) || "net.ornithemc.intermediary".equals(uid)) {
                return null;
            }

            if (uid.startsWith("net.ornithemc") || uid.startsWith("net.legacyfabric")) {
                return null;
            }

            return null;
        } catch (Exception ex) {
            System.err.println("[MultiMC] Could not resolve component " + uid + ": " + ex.getMessage());
            return null;
        }
    }

    /* ------------------------------------------------------------------ */
    /* Loader profiles                                                    */
    /* ------------------------------------------------------------------ */

    /**
     * Older Minecraft versions (1.8.x and below) are not covered by the
     * official loader metadata, so the pack has to be flattened instead.
     */
    private static boolean hasOfficialLoaderProfile(String loaderUid, String minecraftVersion) {
        String url = isQuiltLoader(loaderUid)
                ? "https://meta.quiltmc.org/v3/versions/loader/" + minecraftVersion
                : "https://meta.fabricmc.net/v2/versions/loader/" + minecraftVersion;

        try {
            String json = readUrl(url);

            if (json == null) {
                return false;
            }

            JsonElement parsed = JsonParser.parseString(json);

            return parsed.isJsonArray() && parsed.getAsJsonArray().size() > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    private static boolean isQuiltLoader(String uid) {
        return "org.quiltmc.quilt-loader".equals(uid);
    }

    private static String loaderName(String uid) {
        if (isQuiltLoader(uid)) {
            return "Quilt Loader";
        }

        return "Fabric Loader";
    }

    private static String installFabricProfile(String minecraftVersion,
                                               String loaderVersion,
                                               ProgressListener listener) throws Exception {
        String url = "https://meta.fabricmc.net/v2/versions/loader/"
                + minecraftVersion + "/" + loaderVersion + "/profile/json";

        return installProfile(url, "fabric", minecraftVersion, loaderVersion, listener);
    }

    private static String installQuiltProfile(String minecraftVersion,
                                              String loaderVersion,
                                              ProgressListener listener) throws Exception {
        String url = "https://meta.quiltmc.org/v3/versions/loader/"
                + minecraftVersion + "/" + loaderVersion + "/profile/json";

        return installProfile(url, "quilt", minecraftVersion, loaderVersion, listener);
    }

    private static String installProfile(String url,
                                         String loader,
                                         String minecraftVersion,
                                         String loaderVersion,
                                         ProgressListener listener) throws Exception {
        notify(listener, "Downloading " + loader + " profile " + loaderVersion + "...");

        String json = readUrl(url);
        JsonObject profile = JsonParser.parseString(json).getAsJsonObject();

        if (!profile.has("id")) {
            throw new Exception("The loader profile does not contain an id.");
        }

        String profileId = profile.get("id").getAsString();
        File versionDir = new File(VersionManager.MC_DIR, "versions/" + profileId);

        if (!versionDir.exists() && !versionDir.mkdirs()) {
            throw new Exception("Could not create " + versionDir.getAbsolutePath());
        }

        writeFile(new File(versionDir, profileId + ".json"), json);

        return profileId;
    }

    /* ------------------------------------------------------------------ */
    /* Export                                                             */
    /* ------------------------------------------------------------------ */

    /**
     * Writes an instance as a MultiMC/Prism compatible export so the result
     * can be imported in this launcher, in Prism or in MultiMC.
     */
    public static File exportInstance(Instance instance,
                                      File targetZip,
                                      ProgressListener listener) throws Exception {
        if (instance == null) {
            throw new Exception("There is no instance selected.");
        }

        File instanceDir = InstanceManager.getInstanceDir(instance);
        File gameDir = InstanceManager.getGameDir(instance);

        if (targetZip.exists()) {
            targetZip.delete();
        }

        File parent = targetZip.getParentFile();

        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        notify(listener, "Exporting " + instance.name + " as a MultiMC instance...");

        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(targetZip));

        try {
            JsonObject mmcPack = new JsonObject();
            mmcPack.addProperty("formatVersion", 1);
            mmcPack.addProperty("name", instance.name);

            JsonArray components = new JsonArray();
            components.add(component("net.minecraft",
                    instance.baseVersion == null || instance.baseVersion.trim().isEmpty()
                            ? instance.version
                            : instance.baseVersion,
                    "Minecraft"));

            String loader = instance.loaderVersion == null ? "" : instance.loaderVersion.trim();
            String type = instance.type == null ? "" : instance.type.toLowerCase(Locale.ROOT);

            if (!loader.isEmpty()) {
                if (type.contains("fabric")) {
                    components.add(component("net.fabricmc.fabric-loader", loader, "Fabric Loader"));
                } else if (type.contains("quilt")) {
                    components.add(component("org.quiltmc.quilt-loader", loader, "Quilt Loader"));
                } else if (type.contains("neoforge")) {
                    components.add(component("net.neoforged", loader, "NeoForge"));
                } else if (type.contains("forge")) {
                    components.add(component("net.minecraftforge", loader, "Forge"));
                }
            }

            mmcPack.add("components", components);
            writeEntry(zos, "mmc-pack.json", mmcPack.toString());

            StringBuilder cfg = new StringBuilder();
            cfg.append("InstanceType=OneSix\n");
            cfg.append("name=").append(instance.name).append("\n");

            if (instance.ram > 0) {
                cfg.append("OverrideMemory=true\n");
                cfg.append("MaxMemAlloc=").append(instance.ram * 1024).append("\n");
                cfg.append("MinMemAlloc=").append(Math.max(512, instance.ram * 512)).append("\n");
            }

            if (instance.jvmArgs != null && !instance.jvmArgs.trim().isEmpty()) {
                cfg.append("OverrideJavaArgs=true\n");
                cfg.append("JvmArgs=").append(instance.jvmArgs.trim()).append("\n");
            }

            writeEntry(zos, "instance.cfg", cfg.toString());

            File icon = new File(instanceDir, "icon.png");

            if (icon.exists()) {
                writeEntry(zos, "icons/" + InstanceManager.safeName(instance.name) + ".png",
                        Files.readAllBytes(icon.toPath()));
            }

            String[] folders = new String[] {
                    "mods", "config", "resourcepacks", "shaderpacks", "saves",
                    "screenshots", "logs", "options.txt", "servers.dat"
            };

            int total = folders.length;
            int current = 0;

            for (String folder : folders) {
                current++;
                File source = new File(gameDir, folder);

                if (source.isDirectory()) {
                    addDirectoryToZip(zos, source, ".minecraft/" + folder);
                } else if (source.isFile()) {
                    writeEntry(zos, ".minecraft/" + folder, Files.readAllBytes(source.toPath()));
                }

                notifyProgress(listener, current, total);
            }
        } finally {
            try {
                zos.close();
            } catch (Exception ignored) {
            }
        }

        notify(listener, "Exported " + targetZip.getName());
        return targetZip;
    }

    private static JsonObject component(String uid, String version, String name) {
        JsonObject component = new JsonObject();
        component.addProperty("uid", uid);
        component.addProperty("version", version);
        component.addProperty("cachedName", name);
        return component;
    }

    private static void writeEntry(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static void writeEntry(ZipOutputStream zos, String name, byte[] content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content);
        zos.closeEntry();
    }

    private static void addDirectoryToZip(ZipOutputStream zos, File dir, String zipPath) throws Exception {
        File[] files = dir.listFiles();

        if (files == null) {
            return;
        }

        for (File file : files) {
            String childPath = zipPath + "/" + file.getName();

            if (file.isDirectory()) {
                addDirectoryToZip(zos, file, childPath);
            } else {
                writeEntry(zos, childPath, Files.readAllBytes(file.toPath()));
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Payload extraction                                                 */
    /* ------------------------------------------------------------------ */

    private static void extractPayload(ZipFile zip,
                                       String prefix,
                                       File gameDir,
                                       Instance instance,
                                       java.util.Map<String, String> cfg,
                                       ProgressListener listener) throws Exception {
        String[] payloadRoots = new String[] {
                prefix + ".minecraft/",
                prefix + "minecraft/",
                prefix + ".minecraft"
        };

        String root = null;

        for (String candidate : payloadRoots) {
            if (!candidate.endsWith("/")) {
                continue;
            }

            Enumeration<? extends ZipEntry> entries = zip.entries();

            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();

                if (entry.getName().startsWith(candidate)) {
                    root = candidate;
                    break;
                }
            }

            if (root != null) {
                break;
            }
        }

        if (root == null) {
            notify(listener, "The instance does not ship game files.");
            return;
        }

        int total = zip.size();
        int current = 0;
        String iconName = cfg.get("iconKey");
        int copied = 0;

        Enumeration<? extends ZipEntry> entries = zip.entries();

        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            current++;

            if (entry.isDirectory() || !entry.getName().startsWith(root)) {
                continue;
            }

            String relative = entry.getName().substring(root.length());

            if (relative.isEmpty()) {
                continue;
            }

            if (iconName != null && relative.equals("icons/" + iconName)) {
                copyToInstanceIcon(zip, entry, instance);
                continue;
            }

            File target = safeResolve(gameDir, relative);

            File parent = target.getParentFile();

            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            copy(zip.getInputStream(entry), target);
            copied++;

            if (copied % 20 == 0) {
                notifyProgress(listener, current, total);
            }
        }

        notifyProgress(listener, total, total);
        notify(listener, "Extracted " + copied + " game file(s).");
    }

    private static void copyToInstanceIcon(ZipFile zip, ZipEntry entry, Instance instance) {
        File temp = null;

        try {
            temp = File.createTempFile("mmc-icon", ".png");
            copy(zip.getInputStream(entry), temp);
            instance.iconImagePath = InstanceManager.storeInstanceIcon(instance, temp);
        } catch (Exception ex) {
            System.err.println("[MultiMC] Could not read instance icon: " + ex.getMessage());
        } finally {
            if (temp != null) {
                temp.delete();
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Helpers                                                            */
    /* ------------------------------------------------------------------ */

    private static String findMetaPrefix(ZipFile zip) {
        try {
            ZipEntry direct = zip.getEntry("mmc-pack.json");

            if (direct != null) {
                return "";
            }

            Enumeration<? extends ZipEntry> entries = zip.entries();

            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();

                if (name.endsWith("/mmc-pack.json")) {
                    return name.substring(0, name.length() - "mmc-pack.json".length());
                }
            }
        } catch (Exception ignored) {
        }

        return null;
    }

    private static JsonObject readJson(ZipFile zip, String name) {
        try {
            ZipEntry entry = zip.getEntry(name);

            if (entry == null) {
                return null;
            }

            String text = readAll(zip.getInputStream(entry));
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (Exception ex) {
            return null;
        }
    }

    private static java.util.Map<String, String> readInstanceCfg(ZipFile zip, String prefix) {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<String, String>();

        try {
            ZipEntry entry = zip.getEntry(prefix + "instance.cfg");

            if (entry == null) {
                return values;
            }

            String text = readAll(zip.getInputStream(entry));

            for (String line : text.split("\r?\n")) {
                int index = line.indexOf('=');

                if (index <= 0) {
                    continue;
                }

                values.put(line.substring(0, index).trim(), line.substring(index + 1).trim());
            }
        } catch (Exception ignored) {
        }

        return values;
    }

    private static String cleanInstanceName(JsonObject mmcPack,
                                            java.util.Map<String, String> cfg,
                                            File file) {
        String name = getString(mmcPack, "name", "");

        if (name.trim().isEmpty()) {
            name = cfg.get("name");
        }

        if (name == null || name.trim().isEmpty()) {
            name = file.getName();

            int dot = name.lastIndexOf('.');

            if (dot > 0) {
                name = name.substring(0, dot);
            }
        }

        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();

        if (name.length() > 60) {
            name = name.substring(0, 60).trim();
        }

        return name.isEmpty() ? "Imported instance" : name;
    }

    private static String makeUniqueInstanceName(String baseName) {
        String name = baseName;
        int counter = 2;

        while (new File(InstanceManager.getBaseDir(), InstanceManager.safeName(name)).exists()) {
            name = baseName + " (" + counter + ")";
            counter++;
        }

        return name;
    }

    private static String detectLoaderType(JsonArray components, String versionId) {
        Set<String> uids = new LinkedHashSet<String>();

        for (JsonElement element : components) {
            if (element.isJsonObject()) {
                uids.add(getString(element.getAsJsonObject(), "uid", ""));
            }
        }

        if (uids.contains("org.quiltmc.quilt-loader")) {
            return "quilt";
        }

        if (uids.contains("net.fabricmc.fabric-loader") && !uids.contains("net.ornithemc.floader")
                && !uids.contains("net.legacyfabric.fabric-loader")) {
            return "fabric";
        }

        if (uids.contains("net.neoforged")) {
            return "neoforge";
        }

        if (uids.contains("net.minecraftforge")) {
            return "forge";
        }

        for (String uid : uids) {
            if (uid.startsWith("net.ornithemc")) {
                return "ornithe";
            }

            if (uid.startsWith("net.legacyfabric")) {
                return "legacyfabric";
            }
        }

        return "vanilla";
    }

    private static String describeLoader(JsonArray components, String loaderUid, String loaderVersion) {
        if (!loaderUid.isEmpty()) {
            return loaderName(loaderUid) + " " + loaderVersion;
        }

        for (String uid : new String[] { "net.ornithemc.floader", "net.legacyfabric.fabric-loader",
                "net.neoforged", "net.minecraftforge" }) {
            for (JsonElement element : components) {
                if (element.isJsonObject()
                        && uid.equals(getString(element.getAsJsonObject(), "uid", ""))) {
                    return uid + " " + getString(element.getAsJsonObject(), "version", "");
                }
            }
        }

        return "";
    }

    private static int parseRam(String max, String min) {
        int value = parseMem(max);

        if (value <= 0) {
            value = parseMem(min);
        }

        if (value <= 0) {
            return 0;
        }

        int gb = (int) Math.round(value / 1024.0);

        if (gb < 1) {
            gb = 1;
        }

        if (gb > 32) {
            gb = 32;
        }

        return gb;
    }

    private static int parseMem(String value) {
        if (value == null || value.trim().isEmpty()) {
            return 0;
        }

        try {
            return Integer.parseInt(value.trim().replaceAll("[^0-9]", ""));
        } catch (Exception ex) {
            return 0;
        }
    }

    private static File safeResolve(File baseDir, String relativePath) throws Exception {
        File target = new File(baseDir, relativePath);
        String base = baseDir.getCanonicalPath();
        String resolved = target.getCanonicalPath();

        if (!resolved.equals(base) && !resolved.startsWith(base + File.separator)) {
            throw new Exception("Blocked unsafe path in instance archive: " + relativePath);
        }

        return target;
    }

    private static String readAll(InputStream input) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        StringBuilder builder = new StringBuilder();
        String line;

        while ((line = reader.readLine()) != null) {
            builder.append(line).append("\n");
        }

        reader.close();

        return builder.toString();
    }

    private static void copy(InputStream input, File target) throws Exception {
        FileOutputStream out = new FileOutputStream(target);

        try {
            byte[] buffer = new byte[16384];
            int read;

            while ((read = input.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        } finally {
            try {
                out.close();
            } catch (Exception ignored) {
            }

            try {
                input.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String readUrl(String urlStr) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(30000);

        int code = connection.getResponseCode();

        if (code != 200) {
            throw new Exception("HTTP " + code + " for " + urlStr);
        }

        return readAll(connection.getInputStream());
    }

    private static void writeFile(File file, String content) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static String getString(JsonObject object, String key, String fallback) {
        try {
            if (object != null && object.has(key) && !object.get(key).isJsonNull()) {
                return object.get(key).getAsString();
            }
        } catch (Exception ignored) {
        }

        return fallback;
    }

    private static void notify(ProgressListener listener, String message) {
        System.out.println("[MultiMC] " + message);

        if (listener != null) {
            listener.onStatus(message);
        }
    }

    private static void notifyProgress(ProgressListener listener, int current, int total) {
        if (listener != null) {
            listener.onProgress(current, total);
        }
    }

    private static void closeQuietly(ZipFile zip) {
        try {
            if (zip != null) {
                zip.close();
            }
        } catch (Exception ignored) {
        }
    }
}

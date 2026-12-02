package launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class ModpackManager {

    private static final String USER_AGENT = "EchoLauncher/1.0";

    public interface ProgressListener {
        void onStatus(String status);

        void onProgress(int current, int total);
    }

    public static Instance importModpack(File file, String curseForgeApiKey) throws Exception {
        return importModpack(file, curseForgeApiKey, null);
    }

    public static Instance importModpack(File file,
                                         String curseForgeApiKey,
                                         ProgressListener listener) throws Exception {
        if (file == null || !file.exists()) {
            throw new Exception("Invalid modpack file.");
        }

        if (MultiMCImporter.isMultiMCInstance(file)) {
            return MultiMCImporter.importInstance(file, curseForgeApiKey, listener);
        }

        if (isModrinthPack(file)) {
            return importModrinthPack(file, listener);
        }

        if (isCurseForgePack(file)) {
            return importCurseForgePack(file, curseForgeApiKey, listener);
        }

        throw new Exception("Unrecognized format. Use a .mrpack, a CurseForge .zip modpack"
                    + " or a MultiMC/Prism instance export (.zip with mmc-pack.json).");
    }

    /**
     * Imports a modpack from a Modrinth/CurseForge page URL or from a direct
     * .mrpack/.zip download URL.
     */
    public static Instance importFromUrl(String url,
                                         String curseForgeApiKey,
                                         File cacheDir,
                                         ProgressListener listener) throws Exception {
        if (url == null || url.trim().isEmpty()) {
            throw new Exception("Invalid modpack URL.");
        }

        String cleanUrl = url.trim();
        URI uri = URI.create(cleanUrl);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();

        if (cacheDir == null) {
            cacheDir = new File(PlatformManager.getLauncherDataDir(), "tmp-modpacks");
        }

        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }

        if (host.contains("modrinth.com") && !host.startsWith("cdn.")) {
            String slug = extractSlug(path, "modpack", "project");
            String version = extractVersionSegment(path);

            if (slug.isEmpty()) {
                throw new Exception("Could not read the Modrinth modpack slug from the URL.");
            }

            notify(listener, "Resolving Modrinth modpack " + slug + "...");

            List<ModrinthClient.ModVersionFile> files = ModrinthClient.getVersionFiles(
                    slug,
                    "",
                    "modpack",
                    null);

            if (files == null || files.isEmpty()) {
                throw new Exception("No .mrpack versions found for " + slug);
            }

            ModrinthClient.ModVersionFile selected = files.get(0);

            if (!version.isEmpty()) {
                for (ModrinthClient.ModVersionFile candidate : files) {
                    if (version.equalsIgnoreCase(candidate.versionNumber)
                            || version.equalsIgnoreCase(candidate.versionId)
                            || (candidate.versionId != null && candidate.versionId.contains(version))) {
                        selected = candidate;
                        break;
                    }
                }
            }

            File downloaded = new File(cacheDir, safeFileName(selected.filename));
            downloadFileWithFallback(singleUrl(selected.url), downloaded, null, null, listener);

            return importModpack(downloaded, curseForgeApiKey, listener);
        }

        if (host.contains("curseforge.com")) {
            if (curseForgeApiKey == null || curseForgeApiKey.trim().isEmpty()) {
                throw new Exception("To import CurseForge modpacks you need to configure the API Key.");
            }

            String slug = extractSlug(path, "modpacks", "projects", "modpack");

            if (slug.isEmpty()) {
                throw new Exception("Could not read the CurseForge modpack slug from the URL.");
            }

            notify(listener, "Resolving CurseForge modpack " + slug + "...");

            String projectId = CurseForgeClient.findProjectIdBySlug(
                    curseForgeApiKey,
                    slug,
                    "modpack");

            ModrinthClient.ModVersionFile file = CurseForgeClient.getLatestVersionFile(
                    curseForgeApiKey,
                    projectId,
                    "",
                    "modpack",
                    null);

            File downloaded = new File(cacheDir, safeFileName(file.filename));
            downloadFileWithFallback(singleUrl(file.url), downloaded, null, null, listener);

            return importModpack(downloaded, curseForgeApiKey, listener);
        }

        String fileName = getFileNameFromUrl(cleanUrl);

        if (fileName.isEmpty()) {
            fileName = "modpack.mrpack";
        }

        String lower = fileName.toLowerCase(Locale.ROOT);

        if (!lower.endsWith(".mrpack") && !lower.endsWith(".zip")) {
            fileName = fileName + ".mrpack";
        }

        File downloaded = new File(cacheDir, safeFileName(fileName));
        notify(listener, "Downloading modpack from URL...");
        downloadFileWithFallback(singleUrl(cleanUrl), downloaded, null, null, listener);

        return importModpack(downloaded, curseForgeApiKey, listener);
    }

    private static List<String> singleUrl(String url) {
        List<String> urls = new ArrayList<String>();

        if (url != null && !url.trim().isEmpty()) {
            urls.add(url.trim());
        }

        return urls;
    }

    private static String extractSlug(String path, String... markers) {
        if (path == null) {
            return "";
        }

        String[] segments = path.split("/");

        for (int i = 0; i < segments.length; i++) {
            for (String marker : markers) {
                if (marker.equalsIgnoreCase(segments[i]) && i + 1 < segments.length) {
                    return segments[i + 1];
                }
            }
        }

        return "";
    }

    private static String extractVersionSegment(String path) {
        if (path == null) {
            return "";
        }

        String[] segments = path.split("/");

        for (int i = 0; i < segments.length - 1; i++) {
            if ("version".equalsIgnoreCase(segments[i]) || "versions".equalsIgnoreCase(segments[i])) {
                return segments[i + 1];
            }
        }

        return "";
    }

    /** True when the archive is a MultiMC/Prism instance export, not a modpack. */
    public static boolean isMultiMCInstance(File file) {
        return MultiMCImporter.isMultiMCInstance(file);
    }

    public static boolean isModpack(File file) {
        if (file == null || !file.exists()) {
            return false;
        }

        return isModrinthPack(file) || isCurseForgePack(file);
    }

    private static boolean isModrinthPack(File file) {
        if (file.getName().toLowerCase(Locale.ROOT).endsWith(".mrpack")) {
            return true;
        }

        ZipFile zip = null;

        try {
            zip = new ZipFile(file);
            return zip.getEntry("modrinth.index.json") != null;
        } catch (Exception ignored) {
            return false;
        } finally {
            closeZip(zip);
        }
    }

    private static boolean isCurseForgePack(File file) {
        ZipFile zip = null;

        try {
            zip = new ZipFile(file);
            return zip.getEntry("manifest.json") != null;
        } catch (Exception ignored) {
            return false;
        } finally {
            closeZip(zip);
        }
    }

    private static Instance importModrinthPack(File packFile,
                                               ProgressListener listener) throws Exception {
        ZipFile zip = new ZipFile(packFile);

        try {
            ZipEntry indexEntry = zip.getEntry("modrinth.index.json");

            if (indexEntry == null) {
                throw new Exception("modrinth.index.json not found.");
            }

            JsonObject index = JsonParser.parseReader(
                    new java.io.InputStreamReader(zip.getInputStream(indexEntry), StandardCharsets.UTF_8))
                    .getAsJsonObject();

            String game = getString(index, "game", "minecraft");

            if (!"minecraft".equalsIgnoreCase(game)) {
                throw new Exception("Unsupported modpack game: " + game);
            }

            String name = getString(index, "name", cleanName(packFile.getName()));
            JsonObject dependencies = index.has("dependencies") && index.get("dependencies").isJsonObject()
                    ? index.getAsJsonObject("dependencies")
                    : new JsonObject();

            String minecraftVersion = getString(dependencies, "minecraft", "");

            if (minecraftVersion.trim().isEmpty()) {
                throw new Exception("The modpack does not specify a Minecraft version.");
            }

            String loader = null;
            String loaderVersion = "";

            if (has(dependencies, "fabric-loader")) {
                loader = "fabric";
                loaderVersion = getString(dependencies, "fabric-loader", "");
            } else if (has(dependencies, "quilt-loader")) {
                loader = "quilt";
                loaderVersion = getString(dependencies, "quilt-loader", "");
            } else if (has(dependencies, "neoforge")) {
                loader = "neoforge";
                loaderVersion = getString(dependencies, "neoforge", "");
            } else if (has(dependencies, "forge")) {
                loader = "forge";
                loaderVersion = getString(dependencies, "forge", "");
            }

            String instanceName = makeUniqueInstanceName(name);
            notify(listener, "Creating instance " + instanceName + "...");

            Instance instance = InstanceManager.createInstance(
                    instanceName,
                    "Steve",
                    minecraftVersion,
                    loader == null ? "vanilla" : loader,
                    4);

            instance.loaderVersion = loaderVersion;
            instance.baseVersion = minecraftVersion;
            instance.modpackSource = "Modrinth";
            instance.modpackId = name;
            instance.modpackVersionId = getString(index, "versionId", "");

            InstanceManager.ensureInstanceFolders(instance);

            List<String> warnings = new ArrayList<String>();

            if (loader != null) {
                try {
                    String installed = LoaderInstaller.install(
                            loader,
                            minecraftVersion,
                            loaderVersion,
                            new LoaderInstaller.Progress() {
                                @Override
                                public void status(String message) {
                                    ModpackManager.notify(listener, message);
                                }
                            });

                    if (installed != null && !installed.trim().isEmpty()) {
                        instance.version = installed;
                    }
                } catch (Exception loaderError) {
                    String warning = loader + " " + loaderVersion
                            + " could not be installed automatically: " + loaderError.getMessage();
                    warnings.add(warning);
                    System.err.println("[Modpack] " + warning);
                    notify(listener, warning);
                }
            }

            File gameDir = InstanceManager.getGameDir(instance);

            if (index.has("files") && index.get("files").isJsonArray()) {
                JsonArray files = index.getAsJsonArray("files");
                int total = files.size();
                int current = 0;

                for (JsonElement element : files) {
                    current++;

                    if (!element.isJsonObject()) {
                        continue;
                    }

                    JsonObject fileObj = element.getAsJsonObject();

                    if (!isClientFile(fileObj)) {
                        System.out.println("[Modpack] Skipping server-only file " + getString(fileObj, "path", ""));
                        continue;
                    }

                    String path = getString(fileObj, "path", "");

                    if (path.trim().isEmpty()) {
                        continue;
                    }

                    if (!fileObj.has("downloads") || !fileObj.get("downloads").isJsonArray()) {
                        continue;
                    }

                    List<String> urls = new ArrayList<String>();

                    for (JsonElement download : fileObj.getAsJsonArray("downloads")) {
                        try {
                            String url = download.getAsString();

                            if (url != null && !url.trim().isEmpty()) {
                                urls.add(url);
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    if (urls.isEmpty()) {
                        continue;
                    }

                    String sha1 = getHash(fileObj, "sha1");
                    String sha512 = getHash(fileObj, "sha512");
                    File target = safeResolve(gameDir, path);

                    notify(listener, "Downloading " + path + "...");
                    notifyProgress(listener, current, total);

                    downloadFileWithFallback(urls, target, sha1, sha512, listener);
                }
            }

            // Mods disabled by the pack author inside overrides (mod.jar.disabled).
            enableExplicitlyDisabledIndexFiles(zip, index, gameDir, listener);

            extractOverrides(zip, "overrides/", gameDir);
            extractOverrides(zip, "client-overrides/", gameDir);

            if (!warnings.isEmpty()) {
                StringBuilder notes = new StringBuilder(instance.notes == null ? "" : instance.notes);

                if (notes.length() > 0) {
                    notes.append("\n\n");
                }

                notes.append("Modpack import warnings:\n");

                for (String warning : warnings) {
                    notes.append("- ").append(warning).append("\n");
                }

                instance.notes = notes.toString();
            }

            InstanceManager.saveInstance(instance);
            notify(listener, "Imported " + instance.name);

            return instance;
        } finally {
            closeZip(zip);
        }
    }

    /**
     * Prism/MultiMC honour the "env.unsupported" flag and mods that the pack
     * author shipped disabled as part of the overrides. Index files are always
     * downloaded, so a disabled override (foo.jar.disabled) has to win over the
     * fresh download.
     */
    private static void enableExplicitlyDisabledIndexFiles(ZipFile zip,
                                                          JsonObject index,
                                                          File gameDir,
                                                          ProgressListener listener) throws Exception {
        if (index == null || !index.has("files") || !index.get("files").isJsonArray()) {
            return;
        }

        String[] overrideRoots = new String[] { "overrides/", "client-overrides/" };

        for (JsonElement element : index.getAsJsonArray("files")) {
            if (!element.isJsonObject()) {
                continue;
            }

            String path = getString(element.getAsJsonObject(), "path", "");

            if (path.trim().isEmpty()) {
                continue;
            }

            for (String root : overrideRoots) {
                ZipEntry disabled = zip.getEntry(root + path + ".disabled");

                if (disabled == null) {
                    continue;
                }

                File downloaded = safeResolve(gameDir, path);

                if (downloaded.exists() && downloaded.delete()) {
                    notify(listener, "Keeping " + path + " disabled as the modpack requests.");
                }

                break;
            }
        }
    }

    private static boolean has(JsonObject obj, String key) {
        return obj != null && obj.has(key) && !obj.get(key).isJsonNull();
    }

    private static String getHash(JsonObject fileObj, String algorithm) {
        if (!fileObj.has("hashes") || !fileObj.get("hashes").isJsonObject()) {
            return "";
        }

        return getString(fileObj.getAsJsonObject("hashes"), algorithm, "");
    }

    private static boolean isClientFile(JsonObject fileObj) {
        if (!fileObj.has("env") || !fileObj.get("env").isJsonObject()) {
            return true;
        }

        String client = getString(fileObj.getAsJsonObject("env"), "client", "required");

        return !"unsupported".equalsIgnoreCase(client);
    }

    private static Instance importCurseForgePack(File packFile,
                                                 String apiKey,
                                                 ProgressListener listener) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new Exception("To import CurseForge modpacks you need to configure the API Key.");
        }

        ZipFile zip = new ZipFile(packFile);

        try {
            ZipEntry manifestEntry = zip.getEntry("manifest.json");

            if (manifestEntry == null) {
                throw new Exception("manifest.json not found.");
            }

            JsonObject manifest = JsonParser.parseReader(
                    new java.io.InputStreamReader(zip.getInputStream(manifestEntry), StandardCharsets.UTF_8))
                    .getAsJsonObject();

            String name = getString(manifest, "name", cleanName(packFile.getName()));

            JsonObject minecraft = manifest.getAsJsonObject("minecraft");
            String minecraftVersion = getString(minecraft, "version", "");

            if (minecraftVersion.trim().isEmpty()) {
                throw new Exception("The modpack does not specify a Minecraft version.");
            }

            String loader = null;
            String loaderVersion = "";

            if (minecraft.has("modLoaders") && minecraft.get("modLoaders").isJsonArray()) {
                JsonArray loaders = minecraft.getAsJsonArray("modLoaders");

                for (JsonElement element : loaders) {
                    JsonObject loaderObj = element.getAsJsonObject();
                    String id = getString(loaderObj, "id", "");

                    if (id.toLowerCase(Locale.ROOT).startsWith("fabric-")) {
                        loader = "fabric";
                        loaderVersion = id.substring("fabric-".length());
                    } else if (id.toLowerCase(Locale.ROOT).startsWith("quilt-")) {
                        loader = "quilt";
                        loaderVersion = id.substring("quilt-".length());
                    } else if (id.toLowerCase(Locale.ROOT).startsWith("neoforge-")) {
                        loader = "neoforge";
                        loaderVersion = id.substring("neoforge-".length());
                    } else if (id.toLowerCase(Locale.ROOT).startsWith("forge-")) {
                        loader = "forge";
                        loaderVersion = id.substring("forge-".length());
                    }
                }
            }

            String instanceName = makeUniqueInstanceName(name);
            notify(listener, "Creating instance " + instanceName + "...");

            Instance instance = InstanceManager.createInstance(
                    instanceName,
                    "Steve",
                    minecraftVersion,
                    loader == null ? "vanilla" : loader,
                    4);

            instance.loaderVersion = loaderVersion;
            instance.baseVersion = minecraftVersion;
            instance.modpackSource = "CurseForge";
            instance.modpackId = getString(manifest, "name", name);
            instance.modpackVersionId = getString(manifest, "version", "");

            InstanceManager.ensureInstanceFolders(instance);

            List<String> warnings = new ArrayList<String>();

            if (loader != null) {
                try {
                    String installed = LoaderInstaller.install(
                            loader,
                            minecraftVersion,
                            loaderVersion,
                            new LoaderInstaller.Progress() {
                                @Override
                                public void status(String message) {
                                    ModpackManager.notify(listener, message);
                                }
                            });

                    if (installed != null && !installed.trim().isEmpty()) {
                        instance.version = installed;
                    }
                } catch (Exception loaderError) {
                    String warning = loader + " " + loaderVersion
                            + " could not be installed automatically: " + loaderError.getMessage();
                    warnings.add(warning);
                    System.err.println("[Modpack] " + warning);
                    notify(listener, warning);
                }
            }

            File gameDir = InstanceManager.getGameDir(instance);
            File modsDir = new File(gameDir, "mods");
            modsDir.mkdirs();

            if (manifest.has("files") && manifest.get("files").isJsonArray()) {
                JsonArray files = manifest.getAsJsonArray("files");
                int total = files.size();
                int current = 0;

                for (JsonElement element : files) {
                    current++;

                    JsonObject fileObj = element.getAsJsonObject();

                    String projectId = getString(fileObj, "projectID", "");
                    String fileId = getString(fileObj, "fileID", "");
                    boolean required = !fileObj.has("required") || fileObj.get("required").getAsBoolean();

                    if (!required || projectId.isEmpty() || fileId.isEmpty()) {
                        continue;
                    }

                    notifyProgress(listener, current, total);
                    notify(listener, "Resolving CurseForge file " + projectId + "/" + fileId + "...");

                    String downloadUrl;

                    try {
                        downloadUrl = CurseForgeClient.getFileDownloadUrl(apiKey, projectId, fileId);
                    } catch (Exception ex) {
                        warnings.add("Could not resolve CurseForge file " + projectId + "/" + fileId
                                + ": " + ex.getMessage());
                        continue;
                    }

                    if (downloadUrl == null || downloadUrl.trim().isEmpty()) {
                        warnings.add("CurseForge file has no download URL: " + projectId + "/" + fileId);
                        continue;
                    }

                    String fileName = getFileNameFromUrl(downloadUrl);

                    if (fileName.trim().isEmpty()) {
                        fileName = projectId + "-" + fileId + ".jar";
                    }

                    File target = new File(modsDir, sanitizeFileName(fileName));

                    try {
                        downloadFileWithFallback(
                                singleUrl(downloadUrl),
                                target,
                                null,
                                null,
                                listener);
                    } catch (Exception downloadError) {
                        warnings.add("Could not download " + fileName + ": " + downloadError.getMessage());
                    }
                }
            }

            String overrides = getString(manifest, "overrides", "overrides");
            extractOverrides(zip, overrides + "/", gameDir);

            if (!warnings.isEmpty()) {
                StringBuilder notes = new StringBuilder(instance.notes == null ? "" : instance.notes);

                if (notes.length() > 0) {
                    notes.append("\n\n");
                }

                notes.append("Modpack import warnings:\n");

                for (String warning : warnings) {
                    notes.append("- ").append(warning).append("\n");
                }

                instance.notes = notes.toString();
            }

            InstanceManager.saveInstance(instance);
            notify(listener, "Imported " + instance.name);

            return instance;
        } finally {
            closeZip(zip);
        }
    }

    private static void extractOverrides(ZipFile zip, String prefix, File gameDir) throws Exception {
        if (prefix == null || prefix.trim().isEmpty()) {
            return;
        }

        java.util.Enumeration<? extends ZipEntry> entries = zip.entries();

        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();

            String name = entry.getName().replace("\\", "/");

            if (!name.startsWith(prefix)) {
                continue;
            }

            String relative = name.substring(prefix.length());

            if (relative.trim().isEmpty()) {
                continue;
            }

            File out = safeResolve(gameDir, relative);

            if (entry.isDirectory()) {
                out.mkdirs();
                continue;
            }

            File parent = out.getParentFile();

            if (parent != null) {
                parent.mkdirs();
            }

            InputStream in = zip.getInputStream(entry);

            try {
                FileOutputStream fos = new FileOutputStream(out);

                try {
                    byte[] buffer = new byte[8192];
                    int read;

                    while ((read = in.read(buffer)) != -1) {
                        fos.write(buffer, 0, read);
                    }
                } finally {
                    fos.close();
                }
            } finally {
                in.close();
            }
        }
    }

    private static void downloadFileWithFallback(List<String> urls,
                                                 File target,
                                                 String expectedSha1,
                                                 String expectedSha512,
                                                 ProgressListener listener) throws Exception {
        Exception lastError = null;

        for (String url : urls) {
            try {
                downloadFile(url, target, expectedSha1, expectedSha512);
                return;
            } catch (Exception ex) {
                lastError = ex;
                System.err.println("[Modpack] Download failed from " + url + ": " + ex.getMessage());
            }
        }

        if (lastError != null) {
            throw lastError;
        }

        throw new Exception("No download URL available for " + target.getName());
    }

    private static void downloadFile(String urlStr,
                                     File target,
                                     String expectedSha1,
                                     String expectedSha512) throws Exception {
        File parent = target.getParentFile();

        if (parent != null) {
            parent.mkdirs();
        }

        if (target.exists() && target.length() > 0) {
            if (matchesHashes(target, expectedSha1, expectedSha512)) {
                return;
            }

            target.delete();
        }

        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;

        File tmp = new File(target.getAbsolutePath() + ".tmp");

        try {
            java.net.URL url = URI.create(urlStr).toURL();

            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();

            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " downloading " + urlStr);
            }

            in = conn.getInputStream();
            out = new FileOutputStream(tmp);

            byte[] buffer = new byte[8192];
            int read;

            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }

            out.close();
            out = null;

            if (tmp.length() == 0) {
                throw new Exception("Downloaded file is empty: " + target.getName());
            }

            if (!matchesHashes(tmp, expectedSha1, expectedSha512)) {
                tmp.delete();
                throw new Exception("Hash mismatch for " + target.getName());
            }

            if (target.exists()) {
                target.delete();
            }

            if (!tmp.renameTo(target)) {
                throw new Exception("Could not move file to " + target.getAbsolutePath());
            }
        } finally {
            if (out != null) {
                out.close();
            }

            if (in != null) {
                in.close();
            }

            if (conn != null) {
                conn.disconnect();
            }

            if (tmp.exists() && (!target.exists() || target.length() == 0)) {
                tmp.delete();
            }
        }
    }

    private static boolean matchesHashes(File file, String expectedSha1, String expectedSha512) {
        try {
            if (expectedSha1 != null && !expectedSha1.trim().isEmpty()) {
                String actual = hash(file, "SHA-1");

                if (!actual.equalsIgnoreCase(expectedSha1.trim())) {
                    return false;
                }
            }

            if (expectedSha512 != null && !expectedSha512.trim().isEmpty()) {
                String actual = hash(file, "SHA-512");

                if (!actual.equalsIgnoreCase(expectedSha512.trim())) {
                    return false;
                }
            }

            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static String hash(File file, String algorithm) throws Exception {
        MessageDigest digest = MessageDigest.getInstance(algorithm);
        InputStream in = new java.io.FileInputStream(file);

        try {
            byte[] buffer = new byte[8192];
            int read;

            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        } finally {
            in.close();
        }

        byte[] bytes = digest.digest();
        StringBuilder sb = new StringBuilder();

        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }

        return sb.toString();
    }

    private static File safeResolve(File baseDir, String relativePath) throws Exception {
        if (relativePath == null || relativePath.trim().isEmpty()) {
            throw new Exception("Invalid empty path in modpack.");
        }

        String normalized = relativePath.replace("\\", "/");

        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }

        File target = new File(baseDir, normalized);

        String base = baseDir.getCanonicalPath();
        String out = target.getCanonicalPath();

        if (!out.equals(base) && !out.startsWith(base + File.separator)) {
            throw new Exception("Unsafe path in modpack: " + relativePath);
        }

        return target;
    }

    private static String makeUniqueInstanceName(String preferred) {
        if (preferred == null || preferred.trim().isEmpty()) {
            preferred = "Imported Modpack";
        }

        String base = preferred.trim();
        String name = base;
        int index = 2;

        while (new File(InstanceManager.getBaseDir(), InstanceManager.safeName(name)).exists()) {
            name = base + " " + index;
            index++;
        }

        return name;
    }

    private static String cleanName(String fileName) {
        if (fileName == null) {
            return "Imported Modpack";
        }

        String name = fileName;

        if (name.toLowerCase(Locale.ROOT).endsWith(".mrpack")) {
            name = name.substring(0, name.length() - ".mrpack".length());
        }

        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            name = name.substring(0, name.length() - ".zip".length());
        }

        name = name.replace("_", " ").replace("-", " ").trim();

        return name.isEmpty() ? "Imported Modpack" : name;
    }

    private static String getFileNameFromUrl(String url) {
        try {
            String clean = url;

            int q = clean.indexOf("?");

            if (q >= 0) {
                clean = clean.substring(0, q);
            }

            int slash = clean.lastIndexOf("/");

            if (slash >= 0) {
                clean = clean.substring(slash + 1);
            }

            return URLDecoder.decode(clean, "UTF-8");
        } catch (Exception ex) {
            return "";
        }
    }

    private static String safeFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "modpack.mrpack";
        }

        return sanitizeFileName(name);
    }

    private static String sanitizeFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "downloaded-file.jar";
        }

        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }

        try {
            return obj.get(key).getAsString();
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static void notify(ProgressListener listener, String message) {
        System.out.println("[Modpack] " + message);

        if (listener != null) {
            listener.onStatus(message);
        }
    }

    private static void notifyProgress(ProgressListener listener, int current, int total) {
        if (listener != null) {
            listener.onProgress(current, total);
        }
    }

    private static void closeZip(ZipFile zip) {
        try {
            if (zip != null) {
                zip.close();
            }
        } catch (Exception ignored) {
        }
    }
}
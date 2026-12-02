package launcher;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Installs mod loaders into the shared Minecraft directory.
 *
 * Fabric and Quilt expose a launcher profile JSON directly. Forge and
 * NeoForge use their official installer in command line mode.
 */
public class LoaderInstaller {

    private static final String USER_AGENT = "EchoLauncher/1.0";

    public interface Progress {
        void status(String message);
    }

    public static String install(String loader,
                                 String minecraftVersion,
                                 String loaderVersion,
                                 Progress progress) throws Exception {
        if (loader == null || loader.trim().isEmpty()) {
            return minecraftVersion;
        }

        String type = loader.trim().toLowerCase();

        if ("fabric".equals(type)) {
            return installProfileLoader("fabric", minecraftVersion, loaderVersion, progress);
        }

        if ("quilt".equals(type)) {
            return installProfileLoader("quilt", minecraftVersion, loaderVersion, progress);
        }

        if ("forge".equals(type)) {
            return installForge(minecraftVersion, loaderVersion, progress);
        }

        if ("neoforge".equals(type)) {
            return installNeoForge(minecraftVersion, loaderVersion, progress);
        }

        return minecraftVersion;
    }

    private static String installProfileLoader(String loader,
                                               String minecraftVersion,
                                               String loaderVersion,
                                               Progress progress) throws Exception {
        String version = loaderVersion == null || loaderVersion.trim().isEmpty()
                ? getLatestLoaderVersion(loader, minecraftVersion)
                : loaderVersion.trim();

        if (version == null || version.trim().isEmpty()) {
            throw new Exception("Could not resolve " + loader + " loader version for Minecraft " + minecraftVersion);
        }

        String profileUrl;

        if ("quilt".equals(loader)) {
            profileUrl = "https://meta.quiltmc.org/v3/versions/loader/"
                    + encode(minecraftVersion) + "/" + encode(version) + "/profile/json";
        } else {
            profileUrl = "https://meta.fabricmc.net/v2/versions/loader/"
                    + encode(minecraftVersion) + "/" + encode(version) + "/profile/json";
        }

        notify(progress, "Downloading " + loader + " profile " + version + "...");

        String profileJson = readUrl(profileUrl);
        JsonObject profile = JsonParser.parseString(profileJson).getAsJsonObject();

        if (!profile.has("id")) {
            throw new Exception(loader + " profile does not contain an id.");
        }

        String profileId = profile.get("id").getAsString();
        File versionDir = new File(VersionManager.MC_DIR, "versions/" + profileId);

        if (!versionDir.exists() && !versionDir.mkdirs()) {
            throw new Exception("Could not create " + versionDir.getAbsolutePath());
        }

        writeFile(new File(versionDir, profileId + ".json"), profileJson);
        notify(progress, loader + " installed as " + profileId);

        return profileId;
    }

    private static String getLatestLoaderVersion(String loader, String minecraftVersion) throws Exception {
        String url;

        if ("quilt".equals(loader)) {
            url = "https://meta.quiltmc.org/v3/versions/loader/" + encode(minecraftVersion);
        } else {
            url = "https://meta.fabricmc.net/v2/versions/loader/" + encode(minecraftVersion);
        }

        String json = readUrl(url);
        com.google.gson.JsonArray array = JsonParser.parseString(json).getAsJsonArray();

        String fallback = "";

        for (int i = 0; i < array.size(); i++) {
            JsonObject entry = array.get(i).getAsJsonObject();

            if (!entry.has("loader")) {
                continue;
            }

            JsonObject loaderObj = entry.getAsJsonObject("loader");
            String version = loaderObj.has("version") ? loaderObj.get("version").getAsString() : "";
            boolean stable = loaderObj.has("stable") && loaderObj.get("stable").getAsBoolean();

            if (fallback.isEmpty() && !version.isEmpty()) {
                fallback = version;
            }

            if (stable && !version.isEmpty()) {
                return version;
            }
        }

        return fallback;
    }

    private static String installForge(String minecraftVersion,
                                       String loaderVersion,
                                       Progress progress) throws Exception {
        if (loaderVersion == null || loaderVersion.trim().isEmpty()) {
            throw new Exception("The modpack does not specify a Forge version.");
        }

        String version = loaderVersion.trim();
        String fullVersion = version.startsWith(minecraftVersion + "-")
                ? version
                : minecraftVersion + "-" + version;

        String url = "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                + fullVersion + "/forge-" + fullVersion + "-installer.jar";

        File installer = downloadInstaller(url, "forge-" + fullVersion + "-installer.jar", progress);

        runInstaller(installer, minecraftVersion, new String[] { "--installClient" }, progress);

        String installed = findInstalledVersion("forge", minecraftVersion, version);

        if (installed == null) {
            throw new Exception("Forge installer finished but no Forge profile was found.");
        }

        return installed;
    }

    private static String installNeoForge(String minecraftVersion,
                                          String loaderVersion,
                                          Progress progress) throws Exception {
        if (loaderVersion == null || loaderVersion.trim().isEmpty()) {
            throw new Exception("The modpack does not specify a NeoForge version.");
        }

        String version = loaderVersion.trim();
        String url;

        if (isModernNeoForge(minecraftVersion, version)) {
            url = "https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                    + version + "/neoforge-" + version + "-installer.jar";
        } else {
            String full = version.startsWith(minecraftVersion + "-")
                    ? version
                    : minecraftVersion + "-" + version;

            url = "https://maven.neoforged.net/releases/net/neoforged/forge/"
                    + full + "/forge-" + full + "-installer.jar";
        }

        File installer = downloadInstaller(url, "neoforge-" + version + "-installer.jar", progress);

        runInstaller(installer, minecraftVersion, new String[] { "--install-client", "--installClient" }, progress);

        String installed = findInstalledVersion("neoforge", minecraftVersion, version);

        if (installed == null) {
            throw new Exception("NeoForge installer finished but no NeoForge profile was found.");
        }

        return installed;
    }

    private static boolean isModernNeoForge(String minecraftVersion, String version) {
        if (version.startsWith(minecraftVersion + "-")) {
            return false;
        }

        if ("1.20.1".equals(minecraftVersion)) {
            return false;
        }

        return true;
    }

    private static void runInstaller(File installer,
                                     String minecraftVersion,
                                     String[] installFlags,
                                     Progress progress) throws Exception {
        File mcDir = VersionManager.MC_DIR;

        if (!mcDir.exists()) {
            mcDir.mkdirs();
        }

        File profiles = new File(mcDir, "launcher_profiles.json");

        if (!profiles.exists()) {
            writeFile(profiles, "{\"profiles\":{}}");
        }

        int javaMajor = getInstallerJavaMajor(minecraftVersion);
        String java = JavaRuntimeManager.getJava(javaMajor);

        Exception lastError = null;

        for (String flag : installFlags) {
            List<String> command = new ArrayList<String>();
            command.add(java);
            command.add("-jar");
            command.add(installer.getAbsolutePath());
            command.add(flag);
            command.add(mcDir.getAbsolutePath());

            notify(progress, "Running " + installer.getName() + " " + flag + "...");

            try {
                int exit = runProcess(command, mcDir);

                if (exit == 0) {
                    return;
                }

                lastError = new Exception("Installer exited with code " + exit);
            } catch (Exception ex) {
                lastError = ex;
            }
        }

        // Old Forge installers (1.7-1.12) ignore the client flag and install
        // their profile in the working folder instead.
        List<String> legacy = new ArrayList<String>();
        legacy.add(java);
        legacy.add("-jar");
        legacy.add(installer.getAbsolutePath());

        notify(progress, "Retrying " + installer.getName() + " without arguments...");

        try {
            int exit = runProcess(legacy, mcDir);

            if (exit == 0) {
                return;
            }

            lastError = new Exception("Installer exited with code " + exit);
        } catch (Exception ex) {
            lastError = ex;
        }

        if (lastError != null) {
            throw lastError;
        }
    }

    private static int getInstallerJavaMajor(String minecraftVersion) {
        if (isAtLeast(minecraftVersion, "1.20.5")) {
            return 21;
        }

        if (isAtLeast(minecraftVersion, "1.18")) {
            return 17;
        }

        if (isAtLeast(minecraftVersion, "1.17")) {
            return 16;
        }

        return 8;
    }

    private static int runProcess(List<String> command, File workingDir) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workingDir);
        builder.redirectErrorStream(true);

        Process process = builder.start();

        BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));

        Thread readerThread = new Thread(() -> {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    System.out.println("[LoaderInstaller] " + line);
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    reader.close();
                } catch (Exception ignored) {
                }
            }
        }, "Loader-Installer-Output");

        readerThread.setDaemon(true);
        readerThread.start();

        boolean finished = process.waitFor(8, TimeUnit.MINUTES);

        if (!finished) {
            process.destroyForcibly();
            throw new Exception("Loader installer timed out.");
        }

        readerThread.join(3000);

        return process.exitValue();
    }

    private static String findInstalledVersion(String loader,
                                              String minecraftVersion,
                                              String loaderVersion) {
        File versionsDir = new File(VersionManager.MC_DIR, "versions");
        File[] dirs = versionsDir.listFiles();

        if (dirs == null) {
            return null;
        }
        File best = null;
        long bestModified = 0;

        String loaderLower = loader.toLowerCase();

        for (File dir : dirs) {
            if (!dir.isDirectory()) {
                continue;
            }

            String name = dir.getName().toLowerCase();

            if (!name.contains(loaderLower)) {
                continue;
            }

            File json = new File(dir, dir.getName() + ".json");

            if (!json.exists()) {
                continue;
            }

            if (loaderVersion != null && !loaderVersion.isEmpty()) {
                String compact = loaderVersion.toLowerCase().replace("-", "");

                if (!name.replace("-", "").contains(compact)
                        && !name.contains(loaderVersion.toLowerCase())) {
                    continue;
                }
            }

            long modified = json.lastModified();

            if (best == null || modified > bestModified) {
                best = dir;
                bestModified = modified;
            }
        }

        return best == null ? null : best.getName();
    }

    private static File downloadInstaller(String url,
                                          String fileName,
                                          Progress progress) throws Exception {
        File dir = new File(PlatformManager.getLauncherDataDir(), "cache/installers");

        if (!dir.exists()) {
            dir.mkdirs();
        }

        File target = new File(dir, fileName);

        if (target.exists() && target.length() > 0) {
            return target;
        }

        notify(progress, "Downloading " + fileName + "...");

        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        File tmp = new File(target.getAbsolutePath() + ".tmp");

        try {
            conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();

            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " downloading " + url);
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
                throw new Exception("Downloaded installer is empty.");
            }

            if (target.exists()) {
                target.delete();
            }

            if (!tmp.renameTo(target)) {
                throw new Exception("Could not move installer to " + target.getAbsolutePath());
            }

            return target;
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

    private static String readUrl(String url) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;

        try {
            conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(40000);
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();

            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " from " + url);
            }

            in = conn.getInputStream();

            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;

            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }

            reader.close();

            return sb.toString();
        } finally {
            if (in != null) {
                in.close();
            }

            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void writeFile(File file, String text) throws Exception {
        File parent = file.getParentFile();

        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        FileOutputStream out = new FileOutputStream(file);

        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } finally {
            out.close();
        }
    }

    private static void notify(Progress progress, String message) {
        System.out.println("[LoaderInstaller] " + message);

        if (progress != null) {
            progress.status(message);
        }
    }

    private static String encode(String value) throws Exception {
        return java.net.URLEncoder.encode(value, "UTF-8");
    }

    private static boolean isAtLeast(String version, String base) {
        try {
            String[] a = version.split("\\.");
            String[] b = base.split("\\.");
            int max = Math.max(a.length, b.length);

            for (int i = 0; i < max; i++) {
                int av = i < a.length ? parsePart(a[i]) : 0;
                int bv = i < b.length ? parsePart(b[i]) : 0;

                if (av > bv) {
                    return true;
                }

                if (av < bv) {
                    return false;
                }
            }

            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static int parsePart(String part) {
        String digits = part.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }
}
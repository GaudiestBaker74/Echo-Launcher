package launcher;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks installed content against Modrinth and CurseForge and applies
 * updates. Modrinth files without a launcher marker are identified by their
 * SHA-1 hash, so modpack-installed mods can be updated too.
 */
public class ModUpdater {

    private static final String USER_AGENT = "EchoLauncher/1.0";
    private static final Map<String, String> HASH_PROJECT_CACHE = new HashMap<String, String>();

    public static class UpdateCandidate {
        public File currentFile;
        public String projectId;
        public String type;
        public String title;
        public String provider;
        public String currentVersion;
        public String latestVersion;
        public String latestFilename;
        public String latestVersionId;
        public String downloadUrl;
        public boolean selected = true;
        public ModrinthClient.ModVersionFile latestFile;

        public String getDisplayTitle() {
            if (title != null && !title.trim().isEmpty()) {
                return title;
            }

            return currentFile == null ? "Content" : currentFile.getName();
        }
    }

    public interface Progress {
        void status(String message);
    }

    private static class Marker {
        String projectId = "";
        String type = "";
        String title = "";
        String provider = "";
        String versionId = "";
        String filePath = "";
        File markerFile;
    }

    public static List<UpdateCandidate> checkForUpdates(Instance instance,
                                                        String minecraftVersion,
                                                        String loader,
                                                        String curseForgeApiKey,
                                                        Progress progress) throws Exception {
        List<UpdateCandidate> candidates = new ArrayList<UpdateCandidate>();

        if (instance == null) {
            return candidates;
        }

        File gameDir = InstanceManager.getGameDir(instance);
        Map<String, Marker> markersByFile = readMarkers(gameDir);
        Set<String> handled = new HashSet<String>();

        for (Marker marker : markersByFile.values()) {
            if (marker.projectId == null || marker.projectId.trim().isEmpty()) {
                continue;
            }

            if ("Local".equalsIgnoreCase(marker.provider)) {
                continue;
            }

            File current = new File(marker.filePath);

            if (!current.exists()) {
                continue;
            }

            String canonical = canonical(current);

            if (!handled.add(canonical)) {
                continue;
            }

            UpdateCandidate candidate = buildCandidate(
                    current,
                    marker.projectId,
                    marker.type == null || marker.type.trim().isEmpty() ? "mod" : marker.type,
                    marker.title,
                    marker.provider,
                    marker.versionId,
                    minecraftVersion,
                    loader,
                    curseForgeApiKey,
                    progress);

            if (candidate != null) {
                candidates.add(candidate);
            }
        }

        // Modrinth can identify files installed by modpacks or copied manually.
        File modsDir = new File(gameDir, "mods");
        File[] mods = modsDir.listFiles();

        if (mods != null) {
            for (File mod : mods) {
                String lower = mod.getName().toLowerCase(Locale.ROOT);

                if (!lower.endsWith(".jar") && !lower.endsWith(".jar.disabled")) {
                    continue;
                }

                String canonical = canonical(mod);

                if (handled.contains(canonical)) {
                    continue;
                }

                handled.add(canonical);

                notify(progress, "Identifying " + mod.getName() + "...");

                ModrinthClient.ModVersionFile installedVersion = null;

                try {
                    String sha1 = sha1(mod);
                    String cachedProject = HASH_PROJECT_CACHE.get(sha1);

                    if (cachedProject != null && !cachedProject.isEmpty()) {
                        installedVersion = ModrinthClient.getVersionByFileHash(sha1);
                    } else {
                        installedVersion = ModrinthClient.getVersionByFileHash(sha1);
                        HASH_PROJECT_CACHE.put(sha1, installedVersion.projectId == null ? "" : installedVersion.projectId);
                    }
                } catch (Exception ex) {
                    System.out.println("[Updater] Could not identify " + mod.getName() + ": " + ex.getMessage());
                }

                if (installedVersion == null || installedVersion.projectId == null
                        || installedVersion.projectId.trim().isEmpty()) {
                    continue;
                }

                String title = ModrinthClient.getProjectTitle(installedVersion.projectId);

                UpdateCandidate candidate = buildCandidate(
                        mod,
                        installedVersion.projectId,
                        "mod",
                        title,
                        "Modrinth",
                        installedVersion.versionId,
                        minecraftVersion,
                        loader,
                        curseForgeApiKey,
                        progress);

                if (candidate != null) {
                    candidates.add(candidate);
                }
            }
        }

        return candidates;
    }

    private static UpdateCandidate buildCandidate(File current,
                                                  String projectId,
                                                  String type,
                                                  String title,
                                                  String provider,
                                                  String currentVersionId,
                                                  String minecraftVersion,
                                                  String loader,
                                                  String apiKey,
                                                  Progress progress) {
        try {
            notify(progress, "Checking " + (title == null || title.isEmpty() ? current.getName() : title) + "...");

            ModrinthClient.ModVersionFile latest;

            if (projectId.toLowerCase(Locale.ROOT).startsWith("curseforge:")) {
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    return null;
                }

                latest = CurseForgeClient.getLatestVersionFile(
                        apiKey,
                        projectId,
                        minecraftVersion,
                        type,
                        loader);
                provider = "CurseForge";
            } else {
                latest = ModrinthClient.getLatestVersionFile(
                        projectId,
                        minecraftVersion,
                        type,
                        loader);
                provider = "Modrinth";
            }

            if (latest == null || latest.url == null || latest.url.trim().isEmpty()) {
                return null;
            }

            boolean sameVersion = currentVersionId != null
                    && !currentVersionId.trim().isEmpty()
                    && currentVersionId.equals(latest.versionId);

            boolean sameFile = latest.filename != null
                    && latest.filename.equals(current.getName());

            if (sameVersion || sameFile) {
                return null;
            }

            UpdateCandidate candidate = new UpdateCandidate();
            candidate.currentFile = current;
            candidate.projectId = projectId;
            candidate.type = type;
            candidate.title = title;
            candidate.provider = provider;
            candidate.currentVersion = currentVersionId == null || currentVersionId.isEmpty()
                    ? current.getName()
                    : currentVersionId;
            candidate.latestVersion = latest.versionName == null || latest.versionName.isEmpty()
                    ? latest.filename
                    : latest.versionName;
            candidate.latestFilename = latest.filename;
            candidate.latestVersionId = latest.versionId;
            candidate.downloadUrl = latest.url;
            candidate.latestFile = latest;

            return candidate;
        } catch (Exception ex) {
            System.err.println("[Updater] Could not check " + current.getName() + ": " + ex.getMessage());
            return null;
        }
    }

    public static File applyUpdate(Instance instance, UpdateCandidate candidate) throws Exception {
        if (instance == null || candidate == null || candidate.currentFile == null) {
            throw new Exception("Invalid update.");
        }

        File current = candidate.currentFile;
        File parent = current.getParentFile();

        if (parent == null) {
            parent = new File(InstanceManager.getGameDir(instance), "mods");
        }

        if (!parent.exists()) {
            parent.mkdirs();
        }

        String newFileName = sanitize(candidate.latestFilename);

        if (newFileName.isEmpty()) {
            newFileName = current.getName();
        }

        if (current.getName().toLowerCase(Locale.ROOT).endsWith(".disabled")
                && !newFileName.toLowerCase(Locale.ROOT).endsWith(".disabled")) {
            newFileName = newFileName + ".disabled";
        }

        File target = new File(parent, newFileName);
        File temp = new File(parent, newFileName + ".update-tmp");

        download(candidate.downloadUrl, temp);

        File backupDir = new File(InstanceManager.getGameDir(instance),
                "backups/updates/" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()));

        if (!backupDir.exists()) {
            backupDir.mkdirs();
        }

        File backup = new File(backupDir, current.getName());
        Files.copy(current.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);

        if (target.exists() && !sameFile(target, current)) {
            target.delete();
        }

        Files.copy(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        temp.delete();

        if (!sameFile(target, current)) {
            current.delete();
        }

        updateMarkers(instance, current, target, candidate);

        return target;
    }

    private static boolean sameFile(File a, File b) {
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (Exception ex) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    private static void updateMarkers(Instance instance, File oldFile, File newFile, UpdateCandidate candidate) {
        File registry = new File(InstanceManager.getGameDir(instance), ".launcher-content");
        File[] markers = registry.listFiles();

        if (markers == null) {
            return;
        }

        String oldPath = oldFile.getAbsolutePath();

        for (File marker : markers) {
            if (!marker.isFile() || !marker.getName().toLowerCase(Locale.ROOT).endsWith(".txt")) {
                continue;
            }

            try {
                List<String> lines = Files.readAllLines(marker.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                boolean changed = false;
                List<String> output = new ArrayList<String>();

                for (String line : lines) {
                    if (line.startsWith("file=") && line.substring(5).trim().equals(oldPath)) {
                        output.add("file=" + newFile.getAbsolutePath());
                        changed = true;
                    } else if (line.startsWith("versionId=")) {
                        output.add("versionId=" + safe(candidate.latestVersionId));
                        changed = true;
                    } else if (line.startsWith("title=") && candidate.title != null) {
                        output.add("title=" + candidate.title);
                        changed = true;
                    } else {
                        output.add(line);
                    }
                }

                if (changed) {
                    if (output.stream().noneMatch(line -> line.startsWith("versionId="))) {
                        output.add("versionId=" + safe(candidate.latestVersionId));
                    }

                    Files.write(marker.toPath(), output, java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (Exception ex) {
                System.err.println("[Updater] Could not update marker " + marker.getName() + ": " + ex.getMessage());
            }
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static Map<String, Marker> readMarkers(File gameDir) {
        Map<String, Marker> markers = new HashMap<String, Marker>();
        File registry = new File(gameDir, ".launcher-content");
        File[] files = registry.listFiles();

        if (files == null) {
            return markers;
        }

        for (File file : files) {
            if (!file.isFile() || !file.getName().toLowerCase(Locale.ROOT).endsWith(".txt")) {
                continue;
            }

            Marker marker = parseMarker(file);

            if (marker.filePath == null || marker.filePath.trim().isEmpty()) {
                continue;
            }

            markers.put(canonical(new File(marker.filePath)), marker);
        }

        return markers;
    }

    private static Marker parseMarker(File file) {
        Marker marker = new Marker();
        marker.markerFile = file;

        BufferedReader reader = null;

        try {
            reader = new BufferedReader(new FileReader(file));
            String line;

            while ((line = reader.readLine()) != null) {
                if (line.startsWith("projectId=")) {
                    marker.projectId = line.substring("projectId=".length()).trim();
                } else if (line.startsWith("type=")) {
                    marker.type = line.substring("type=".length()).trim();
                } else if (line.startsWith("title=")) {
                    marker.title = line.substring("title=".length()).trim();
                } else if (line.startsWith("provider=")) {
                    marker.provider = line.substring("provider=".length()).trim();
                } else if (line.startsWith("versionId=")) {
                    marker.versionId = line.substring("versionId=".length()).trim();
                } else if (line.startsWith("file=")) {
                    marker.filePath = line.substring("file=".length()).trim();
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (reader != null) {
                    reader.close();
                }
            } catch (Exception ignored) {
            }
        }

        if ((marker.provider == null || marker.provider.isEmpty()) && marker.projectId != null) {
            marker.provider = marker.projectId.toLowerCase(Locale.ROOT).startsWith("curseforge:")
                    ? "CurseForge"
                    : "Modrinth";
        }

        return marker;
    }

    private static String canonical(File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ex) {
            return file.getAbsolutePath();
        }
    }

    private static String sanitize(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "";
        }

        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static String sha1(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        InputStream in = new FileInputStream(file);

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

    private static void download(String urlStr, File target) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;

        try {
            conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();

            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " downloading update");
            }

            in = conn.getInputStream();
            out = new FileOutputStream(target);

            byte[] buffer = new byte[8192];
            int read;

            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }

            out.close();
            out = null;

            if (target.length() == 0) {
                throw new Exception("Downloaded update is empty.");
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
        }
    }

    private static void notify(Progress progress, String message) {
        System.out.println("[Updater] " + message);

        if (progress != null) {
            progress.status(message);
        }
    }
}
package launcher;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Advanced per-instance backup/restore. Backups are stored outside the game
 * folder so they never get mixed with the instance content.
 */
public class BackupManager {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public interface ProgressListener {
        void onStatus(String message);

        void onProgress(int current, int total);
    }

    public static class BackupOptions {
        public boolean mods = true;
        public boolean config = true;
        public boolean resourcePacks = true;
        public boolean shaderPacks = true;
        public boolean saves = true;
        public boolean screenshots = false;
        public boolean logs = false;
        public boolean options = true;
        public boolean client = true;
        public boolean registry = true;

        public static BackupOptions full() {
            return new BackupOptions();
        }

        public static BackupOptions worldsOnly() {
            BackupOptions options = new BackupOptions();
            options.mods = false;
            options.config = false;
            options.resourcePacks = false;
            options.shaderPacks = false;
            options.saves = true;
            options.screenshots = false;
            options.logs = false;
            options.options = false;
            options.client = false;
            options.registry = false;
            return options;
        }
    }

    public static File getBackupsRoot() {
        File dir = new File(PlatformManager.getLauncherDataDir(), "backups");

        if (!dir.exists()) {
            dir.mkdirs();
        }

        return dir;
    }

    public static File getInstanceBackupDir(Instance instance) {
        String name = instance == null ? "instance" : InstanceManager.safeName(instance.name);
        File dir = new File(getBackupsRoot(), name);

        if (!dir.exists()) {
            dir.mkdirs();
        }

        return dir;
    }

    public static List<File> listBackups(Instance instance) {
        File dir = getInstanceBackupDir(instance);
        File[] files = dir.listFiles();

        if (files == null) {
            return new ArrayList<File>();
        }

        List<File> backups = new ArrayList<File>();

        for (File file : files) {
            if (file.isFile() && file.getName().toLowerCase().endsWith(".zip")) {
                backups.add(file);
            }
        }

        backups.sort(new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });

        return backups;
    }

    public static File createBackup(Instance instance,
                                    BackupOptions options,
                                    ProgressListener listener) throws Exception {
        if (instance == null) {
            throw new Exception("There is no instance selected.");
        }

        if (options == null) {
            options = new BackupOptions();
        }

        InstanceManager.saveInstance(instance);

        File instanceDir = InstanceManager.getInstanceDir(instance);
        File gameDir = InstanceManager.getGameDir(instance);
        File backupDir = getInstanceBackupDir(instance);

        String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        File target = new File(backupDir,
                InstanceManager.safeName(instance.name) + "-" + timestamp + ".zip");

        notify(listener, "Creating backup " + target.getName() + "...");

        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(target));

        try {
            addFileToZip(zos, new File(instanceDir, "instance.json"), "instance.json");
            addFileToZip(zos, new File(instanceDir, "icon.png"), "icon.png");

            JsonObject manifest = new JsonObject();
            manifest.addProperty("name", instance.name);
            manifest.addProperty("version", instance.version);
            manifest.addProperty("type", instance.type);
            manifest.addProperty("createdAt", java.time.LocalDateTime.now().toString());

            ZipEntry manifestEntry = new ZipEntry("backup.json");
            zos.putNextEntry(manifestEntry);
            zos.write(GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            List<String> dirs = new ArrayList<String>();

            if (options.mods) {
                dirs.add("mods");
            }

            if (options.config) {
                dirs.add("config");
            }

            if (options.resourcePacks) {
                dirs.add("resourcepacks");
            }

            if (options.shaderPacks) {
                dirs.add("shaderpacks");
            }

            if (options.saves) {
                dirs.add("saves");
            }

            if (options.screenshots) {
                dirs.add("screenshots");
            }

            if (options.logs) {
                dirs.add("logs");
            }

            if (options.client) {
                dirs.add("client");
            }

            if (options.registry) {
                dirs.add(".launcher-content");
            }

            int total = dirs.size() + 2;
            int current = 0;

            for (String dir : dirs) {
                current++;
                notifyProgress(listener, current, total);
                notify(listener, "Adding " + dir + "...");
                addDirectoryToZipIfExists(zos, new File(gameDir, dir), "minecraft/" + dir);
            }

            if (options.options) {
                current++;
                notifyProgress(listener, current, total);
                addFileToZip(zos, new File(gameDir, "options.txt"), "minecraft/options.txt");
                addFileToZip(zos, new File(gameDir, "optionsof.txt"), "minecraft/optionsof.txt");
                addFileToZip(zos, new File(gameDir, "optionsshaders.txt"), "minecraft/optionsshaders.txt");
                addFileToZip(zos, new File(gameDir, "servers.dat"), "minecraft/servers.dat");
            }
        } finally {
            zos.close();
        }

        if (!target.exists() || target.length() == 0) {
            throw new Exception("The backup file could not be created.");
        }

        notify(listener, "Backup created: " + target.getName());
        return target;
    }

    public static Instance restoreBackup(Instance target,
                                         File backupZip,
                                         boolean safetyBackup,
                                         ProgressListener listener) throws Exception {
        if (target == null) {
            throw new Exception("There is no instance selected.");
        }

        if (backupZip == null || !backupZip.exists()) {
            throw new Exception("Invalid backup file.");
        }

        if (safetyBackup) {
            notify(listener, "Creating safety backup of the current instance...");
            createBackup(target, BackupOptions.full(), listener);
        }

        File instanceDir = InstanceManager.getInstanceDir(target);
        File gameDir = InstanceManager.getGameDir(target);

        ZipFile zip = new ZipFile(backupZip);

        try {
            if (zip.getEntry("instance.json") == null) {
                throw new Exception("The backup does not contain instance.json.");
            }

            notify(listener, "Restoring " + backupZip.getName() + "...");

            deleteDirectory(gameDir);
            gameDir.mkdirs();

            Enumeration<? extends ZipEntry> entries = zip.entries();
            int total = zip.size();
            int current = 0;

            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                current++;

                String name = entry.getName().replace("\\", "/");

                if (name.equals("backup.json")) {
                    continue;
                }

                if (name.startsWith("/")) {
                    throw new Exception("Unsafe backup entry: " + entry.getName());
                }

                File out;

                if (name.equals("instance.json")) {
                    out = new File(instanceDir, "instance.json");
                } else if (name.equals("icon.png")) {
                    out = new File(instanceDir, "icon.png");
                } else if (name.startsWith("minecraft/")) {
                    out = safeResolve(gameDir, name.substring("minecraft/".length()));
                } else {
                    continue;
                }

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

                if (current % 25 == 0) {
                    notifyProgress(listener, current, total);
                }
            }

            File json = new File(instanceDir, "instance.json");
            Instance restored = GSON.fromJson(
                    new InputStreamReader(new FileInputStream(json), StandardCharsets.UTF_8),
                    Instance.class);

            if (restored != null) {
                target.username = restored.username;
                target.version = restored.version;
                target.type = restored.type;
                target.ram = restored.ram;
                target.icon = restored.icon;
                target.notes = restored.notes;
                target.customClientJarPath = restored.customClientJarPath;
                target.jvmArgs = restored.jvmArgs;
                target.javaMajorVersion = restored.javaMajorVersion;
                target.javaPath = restored.javaPath;
                target.loaderVersion = restored.loaderVersion;
                target.modpackSource = restored.modpackSource;
                target.modpackId = restored.modpackId;
                target.modpackVersionId = restored.modpackVersionId;
            }

            File icon = new File(instanceDir, "icon.png");
            target.iconImagePath = icon.exists() ? icon.getAbsolutePath() : "";

            InstanceManager.ensureInstanceFolders(target);
            InstanceManager.saveInstance(target);

            notify(listener, "Restore completed.");
            return target;
        } finally {
            try {
                zip.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static File restoreWorldBackup(File backupZip, File savesDir) throws Exception {
        if (backupZip == null || !backupZip.exists()) {
            throw new Exception("Invalid world backup.");
        }

        if (savesDir == null) {
            throw new Exception("Invalid saves folder.");
        }

        if (!savesDir.exists()) {
            savesDir.mkdirs();
        }

        String base = backupZip.getName();

        if (base.toLowerCase().endsWith(".zip")) {
            base = base.substring(0, base.length() - 4);
        }

        base = base.replaceAll("-\\d{8}-\\d{6}$", "");

        File target = uniqueDirectory(new File(savesDir, InstanceManager.safeName(base)));

        ZipFile zip = new ZipFile(backupZip);

        try {
            String rootPrefix = detectWorldRoot(zip);

            Enumeration<? extends ZipEntry> entries = zip.entries();

            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace("\\", "/");

                if (rootPrefix != null && !rootPrefix.isEmpty()) {
                    if (!name.startsWith(rootPrefix)) {
                        continue;
                    }

                    name = name.substring(rootPrefix.length());
                }

                if (name.trim().isEmpty()) {
                    continue;
                }

                File out = safeResolve(target, name);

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
        } finally {
            try {
                zip.close();
            } catch (Exception ignored) {
            }
        }

        return target;
    }

    private static String detectWorldRoot(ZipFile zip) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        String root = null;

        while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName().replace("\\", "/");

            if (name.equals("level.dat")) {
                return "";
            }

            int slash = name.indexOf('/');

            if (slash > 0) {
                String candidate = name.substring(0, slash + 1);

                if (zip.getEntry(candidate + "level.dat") != null) {
                    root = candidate;
                    break;
                }
            }
        }

        return root == null ? "" : root;
    }

    private static File uniqueDirectory(File dir) {
        if (!dir.exists()) {
            return dir;
        }

        String base = dir.getName();
        int i = 2;

        while (true) {
            File candidate = new File(dir.getParentFile(), base + " " + i);

            if (!candidate.exists()) {
                return candidate;
            }

            i++;
        }
    }

    private static File safeResolve(File baseDir, String relativePath) throws Exception {
        if (relativePath == null || relativePath.trim().isEmpty()) {
            throw new Exception("Invalid empty path in backup.");
        }

        File target = new File(baseDir, relativePath);
        String base = baseDir.getCanonicalPath();
        String out = target.getCanonicalPath();

        if (!out.equals(base) && !out.startsWith(base + File.separator)) {
            throw new Exception("Unsafe path in backup: " + relativePath);
        }

        return target;
    }

    private static void addDirectoryToZipIfExists(ZipOutputStream zos,
                                                  File dir,
                                                  String zipPath) throws Exception {
        if (dir == null || !dir.exists()) {
            return;
        }

        addDirectoryToZip(zos, dir, zipPath);
    }

    private static void addDirectoryToZip(ZipOutputStream zos, File dir, String zipPath) throws Exception {
        File[] files = dir.listFiles();

        if (files == null || files.length == 0) {
            ZipEntry entry = new ZipEntry(zipPath.endsWith("/") ? zipPath : zipPath + "/");
            zos.putNextEntry(entry);
            zos.closeEntry();
            return;
        }

        for (File file : files) {
            String childPath = zipPath + "/" + file.getName();

            if (file.isDirectory()) {
                addDirectoryToZip(zos, file, childPath);
            } else {
                addFileToZip(zos, file, childPath);
            }
        }
    }

    private static void addFileToZip(ZipOutputStream zos, File file, String zipPath) throws Exception {
        if (file == null || !file.exists() || file.isDirectory()) {
            return;
        }

        ZipEntry entry = new ZipEntry(zipPath.replace("\\", "/"));
        zos.putNextEntry(entry);

        FileInputStream in = new FileInputStream(file);

        try {
            byte[] buffer = new byte[8192];
            int read;

            while ((read = in.read(buffer)) != -1) {
                zos.write(buffer, 0, read);
            }
        } finally {
            in.close();
        }

        zos.closeEntry();
    }

    private static void deleteDirectory(File file) {
        if (file == null || !file.exists()) {
            return;
        }

        if (file.isDirectory()) {
            File[] children = file.listFiles();

            if (children != null) {
                for (File child : children) {
                    deleteDirectory(child);
                }
            }
        }

        file.delete();
    }

    private static void notify(ProgressListener listener, String message) {
        System.out.println("[Backup] " + message);

        if (listener != null) {
            listener.onStatus(message);
        }
    }

    private static void notifyProgress(ProgressListener listener, int current, int total) {
        if (listener != null) {
            listener.onProgress(current, total);
        }
    }
}
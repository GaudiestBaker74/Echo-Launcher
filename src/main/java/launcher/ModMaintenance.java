package launcher;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Detects and fixes duplicate mods. Duplicates are not deleted: they are
 * moved to a timestamped backup folder inside the instance.
 */
public class ModMaintenance {

    public static class DuplicateGroup {
        public String key;
        public File keep;
        public List<File> duplicates = new ArrayList<File>();

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(keep == null ? key : keep.getName()).append(" -> keep\n");

            for (File duplicate : duplicates) {
                sb.append("  duplicate: ").append(duplicate.getName()).append("\n");
            }

            return sb.toString();
        }
    }

    public static class ModIdentity {
        public String modId = "";
        public String version = "";
    }

    public static List<DuplicateGroup> findDuplicates(File modsDir) {
        List<DuplicateGroup> groups = new ArrayList<DuplicateGroup>();

        if (modsDir == null || !modsDir.exists()) {
            return groups;
        }

        File[] files = modsDir.listFiles();

        if (files == null) {
            return groups;
        }

        Map<String, List<File>> byKey = new LinkedHashMap<String, List<File>>();

        for (File file : files) {
            if (!file.isFile() || !file.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }

            ModIdentity identity = readIdentity(file);
            String key;

            if (identity.modId != null && !identity.modId.trim().isEmpty()) {
                key = "id:" + identity.modId.trim().toLowerCase(Locale.ROOT);
            } else {
                key = "file:" + normalizeFileName(file.getName());
            }

            if (key.endsWith(":") || key.equals("file:")) {
                continue;
            }

            List<File> list = byKey.get(key);

            if (list == null) {
                list = new ArrayList<File>();
                byKey.put(key, list);
            }

            list.add(file);
        }

        for (Map.Entry<String, List<File>> entry : byKey.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }

            List<File> sorted = new ArrayList<File>(entry.getValue());
            sorted.sort(new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return compareCandidates(a, b);
                }
            });

            DuplicateGroup group = new DuplicateGroup();
            group.key = entry.getKey();
            group.keep = sorted.get(0);

            for (int i = 1; i < sorted.size(); i++) {
                group.duplicates.add(sorted.get(i));
            }

            groups.add(group);
        }

        return groups;
    }

    private static int compareCandidates(File a, File b) {
        ModIdentity ia = readIdentity(a);
        ModIdentity ib = readIdentity(b);

        int versionCompare = compareVersions(ia.version, ib.version);

        if (versionCompare != 0) {
            return -versionCompare;
        }

        int modified = Long.compare(a.lastModified(), b.lastModified());

        if (modified != 0) {
            return -modified;
        }

        return Long.compare(a.length(), b.length()) < 0 ? -1
                : (a.length() == b.length() ? 0 : 1);
    }

    private static int compareVersions(String a, String b) {
        if (a == null || a.isEmpty()) {
            return (b == null || b.isEmpty()) ? 0 : -1;
        }

        if (b == null || b.isEmpty()) {
            return 1;
        }

        String[] pa = a.split("[^0-9A-Za-z]+");
        String[] pb = b.split("[^0-9A-Za-z]+");
        int max = Math.max(pa.length, pb.length);

        for (int i = 0; i < max; i++) {
            String xa = i < pa.length ? pa[i] : "0";
            String xb = i < pb.length ? pb[i] : "0";

            boolean na = xa.matches("\\d+");
            boolean nb = xb.matches("\\d+");

            if (na && nb) {
                int cmp = Integer.compare(Integer.parseInt(xa), Integer.parseInt(xb));

                if (cmp != 0) {
                    return cmp;
                }
            } else {
                int cmp = xa.compareToIgnoreCase(xb);

                if (cmp != 0) {
                    return cmp;
                }
            }
        }

        return 0;
    }

    public static ModIdentity readIdentity(File file) {
        ModIdentity identity = new ModIdentity();
        ZipFile zip = null;

        try {
            zip = new ZipFile(file);

            ZipEntry fabric = zip.getEntry("fabric.mod.json");

            if (fabric != null) {
                JsonObject json = JsonParser.parseReader(
                        new InputStreamReader(zip.getInputStream(fabric), StandardCharsets.UTF_8))
                        .getAsJsonObject();

                if (json.has("id") && !json.get("id").isJsonNull()) {
                    identity.modId = json.get("id").getAsString();
                }

                if (json.has("version") && !json.get("version").isJsonNull()) {
                    identity.version = json.get("version").getAsString();
                }
            }

            if (identity.modId.isEmpty()) {
                ZipEntry quilt = zip.getEntry("quilt.mod.json");

                if (quilt != null) {
                    String text = readZipEntry(zip, quilt);
                    String id = findJsonLikeValue(text, "id");
                    String version = findJsonLikeValue(text, "version");

                    if (!id.isEmpty()) {
                        identity.modId = id;
                    }

                    if (!version.isEmpty()) {
                        identity.version = version;
                    }
                }
            }

            if (identity.modId.isEmpty()) {
                ZipEntry forge = zip.getEntry("META-INF/mods.toml");

                if (forge == null) {
                    forge = zip.getEntry("META-INF/neoforge.mods.toml");
                }

                if (forge != null) {
                    String text = readZipEntry(zip, forge);
                    String id = findTomlValue(text, "modId");
                    String version = findTomlValue(text, "version");

                    if (!id.isEmpty()) {
                        identity.modId = id;
                    }

                    if (!version.isEmpty() && !version.contains("${")) {
                        identity.version = version;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (zip != null) {
                try {
                    zip.close();
                } catch (Exception ignored) {
                }
            }
        }

        return identity;
    }

    private static String readZipEntry(ZipFile zip, ZipEntry entry) throws Exception {
        InputStream in = zip.getInputStream(entry);

        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;

            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }

            return sb.toString();
        } finally {
            in.close();
        }
    }

    private static String findTomlValue(String text, String key) {
        try {
            Pattern pattern = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + "\\s*=\\s*\"([^\"]*)\"");
            Matcher matcher = pattern.matcher(text);

            if (matcher.find()) {
                return matcher.group(1).trim();
            }
        } catch (Exception ignored) {
        }

        return "";
    }

    private static String findJsonLikeValue(String text, String key) {
        try {
            Pattern pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"");
            Matcher matcher = pattern.matcher(text);

            if (matcher.find()) {
                return matcher.group(1).trim();
            }
        } catch (Exception ignored) {
        }

        return "";
    }

    public static String normalizeFileName(String fileName) {
        if (fileName == null) {
            return "";
        }

        String name = fileName.toLowerCase(Locale.ROOT);

        if (name.endsWith(".jar")) {
            name = name.substring(0, name.length() - 4);
        }

        name = name.replaceAll("\\+mc\\d+\\.\\d+(\\.\\d+)?", "");
        name = name.replaceAll("mc\\d+\\.\\d+(\\.\\d+)?", "");
        name = name.replaceAll("\\d+\\.\\d+(\\.\\d+)?", "");
        name = name.replaceAll("fabric|forge|quilt|neoforge", "");
        name = name.replaceAll("[^a-z0-9]+", "-");
        name = name.replaceAll("-+", "-");
        name = name.replaceAll("^-|-$", "");

        return name;
    }

    public static List<File> fixDuplicates(File modsDir, File backupsRoot) throws Exception {
        List<DuplicateGroup> groups = findDuplicates(modsDir);
        List<File> moved = new ArrayList<File>();

        if (groups.isEmpty()) {
            return moved;
        }

        File backupDir = new File(backupsRoot,
                "duplicates/" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()));

        if (!backupDir.exists() && !backupDir.mkdirs()) {
            throw new Exception("Could not create backup folder: " + backupDir.getAbsolutePath());
        }

        for (DuplicateGroup group : groups) {
            for (File duplicate : group.duplicates) {
                File target = uniqueFile(new File(backupDir, duplicate.getName()));
                Files.move(duplicate.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                moved.add(target);
                System.out.println("[ModMaintenance] Moved duplicate " + duplicate.getName()
                        + " (keeping " + group.keep.getName() + ")");
            }
        }

        return moved;
    }

    private static File uniqueFile(File file) {
        if (!file.exists()) {
            return file;
        }

        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int i = 2;

        while (true) {
            File candidate = new File(file.getParentFile(), base + "-" + i + ext);

            if (!candidate.exists()) {
                return candidate;
            }

            i++;
        }
    }

    public static String buildReport(List<DuplicateGroup> groups) {
        if (groups == null || groups.isEmpty()) {
            return "No duplicate mods found.";
        }

        StringBuilder sb = new StringBuilder();
        int duplicates = 0;

        for (DuplicateGroup group : groups) {
            duplicates += group.duplicates.size();
            sb.append(group.describe()).append("\n");
        }

        return "Duplicate groups: " + groups.size() + ", files to move: " + duplicates + "\n\n" + sb;
    }

    public static List<File> getActiveMods(File modsDir) {
        List<File> result = new ArrayList<File>();

        if (modsDir == null || !modsDir.exists()) {
            return result;
        }

        File[] files = modsDir.listFiles();

        if (files == null) {
            return result;
        }

        Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));

        for (File file : files) {
            if (file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                result.add(file);
            }
        }

        return result;
    }
}
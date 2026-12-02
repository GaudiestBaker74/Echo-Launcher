package launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class ModrinthClient {

    private static final String API_BASE = "https://api.modrinth.com/v2";
    private static final String USER_AGENT = "ProfessionalMinecraftLauncher/1.0";

    public static class ModResult {
        public String slug;
        public String title;
        public String description;
        public String projectId;
        public String iconUrl;
        public String projectType;
        public List<String> categories;
        public List<String> versions;

        /** Optional pinned version id, used by dependency resolution. */
        public String versionId;

        public ModResult(String slug, String title, String description, String projectId) {
            this(slug, title, description, projectId, "mod");
        }

        public ModResult(String slug, String title, String description, String projectId, String projectType) {
            this.slug = slug;
            this.title = title;
            this.description = description;
            this.projectId = projectId;
            this.projectType = projectType;
            this.categories = new ArrayList<String>();
            this.versions = new ArrayList<String>();
        }

        @Override
        public String toString() {
            return title + " (" + slug + ")";
        }
    }

    public static class Dependency {
        public String projectId;
        public String versionId;
        public String dependencyType;
        public String fileName;

        public Dependency(String projectId, String versionId, String dependencyType, String fileName) {
            this.projectId = projectId == null ? "" : projectId;
            this.versionId = versionId == null ? "" : versionId;
            this.dependencyType = dependencyType == null ? "required" : dependencyType;
            this.fileName = fileName == null ? "" : fileName;
        }

        public boolean isRequired() {
            return "required".equalsIgnoreCase(dependencyType);
        }
    }

    public static class ModVersionFile {
        public String url;
        public String filename;
        public String versionId;
        public String projectId;
        public String projectType;
        public List<String> dependencyProjectIds;
        public List<Dependency> dependencies;
        public String versionName;
        public String versionNumber;
        public List<String> gameVersions;
        public List<String> loaders;

        public ModVersionFile(String url, String filename) {
            this.url = url;
            this.filename = filename;
            this.dependencyProjectIds = new ArrayList<String>();
            this.dependencies = new ArrayList<Dependency>();
            this.versionName = "";
            this.versionNumber = "";
            this.gameVersions = new ArrayList<String>();
            this.loaders = new ArrayList<String>();
        }

        public ModVersionFile(String url, String filename, String versionId, String projectId, String projectType, List<String> dependencyProjectIds) {
            this(url, filename);
            this.versionId = versionId;
            this.projectId = projectId;
            this.projectType = projectType;
            this.dependencyProjectIds = dependencyProjectIds == null ? new ArrayList<String>() : dependencyProjectIds;
        }
    }

    public static List<ModResult> searchMods(String query) throws Exception {
        return searchProjects(query, "mod");
    }

    public static List<ModResult> searchProjects(String query, String projectType) throws Exception {
        if (query == null || query.trim().isEmpty()) {
            return searchPopularProjects(projectType);
        }

        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        String facets = "[[\"project_type:" + projectType + "\"]]";
        String urlString = API_BASE
                + "/search?query=" + encode(query.trim())
                + "&limit=20"
                + "&facets=" + encode(facets);

        return parseSearchResponse(readJsonObject(urlString), projectType);
    }

    public static List<ModResult> searchPopularProjects(String projectType) throws Exception {
        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        String facets = "[[\"project_type:" + projectType + "\"]]";
        String urlString = API_BASE
                + "/search?limit=20"
                + "&index=downloads"
                + "&facets=" + encode(facets);

        return parseSearchResponse(readJsonObject(urlString), projectType);
    }

    private static List<ModResult> parseSearchResponse(JsonObject response, String expectedProjectType) throws Exception {
        if (!response.has("hits") || !response.get("hits").isJsonArray()) {
            throw new Exception("Invalid Modrinth response: 'hits' array does not exist.");
        }

        JsonArray hits = response.getAsJsonArray("hits");
        List<ModResult> results = new ArrayList<ModResult>();

        for (JsonElement element : hits) {
            try {
                JsonObject hit = element.getAsJsonObject();

                String hitType = getString(hit, "project_type", expectedProjectType);

                if (expectedProjectType != null && !expectedProjectType.equalsIgnoreCase(hitType)) {
                    continue;
                }

                String slug = getString(hit, "slug", "");
                String title = getString(hit, "title", "Unknown");
                String description = getString(hit, "description", "");
                String projectId = getString(hit, "project_id", "");

                if (projectId.isEmpty()) {
                    continue;
                }

                ModResult result = new ModResult(slug, title, description, projectId, hitType);
                result.iconUrl = getString(hit, "icon_url", "");

                if (hit.has("categories") && hit.get("categories").isJsonArray()) {
                    JsonArray categories = hit.getAsJsonArray("categories");

                    for (JsonElement c : categories) {
                        result.categories.add(c.getAsString());
                    }
                }

                if (hit.has("versions") && hit.get("versions").isJsonArray()) {
                    JsonArray versions = hit.getAsJsonArray("versions");

                    for (JsonElement v : versions) {
                        result.versions.add(v.getAsString());
                    }
                }

                results.add(result);
            } catch (Exception ex) {
                System.err.println("[Modrinth] Error parsing result: " + ex.getMessage());
            }
        }

        System.out.println("[Modrinth] Results found: " + results.size() + " | type=" + expectedProjectType);

        return results;
    }

    public static ModVersionFile getLatestVersionFile(String projectId, String gameVersion) throws Exception {
        return getLatestVersionFile(projectId, gameVersion, "mod");
    }

    public static ModVersionFile getLatestVersionFile(String projectId, String gameVersion, String projectType) throws Exception {
        return getLatestVersionFile(projectId, gameVersion, projectType, "mod".equalsIgnoreCase(projectType) ? "fabric" : null);
    }

    public static ModVersionFile getLatestVersionFile(String projectId,
                                                      String gameVersion,
                                                      String projectType,
                                                      String loader) throws Exception {
        if (projectId == null || projectId.trim().isEmpty()) {
            throw new Exception("Invalid Project ID.");
        }

        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        String normalizedGameVersion = normalizeMinecraftVersion(gameVersion);
        JsonArray versions = null;

        if ("mod".equalsIgnoreCase(projectType)) {
            if (loader != null && !loader.trim().isEmpty()) {
                if (normalizedGameVersion != null && !normalizedGameVersion.isEmpty()) {
                    versions = requestVersions(projectId, normalizedGameVersion, loader);
                }

                if (versions == null || versions.size() == 0) {
                    versions = requestVersions(projectId, null, loader);
                }
            }

            if (versions == null || versions.size() == 0) {
                if (normalizedGameVersion != null && !normalizedGameVersion.isEmpty()) {
                    versions = requestVersions(projectId, normalizedGameVersion, null);
                }
            }

            if (versions == null || versions.size() == 0) {
                versions = requestVersions(projectId, null, null);
            }
        } else {
            if (normalizedGameVersion != null && !normalizedGameVersion.isEmpty()) {
                versions = requestVersions(projectId, normalizedGameVersion, null);
            }

            if (versions == null || versions.size() == 0) {
                versions = requestVersions(projectId, null, null);
            }
        }

        if (versions == null || versions.size() == 0) {
            throw new Exception("No downloadable versions found for this content.");
        }

        return parseVersionFile(versions.get(0).getAsJsonObject(), projectId, projectType);
    }

    public static ModVersionFile getVersionFileByVersionId(String versionId) throws Exception {
        if (versionId == null || versionId.trim().isEmpty()) {
            throw new Exception("Invalid version ID.");
        }

        String url = API_BASE + "/version/" + encode(versionId.trim());
        JsonObject version = readJsonObject(url);

        String projectId = getString(version, "project_id", "");
        String projectType = "mod";

        return parseVersionFile(version, projectId, projectType);
    }

    public static ModVersionFile getVersionByFileHash(String sha1) throws Exception {
        if (sha1 == null || sha1.trim().isEmpty()) {
            throw new Exception("Invalid file hash.");
        }

        String url = API_BASE + "/version_file/" + encode(sha1.trim()) + "?algorithm=sha1";
        JsonObject version = readJsonObject(url);
        String projectId = getString(version, "project_id", "");

        return parseVersionFile(version, projectId, "mod");
    }

    public static String getProjectTitle(String projectId) {
        if (projectId == null || projectId.trim().isEmpty()) {
            return "";
        }

        try {
            JsonObject project = readJsonObject(API_BASE + "/project/" + encode(projectId.trim()));
            return getString(project, "title", "");
        } catch (Exception ex) {
            return "";
        }
    }

    private static ModVersionFile parseVersionFile(JsonObject selectedVersion,
                                                   String projectId,
                                                   String projectType) throws Exception {
        if (selectedVersion == null) {
            throw new Exception("Invalid version data.");
        }

        String selectedVersionId = getString(selectedVersion, "id", "");
        String resolvedProjectId = getString(selectedVersion, "project_id", projectId);

        List<String> dependencyProjectIds = new ArrayList<String>();
        List<Dependency> dependencies = new ArrayList<Dependency>();

        if (selectedVersion.has("dependencies") && selectedVersion.get("dependencies").isJsonArray()) {
            JsonArray deps = selectedVersion.getAsJsonArray("dependencies");

            for (JsonElement depElement : deps) {
                try {
                    JsonObject dep = depElement.getAsJsonObject();

                    String dependencyType = getString(dep, "dependency_type", "required");
                    String depProjectId = getString(dep, "project_id", "");
                    String depVersionId = getString(dep, "version_id", "");
                    String depFileName = getString(dep, "file_name", "");

                    Dependency dependency = new Dependency(
                            depProjectId,
                            depVersionId,
                            dependencyType,
                            depFileName);

                    dependencies.add(dependency);

                    if ("required".equalsIgnoreCase(dependencyType)
                            && depProjectId != null
                            && !depProjectId.trim().isEmpty()
                            && !dependencyProjectIds.contains(depProjectId)) {
                        dependencyProjectIds.add(depProjectId);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        if (!selectedVersion.has("files") || !selectedVersion.get("files").isJsonArray()) {
            throw new Exception("The selected version contains no files.");
        }

        JsonArray files = selectedVersion.getAsJsonArray("files");

        if (files.size() == 0) {
            throw new Exception("No downloadable file found.");
        }

        JsonObject selectedFile = null;

        for (JsonElement f : files) {
            JsonObject fileObj = f.getAsJsonObject();

            if (fileObj.has("primary") && fileObj.get("primary").getAsBoolean()) {
                selectedFile = fileObj;
                break;
            }
        }

        if (selectedFile == null) {
            for (JsonElement f : files) {
                JsonObject fileObj = f.getAsJsonObject();
                String filename = getString(fileObj, "filename", "").toLowerCase();

                if ("mod".equalsIgnoreCase(projectType) && filename.endsWith(".jar")) {
                    selectedFile = fileObj;
                    break;
                }

                if ("resourcepack".equalsIgnoreCase(projectType) && filename.endsWith(".zip")) {
                    selectedFile = fileObj;
                    break;
                }

                if ("shader".equalsIgnoreCase(projectType) && filename.endsWith(".zip")) {
                    selectedFile = fileObj;
                    break;
                }

                if ("modpack".equalsIgnoreCase(projectType) && filename.endsWith(".mrpack")) {
                    selectedFile = fileObj;
                    break;
                }
            }
        }

        if (selectedFile == null) {
            selectedFile = files.get(0).getAsJsonObject();
        }

        String url = getString(selectedFile, "url", "");
        String filename = getString(selectedFile, "filename", "");

        if (url.isEmpty()) {
            throw new Exception("The selected file has no URL.");
        }

        if (filename.isEmpty()) {
            if ("mod".equalsIgnoreCase(projectType)) {
                filename = "modrinth-mod.jar";
            } else if ("modpack".equalsIgnoreCase(projectType)) {
                filename = "modrinth-modpack.mrpack";
            } else {
                filename = "modrinth-content.zip";
            }
        }

        ModVersionFile file = new ModVersionFile(
                url,
                filename,
                selectedVersionId,
                resolvedProjectId,
                projectType,
                dependencyProjectIds);

        file.dependencies = dependencies;
        file.versionName = getString(selectedVersion, "name", "");
        file.versionNumber = getString(selectedVersion, "version_number", "");
        file.gameVersions = getStringArray(selectedVersion, "game_versions");
        file.loaders = getStringArray(selectedVersion, "loaders");

        return file;
    }

    private static List<String> getStringArray(JsonObject obj, String key) {
        List<String> values = new ArrayList<String>();

        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) {
            return values;
        }

        for (JsonElement element : obj.getAsJsonArray(key)) {
            try {
                values.add(element.getAsString());
            } catch (Exception ignored) {
            }
        }

        return values;
    }

    private static JsonArray requestVersions(String projectId, String gameVersion, String loader) throws Exception {
        StringBuilder url = new StringBuilder();

        url.append(API_BASE)
                .append("/project/")
                .append(encode(projectId))
                .append("/version");

        List<String> params = new ArrayList<String>();

        if (gameVersion != null && !gameVersion.trim().isEmpty()) {
            params.add("game_versions=" + encode("[\"" + gameVersion.trim() + "\"]"));
        }

        if (loader != null && !loader.trim().isEmpty()) {
            params.add("loaders=" + encode("[\"" + loader.trim() + "\"]"));
        }

        if (!params.isEmpty()) {
            url.append("?");

            for (int i = 0; i < params.size(); i++) {
                if (i > 0) {
                    url.append("&");
                }

                url.append(params.get(i));
            }
        }

        return readJsonArray(url.toString());
    }

    public static List<ModVersionFile> getVersionFiles(String projectId,
                                                       String gameVersion,
                                                       String projectType) throws Exception {
        return getVersionFiles(projectId, gameVersion, projectType,
                "mod".equalsIgnoreCase(projectType) ? "fabric" : null);
    }

    public static List<ModVersionFile> getVersionFiles(String projectId,
                                                       String gameVersion,
                                                       String projectType,
                                                       String loader) throws Exception {
        if (projectId == null || projectId.trim().isEmpty()) {
            throw new Exception("Invalid Project ID.");
        }

        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        String normalizedGameVersion = normalizeMinecraftVersion(gameVersion);
        JsonArray versions = null;

        if ("mod".equalsIgnoreCase(projectType)) {
            if (loader != null && !loader.trim().isEmpty() && normalizedGameVersion != null) {
                versions = requestVersions(projectId, normalizedGameVersion, loader);
            }

            if ((versions == null || versions.size() == 0) && normalizedGameVersion != null) {
                versions = requestVersions(projectId, normalizedGameVersion, null);
            }

            if ((versions == null || versions.size() == 0) && loader != null && !loader.trim().isEmpty()) {
                versions = requestVersions(projectId, null, loader);
            }
        } else if (normalizedGameVersion != null && !normalizedGameVersion.isEmpty()) {
            versions = requestVersions(projectId, normalizedGameVersion, null);
        }

        if (versions == null || versions.size() == 0) {
            versions = requestVersions(projectId, null, null);
        }

        List<ModVersionFile> result = new ArrayList<ModVersionFile>();

        for (JsonElement element : versions) {
            try {
                JsonObject versionObj = element.getAsJsonObject();
                ModVersionFile file = parseVersionFile(versionObj, projectId, projectType);

                String versionName = getString(versionObj, "name", file.versionId);
                String versionNumber = getString(versionObj, "version_number", "");

                file.versionId = versionName + (versionNumber.isEmpty() ? "" : " (" + versionNumber + ")");
                result.add(file);
            } catch (Exception ignored) {
            }
        }

        return result;
    }

    private static String normalizeMinecraftVersion(String version) {
        if (version == null) {
            return null;
        }

        version = version.trim();

        if (version.isEmpty()) {
            return null;
        }

        if (version.matches("\\d+\\.\\d+(\\.\\d+)?")) {
            return version;
        }

        String[] parts = version.split("-");

        for (int i = parts.length - 1; i >= 0; i--) {
            if (parts[i].matches("\\d+\\.\\d+(\\.\\d+)?")) {
                return parts[i];
            }
        }

        return version;
    }

    private static JsonObject readJsonObject(String urlString) throws Exception {
        String text = readUrl(urlString);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static JsonArray readJsonArray(String urlString) throws Exception {
        String text = readUrl(urlString);
        return JsonParser.parseString(text).getAsJsonArray();
    }

    private static String readUrl(String urlString) throws Exception {
        System.out.println("[Modrinth] GET " + urlString);

        HttpURLConnection conn = null;

        try {
            URL url = java.net.URI.create(urlString).toURL();
            conn = (HttpURLConnection) url.openConnection();

            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();

            InputStream stream;

            if (code >= 200 && code < 300) {
                stream = conn.getInputStream();
            } else {
                stream = conn.getErrorStream();

                String errorBody = "";

                if (stream != null) {
                    errorBody = readStream(stream);
                }

                throw new Exception("HTTP " + code + " - " + conn.getResponseMessage() + ". " + errorBody);
            }

            return readStream(stream);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readStream(InputStream stream) throws Exception {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8)
        );

        StringBuilder sb = new StringBuilder();

        try {
            String line;

            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        } finally {
            reader.close();
        }

        return sb.toString();
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }

        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }
}
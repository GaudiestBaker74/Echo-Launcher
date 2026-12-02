package launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class CurseForgeClient {

    private static final String API_BASE = "https://api.curseforge.com/v1";
    private static final String USER_AGENT = "ProfessionalMinecraftLauncher/1.0";
    private static final int MINECRAFT_GAME_ID = 432;

    private static int getClassId(String projectType) {
        if ("resourcepack".equalsIgnoreCase(projectType)) {
            return 12;
        }

        if ("shader".equalsIgnoreCase(projectType)) {
            return 6552;
        }

        if ("modpack".equalsIgnoreCase(projectType)) {
            return 4471;
        }

        return 6;
    }

    private static int getLoaderType(String loader) {
        if (loader == null) {
            return 0;
        }

        String value = loader.trim().toLowerCase();

        if ("forge".equals(value)) {
            return 1;
        }

        if ("fabric".equals(value)) {
            return 4;
        }

        if ("quilt".equals(value)) {
            return 5;
        }

        if ("neoforge".equals(value)) {
            return 6;
        }

        return 0;
    }

    public static boolean validateApiKey(String apiKey) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new Exception("API Key vacía.");
        }

        String cleanKey = apiKey.trim();
        String url = API_BASE + "/games/" + MINECRAFT_GAME_ID;

        JsonObject response = readJsonObject(cleanKey, url);

        return response.has("data");
    }

    public static List<ModrinthClient.ModResult> searchProjects(String apiKey,
            String query,
            String projectType) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new Exception("CurseForge API Key no configurada.");
        }

        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        StringBuilder url = new StringBuilder();

        url.append(API_BASE)
                .append("/mods/search")
                .append("?gameId=").append(MINECRAFT_GAME_ID)
                .append("&classId=").append(getClassId(projectType))
                .append("&pageSize=20")
                .append("&sortField=6")
                .append("&sortOrder=desc");

        if (query != null && !query.trim().isEmpty()) {
            url.append("&searchFilter=").append(encode(query.trim()));
        }

        JsonObject response = readJsonObject(apiKey, url.toString());

        if (!response.has("data") || !response.get("data").isJsonArray()) {
            throw new Exception("Respuesta inválida de CurseForge.");
        }

        JsonArray data = response.getAsJsonArray("data");
        List<ModrinthClient.ModResult> results = new ArrayList<ModrinthClient.ModResult>();

        for (JsonElement element : data) {
            try {
                JsonObject obj = element.getAsJsonObject();

                String id = getString(obj, "id", "");
                String slug = getString(obj, "slug", "");
                String name = getString(obj, "name", "Unknown");
                String summary = getString(obj, "summary", "");
                String iconUrl = "";

                if (obj.has("logo") && obj.get("logo").isJsonObject()) {
                    JsonObject logo = obj.getAsJsonObject("logo");
                    iconUrl = getString(logo, "url", "");
                }

                if (id == null || id.trim().isEmpty()) {
                    continue;
                }

                ModrinthClient.ModResult result = new ModrinthClient.ModResult(
                        slug,
                        name,
                        summary,
                        "curseforge:" + id,
                        projectType);

                result.iconUrl = iconUrl;
                results.add(result);
            } catch (Exception ex) {
                System.err.println("[CurseForge] Error parsing result: " + ex.getMessage());
            }
        }

        System.out.println("[CurseForge] Results found: " + results.size() + " | type=" + projectType);

        return results;
    }

    public static List<ModrinthClient.ModResult> searchPopularProjects(String apiKey,
            String projectType) throws Exception {
        return searchProjects(apiKey, "", projectType);
    }

    public static String findProjectIdBySlug(String apiKey, String slug, String projectType) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new Exception("CurseForge API Key not configured.");
        }

        if (slug == null || slug.trim().isEmpty()) {
            throw new Exception("Invalid CurseForge slug.");
        }

        String cleanSlug = slug.trim();

        String url = API_BASE
                + "/mods/search"
                + "?gameId=" + MINECRAFT_GAME_ID
                + "&classId=" + getClassId(projectType)
                + "&slug=" + encode(cleanSlug);

        try {
            JsonObject response = readJsonObject(apiKey, url);
            String found = findSlugInResponse(response, cleanSlug);

            if (!found.isEmpty()) {
                return "curseforge:" + found;
            }
        } catch (Exception ex) {
            System.err.println("[CurseForge] Slug lookup failed, trying search: " + ex.getMessage());
        }

        List<ModrinthClient.ModResult> results = searchProjects(apiKey, cleanSlug, projectType);
        String fallback = "";

        for (ModrinthClient.ModResult result : results) {
            if (cleanSlug.equalsIgnoreCase(result.slug)) {
                return result.projectId;
            }

            if (fallback.isEmpty()) {
                fallback = result.projectId;
            }
        }

        if (!fallback.isEmpty()) {
            return fallback;
        }

        throw new Exception("CurseForge project not found: " + cleanSlug);
    }

    private static String findSlugInResponse(JsonObject response, String slug) {
        if (response == null || !response.has("data") || !response.get("data").isJsonArray()) {
            return "";
        }

        JsonArray data = response.getAsJsonArray("data");
        String first = "";

        for (JsonElement element : data) {
            try {
                JsonObject obj = element.getAsJsonObject();
                String id = getString(obj, "id", "");
                String resultSlug = getString(obj, "slug", "");

                if (first.isEmpty() && !id.isEmpty()) {
                    first = id;
                }

                if (slug.equalsIgnoreCase(resultSlug)) {
                    return id;
                }
            } catch (Exception ignored) {
            }
        }

        return first;
    }

    public static ModrinthClient.ModVersionFile getLatestVersionFile(String apiKey,
            String projectId,
            String gameVersion,
            String projectType) throws Exception {
        return getLatestVersionFile(apiKey, projectId, gameVersion, projectType,
                "mod".equalsIgnoreCase(projectType) ? "fabric" : null);
    }

    public static ModrinthClient.ModVersionFile getLatestVersionFile(String apiKey,
            String projectId,
            String gameVersion,
            String projectType,
            String loader) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new Exception("CurseForge API Key not configured.");
        }

        String numericId = stripCurseForgePrefix(projectId);

        if (numericId == null || numericId.trim().isEmpty()) {
            throw new Exception("Invalid CurseForge Project ID.");
        }

        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        JsonArray files = requestFiles(apiKey, numericId, gameVersion, projectType, loader);

        if (files == null || files.size() == 0) {
            files = requestFiles(apiKey, numericId, gameVersion, projectType, null);
        }

        if (files == null || files.size() == 0) {
            files = requestFiles(apiKey, numericId, null, projectType, loader);
        }

        if (files == null || files.size() == 0) {
            files = requestFiles(apiKey, numericId, null, projectType, null);
        }

        if (files == null || files.size() == 0) {
            throw new Exception("No downloadable files found on CurseForge.");
        }

        JsonObject selectedFile = selectBestFile(files, projectType);

        return parseFile(apiKey, numericId, selectedFile, projectType);
    }

    public static ModrinthClient.ModVersionFile getVersionFileByFileId(String apiKey,
            String projectId,
            String fileId,
            String projectType) throws Exception {
        String numericId = stripCurseForgePrefix(projectId);

        if (numericId.isEmpty() || fileId == null || fileId.trim().isEmpty()) {
            throw new Exception("Invalid CurseForge file ID.");
        }

        String url = API_BASE
                + "/mods/"
                + encode(numericId)
                + "/files/"
                + encode(fileId.trim());

        JsonObject response = readJsonObject(apiKey, url);

        if (!response.has("data") || !response.get("data").isJsonObject()) {
            throw new Exception("CurseForge did not return the requested file.");
        }

        return parseFile(apiKey, numericId, response.getAsJsonObject("data"), projectType);
    }

    private static JsonArray requestFiles(String apiKey,
            String numericProjectId,
            String gameVersion,
            String projectType,
            String loader) throws Exception {
        StringBuilder url = new StringBuilder();

        url.append(API_BASE)
                .append("/mods/")
                .append(encode(numericProjectId))
                .append("/files")
                .append("?pageSize=50");

        if (gameVersion != null && !gameVersion.trim().isEmpty()) {
            url.append("&gameVersion=").append(encode(gameVersion.trim()));
        }

        int loaderType = getLoaderType(loader);

        if (loaderType > 0 && "mod".equalsIgnoreCase(projectType)) {
            url.append("&modLoaderType=").append(loaderType);
        }

        JsonObject response = readJsonObject(apiKey, url.toString());

        if (!response.has("data") || !response.get("data").isJsonArray()) {
            return new JsonArray();
        }

        return response.getAsJsonArray("data");
    }

    private static JsonObject selectBestFile(JsonArray files, String projectType) throws Exception {
        JsonObject fallback = null;

        for (JsonElement element : files) {
            JsonObject file = element.getAsJsonObject();

            String fileName = getString(file, "fileName", "").toLowerCase();
            String downloadUrl = getString(file, "downloadUrl", "");

            boolean extOk = ("mod".equalsIgnoreCase(projectType) && fileName.endsWith(".jar")) ||
                    ("resourcepack".equalsIgnoreCase(projectType) && fileName.endsWith(".zip")) ||
                    ("shader".equalsIgnoreCase(projectType) && fileName.endsWith(".zip")) ||
                    ("modpack".equalsIgnoreCase(projectType) && fileName.endsWith(".zip"));

            if (!extOk) {
                continue;
            }

            if (fallback == null) {
                fallback = file;
            }

            if (downloadUrl != null && !downloadUrl.trim().isEmpty()) {
                return file;
            }
        }

        if (fallback != null) {
            return fallback;
        }

        if (files.size() > 0) {
            return files.get(0).getAsJsonObject();
        }

        throw new Exception("No valid files found.");
    }

    private static ModrinthClient.ModVersionFile parseFile(String apiKey,
            String numericProjectId,
            JsonObject file,
            String projectType) throws Exception {
        String fileId = getString(file, "id", "");
        String fileName = getString(file, "fileName", "");
        String displayName = getString(file, "displayName", fileName);
        String downloadUrl = getString(file, "downloadUrl", "");

        if (downloadUrl == null || downloadUrl.trim().isEmpty()) {
            downloadUrl = requestDownloadUrl(apiKey, numericProjectId, fileId);
        }

        if (downloadUrl == null || downloadUrl.trim().isEmpty()) {
            throw new Exception("CurseForge didn't return download URL for " + fileName);
        }

        List<ModrinthClient.Dependency> dependencies = extractDependencies(file);
        List<String> dependencyProjectIds = new ArrayList<String>();

        for (ModrinthClient.Dependency dependency : dependencies) {
            if (dependency.isRequired()
                    && dependency.projectId != null
                    && !dependency.projectId.trim().isEmpty()
                    && !dependencyProjectIds.contains(dependency.projectId)) {
                dependencyProjectIds.add(dependency.projectId);
            }
        }

        ModrinthClient.ModVersionFile result = new ModrinthClient.ModVersionFile(
                downloadUrl,
                fileName,
                fileId,
                "curseforge:" + numericProjectId,
                projectType,
                dependencyProjectIds);

        result.dependencies = dependencies;
        result.versionName = displayName;
        result.versionNumber = displayName;
        result.gameVersions = getStringArray(file, "gameVersions");
        result.loaders = getStringArray(file, "gameVersions");

        return result;
    }

    private static List<ModrinthClient.Dependency> extractDependencies(JsonObject file) {
        List<ModrinthClient.Dependency> deps = new ArrayList<ModrinthClient.Dependency>();

        try {
            if (!file.has("dependencies") || !file.get("dependencies").isJsonArray()) {
                return deps;
            }

            JsonArray arr = file.getAsJsonArray("dependencies");

            for (JsonElement element : arr) {
                JsonObject dep = element.getAsJsonObject();

                int relationType = dep.has("relationType") ? dep.get("relationType").getAsInt() : -1;
                String modId = getString(dep, "modId", "");
                String fileId = getString(dep, "fileId", "");

                String type;

                switch (relationType) {
                    case 2:
                        type = "optional";
                        break;
                    case 3:
                        type = "required";
                        break;
                    case 4:
                        type = "embedded";
                        break;
                    case 5:
                        type = "incompatible";
                        break;
                    case 6:
                        type = "tool";
                        break;
                    default:
                        type = "optional";
                        break;
                }

                if (modId != null && !modId.trim().isEmpty()) {
                    deps.add(new ModrinthClient.Dependency(
                            "curseforge:" + modId.trim(),
                            fileId,
                            type,
                            ""));
                }
            }
        } catch (Exception ignored) {
        }

        return deps;
    }

    private static List<String> extractRequiredDependencies(JsonObject file) {
        List<String> deps = new ArrayList<String>();

        for (ModrinthClient.Dependency dependency : extractDependencies(file)) {
            if (dependency.isRequired()
                    && !dependency.projectId.isEmpty()
                    && !deps.contains(dependency.projectId)) {
                deps.add(dependency.projectId);
            }
        }

        return deps;
    }

    private static String requestDownloadUrl(String apiKey,
            String numericProjectId,
            String fileId) throws Exception {
        if (fileId == null || fileId.trim().isEmpty()) {
            return "";
        }

        String url = API_BASE
                + "/mods/"
                + encode(numericProjectId)
                + "/files/"
                + encode(fileId)
                + "/download-url";

        try {
            JsonObject response = readJsonObject(apiKey, url);

            if (!response.has("data") || response.get("data").isJsonNull()) {
                return "";
            }

            return response.get("data").getAsString();
        } catch (Exception ex) {
            throw new Exception(
                    "Could not get download URL from CurseForge. " +
                            "The file may not allow external distribution or the API Key may not have access. " +
                            ex.getMessage());
        }
    }

    private static JsonObject readJsonObject(String apiKey,
            String urlString) throws Exception {
        String text = readUrl(apiKey, urlString);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static String readUrl(String apiKey,
            String urlString) throws Exception {
        System.out.println("[CurseForge] GET " + urlString);

        HttpURLConnection conn = null;
        InputStream stream = null;

        try {
            conn = (HttpURLConnection) URI.create(urlString).toURL().openConnection();

            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("x-api-key", apiKey);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();

            if (code >= 200 && code < 300) {
                stream = conn.getInputStream();
            } else {
                stream = conn.getErrorStream();

                String errorBody = stream == null ? "" : readStream(stream);

                if (code == 401 || code == 403) {
                    throw new Exception(
                            "CurseForge rejected request with HTTP " + code + ". " +
                                    "The API Key may be invalid, incorrectly copied or lack permissions. " +
                                    "Response: " + errorBody);
                }

                throw new Exception("CurseForge HTTP " + code + " - " + conn.getResponseMessage() + ". " + errorBody);
            }

            return readStream(stream);
        } finally {
            if (stream != null) {
                stream.close();
            }

            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readStream(InputStream stream) throws Exception {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8));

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

    private static String stripCurseForgePrefix(String projectId) {
        if (projectId == null) {
            return "";
        }

        String id = projectId.trim();

        if (id.toLowerCase().startsWith("curseforge:")) {
            return id.substring("curseforge:".length());
        }

        return id;
    }

    private static String getString(JsonObject obj,
            String key,
            String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }

        try {
            return obj.get(key).getAsString();
        } catch (Exception ex) {
            return fallback;
        }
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

    public static List<ModrinthClient.ModVersionFile> getVersionFiles(String apiKey,
            String projectId,
            String gameVersion,
            String projectType) throws Exception {
        return getVersionFiles(apiKey, projectId, gameVersion, projectType,
                "mod".equalsIgnoreCase(projectType) ? "fabric" : null);
    }

    public static List<ModrinthClient.ModVersionFile> getVersionFiles(String apiKey,
            String projectId,
            String gameVersion,
            String projectType,
            String loader) throws Exception {
        String numericId = stripCurseForgePrefix(projectId);

        if (numericId.isEmpty()) {
            throw new Exception("Invalid CurseForge Project ID.");
        }

        if (projectType == null || projectType.trim().isEmpty()) {
            projectType = "mod";
        }

        JsonArray files = requestFiles(apiKey, numericId, gameVersion, projectType, loader);

        if (files == null || files.size() == 0) {
            files = requestFiles(apiKey, numericId, gameVersion, projectType, null);
        }

        if (files == null || files.size() == 0) {
            files = requestFiles(apiKey, numericId, null, projectType, loader);
        }

        if (files == null || files.size() == 0) {
            files = requestFiles(apiKey, numericId, null, projectType, null);
        }

        List<ModrinthClient.ModVersionFile> result = new ArrayList<ModrinthClient.ModVersionFile>();

        for (JsonElement element : files) {
            try {
                JsonObject fileObj = element.getAsJsonObject();
                ModrinthClient.ModVersionFile file = parseFile(apiKey, numericId, fileObj, projectType);

                file.versionId = file.versionName == null || file.versionName.trim().isEmpty()
                        ? getString(fileObj, "displayName", file.filename)
                        : file.versionName;

                result.add(file);
            } catch (Exception ignored) {
            }
        }

        return result;
    }

    public static String getFileDownloadUrl(String apiKey, String projectId, String fileId) throws Exception {
        String numericProjectId = stripCurseForgePrefix(projectId);
        return requestDownloadUrl(apiKey, numericProjectId, fileId);
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }
}
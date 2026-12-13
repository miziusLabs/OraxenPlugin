package io.th0rgal.oraxen.pack.generation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import io.th0rgal.oraxen.utils.AdventureUtils;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Collects files from the pack folder into VirtualFile objects. */
class PackFileCollector {

    private final File packFolder;
    private final PackExclusions exclusions;

    PackFileCollector(File packFolder) {
        this(packFolder, PackExclusions.load());
    }

    PackFileCollector(File packFolder, PackExclusions exclusions) {
        this.packFolder = packFolder;
        this.exclusions = exclusions;
    }

    void getAllFiles(File dir, Collection<VirtualFile> fileList, String newFolder, String... excluded) {
        final File[] files = dir.listFiles();
        final List<String> blacklist = Arrays.asList(excluded);
        if (files != null)
            for (final File file : files) {
                if (shouldIgnorePackFile(file, packFolder))
                    continue;
                if (file.isDirectory())
                    getAllFiles(file, fileList, newFolder, excluded);
                else if (!blacklist.contains(file.getName()))
                    readFileToVirtuals(fileList, file, newFolder);
            }
    }

    void getFilesInFolder(File dir, Collection<VirtualFile> fileList, String newFolder, String... excluded) {
        final File[] files = dir.listFiles();
        final List<String> blacklist = Arrays.asList(excluded);
        if (files != null)
            for (final File file : files)
                if (!file.isDirectory() && !blacklist.contains(file.getName()) && !shouldIgnorePackFile(file, packFolder))
                    readFileToVirtuals(fileList, file, newFolder);
    }

    static boolean shouldIgnorePackFile(File file) {
        return shouldIgnorePackFile(file, null);
    }

    static boolean shouldIgnorePackFile(File file, File packFolder) {
        String name = file.getName();
        if (".DS_Store".equals(name) || "Thumbs.db".equalsIgnoreCase(name) || "desktop.ini".equalsIgnoreCase(name))
            return true;

        if (file.isDirectory() && "__MACOSX".equals(name))
            return true;

        // Exclude .zip files only at the pack folder root — these are generated outputs
        // (main pack.zip and multi-version zips like pack_1_20.zip). User .zip assets in
        // subdirectories (e.g., assets/) are preserved.
        if (!file.isDirectory() && name.toLowerCase().endsWith(".zip")
                && packFolder != null && packFolder.equals(file.getParentFile()))
            return true;

        return false;
    }

    private void readFileToVirtuals(final Collection<VirtualFile> output, File file, String newFolder) {
        String relativePath = packFolder.toPath().relativize(file.toPath()).toString();
        if (!relativePath.equals("pack.mcmeta") && exclusions.matches(relativePath)) return;
        try {
            String parentPath = getZipFilePath(file.getParentFile().getCanonicalPath(), newFolder);
            final InputStream fis;
            if (file.getName().endsWith(".json"))
                fis = processJsonFile(file);
            else
                fis = new FileInputStream(file);

            output.add(new VirtualFile(parentPath, file.getName(), fis));
        } catch (IOException e) {
            output.forEach(VirtualFile::closeUnreadInput);
            Logs.logError("Failed to read " + relativePath);
            throw new UncheckedIOException(e);
        }
    }

    private InputStream processJsonFile(File file) throws IOException {
        if (!file.exists())
            return new ByteArrayInputStream("".getBytes(StandardCharsets.UTF_8));
        String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);

        String normalisedPath = file.getPath().replace("\\", "/");

        // If the json file is a font file, do not format it through MiniMessage
        if (normalisedPath.split("assets/.*/font/").length > 1) {
            return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
        }

        // Only lang files are at risk of double-glyph expansion, because their values
        // are re-rendered through MiniMessage at runtime by the chat/translation system.
        // Restrict the structural processor to that scope; other JSON keeps the legacy
        // raw-text path so byte output (and hash-based caches) stay unchanged.
        return isLangFile(normalisedPath) ? processLangJson(content) : processJson(content);
    }

    private static boolean isLangFile(String normalisedPath) {
        return normalisedPath.matches(".*assets/[^/]+/lang/[^/]+\\.json");
    }

    static InputStream processJson(String content) {
        String parsedContent = AdventureUtils.parseLegacyThroughMiniMessage(content).replace("\\<", "<");
        return new ByteArrayInputStream(parsedContent.getBytes(StandardCharsets.UTF_8));
    }

    static InputStream processLangJson(String content) {
        String parsedContent = processLangJsonContent(content);
        return new ByteArrayInputStream(parsedContent.getBytes(StandardCharsets.UTF_8));
    }

    // Default Gson HTML-escapes '<' and '>' to '\u003c' / '\u003e', which would
    // (a) bloat lang files now full of MiniMessage tags, (b) change pack hashes
    // and force re-downloads, and (c) make the trailing `\<` cleanup a no-op.
    // Disable HTML escaping so MiniMessage tags survive serialization unchanged.
    private static final Gson LANG_JSON_GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static String processLangJsonContent(String content) {
        try {
            JsonElement parsedJson = JsonParser.parseString(content);
            Map<String, String> cache = new HashMap<>();
            processJsonElement(parsedJson, cache);
            return LANG_JSON_GSON.toJson(parsedJson).replace("\\<", "<");
        } catch (JsonSyntaxException syntaxError) {
            Logs.debug("Lang JSON failed structural parse, falling back to raw MiniMessage: " + syntaxError.getMessage());
            return AdventureUtils.parseLegacyThroughMiniMessage(content).replace("\\<", "<");
        }
    }

    private static void processJsonElement(JsonElement element, Map<String, String> cache) {
        // Iterative walk to avoid recursion overflow on deep documents.
        Deque<JsonElement> stack = new ArrayDeque<>();
        stack.push(element);
        while (!stack.isEmpty()) {
            JsonElement current = stack.pop();
            if (current == null || current.isJsonNull() || current.isJsonPrimitive()) continue;

            if (current.isJsonArray()) {
                JsonArray array = current.getAsJsonArray();
                for (int i = 0; i < array.size(); i++) {
                    JsonElement child = array.get(i);
                    if (child != null && child.isJsonPrimitive() && child.getAsJsonPrimitive().isString())
                        array.set(i, parseJsonString(child.getAsString(), cache));
                    else
                        stack.push(child);
                }
                continue;
            }

            JsonObject jsonObject = current.getAsJsonObject();
            // Snapshot keys first because we may mutate the map under iteration.
            List<String> keys = new ArrayList<>(jsonObject.keySet());
            for (String key : keys) {
                JsonElement child = jsonObject.get(key);
                if (child == null || child.isJsonNull()) continue;

                if (child.isJsonPrimitive() && child.getAsJsonPrimitive().isString()) {
                    jsonObject.add(key, parseJsonString(child.getAsString(), cache));
                } else {
                    stack.push(child);
                }
            }
        }
    }

    private static JsonElement parseJsonString(String value, Map<String, String> cache) {
        String transformed = cache.computeIfAbsent(value,
                v -> AdventureUtils.parseLegacyThroughMiniMessage(v).replace("\\<", "<"));
        return new JsonPrimitive(transformed);
    }

    private String getZipFilePath(String path, String newFolder) throws IOException {
        // we want the zipEntry's path to be a relative path that is relative
        // to the directory being zipped, so chop off the rest of the path
        if (newFolder.equals(packFolder.getCanonicalPath()))
            return "";
        String prefix = newFolder.isEmpty() ? newFolder : newFolder + "/";
        return prefix + path.substring(packFolder.getCanonicalPath().length() + 1);
    }
}

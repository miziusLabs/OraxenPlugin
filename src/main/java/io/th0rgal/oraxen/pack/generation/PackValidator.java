package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.th0rgal.oraxen.pack.generation.AtlasDependencyResolver.ParsedModel;
import io.th0rgal.oraxen.pack.generation.AtlasDependencyResolver.TextureRef;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.logs.Logs;

import javax.imageio.ImageIO;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** Checks one resolved pack snapshot. Only diagnostics are shared across versions. */
final class PackValidator {
    private static final Pattern ASSET = Pattern.compile("assets/[^/]+/(models|items|blockstates)/.+\\.json");
    private static final Pattern TEXTURE = Pattern.compile("assets/[^/]+/textures/.+\\.png");
    private static final Pattern PATH = Pattern.compile("[a-z0-9/._-]+");
    private static final Pattern REFERENCE = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9/._-]+");
    private static final Set<String> VANILLA = vanillaAssets();

    record Issue(String source, String message) {}

    static final class Report {
        // Repeated base files in overlay snapshots should only warn once.
        private final Map<Issue, String> firstLayer = new LinkedHashMap<>();

        PackValidator check(String prefix, List<VirtualFile> files) {
            PackValidator snapshot = new PackValidator(files);
            for (Issue issue : snapshot.issues) firstLayer.putIfAbsent(issue, prefix);
            return snapshot;
        }

        List<String> warnings() {
            return firstLayer.entrySet().stream().map(entry -> {
                Issue issue = entry.getKey();
                return "<blue>" + entry.getValue() + issue.source() + "</blue> - " + issue.message();
            }).toList();
        }

        void log() {
            if (firstLayer.isEmpty()) {
                Logs.logSuccess("No broken models or textures were found in the resourcepack");
                return;
            }
            warnings().forEach(Logs::logWarning);
            int count = firstLayer.size();
            Logs.logWarning("Resource pack verification found " + count + (count == 1 ? " issue" : " issues"));
        }
    }

    private final Set<String> paths = new HashSet<>();
    private final Map<String, ParsedModel> models = new LinkedHashMap<>();
    private final Set<Issue> issues = new LinkedHashSet<>();
    private final Set<String> malformedTextures = new HashSet<>();

    PackValidator(List<VirtualFile> files) {
        for (VirtualFile file : files) {
            paths.add(file.getPath());
        }
        for (VirtualFile file : files) {
            String path = file.getPath();
            if (TEXTURE.matcher(path).matches()) {
                if (!validPath(path) || !readableTexture(file)) malformedTextures.add(path);
                continue;
            }
            var asset = ASSET.matcher(path);
            if (!asset.matches()) continue;
            validPath(path);
            JsonObject json = AtlasDependencyResolver.readJsonObjectNonDestructive(file);
            if (json == null) {
                issues.add(new Issue(path, "Expected a JSON object"));
            } else if (asset.group(1).equals("models")) {
                checkModel(path, json);
            } else {
                if (asset.group(1).equals("items") && !(json.get("model") instanceof JsonObject))
                    issues.add(new Issue(path, "Expected an item model object in 'model'"));
                checkModelReferences(path, json);
            }
        }
    }

    Set<Issue> issues() {
        return issues;
    }

    Map<String, ParsedModel> models() {
        return models;
    }

    Set<String> malformedTextures() {
        return malformedTextures;
    }

    private boolean validPath(String path) {
        if (PATH.matcher(path).matches()) return true;
        issues.add(new Issue(path, "Use only [a-z0-9/._-] in resource paths"));
        return false;
    }

    private boolean readableTexture(VirtualFile file) {
        String path = file.getPath();
        try (InputStream input = file.getInputStream()) {
            if (input != null) {
                byte[] bytes = input.readAllBytes();
                file.setInputStream(new ByteArrayInputStream(bytes));
                if (ImageIO.read(new ByteArrayInputStream(bytes)) != null) return true;
            }
        } catch (IOException | RuntimeException ignored) {
            // A corrupt image should not abort generation.
        }
        issues.add(new Issue(path, "Unreadable texture, check the PNG data"));
        return false;
    }

    private void checkModel(String path, JsonObject json) {
        String key = AtlasDependencyResolver.modelKeyFromPackPath(path);
        models.put(key, AtlasDependencyResolver.parseModel(key, json));
        if (json.has("parent")) checkReference(path, "parent", json.get("parent"), false);
        if (json.has("overrides")) checkModelReferences(path, json.get("overrides"));
        if (json.get("textures") instanceof JsonObject textures) {
            for (var entry : textures.entrySet()) {
                checkReference(path, "textures." + entry.getKey(), AtlasDependencyResolver.textureSprite(entry.getValue()), true);
            }
        } else if (json.has("textures")) {
            issues.add(new Issue(path, "Expected a JSON object for textures"));
        }
    }

    // Selects, conditions, dispatches and composites can be nested in any order.
    private void checkModelReferences(String path, JsonElement root) {
        Deque<JsonElement> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            JsonElement node = pending.pop();
            if (node instanceof JsonArray array) {
                array.forEach(pending::push);
            } else if (node instanceof JsonObject object) {
                String type = object.get("type") instanceof JsonPrimitive value ? value.getAsString() : "";
                if (type.equals("minecraft:special") || type.equals("special")) {
                    checkReference(path, "base", object.get("base"), false);
                    continue;
                }
                if (type.equals("minecraft:model") || type.equals("model")) {
                    checkReference(path, "model", object.get("model"), false);
                    continue;
                }
                for (var entry : object.entrySet()) {
                    String field = entry.getKey();
                    JsonElement value = entry.getValue();
                    if (field.equals("when") || field.equals("predicate")) continue;
                    if (field.equals("model") && !value.isJsonObject())
                        checkReference(path, field, value, false);
                    else if (value.isJsonObject() || value.isJsonArray()) pending.push(value);
                }
            }
        }
    }

    private void checkReference(String source, String field, JsonElement value, boolean texture) {
        if (!(value instanceof JsonPrimitive string) || !string.isString()) {
            issues.add(new Issue(source, "Expected a resource path for " + field));
            return;
        }
        String reference = string.getAsString();
        // A child model can supply a variable declared by its parent.
        if (texture && reference.startsWith("#") && reference.length() > 1) return;
        if (!REFERENCE.matcher(reference).matches()) {
            issues.add(new Issue(source, "Invalid " + field + " path '" + reference + "'"));
            return;
        }
        String target;
        if (texture) {
            TextureRef ref = TextureRef.parse(reference);
            target = ref.toPackFilePath();
            if (paths.contains(target) || VANILLA.contains(target) || vanillaTexture(ref)) return;
        } else {
            String key = AtlasDependencyResolver.normalizeModelKey(reference);
            if (key.equals("minecraft:builtin/entity") || key.equals("minecraft:builtin/generated")) return;
            target = "assets/" + key.replace(":", "/models/") + ".json";
            if (paths.contains(target) || VANILLA.contains(target)) return;
        }
        issues.add(new Issue(source, "Missing " + field + " '" + reference + "'. Expected " + target));
    }

    private static boolean vanillaTexture(TextureRef ref) {
        if (!ref.namespace().equals("minecraft")) return false;
        String path = ref.path();
        if (path.startsWith("trims/") || path.equals("missingno")) return true;
        if (path.startsWith("entity/"))
            return VANILLA.contains("assets/minecraft/textures/" + path + "/" + path.substring(7) + ".png");
        // Older packs also use bare material names or item paths for block materials.
        String material = path.startsWith("item/") ? path.substring(5) : path;
        return !material.contains("/") && (VANILLA.contains("assets/minecraft/models/item/" + material + ".json")
                || VANILLA.contains("assets/minecraft/textures/block/" + material + ".png"));
    }

    private static Set<String> vanillaAssets() {
        // Client resources are absent from the server jar. See scripts/vanilla-assets.sh.
        try (InputStream input = PackValidator.class.getResourceAsStream("/vanilla-assets.txt.gz")) {
            if (input == null) throw new FileNotFoundException("vanilla-assets.txt.gz");
            try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(input), StandardCharsets.UTF_8))) {
                return reader.lines().collect(Collectors.toSet());
            }
        } catch (IOException | UncheckedIOException exception) {
            Logs.logWarning("Failed to load the vanilla resource pack index");
            Logs.debug(exception);
            return Set.of();
        }
    }
}

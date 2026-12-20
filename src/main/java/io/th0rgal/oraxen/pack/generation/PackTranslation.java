package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Translate path changes before merging, while source priority and explicit alternatives are known. */
final class PackTranslation {
    private static final String VANILLA = "assets/minecraft/";
    private static final String ITEMS = VANILLA + "items/";
    private static final String MODELS = VANILLA + "models/item/";
    private final Set<String> warnings = new HashSet<>();
    private final Map<String, byte[]> originals = new HashMap<>();
    private final Map<String, byte[]> merged = new HashMap<>();
    private final Map<String, List<String>> dependencies = new HashMap<>();
    private final Map<String, Translation> translations = new HashMap<>();

    private record Translation(List<String> sources, byte[] geometry) {}

    // Legacy fallbacks already include lower overrides in the correct order.
    record Layer(Map<String, byte[]> files, Set<String> mergedModels, Map<String, List<String>> sources) {
        Layer(Map<String, byte[]> files) {
            this(files, new HashSet<>(), new HashMap<>());
        }

        void alias(String source, String target) {
            if (files.putIfAbsent(target, files.get(source)) != null) return;
            sources.put(target, sources.getOrDefault(source, List.of(source)));
            String metadata = source + ".mcmeta";
            if (files.containsKey(metadata) && files.putIfAbsent(target + ".mcmeta", files.get(metadata)) == null)
                sources.put(target + ".mcmeta", List.of(source, metadata));
        }
    }

    void resetSnapshots() {
        originals.clear();
        merged.clear();
        translations.clear();
        dependencies.clear();
    }

    void rememberSnapshot(String prefix, Map<String, byte[]> files) {
        files.forEach((path, bytes) -> merged.put(prefix + path, bytes));
        dependencies.forEach((path, sources) -> {
            if (!files.containsKey(path)) return;
            byte[] original = originals.get(path);
            if (original != null) {
                // Preserve authored geometry when only the overrides came from a definition.
                if (!path.startsWith(MODELS) || original == files.get(path)) return;
                JsonObject model = PackMerger.object(original);
                if (model == null || model.has("overrides")) return;
            }
            translations.put(prefix + path, new Translation(sources, original));
        });
        originals.clear();
        dependencies.clear();
    }

    Layer translateLayer(Map<String, byte[]> active, Map<String, byte[]> lower,
                         JsonObject metadata, String source, boolean mergeDuplicates) {
        // Only convert the originals in either direction. Feeding synthesized predicates back into
        // the forward converter would replace rich modern selectors with their legacy approximation.
        Map<String, byte[]> result = ItemModelMerger.convertLegacyLayer(active, lower, mergeDuplicates, true);
        Layer layer = new Layer(result);
        for (String path : result.keySet()) {
            if (path.startsWith(ITEMS) && !active.containsKey(path))
                layer.sources.put(path, List.of(MODELS + path.substring(ITEMS.length())));
        }
        active.forEach((path, bytes) -> {
            if (path.startsWith(ITEMS) && path.endsWith(".json")) {
                String item = path.substring(ITEMS.length(), path.length() - 5);
                if (!item.contains("/")) addLegacyModel(item, bytes, layer, mergeDuplicates ? lower : Map.of(), source);
            } else if (path.endsWith(".json") && path.contains("/equipment/")) {
                String other = equipmentCounterpart(path);
                if (PackAssetMerger.isLegacyEquipmentPath(other) || PackAssetMerger.isLegacyEquipmentPath(path)) {
                    if (PackAssetMerger.isLegacyEquipment(PackMerger.object(bytes))) layer.alias(path, other);
                }
            }
        });
        for (var rename : AssetFormatTranslator.RENAMES) rename.addAliases(layer);
        TextureFormatRules.addAliases(layer);
        SpriteSheetRules.translate(layer, declaredFormat(metadata));
        active.keySet().forEach(dependencies::remove);
        dependencies.putAll(layer.sources);
        if (!mergeDuplicates) originals.keySet().removeAll(result.keySet());
        originals.putAll(active);
        return layer;
    }

    private static String equipmentCounterpart(String path) {
        return path.contains("/models/equipment/")
                ? path.replace("/models/equipment/", "/equipment/")
                : path.replace("/equipment/", "/models/equipment/");
    }

    private void addLegacyModel(String item, byte[] definition, Layer layer, Map<String, byte[]> lower, String source) {
        String path = MODELS + item + ".json";
        JsonObject existing = PackMerger.object(layer.files.get(path));
        if (layer.files.containsKey(path) && (existing == null || existing.has("overrides"))) return;

        JsonObject modern = PackMerger.object(definition);
        if (modern == null || !modern.has("model")) return;
        try {
            ModernToLegacyItemTranslator converter = new ModernToLegacyItemTranslator(item);
            JsonObject prior = PackMerger.object(lower.get(path));
            JsonArray rules = null;
            if (prior != null) {
                rules = prior.getAsJsonArray("overrides");
                prior.remove("overrides");
                if (originals.containsKey(path))
                    existing = existing == null ? prior : ItemModelMerger.mergeLegacy(existing, prior, path);
            }
            JsonObject legacy = converter.translate(modern, existing, rules);
            if (legacy != null) {
                layer.files.put(path, bytes(legacy));
                layer.sources.put(path, List.of(ITEMS + item + ".json"));
                if (prior != null) layer.mergedModels.add(path);
            }
            if (converter.hasUnsupportedBranches()) warn(source, item, "some selectors have no legacy equivalent");
        } catch (RuntimeException exception) {
            warn(source, item, "the definition is malformed");
        }
    }

    private void warn(String source, String item, String reason) {
        if (warnings.add(source + "/" + item))
            Logs.logWarning("Could not translate every rule in <blue>" + ITEMS + item + ".json</blue> from <blue>"
                    + source.replace("<", "\\<") + "</blue> for Minecraft 1.20.1 through 1.21.3 because " + reason + ".");
    }

    private static int declaredFormat(JsonObject metadata) {
        if (!(metadata.get("pack") instanceof JsonObject pack)) return 0;
        JsonElement value = pack.has("pack_format") ? pack.get("pack_format") : pack.get("min_format");
        if (value == null) return 0;
        if (value.isJsonArray() && !value.getAsJsonArray().isEmpty()) value = value.getAsJsonArray().get(0);
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsInt() : 0;
    }

    /** The pack event has run. Translate the effective, merged JSON before obfuscating references. */
    Set<String> translateOutput(Map<String, byte[]> files, JsonObject metadata) {
        completeOutput(files, metadata);
        Set<String> legacyOnly = new HashSet<>();
        translations.forEach((path, translation) -> {
            var asset = PackPipeline.splitAssetPath(path);
            if (translation.geometry == null && asset.path().startsWith(MODELS)
                    && translation.sources.getFirst().startsWith(ITEMS)) legacyOnly.add(path);
        });
        resetSnapshots();
        if (TranslationOverlays.apply(files, metadata, legacyOnly)) files.put("pack.mcmeta", bytes(metadata));
        return legacyOnly;
    }

    // An event can replace an asset as well as add one. Only regenerate translations of
    // changed sources. Authored alternatives and paths removed by filters take priority.
    private void completeOutput(Map<String, byte[]> files, JsonObject metadata) {
        // The merger emits full snapshots. A root edit must also reach any snapshot
        // that still carries a copy of the old root after overlay sparsification.
        files.entrySet().removeIf(entry -> {
            String path = entry.getKey();
            if (path.startsWith("assets/") || !merged.containsKey(path)) return false;
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            return asset != null && Arrays.equals(entry.getValue(), merged.get(path))
                    && Arrays.equals(entry.getValue(), merged.get(asset.path()))
                    && !Arrays.equals(entry.getValue(), files.get(asset.path()));
        });
        Map<String, Map<String, byte[]>> changes = new LinkedHashMap<>();
        files.forEach((path, content) -> {
            if (Arrays.equals(content, merged.get(path))) return;
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            if (asset == null) return;
            translations.remove(path);
            changes.computeIfAbsent(asset.prefix(), ignored -> new LinkedHashMap<>()).put(asset.path(), content);
        });
        // Sparse overlays inherit missing inputs from the root. A combined sheet
        // or an alias with metadata needs all its inputs if any of them changed.
        translations.forEach((path, translation) -> {
            if (!files.containsKey(path)) return;
            String prefix = PackPipeline.splitAssetPath(path).prefix();
            boolean changed = translation.sources.stream().anyMatch(source ->
                    !Arrays.equals(merged.get(prefix + source), files.getOrDefault(prefix + source, files.get(source))));
            if (!changed) return;
            if (translation.geometry == null) files.remove(path);
            else files.put(path, translation.geometry);
            if (translation.sources.size() > 1) {
                var inputs = changes.computeIfAbsent(prefix, ignored -> new LinkedHashMap<>());
                for (String source : translation.sources) {
                    byte[] content = files.getOrDefault(prefix + source, files.get(source));
                    if (content != null) inputs.put(source, content);
                }
            }
        });
        changes.forEach((prefix, assets) -> translateChanges(files, metadata, prefix, assets));
    }

    private void translateChanges(Map<String, byte[]> files, JsonObject metadata, String prefix, Map<String, byte[]> assets) {
        Map<String, byte[]> inputs = new LinkedHashMap<>(assets);
        for (String key : assets.keySet()) {
            if (!key.startsWith(ITEMS)) continue;
            String model = MODELS + key.substring(ITEMS.length());
            byte[] base = files.get(prefix + model);
            if (base != null) inputs.putIfAbsent(model, base);
        }
        var translated = translateLayer(inputs, Map.of(), metadata, "generated pack", false);
        translated.files.forEach((key, bytes) -> {
            String path = prefix + key;
            if (assets.containsKey(key)) return;
            if (inputs.containsKey(key)) {
                files.put(path, bytes);
                return;
            }
            if (files.containsKey(path) && !translations.containsKey(path)) return;
            files.put(path, bytes);
            translations.put(path, new Translation(translated.sources.get(key), null));
        });
    }

    static byte[] bytes(JsonObject value) {
        return value.toString().getBytes(StandardCharsets.UTF_8);
    }
}

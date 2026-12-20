package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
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
    private final Set<String> generated = new HashSet<>();
    private final Map<String, byte[]> geometry = new HashMap<>();

    // Legacy fallbacks are inserted before the combined overrides. The merger
    // must not append the lower rules a second time after that ordering is set.
    record Layer(Map<String, byte[]> files, Set<String> mergedModels) {}

    void resetSnapshots() {
        originals.clear();
        merged.clear();
        generated.clear();
        geometry.clear();
    }

    // Retain references to the merged bytes, not the mutable streams passed to listeners.
    void rememberSnapshot(String prefix, Map<String, byte[]> files) {
        files.forEach((path, bytes) -> {
            merged.put(prefix + path, bytes);
            byte[] original = originals.get(path);
            if (original == null) generated.add(prefix + path);
            else if (original != bytes && path.startsWith(MODELS)) {
                // A pack can supply the geometry while Oraxen supplies the overrides.
                JsonObject model = PackMerger.object(original);
                if (model != null && !model.has("overrides")) geometry.put(prefix + path, original);
            }
        });
        originals.clear();
    }

    Layer translateLayer(Map<String, byte[]> active, Map<String, byte[]> lower,
                         JsonObject metadata, String source, boolean mergeDuplicates) {
        // Only convert the originals in either direction. Feeding synthesized predicates back into
        // the forward converter would replace rich modern selectors with their legacy approximation.
        Map<String, byte[]> result = ItemModelMerger.convertLegacyLayer(active, lower, mergeDuplicates, true);
        Layer layer = new Layer(result, new HashSet<>());
        int sourceFormat = declaredFormat(metadata);
        active.forEach((path, bytes) -> {
            if (path.startsWith(ITEMS) && path.endsWith(".json")) {
                String item = path.substring(ITEMS.length(), path.length() - 5);
                if (!item.contains("/")) addLegacyModel(item, bytes, layer, mergeDuplicates ? lower : Map.of(), source);
            } else if (path.endsWith(".json") && path.contains("/equipment/")) {
                String other = equipmentCounterpart(path);
                if (PackAssetMerger.isLegacyEquipmentPath(other) || PackAssetMerger.isLegacyEquipmentPath(path)) {
                    if (PackAssetMerger.isLegacyEquipment(PackMerger.object(bytes))) result.putIfAbsent(other, bytes);
                }
            }
        });
        for (var rename : ResourcePackRules.RENAMES) rename.addAliases(result, sourceFormat);
        TextureFormatRules.addAliases(result);
        SpriteSheetRules.translate(result, sourceFormat);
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
            LegacyItemTranslator converter = new LegacyItemTranslator(item);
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
    Set<String> translateOutput(List<VirtualFile> output) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (VirtualFile file : output) {
            try (InputStream input = file.getInputStream()) {
                if (input == null) throw new IOException("Unreadable pack entry " + file.getPath());
                files.putIfAbsent(file.getPath(), input.readAllBytes());
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }
        JsonObject metadata = PackMerger.object(files.get("pack.mcmeta"));
        if (metadata == null) metadata = new JsonObject();
        completeOutput(files, metadata);
        Set<String> legacyOnly = new HashSet<>();
        for (String path : generated) {
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            if (asset == null || !asset.path().startsWith(MODELS)) continue;
            String definition = itemCounterpart(asset);
            if (!generated.contains(definition) && (files.containsKey(definition) || merged.containsKey(definition)))
                legacyOnly.add(path);
        }
        resetSnapshots();
        if (TranslationOverlays.apply(files, metadata, legacyOnly)) files.put("pack.mcmeta", bytes(metadata));
        output.clear();
        output.addAll(PackMerger.virtualFiles(files));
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
            generated.remove(path);
            changes.computeIfAbsent(asset.prefix(), ignored -> new LinkedHashMap<>()).put(asset.path(), content);
        });
        // A replacement or deletion can remove the last custom rule. Restore
        // authored geometry and discard any stale generated counterpart.
        files.entrySet().removeIf(entry -> {
            String path = entry.getKey();
            byte[] base = geometry.get(path);
            if (base == null && !generated.contains(path)) return false;
            if (!Arrays.equals(merged.get(path), entry.getValue())) return false;
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            if (asset == null) return false;
            String source = itemCounterpart(asset);
            if (source == null || !merged.containsKey(source)) return false;
            if (!asset.prefix().isEmpty() && !files.containsKey(source)
                    && files.containsKey(source.substring(asset.prefix().length()))) return false;
            if (Arrays.equals(merged.get(source), files.get(source))) return false;
            if (base == null) return true;
            entry.setValue(base);
            return false;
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
            if (files.containsKey(path) && !generated.contains(path)) return;
            files.put(path, bytes);
            generated.add(path);
        });
    }

    private static String itemCounterpart(PackPipeline.AssetPath asset) {
        String path = asset.path();
        if (path.startsWith(MODELS)) return asset.prefix() + ITEMS + path.substring(MODELS.length());
        if (path.startsWith(ITEMS)) return asset.prefix() + MODELS + path.substring(ITEMS.length());
        return null;
    }

    static byte[] bytes(JsonObject value) {
        return value.toString().getBytes(StandardCharsets.UTF_8);
    }
}

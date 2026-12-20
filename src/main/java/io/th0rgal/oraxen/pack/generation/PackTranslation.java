package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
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

    Map<String, byte[]> translateLayer(Map<String, byte[]> active, Map<String, byte[]> lower,
                                       JsonObject metadata, String source, boolean mergeDuplicates) {
        // Only convert the originals in either direction. Feeding synthesized predicates back into
        // the forward converter would replace rich modern selectors with their legacy approximation.
        Map<String, byte[]> result = ItemModelMerger.convertLegacyLayer(active, lower, mergeDuplicates, true);
        int sourceFormat = declaredFormat(metadata);
        active.forEach((path, bytes) -> {
            if (path.startsWith(ITEMS) && path.endsWith(".json")) {
                String item = path.substring(ITEMS.length(), path.length() - 5);
                if (!item.contains("/")) addLegacyModel(item, bytes, result, lower, source, mergeDuplicates);
            } else if (path.endsWith(".json") && path.contains("/equipment/")) {
                String other = equipmentCounterpart(path);
                if (PackAssetMerger.isLegacyEquipmentPath(other) || PackAssetMerger.isLegacyEquipmentPath(path)) {
                    if (PackAssetMerger.isLegacyEquipment(PackMerger.object(bytes))) result.putIfAbsent(other, bytes);
                }
            }
        });
        for (var rename : ResourcePackRules.RENAMES) rename.addAliases(result, sourceFormat);
        TextureFormatRules.addAliases(result);
        SpriteSheetRules.translate(result);
        return result;
    }

    private static String equipmentCounterpart(String path) {
        return path.contains("/models/equipment/")
                ? path.replace("/models/equipment/", "/equipment/")
                : path.replace("/equipment/", "/models/equipment/");
    }

    private void addLegacyModel(String item, byte[] definition, Map<String, byte[]> result,
                                Map<String, byte[]> lower, String source, boolean mergeDuplicates) {
        String path = MODELS + item + ".json";
        JsonObject existing = PackMerger.object(result.get(path));
        if (result.containsKey(path) && (existing == null || existing.has("overrides"))) return;

        JsonObject modern = PackMerger.object(definition);
        if (modern == null || !modern.has("model")) return;
        try {
            LegacyItemTranslator converter = new LegacyItemTranslator(item);
            JsonObject legacy = converter.translate(modern, existing);
            if (legacy != null) {
                // A higher dispatch can add thresholds without changing lower custom geometry.
                if (existing == null && mergeDuplicates && lower.containsKey(path) && legacy.has("overrides")) {
                    JsonObject prior = PackMerger.object(lower.get(path));
                    if (prior != null) {
                        JsonElement overrides = legacy.get("overrides");
                        legacy = prior.deepCopy();
                        legacy.add("overrides", overrides);
                    }
                }
                result.put(path, bytes(legacy));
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
    static void translateOutput(List<VirtualFile> output) {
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
        new PackTranslation().completeOutput(files, metadata);
        if (TranslationOverlays.apply(files, metadata)) files.put("pack.mcmeta", bytes(metadata));
        output.clear();
        output.addAll(PackMerger.virtualFiles(files));
    }

    // Event listeners can contribute assets after the source packs have been merged. Only
    // fill absent counterparts here, so an explicit version supplied by the author wins.
    private void completeOutput(Map<String, byte[]> files, JsonObject metadata) {
        Map<String, Map<String, byte[]>> additions = new LinkedHashMap<>();
        files.forEach((path, content) -> {
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            if (asset == null) return;
            String key = asset.path();
            if (!key.endsWith(".json")) return;
            String counterpart;
            if (key.startsWith(ITEMS)) counterpart = MODELS + key.substring(ITEMS.length());
            else if (key.startsWith(MODELS)) counterpart = ITEMS + key.substring(MODELS.length());
            else if (key.contains("/equipment/")) counterpart = equipmentCounterpart(key);
            else return;
            if (files.containsKey(counterpart) || files.containsKey(asset.prefix() + counterpart)) return;
            additions.computeIfAbsent(asset.prefix(), ignored -> new LinkedHashMap<>()).put(key, content);
        });
        additions.forEach((prefix, assets) -> {
            var translated = translateLayer(assets, Map.of(), metadata, "generated pack", false);
            translated.forEach((path, bytes) -> files.putIfAbsent(prefix + path, bytes));
        });
        int sourceFormat = declaredFormat(metadata);
        for (var rename : ResourcePackRules.RENAMES) rename.addAliases(files, sourceFormat);
        TextureFormatRules.addAliases(files);
        SpriteSheetRules.translate(files);
    }

    static byte[] bytes(JsonObject value) {
        return value.toString().getBytes(StandardCharsets.UTF_8);
    }
}

package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static io.th0rgal.oraxen.pack.generation.PackFormatRange.MINOR_SCALE;

/** Compile only changed resources into overlays. A 1.20.1 client sees the root without overlays. */
final class TranslationOverlays {
    private static final PackFormatRange SUPPORTED = PackFormatRange.majors(15, 999);
    private static final String BLOCKS = "assets/minecraft/atlases/blocks.json";
    private static final String ITEMS = "assets/minecraft/atlases/items.json";
    private static final byte[] EMPTY_ATLAS = "{\"sources\":[]}".getBytes(StandardCharsets.UTF_8);

    // Aliases can share bytes but need different path-specific rules.
    private record Source(String path, byte[] bytes) {}
    private record Layer(String prefix, PackFormatRange range, Map<String, byte[]> files) {}

    private final Map<Source, AssetFormatTranslator> rules = new HashMap<>();
    private final Map<String, byte[]> output;
    private final JsonArray declarations;
    private final Set<String> directories = new HashSet<>();
    private final List<Layer> layers = new ArrayList<>();
    private final SortedSet<Long> boundaries = new TreeSet<>();
    private final Map<PackFormatRange, String> added = new LinkedHashMap<>();

    private TranslationOverlays(Map<String, byte[]> output, JsonArray declarations) {
        this.output = output;
        this.declarations = declarations;
        Map<String, Map<String, byte[]>> folders = new LinkedHashMap<>();
        output.forEach((path, bytes) -> {
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            if (asset == null) return;
            directories.add(asset.prefix());
            if (AssetFormatTranslator.supports(asset.path()))
                folders.computeIfAbsent(asset.prefix(), ignored -> new LinkedHashMap<>()).put(asset.path(), bytes);
        });
        layers.add(new Layer("", SUPPORTED, folders.getOrDefault("", Map.of())));
        boundaries.add(SUPPORTED.start());
        boundaries.add(SUPPORTED.end());
        for (int format : AssetFormatTranslator.BOUNDARIES) boundaries.add(format * MINOR_SCALE);

        for (JsonElement element : declarations) {
            if (!(element instanceof JsonObject entry) || !entry.has("directory")
                    || !entry.get("directory").isJsonPrimitive()) continue;
            String prefix = entry.get("directory").getAsString() + "/";
            directories.add(prefix);
            PackFormatRange range = SUPPORTED.intersection(entry);
            if (range == null || !folders.containsKey(prefix)) continue;
            boundaries.add(range.start());
            boundaries.add(range.end());
            layers.add(new Layer(prefix, range, folders.get(prefix)));
        }
    }

    static boolean apply(Map<String, byte[]> files, JsonObject metadata) {
        return apply(files, metadata, Set.of());
    }

    static boolean apply(Map<String, byte[]> files, JsonObject metadata, Set<String> legacyOnly) {
        JsonObject overlays = metadata.get("overlays") instanceof JsonObject section ? section : new JsonObject();
        JsonArray entries = overlays.get("entries") instanceof JsonArray array ? array : new JsonArray();
        TranslationOverlays translator = new TranslationOverlays(files, entries);
        translator.compile(legacyOnly);
        if (translator.added.isEmpty()) return false;
        overlays.add("entries", PackMcmetaUtils.normalizeOverlayEntries(entries));
        metadata.add("overlays", overlays);
        return true;
    }

    /** Clip the declarations in a per-download metadata copy and return the unused directories. */
    static Set<String> restrictTo(JsonObject metadata, int minimum, int maximum) {
        if (!(metadata.get("overlays") instanceof JsonObject overlays)
                || !(overlays.get("entries") instanceof JsonArray entries)) return Set.of();
        PackFormatRange download = PackFormatRange.majors(minimum, maximum);
        Set<String> excluded = new HashSet<>();
        Set<String> retained = new HashSet<>();
        JsonArray matching = new JsonArray();
        for (JsonElement element : entries) {
            if (!(element instanceof JsonObject entry) || !entry.has("directory")
                    || !entry.get("directory").isJsonPrimitive()) continue;
            String directory = entry.get("directory").getAsString();
            PackFormatRange range = download.intersection(entry);
            if (range == null) {
                excluded.add(directory);
                continue;
            }
            retained.add(directory);
            range.writeTo(entry);
            matching.add(entry);
        }
        // A native pack may declare the same folder for several disjoint intervals.
        excluded.removeAll(retained);
        if (matching.isEmpty()) metadata.remove("overlays");
        else overlays.add("entries", PackMcmetaUtils.normalizeOverlayEntries(matching));
        return excluded;
    }

    private byte[] translate(String path, byte[] source, int format) {
        return rules.computeIfAbsent(new Source(path, source),
                key -> new AssetFormatTranslator(key.path(), key.bytes())).forFormat(format);
    }

    private Map<String, byte[]> changesAt(long point, Set<String> legacyOnly) {
        int format = (int) (point / MINOR_SCALE);
        Map<String, byte[]> active = new LinkedHashMap<>();
        for (Layer layer : layers) {
            if (!layer.range.contains(point)) continue;
            layer.files.forEach((path, bytes) -> {
                if (format < 46 || !legacyOnly.contains(layer.prefix + path)) active.put(path, bytes);
            });
        }

        // If only the item atlas exists, older clients need a combined root atlas
        // and newer clients need an empty block atlas to undo that combination.
        byte[] items = active.get(ITEMS);
        if (items != null) active.putIfAbsent(BLOCKS, EMPTY_ATLAS);
        Map<String, byte[]> root = layers.getFirst().files;
        Map<String, byte[]> changes = new LinkedHashMap<>();
        for (var entry : active.entrySet()) {
            String path = entry.getKey();
            if (format < 75 && path.equals(ITEMS)) continue;
            byte[] source = entry.getValue();
            byte[] translated = translate(path, source, format);
            if (format < 75 && path.equals(BLOCKS) && items != null)
                translated = AtlasGenerator.mergeSplitAtlasesForLegacyTarget(translated, translate(ITEMS, items, format));

            // Always translate the original. Compare it with what this client inherits
            // after the oldest client's changes have been written to the root.
            byte[] inherited = source == root.get(path) || source == EMPTY_ATLAS ? output.get(path) : source;
            if (!Arrays.equals(inherited, translated)) changes.put(path, translated);
        }
        return changes;
    }

    private void compile(Set<String> legacyOnly) {
        Map<String, byte[]> pending = new LinkedHashMap<>();
        Map<String, Long> starts = new HashMap<>();
        for (long point : boundaries) {
            Map<String, byte[]> changes = changesAt(point, legacyOnly);
            if (point == SUPPORTED.start()) {
                output.putAll(changes);
                continue;
            }
            // Coalesce adjacent intervals even when an unrelated asset changes between them.
            for (var previous : pending.entrySet()) {
                String path = previous.getKey();
                if (Arrays.equals(previous.getValue(), changes.get(path))) continue;
                PackFormatRange range = new PackFormatRange(starts.remove(path), point);
                String directory = added.computeIfAbsent(range, this::declare);
                output.put(directory + "/" + path, previous.getValue());
            }
            for (String path : changes.keySet()) starts.putIfAbsent(path, point);
            pending = changes;
        }
    }

    private String declare(PackFormatRange range) {
        String name = "oraxen_format_" + range.start() / MINOR_SCALE;
        String directory = name;
        int index = 0;
        while (!directories.add(directory + "/")) directory = name + "_" + ++index;
        JsonObject entry = new JsonObject();
        entry.addProperty("directory", directory);
        range.writeTo(entry);
        declarations.add(entry);
        return directory;
    }
}

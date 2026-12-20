package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static io.th0rgal.oraxen.pack.generation.PackMerger.MINOR_SCALE;

/** Compile only changed resources into overlays. A 1.20.1 client sees the root without overlays. */
final class TranslationOverlays {
    private static final long FIRST = 15 * MINOR_SCALE;
    private static final long END = 1000 * MINOR_SCALE;
    private static final String BLOCKS = "assets/minecraft/atlases/blocks.json";
    private static final String ITEMS = "assets/minecraft/atlases/items.json";
    private static final byte[] EMPTY_ATLAS = "{\"sources\":[]}".getBytes(StandardCharsets.UTF_8);

    private record Range(long start, long end) {}
    private record Layer(String prefix, long start, long end, Map<String, byte[]> files) {}

    private final Map<String, byte[]> output;
    private final JsonArray declarations;
    private final Set<String> directories = new HashSet<>();
    private final List<Layer> layers = new ArrayList<>();
    private final SortedSet<Long> boundaries = new TreeSet<>();
    private final Map<Range, String> added = new LinkedHashMap<>();

    private TranslationOverlays(Map<String, byte[]> output, JsonArray declarations) {
        this.output = output;
        this.declarations = declarations;
        Map<String, Map<String, byte[]>> folders = new LinkedHashMap<>();
        output.forEach((path, bytes) -> {
            PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
            if (asset == null) return;
            directories.add(asset.prefix());
            if (ResourcePackRules.supports(asset.path()) || asset.path().equals(BLOCKS) || asset.path().equals(ITEMS))
                folders.computeIfAbsent(asset.prefix(), ignored -> new LinkedHashMap<>()).put(asset.path(), bytes);
        });
        layers.add(new Layer("", FIRST, END, folders.getOrDefault("", Map.of())));
        boundaries.add(FIRST);
        boundaries.add(END);
        for (int format : ResourcePackRules.BOUNDARIES) boundaries.add(format * MINOR_SCALE);

        for (JsonElement element : declarations) {
            if (!(element instanceof JsonObject entry) || !entry.has("directory")
                    || !entry.get("directory").isJsonPrimitive()) continue;
            String prefix = entry.get("directory").getAsString() + "/";
            directories.add(prefix);
            long[] range = PackMerger.range(entry);
            if (range == null || !folders.containsKey(prefix)) continue;
            long start = Math.max(range[0], FIRST);
            long end = Math.min(range[1] + 1, END);
            if (start >= end) continue;
            boundaries.add(start);
            boundaries.add(end);
            layers.add(new Layer(prefix, start, end, folders.get(prefix)));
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
        long first = minimum * MINOR_SCALE;
        long last = (maximum + 1L) * MINOR_SCALE - 1;
        Set<String> excluded = new HashSet<>();
        Set<String> retained = new HashSet<>();
        JsonArray matching = new JsonArray();
        for (JsonElement element : entries) {
            if (!(element instanceof JsonObject entry) || !entry.has("directory")
                    || !entry.get("directory").isJsonPrimitive()) continue;
            String directory = entry.get("directory").getAsString();
            long[] range = PackMerger.range(entry);
            if (range == null || range[1] < first || range[0] > last) {
                excluded.add(directory);
                continue;
            }
            retained.add(directory);
            PackMerger.addRange(entry, Math.max(first, range[0]), Math.min(last, range[1]));
            matching.add(entry);
        }
        // A native pack may declare the same folder for several disjoint intervals.
        excluded.removeAll(retained);
        if (matching.isEmpty()) metadata.remove("overlays");
        else overlays.add("entries", PackMcmetaUtils.normalizeOverlayEntries(matching));
        return excluded;
    }

    private void compile(Set<String> legacyOnly) {
        // Read each original independently. A lossy downgrade must never feed the next upgrade.
        // Aliased files can share bytes but have different path-specific translation rules.
        record Source(String path, byte[] bytes) {}
        Map<Source, ResourcePackRules> cache = new HashMap<>();
        Map<String, byte[]> root = layers.getFirst().files;
        List<Long> points = new ArrayList<>(boundaries);
        Map<String, byte[]> pending = new LinkedHashMap<>();
        Map<String, Long> starts = new HashMap<>();
        for (long point : points) {
            int format = (int) (point / MINOR_SCALE);
            Map<String, byte[]> active = new LinkedHashMap<>();
            for (Layer layer : layers) {
                if (point < layer.start || point >= layer.end) continue;
                layer.files.forEach((path, bytes) -> {
                    if (format < 46 || !legacyOnly.contains(layer.prefix + path)) active.put(path, bytes);
                });
            }
            Map<String, byte[]> changes = new LinkedHashMap<>();
            for (var entry : active.entrySet()) {
                String path = entry.getKey();
                byte[] source = entry.getValue();
                if (path.equals(BLOCKS) && active.containsKey(ITEMS)) continue;
                ResourcePackRules rules = cache.computeIfAbsent(new Source(path, source),
                        key -> new ResourcePackRules(key.path(), key.bytes()));
                byte[] translated = rules.forFormat(format);
                if (path.equals(ITEMS) && format < 75) continue;
                byte[] inherited = source == root.get(path) ? output.get(path) : source;
                if (!Arrays.equals(inherited, translated)) changes.put(path, translated);
            }
            if (active.containsKey(ITEMS)) {
                byte[] blocks = active.getOrDefault(BLOCKS, EMPTY_ATLAS);
                byte[] translated = cache.computeIfAbsent(new Source(BLOCKS, blocks),
                        key -> new ResourcePackRules(key.path(), key.bytes())).forFormat(format);
                if (format < 75) {
                    byte[] items = cache.get(new Source(ITEMS, active.get(ITEMS))).forFormat(format);
                    translated = AtlasGenerator.mergeSplitAtlasesForLegacyTarget(translated, items);
                }
                byte[] inherited = blocks == root.get(BLOCKS) || !active.containsKey(BLOCKS) ? output.get(BLOCKS) : blocks;
                if (!Arrays.equals(inherited, translated)) changes.put(BLOCKS, translated);
            }
            if (point == FIRST) {
                output.putAll(changes);
                continue;
            }
            // Coalesce adjacent intervals even when an unrelated asset changes between them.
            for (var previous : pending.entrySet()) {
                String path = previous.getKey();
                if (Arrays.equals(previous.getValue(), changes.get(path))) continue;
                Range range = new Range(starts.remove(path), point);
                String directory = added.computeIfAbsent(range, this::declare);
                output.put(directory + "/" + path, previous.getValue());
            }
            for (String path : changes.keySet()) starts.putIfAbsent(path, point);
            pending = changes;
        }
    }

    private String declare(Range range) {
        String name = "oraxen_format_" + range.start / MINOR_SCALE;
        String directory = name;
        int index = 0;
        while (!directories.add(directory + "/")) directory = name + "_" + ++index;
        JsonObject entry = new JsonObject();
        entry.addProperty("directory", directory);
        PackMerger.addRange(entry, range.start, range.end - 1);
        declarations.add(entry);
        return directory;
    }
}

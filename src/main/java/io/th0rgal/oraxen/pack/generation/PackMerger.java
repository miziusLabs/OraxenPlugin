package io.th0rgal.oraxen.pack.generation;

import com.google.gson.*;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Imports complete source layers before resolving their resource priority. */
public class PackMerger {
    private static final Pattern ITEM_RESOURCE = Pattern.compile("assets/[^/]+/(items|models/item)/.+\\.json");
    private static final Comparator<String> PATH_ORDER = String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());
    private final File uploadsDirectory;
    private final PackExclusions exclusions;
    private final List<Layer> layers = new ArrayList<>();
    private final JsonArray mergedOverlayEntries = new JsonArray();
    private final JsonObject languageMetadata = new JsonObject();
    private final JsonObject filterMetadata = new JsonObject();
    private final JsonObject sodiumMetadata = new JsonObject();
    private boolean convertLegacyItemModels;
    private PackTranslation translation;
    private boolean shaderWarningShown;

    private record Overlay(JsonObject declaration, PackFormatRange range, Map<String, byte[]> files) {}
    private record Layer(Map<String, byte[]> base, List<Overlay> overlays, JsonObject metadata, String source) {}
    private record PackOverride(String path, String previous, String replacement) {}

    public PackMerger(File packFolder) { this(packFolder, PackExclusions.load()); }

    PackMerger(File packFolder, PackExclusions exclusions) {
        uploadsDirectory = new File(packFolder, "uploads");
        this.exclusions = exclusions;
    }

    public void setConvertLegacyItemModels(boolean convertLegacyItemModels) {
        this.convertLegacyItemModels = convertLegacyItemModels;
    }

    PackTranslation translateVersions() {
        translation = new PackTranslation();
        return translation;
    }

    public List<VirtualFile> mergeUploadedPacks() {
        importUploadedPacks();
        return buildFiles();
    }

    // ResourcePack collects every layer before resolving the root and overlays once.
    void importUploadedPacks() {
        layers.clear();
        languageMetadata.entrySet().clear();
        filterMetadata.entrySet().clear();
        sodiumMetadata.entrySet().clear();
        if (!uploadsDirectory.exists()) uploadsDirectory.mkdirs();
        File[] packs = uploadsDirectory.listFiles(file -> file.isDirectory() || file.getName().toLowerCase(Locale.ROOT).endsWith(".zip"));
        if (packs != null) {
            Arrays.sort(packs, Comparator.comparing(File::getName, PATH_ORDER));
            for (File pack : packs) importPack(pack, true);
        }
    }

    private static String logLabel(String value) { return value.replace("\\", "\\\\").replace("<", "\\<").replace("\r", "\\r").replace("\n", "\\n"); }

    /** ModelEngine has higher priority than uploaded packs. */
    public List<VirtualFile> mergeModelEnginePack(File pack) {
        importModelEnginePack(pack);
        return buildFiles();
    }

    void importModelEnginePack(File pack) {
        importPack(pack, false);
    }

    public JsonArray getMergedOverlayEntries() { return PackMcmetaUtils.normalizeOverlayEntries(mergedOverlayEntries); }
    public JsonObject getMergedLanguageMetadata() { return languageMetadata.deepCopy(); }
    public JsonObject getMergedFilterMetadata() { return filterMetadata.deepCopy(); }
    public JsonObject getMergedSodiumMetadata() { return sodiumMetadata.deepCopy(); }

    private void importPack(File pack, boolean includeIcon) {
        try {
            Map<String, byte[]> entries = readEntries(pack);
            importEntries(entries, includeIcon, true, pack.getName());
        } catch (IOException | IllegalArgumentException exception) {
            Logs.logError("Failed to import resource pack <blue>" + pack.getName() + "</blue>");
            Logs.debug(exception);
        }
    }

    private void importEntries(Map<String, byte[]> entries, boolean includeIcon, boolean applyExclusions, String source) {
            List<String> roots = roots(entries);
            for (String root : roots) {
                JsonObject metadata = object(entries.get(root + "pack.mcmeta"));
                if (metadata == null) metadata = new JsonObject();
                List<Overlay> overlays = new ArrayList<>();
                if (metadata.has("overlays") && metadata.get("overlays").isJsonObject()) {
                    JsonElement declarations = metadata.getAsJsonObject("overlays").get("entries");
                    if (declarations != null && declarations.isJsonArray()) {
                        for (JsonElement value : declarations.getAsJsonArray()) {
                            if (!value.isJsonObject()) continue;
                            JsonObject declaration = value.getAsJsonObject();
                            if (!declaration.has("directory") || !declaration.get("directory").isJsonPrimitive()) continue;
                            String directory = declaration.get("directory").getAsString();
                            if (!safePath(directory) || directory.contains("/")) continue;
                            PackFormatRange range = PackFormatRange.parse(declaration);
                            if (range == null) continue;
                            overlays.add(new Overlay(declaration.deepCopy(), range, collect(entries, root + directory + "/", applyExclusions)));
                        }
                    }
                }
                Map<String, byte[]> base = collect(entries, root, applyExclusions);
                if (includeIcon && (!applyExclusions || !exclusions.matches("pack.png")) && entries.containsKey(root + "pack.png")) base.put("pack.png", entries.get(root + "pack.png"));
                // Filter the inputs too. Otherwise a blocked source can survive under a
                // translated path, even after the normal filter pass over merged files.
                if (translation != null && metadata.has("filter")) {
                    for (Layer lower : layers) {
                        applyFilters(lower.base, metadata);
                        for (Overlay overlay : lower.overlays) applyFilters(overlay.files, metadata);
                    }
                }
                layers.add(new Layer(base, overlays, metadata,
                        root.isEmpty() ? source : source + "/" + root.substring(0, root.length() - 1)));
                if (metadata.has("language") && metadata.get("language").isJsonObject())
                    metadata.getAsJsonObject("language").entrySet().forEach(entry ->
                            languageMetadata.add(entry.getKey(), entry.getValue().deepCopy()));
                if (metadata.has("filter") && metadata.get("filter").isJsonObject()) {
                    JsonElement blocks = metadata.getAsJsonObject("filter").get("block");
                    if (blocks != null && blocks.isJsonArray()) {
                        if (!filterMetadata.has("block")) filterMetadata.add("block", new JsonArray());
                        blocks.getAsJsonArray().forEach(block -> filterMetadata.getAsJsonArray("block").add(block.deepCopy()));
                    }
                }
                mergeSodiumMetadata(metadata.get("sodium"));
            }
    }

    private void mergeSodiumMetadata(JsonElement section) {
        if (section == null || !section.isJsonObject()) return;
        for (var entry : section.getAsJsonObject().entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            boolean ignoredShaders = key.equals("ignored_shaders");
            if (!value.isJsonArray()) {
                if (!ignoredShaders) sodiumMetadata.add(key, value.deepCopy());
                continue;
            }

            JsonElement previous = sodiumMetadata.get(key);
            JsonArray merged = previous != null && previous.isJsonArray() ? previous.getAsJsonArray() : new JsonArray();
            Set<JsonElement> seen = new HashSet<>();
            merged.forEach(seen::add);
            for (JsonElement element : value.getAsJsonArray()) {
                if (ignoredShaders && (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())) continue;
                if (seen.add(element)) merged.add(element.deepCopy());
            }
            sodiumMetadata.add(key, merged);
        }
    }

    private Map<String, byte[]> readEntries(File pack) throws IOException {
        Map<String, byte[]> entries = new TreeMap<>(PATH_ORDER);
        if (pack.isDirectory()) {
            Path base = pack.toPath();
            try (var files = Files.walk(base)) {
                for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
                    String name = base.relativize(path).toString().replace('\\', '/');
                    if (safePath(name)) entries.put(name, Files.readAllBytes(path));
                }
            }
        } else {
            try (ZipInputStream zip = new ZipInputStream(new FileInputStream(pack), StandardCharsets.UTF_8)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName().replace('\\', '/');
                    if (!entry.isDirectory() && safePath(name)) {
                        byte[] bytes = zip.readAllBytes();
                        // Duplicate ZIP members have no reliable priority. Choose by bytes, independent of entry order.
                        entries.merge(name, bytes, (first, second) -> Arrays.compareUnsigned(first, second) >= 0 ? first : second);
                    }
                    zip.closeEntry();
                }
            }
        }
        return entries;
    }

    private static boolean safePath(String path) {
        return !path.isEmpty() && !path.startsWith("/") && !path.contains(":")
                && Arrays.stream(path.split("/", -1)).noneMatch(part -> part.equals("..") || part.equals(".") || part.equals("__MACOSX"))
                && !path.endsWith("/.DS_Store") && !path.equals(".DS_Store")
                && !path.endsWith("/Thumbs.db") && !path.endsWith("/desktop.ini");
    }

    private List<String> roots(Map<String, byte[]> entries) {
        Set<String> roots = new TreeSet<>(PATH_ORDER);
        Set<String> declaredOverlays = new HashSet<>();
        for (var entry : entries.entrySet()) {
            String name = entry.getKey();
            if (name.equals("pack.mcmeta") || name.endsWith("/pack.mcmeta")) {
                String root = name.substring(0, name.length() - "pack.mcmeta".length());
                roots.add(root);
                JsonObject metadata = object(entry.getValue());
                if (metadata == null || !metadata.has("overlays") || !metadata.get("overlays").isJsonObject()) continue;
                JsonElement declarations = metadata.getAsJsonObject("overlays").get("entries");
                if (declarations == null || !declarations.isJsonArray()) continue;
                for (JsonElement value : declarations.getAsJsonArray()) {
                    if (!value.isJsonObject()) continue;
                    JsonElement directory = value.getAsJsonObject().get("directory");
                    if (directory != null && directory.isJsonPrimitive() && directory.getAsJsonPrimitive().isString()
                            && safePath(directory.getAsString()) && !directory.getAsString().contains("/"))
                        declaredOverlays.add(root + directory.getAsString() + "/");
                }
            }
            int index = name.startsWith("assets/") ? 0 : name.indexOf("/assets/") + 1;
            if (index >= 0 && name.startsWith("assets/", index)) roots.add(name.substring(0, index));
        }
        roots.removeAll(declaredOverlays);
        return new ArrayList<>(roots);
    }

    private Map<String, byte[]> collect(Map<String, byte[]> entries, String prefix, boolean applyExclusions) {
        Map<String, byte[]> result = new LinkedHashMap<>();
        for (var entry : entries.entrySet()) {
            if (!entry.getKey().startsWith(prefix + "assets/")) continue;
            String path = entry.getKey().substring(prefix.length());
            if (applyExclusions && exclusions.matches(path)) continue;
            result.put(path, entry.getValue());
        }
        return result;
    }

    /** Compose generated and local resources, including their native overlay replacement rules. */
    public List<VirtualFile> mergeWithHigherPriorityFiles(List<VirtualFile> higherFiles) {
        return mergeWithHigherPriorityFiles(higherFiles, false);
    }

    /**
     * Compose generated and local resources, optionally retaining overlay files declared by
     * the local pack metadata at their original paths. The compiled snapshots still include
     * those overlays so imported pack priority and additive-resource composition are unchanged.
     */
    public List<VirtualFile> mergeWithHigherPriorityFiles(List<VirtualFile> higherFiles, boolean preserveNativeOverlays) {
        List<Map<String, byte[]>> duplicateShaders = new ArrayList<>();
        Map<String, byte[]> entries = collectLocalFiles(higherFiles, duplicateShaders,
                !Boolean.FALSE.equals(Settings.MERGE_DUPLICATE_FONTS.getValue()));
        if (!duplicateShaders.isEmpty()) {
            Map<String, byte[]> declaredOverlayFiles = collectDeclaredOverlayFiles(entries);
            Map<String, byte[]> shaderEntries = new LinkedHashMap<>();
            entries.forEach((path, bytes) -> {
                if (CoreShaderMerger.isCoreShader(path) || declaredOverlayFiles.containsKey(path))
                    shaderEntries.put(path, bytes);
            });
            for (var lower : duplicateShaders.reversed()) {
                lower.keySet().retainAll(shaderEntries.keySet());
                shaderEntries.putAll(mergeShaderGroups(lower, shaderEntries));
            }
            entries.putAll(shaderEntries);
        }
        Map<String, byte[]> preservedOverlayFiles = preserveNativeOverlays
                ? collectDeclaredOverlayFiles(entries)
                : Collections.emptyMap();
        importEntries(entries, true, false, "local pack");
        List<VirtualFile> result = buildFiles();
        result.addAll(virtualFiles(preservedOverlayFiles));
        return result;
    }

    // Generated files come first. Keep shader groups intact for their cross-file merge.
    static Map<String, byte[]> collectLocalFiles(List<VirtualFile> files, List<Map<String, byte[]>> duplicateShaders,
                                                  boolean mergeFonts) {
        Map<String, byte[]> entries = new TreeMap<>(PATH_ORDER);
        Map<String, Integer> shaderDuplicates = new HashMap<>();
        for (VirtualFile file : files) {
            String path = PackAssetIndex.normalizePath(file.getPath());
            file.setPath(path);
            try (InputStream input = file.getInputStream()) {
                if (input == null) throw new IOException("Unreadable pack entry " + path);
                byte[] bytes = input.readAllBytes();
                file.setInputStream(new ByteArrayInputStream(bytes));
                byte[] first = entries.putIfAbsent(path, bytes);
                if (first == null) continue;
                if (CoreShaderMerger.isCoreShader(shaderResourcePath(path)) && Boolean.TRUE.equals(Settings.MERGE_SHADERS.toBool())) {
                    int depth = shaderDuplicates.merge(path, 1, Integer::sum) - 1;
                    while (duplicateShaders.size() <= depth) duplicateShaders.add(new LinkedHashMap<>());
                    duplicateShaders.get(depth).put(path, bytes);
                } else {
                    entries.put(path, mergeLocalResource(path, first, bytes, mergeFonts));
                }
            } catch (IOException exception) {
                throw new UncheckedIOException("Failed to read " + path, exception);
            }
        }
        return entries;
    }

    private static byte[] mergeLocalResource(String path, byte[] higher, byte[] lower, boolean mergeFonts) {
        String type = PackAssetMerger.additiveType(path);
        if (PackAssetMerger.isLegacyEquipmentPath(path) && PackAssetMerger.isLegacyEquipment(object(higher)))
            type = "equipment";
        if (type.isEmpty()) return mergeItemResource(path, higher, lower);
        JsonObject low = object(lower);
        if (!validResource(type, low)) return higher;
        JsonObject high = object(higher);
        if (!validResource(type, high)) return lower;
        if (!mergeFonts && type.equals("font")) return higher;
        return PackTranslation.bytes(PackAssetMerger.mergeJson(path, low, high));
    }

    private List<VirtualFile> buildFiles() {
        Set<PackOverride> overrides = Boolean.TRUE.equals(Settings.DEBUG.toBool()) ? new LinkedHashSet<>() : null;
        while (!mergedOverlayEntries.isEmpty()) mergedOverlayEntries.remove(0);
        if (translation != null) translation.resetSnapshots();
        Map<String, byte[]> base = resolve(null, "", overrides);
        TreeSet<Long> boundaries = new TreeSet<>();
        for (Layer layer : layers) for (Overlay overlay : layer.overlays) {
            boundaries.add(overlay.range.start());
            boundaries.add(overlay.range.end());
        }
        List<Long> points = new ArrayList<>(boundaries);
        Map<String, byte[]> result = new LinkedHashMap<>(base);
        Set<String> usedDirectories = new HashSet<>();
        for (Layer layer : layers) {
            for (Overlay overlay : layer.overlays) {
                usedDirectories.add(overlay.declaration.get("directory").getAsString());
            }
        }
        int nextOverlayDirectory = 0;
        for (int index = 0; index + 1 < points.size(); index++) {
            long min = points.get(index);
            if (layers.stream().noneMatch(layer -> layer.overlays.stream().anyMatch(overlay -> overlay.range.contains(min)))) continue;
            String directory;
            do {
                directory = "oraxen_import_" + nextOverlayDirectory++;
            } while (!usedDirectories.add(directory));
            Map<String, byte[]> snapshot = resolve(min, directory + "/", overrides);
            // Missing files still inherit the base pack. Mask removed additive
            // resources and metadata with an empty resource in the overlay. Equipment has no valid empty definition.
            base.forEach((path, bytes) -> {
                String type = PackAssetMerger.additiveType(path);
                if (((!type.isEmpty() && !type.equals("equipment")) || path.endsWith(".png.mcmeta")) && !snapshot.containsKey(path))
                    snapshot.put(path, emptyResource(type).toString().getBytes(StandardCharsets.UTF_8));
            });
            JsonObject declaration = new JsonObject();
            declaration.addProperty("directory", directory);
            new PackFormatRange(min, points.get(index + 1)).writeTo(declaration);
            mergedOverlayEntries.add(declaration);
            String snapshotDirectory = directory;
            snapshot.forEach((path, bytes) -> result.put(snapshotDirectory + "/" + path, bytes));
        }
        if (overrides != null) for (PackOverride override : overrides) {
            Logs.logInfo("[Debug] Resource pack override '<blue>" + logLabel(override.path()) + "</blue>' from '<blue>" + logLabel(override.previous()) + "</blue>' replaced by '<blue>" + logLabel(override.replacement()) + "</blue>'.");
        }
        return virtualFiles(result);
    }

    private static Map<String, byte[]> collectDeclaredOverlayFiles(Map<String, byte[]> entries) {
        JsonObject metadata = object(entries.get("pack.mcmeta"));
        if (metadata == null || !metadata.has("overlays") || !metadata.get("overlays").isJsonObject()) {
            return Collections.emptyMap();
        }

        JsonElement declarations = metadata.getAsJsonObject("overlays").get("entries");
        if (declarations == null || !declarations.isJsonArray()) {
            return Collections.emptyMap();
        }

        Set<String> directories = new LinkedHashSet<>();
        for (JsonElement value : declarations.getAsJsonArray()) {
            if (!value.isJsonObject()) continue;
            JsonElement directoryValue = value.getAsJsonObject().get("directory");
            if (directoryValue == null || !directoryValue.isJsonPrimitive()
                    || !directoryValue.getAsJsonPrimitive().isString()) continue;
            String directory = directoryValue.getAsString();
            if (safePath(directory) && !directory.contains("/")) directories.add(directory);
        }

        Map<String, byte[]> result = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            for (String directory : directories) {
                if (entry.getKey().startsWith(directory + "/")) {
                    result.putIfAbsent(entry.getKey(), entry.getValue());
                    break;
                }
            }
        }
        return result;
    }

    private Map<String, byte[]> resolve(Long version, String prefix, Set<PackOverride> overrides) {
        Map<String, byte[]> result = new LinkedHashMap<>();
        Map<String, String> sources = overrides == null ? null : new HashMap<>();
        for (Layer layer : layers) {
            applyFilters(result, layer.metadata);
            Map<String, byte[]> active = new LinkedHashMap<>(layer.base);
            if (version != null) for (Overlay overlay : layer.overlays)
                if (overlay.range.contains(version)) replaceAll(active, overlay.files);
            Set<String> mergedModels = Set.of();
            if (translation != null) {
                boolean mergeDuplicates = Boolean.TRUE.equals(Settings.MERGE_DUPLICATES.toBool());
                var translated = translation.translateLayer(active, result, layer.metadata, layer.source, mergeDuplicates);
                active = translated.files();
                mergedModels = translated.mergedModels();
            } else if (convertLegacyItemModels)
                active = ItemModelMerger.convertLegacyLayer(active, result,
                        Boolean.TRUE.equals(Settings.MERGE_DUPLICATES.toBool()));
            mergeAll(result, active, layer.source, sources, overrides, mergedModels);
        }
        if (translation != null) translation.rememberSnapshot(prefix, result);
        return result;
    }

    private static void applyFilters(Map<String, byte[]> files, JsonObject metadata) {
        if (!metadata.has("filter") || !metadata.get("filter").isJsonObject()) return;
        JsonElement blocks = metadata.getAsJsonObject("filter").get("block");
        if (blocks == null || !blocks.isJsonArray()) return;
        for (JsonElement block : blocks.getAsJsonArray()) {
            if (!block.isJsonObject()) continue;
            try {
                JsonObject rule = block.getAsJsonObject();
                Pattern namespace = Pattern.compile(rule.has("namespace") ? rule.get("namespace").getAsString() : ".*");
                Pattern path = Pattern.compile(rule.has("path") ? rule.get("path").getAsString() : ".*");
                files.keySet().removeIf(file -> {
                    String[] parts = file.split("/", 3);
                    return parts.length == 3 && parts[0].equals("assets") && namespace.matcher(parts[1]).matches() && path.matcher(parts[2]).matches();
                });
            } catch (RuntimeException exception) {
                Logs.logWarning("Invalid resource pack filter was ignored");
            }
        }
    }

    private static void replaceAll(Map<String, byte[]> lower, Map<String, byte[]> higher) {
        higher.forEach((path, bytes) -> {
            if (!path.endsWith(".mcmeta")) lower.remove(path + ".mcmeta");
            lower.put(path, bytes);
        });
    }

    private void mergeAll(Map<String, byte[]> lower, Map<String, byte[]> higher, String source,
                          Map<String, String> sources, Set<PackOverride> overrides, Set<String> mergedModels) {
        Map<String, byte[]> shaders = mergeShaderGroups(lower, higher);
        higher.forEach((path, bytes) -> {
            if (!path.endsWith(".mcmeta")) lower.remove(path + ".mcmeta");
            String type = PackAssetMerger.additiveType(path);
            boolean legacyEquipmentPath = PackAssetMerger.isLegacyEquipmentPath(path);
            byte[] previous = lower.get(path);
            JsonObject high = type.isEmpty() && !legacyEquipmentPath ? null : object(bytes);
            if (legacyEquipmentPath && PackAssetMerger.isLegacyEquipment(high))
                type = "equipment";
            if (!type.isEmpty() && !validResource(type, high)) return;
            byte[] incoming = bytes;
            boolean merged = mergedModels.contains(path);
            if (shaders.containsKey(path)) {
                bytes = shaders.get(path);
                merged = true;
            } else if (shouldMergeNative(type)) {
                JsonObject low = object(previous);
                if (low != null && (!legacyEquipmentPath
                        || PackAssetMerger.isLegacyEquipment(low) && PackAssetMerger.hasEquipmentLayers(low))) {
                    bytes = PackAssetMerger.mergeJson(path, low, high).toString().getBytes(StandardCharsets.UTF_8);
                    merged = true;
                }
            } else if (!merged && previous != null) {
                bytes = mergeItemResource(path, incoming, previous);
                merged = bytes != incoming;
            }
            if (sources != null) {
                String previousSource = sources.put(path, source);
                if (!merged && previous != null && !Arrays.equals(previous, incoming))
                    overrides.add(new PackOverride(path, previousSource, source));
            }
            lower.put(path, bytes);
        });
    }

    /** Keep the original bytes when the higher priority file wins outright. */
    private static byte[] mergeItemResource(String path, byte[] higher, byte[] lower) {
        var asset = PackPipeline.splitAssetPath(path);
        if (asset == null) return higher;
        var match = ITEM_RESOURCE.matcher(asset.path());
        if (!match.matches()) return higher;
        boolean baseModel = asset.path().startsWith("assets/minecraft/models/item/");
        if (!Boolean.TRUE.equals(Settings.MERGE_DUPLICATES.toBool())
                && !(baseModel && Boolean.TRUE.equals(Settings.MERGE_ITEM_MODELS.toBool()))) return higher;
        JsonObject high = object(higher);
        JsonObject low = object(lower);
        if (high == null || low == null) return higher;
        try {
            JsonObject combined = match.group(1).equals("items")
                    ? ItemModelMerger.mergeDefinition(high, low, path)
                    : ItemModelMerger.mergeLegacy(high, low, path);
            return combined.equals(high) ? higher : PackTranslation.bytes(combined);
        } catch (RuntimeException exception) {
            Logs.logWarning("Failed to merge duplicate item resource <blue>" + path + "</blue>. Keeping the higher priority file.");
            return higher;
        }
    }

    private static String shaderResourcePath(String path) {
        int assets = path.indexOf("assets/");
        return assets < 0 ? path : path.substring(assets);
    }

    private Map<String, byte[]> mergeShaderGroups(Map<String, byte[]> lower, Map<String, byte[]> higher) {
        Map<String, byte[]> merged = new LinkedHashMap<>();
        if (!Boolean.TRUE.equals(Settings.MERGE_SHADERS.toBool())) return merged;
        Map<String, Set<String>> groups = new LinkedHashMap<>();
        for (String path : higher.keySet()) {
            if (!CoreShaderMerger.isCoreShader(shaderResourcePath(path))) continue;
            String group = path.substring(0, path.lastIndexOf('.'));
            groups.computeIfAbsent(group, ignored -> new LinkedHashSet<>()).add(path);
        }
        // Program files can link vertex and fragment stages with different names.
        for (Map<String, byte[]> source : List.of(lower, higher)) {
            for (var entry : source.entrySet()) {
                String path = entry.getKey();
                if (!path.endsWith(".json") || !CoreShaderMerger.isCoreShader(shaderResourcePath(path))) continue;
                JsonObject program = object(entry.getValue());
                if (program == null) continue;
                String group = path.substring(0, path.lastIndexOf('.'));
                Set<String> connected = groups.computeIfAbsent(group, ignored -> new LinkedHashSet<>());
                for (String stage : List.of("vertex", "fragment")) {
                    if (!program.has(stage) || !program.get(stage).isJsonPrimitive()) continue;
                    String name = program.get(stage).getAsString();
                    String linked;
                    int namespace = name.indexOf(':');
                    if (namespace >= 0) {
                        linked = path.substring(0, path.indexOf("assets/")) + "assets/"
                                + name.substring(0, namespace) + "/shaders/" + name.substring(namespace + 1);
                    } else {
                        linked = path.substring(0, path.lastIndexOf('/') + 1) + name;
                    }
                    Set<String> other = groups.get(linked);
                    if (other != null && other != connected) {
                        connected.addAll(other);
                        groups.replaceAll((key, value) -> value == other ? connected : value);
                    }
                }
            }
        }
        for (Set<String> group : new LinkedHashSet<>(groups.values())) {
            Map<String, byte[]> candidate = new LinkedHashMap<>();
            boolean changed = false;
            try {
                for (String path : group) {
                    byte[] low = lower.get(path);
                    byte[] high = higher.get(path);
                    if (low == null || Arrays.equals(low, high)) continue;
                    candidate.put(path, CoreShaderMerger.merge(shaderResourcePath(path), low, high));
                    changed = true;
                }
                merged.putAll(candidate);
                if (changed && !shaderWarningShown) {
                    Logs.logWarning("Shader merging is experimental and limited. Turn of shader merging in the settings or contact the Support team when running into shader issues.");
                    shaderWarningShown = true;
                }
            } catch (RuntimeException exception) {
                String path = group.iterator().next();
                Logs.logWarning("Failed to merge core shader <blue>" + path + "</blue>. Keeping the higher priority file.");
                Logs.debug(exception);
            }
        }
        return merged;
    }

    private static boolean shouldMergeNative(String type) {
        return !type.isEmpty() && (!type.equals("font") || !Boolean.FALSE.equals(Settings.MERGE_DUPLICATE_FONTS.toBool()));
    }

    private static boolean validResource(String type, JsonObject value) {
        if (value == null) return false;
        if (type.equals("lang")) return value.entrySet().stream().allMatch(entry -> entry.getValue().isJsonPrimitive());
        if (type.equals("font")) return value.has("providers") && value.get("providers").isJsonArray()
                && value.getAsJsonArray("providers").asList().stream().allMatch(JsonElement::isJsonObject);
        if (type.equals("atlases")) return value.has("sources") && value.get("sources").isJsonArray()
                && value.getAsJsonArray("sources").asList().stream().allMatch(JsonElement::isJsonObject);
        if (type.equals("blockstates")) return value.has("variants") && value.get("variants").isJsonObject()
                || value.has("multipart") && value.get("multipart").isJsonArray();
        if (type.equals("equipment")) return PackAssetMerger.hasEquipmentLayers(value);
        return true;
    }

    private static JsonObject emptyResource(String type) {
        JsonObject value = new JsonObject();
        if (type.equals("font")) value.add("providers", new JsonArray());
        else if (type.equals("atlases")) value.add("sources", new JsonArray());
        else if (type.equals("blockstates")) value.add("variants", new JsonObject());
        return value;
    }

    static List<VirtualFile> virtualFiles(Map<String, byte[]> files) {
        List<VirtualFile> result = new ArrayList<>(files.size());
        files.forEach((path, bytes) -> result.add(virtualFile(path, bytes)));
        return result;
    }

    static VirtualFile virtualFile(String path, byte[] bytes) {
        int slash = path.lastIndexOf('/');
        return new VirtualFile(slash < 0 ? "" : path.substring(0, slash), path.substring(slash + 1),
                new ByteArrayInputStream(bytes));
    }

    static JsonObject object(byte[] bytes) {
        if (bytes == null) return null;
        try {
            JsonElement value = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            return value.isJsonObject() ? value.getAsJsonObject() : null;
        } catch (RuntimeException exception) { return null; }
    }
}

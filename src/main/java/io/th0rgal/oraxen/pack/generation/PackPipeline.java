package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Adapts event files to asset snapshots and removes redundant generated overlays. */
final class PackPipeline {
    private PackPipeline() {}

    /** Read one-shot event streams in priority order, keeping the first copy of each path. */
    static Map<String, byte[]> materialize(List<VirtualFile> output) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (VirtualFile file : output) {
            try (InputStream input = file.getInputStream()) {
                if (input == null) throw new IOException("Unreadable pack entry " + file.getPath());
                if (!files.containsKey(file.getPath())) files.put(file.getPath(), input.readAllBytes());
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }
        return files;
    }

    static void processSnapshots(List<VirtualFile> files, Consumer<List<VirtualFile>> processor) {
        processSnapshots(files, (prefix, snapshot) -> processor.accept(snapshot));
    }

    static void processSnapshots(List<VirtualFile> files, BiConsumer<String, List<VirtualFile>> processor) {
        Map<String, List<VirtualFile>> snapshots = new LinkedHashMap<>();
        snapshots.put("", new ArrayList<>());
        List<VirtualFile> retained = new ArrayList<>();
        for (VirtualFile file : files) {
            AssetPath assetPath = splitAssetPath(file.getPath());
            if (assetPath == null) {
                retained.add(file);
                continue;
            }
            String prefix = assetPath.prefix();
            if (!prefix.isEmpty()) file.setPath(assetPath.path());
            snapshots.computeIfAbsent(prefix, ignored -> new ArrayList<>()).add(file);
        }
        snapshots.forEach((prefix, snapshot) -> {
            processor.accept(prefix, snapshot);
            for (VirtualFile file : snapshot) {
                if (!prefix.isEmpty()) file.setPath(prefix + file.getPath());
                retained.add(file);
            }
        });
        files.clear();
        files.addAll(retained);
    }

    static AssetPath splitAssetPath(String path) {
        if (path.startsWith("assets/")) return new AssetPath("", path);
        int assets = path.indexOf("/assets/");
        if (assets < 0) return null;
        int pathStart = assets + 1;
        return new AssetPath(path.substring(0, pathStart), path.substring(pathStart));
    }

    record AssetPath(String prefix, String path) {}

    /** Removes generated overlay resources that already resolve from lower priority packs. */
    static void sparsifyGeneratedOverlays(List<VirtualFile> files, JsonArray generatedEntries) {
        if (files == null || files.isEmpty() || generatedEntries == null || generatedEntries.isEmpty()) return;

        Map<String, PackFormatRange> generatedRanges = new LinkedHashMap<>();
        for (JsonElement element : generatedEntries) {
            if (!element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            if (!entry.has("directory") || !entry.get("directory").isJsonPrimitive()) continue;
            String directory = entry.get("directory").getAsString();
            PackFormatRange range = PackFormatRange.parse(entry);
            if (range != null) generatedRanges.put(directory, range);
        }
        if (generatedRanges.isEmpty()) return;

        VirtualFile rootMetadata = files.stream().filter(file -> file.getPath().equals("pack.mcmeta")).findFirst().orElse(null);
        if (rootMetadata == null) return;

        try {
            JsonObject metadata;
            try {
                JsonElement parsed = JsonParser.parseString(new String(readAndRestore(rootMetadata), StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) return;
                metadata = parsed.getAsJsonObject();
            } catch (RuntimeException exception) {
                return;
            }
            JsonElement overlaysElement = metadata.get("overlays");
            if (overlaysElement == null || !overlaysElement.isJsonObject()) return;
            JsonElement declarationsElement = overlaysElement.getAsJsonObject().get("entries");
            if (declarationsElement == null || !declarationsElement.isJsonArray()) return;

            List<OverlayDeclaration> declarations = new ArrayList<>();
            for (JsonElement element : declarationsElement.getAsJsonArray()) {
                if (!element.isJsonObject()) continue;
                JsonObject declaration = element.getAsJsonObject();
                if (!declaration.has("directory") || !declaration.get("directory").isJsonPrimitive()) continue;
                String directory = declaration.get("directory").getAsString();
                PackFormatRange range = PackFormatRange.parse(declaration);
                if (range != null) declarations.add(new OverlayDeclaration(directory, range));
            }

            Map<String, byte[]> baseAssets = new HashMap<>();
            Map<String, Map<String, VirtualFile>> overlayAssets = new HashMap<>();
            Set<String> directories = declarations.stream().map(OverlayDeclaration::directory)
                    .collect(java.util.stream.Collectors.toSet());
            for (VirtualFile file : files) {
                String path = file.getPath();
                if (path.startsWith("assets/")) {
                    baseAssets.put(path, readAndRestore(file));
                    continue;
                }
                int slash = path.indexOf('/');
                if (slash <= 0) continue;
                String directory = path.substring(0, slash);
                if (!directories.contains(directory) || !path.startsWith(directory + "/assets/")) continue;
                overlayAssets.computeIfAbsent(directory, ignored -> new LinkedHashMap<>())
                        .put(path.substring(slash + 1), file);
            }

            List<VirtualFile> redundantFiles = new ArrayList<>();
            for (Map.Entry<String, PackFormatRange> generated : generatedRanges.entrySet()) {
                int declarationIndex = -1;
                long targetFormat = generated.getValue().start();
                for (int i = 0; i < declarations.size(); i++) {
                    OverlayDeclaration declaration = declarations.get(i);
                    if (!declaration.directory().equals(generated.getKey())) continue;
                    declarationIndex = i;
                    targetFormat = declaration.range().start();
                    break;
                }
                if (declarationIndex < 0) continue;

                Map<String, byte[]> lowerPriorityAssets = new HashMap<>(baseAssets);
                for (int i = 0; i < declarationIndex; i++) {
                    OverlayDeclaration lower = declarations.get(i);
                    if (!lower.range().contains(targetFormat)) continue;
                    Map<String, VirtualFile> lowerFiles = overlayAssets.get(lower.directory());
                    if (lowerFiles == null) continue;
                    for (Map.Entry<String, VirtualFile> asset : lowerFiles.entrySet())
                        lowerPriorityAssets.put(asset.getKey(), readAndRestore(asset.getValue()));
                }

                Map<String, VirtualFile> snapshot = overlayAssets.get(generated.getKey());
                if (snapshot == null) continue;
                for (Map.Entry<String, VirtualFile> asset : snapshot.entrySet()) {
                    byte[] lowerContent = lowerPriorityAssets.get(asset.getKey());
                    if (lowerContent != null && Arrays.equals(lowerContent, readAndRestore(asset.getValue())))
                        redundantFiles.add(asset.getValue());
                }
            }
            files.removeAll(redundantFiles);
        } catch (IOException | RuntimeException exception) {
            Logs.logWarning("Failed to sparsify generated resource pack overlays. Keeping the full overlays.");
            Logs.debug(exception);
        }
    }

    private static byte[] readAndRestore(VirtualFile file) throws IOException {
        InputStream input = file.getInputStream();
        if (input == null) {
            file.setInputStream(new ByteArrayInputStream(new byte[0]));
            return new byte[0];
        }
        byte[] content;
        try (input) {
            content = input.readAllBytes();
        }
        file.setInputStream(new ByteArrayInputStream(content));
        return content;
    }

    private record OverlayDeclaration(String directory, PackFormatRange range) {}
}

package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.api.events.OraxenPackGeneratedEvent;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.utils.MinecraftVersion;
import io.th0rgal.oraxen.utils.HashUtils;
import io.th0rgal.oraxen.utils.PlatformCapabilities;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import io.th0rgal.oraxen.utils.SemanticServerVersion;
import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.ZipUtils;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds both client downloads from the same post-event assets. Each ZIP gets
 * its own metadata, applicable overlays and fresh streams for texture processing.
 * The unsuffixed ZIP remains available to API callers.
 */
public class MultiVersionPackGenerator {

    private static final MinecraftVersion GENERATED_CORE_SHADER_MIN_VERSION = new MinecraftVersion("1.21.4");

    private final File packFolder;
    private final File apiPack;
    private final PackVersionManager versionManager;
    private final Map<String, String> generatedCoreShaderHashes;

    public MultiVersionPackGenerator(File packFolder) {
        this(packFolder, Map.of());
    }

    public MultiVersionPackGenerator(File packFolder, Map<String, String> generatedCoreShaderHashes) {
        this(packFolder, PackOutputLocation.defaultFile(packFolder), generatedCoreShaderHashes);
    }

    MultiVersionPackGenerator(File packFolder, File apiPack, Map<String, String> generatedCoreShaderHashes) {
        this.packFolder = packFolder;
        this.apiPack = apiPack;
        String packName = apiPack.equals(PackOutputLocation.defaultFile(packFolder))
                ? "pack" : PackOutputLocation.packName(apiPack);
        this.versionManager = new PackVersionManager(apiPack.getParentFile(), packName);
        this.generatedCoreShaderHashes = Map.copyOf(generatedCoreShaderHashes);
    }

    /**
     * Generates multiple resource pack versions.
     * Each version will have a different pack.mcmeta with appropriate pack_format.
     *
     * @param output Virtual files to include in all pack versions
     * @param switchingFromSinglePack true if switching from single-pack mode (treat as reload)
     * @return whether the unsuffixed ZIP was written
     */
    public boolean generateMultipleVersions(List<VirtualFile> output, boolean switchingFromSinglePack) {
        return generateMultipleVersions(output, switchingFromSinglePack, new JsonArray());
    }

    public boolean generateMultipleVersions(List<VirtualFile> output, boolean switchingFromSinglePack, JsonArray generatedOverlayEntries) {
        OraxenPackGeneratedEvent event = new OraxenPackGeneratedEvent(output);
        event.callEvent();
        return writeVersions(event.getOutput(), switchingFromSinglePack, generatedOverlayEntries, new PackTranslation());
    }

    boolean writeVersions(List<VirtualFile> output, boolean switchingFromSinglePack, JsonArray generatedOverlayEntries,
                          PackTranslation translation) {
        Logs.logInfo("The multi-version resource packs are being generated.");
        PackPipeline.sparsifyGeneratedOverlays(output, generatedOverlayEntries);
        Map<String, byte[]> files = PackPipeline.materialize(output);
        JsonObject originalMcmeta = readMetadata(files);
        Set<String> legacyOnly = translation.translateOutput(files, originalMcmeta);
        output.clear();
        output.addAll(PackMerger.virtualFiles(files));
        UnprotectedPackWriter.writeConfigured(output, packFolder);
        if (PackObfuscator.obfuscateConfigured(output)) files = PackPipeline.materialize(output);

        versionManager.definePackVersions();
        versionManager.setServerPackVersion(MinecraftVersion.getCurrentVersion().getVersion());
        boolean apiPackWritten = writeApiPack(files);
        Collection<PackVersion> versions = versionManager.getAllVersions();
        int successCount = 0;
        for (PackVersion packVersion : versions) {
            try {
                generatePackVersion(packVersion, files, originalMcmeta, legacyOnly);
                successCount++;
            } catch (Exception e) {
                packVersion.setBuildFailed(true);
                Logs.logError("Failed to generate pack for <blue>" + packVersion.getMinecraftVersion() + "</blue> because <blue>" + e.getMessage() + "</blue>");
                if (Settings.DEBUG.toBool()) {
                    Logs.debug(e);
                }
            }
        }

        if (successCount == versions.size()) {
            Logs.logSuccess("Generated <blue>" + successCount + "</blue> pack versions successfully");
        } else {
            Logs.logWarning("Generated <blue>" + successCount + "</blue>/<blue>" + versions.size() + "</blue> pack versions (<blue>" + (versions.size() - successCount) + "</blue> failed)");
        }

        // Upload and send packs to players
        uploadAndSendPacks(switchingFromSinglePack);
        return apiPackWritten;
    }

    private void generatePackVersion(PackVersion packVersion, Map<String, byte[]> files,
                                     JsonObject originalMcmeta, Set<String> legacyOnly) {
        Logs.logInfo("Generating pack for Minecraft <blue>" + packVersion.getMinecraftVersion() + "</blue> (format <blue>" + packVersion.getPackFormat() + "</blue>)");

        MinecraftVersion minecraftVersion = new MinecraftVersion(packVersion.getMinecraftVersion());
        SemanticServerVersion target = minecraftVersion.toSemanticVersion();
        int minimum = packVersion.getMinFormatInclusive();
        int maximum = packVersion.getMaxFormatInclusive();
        boolean customMetadata = isMcmetaGenerationDisabled();
        JsonObject metadata = customMetadata
                ? (originalMcmeta.size() == 0 ? null : originalMcmeta.deepCopy())
                : PackMcmetaUtils.createPackMcmeta(packVersion.getPackFormat(), minimum, maximum, originalMcmeta);
        Set<String> excluded = metadata == null ? Set.of() : TranslationOverlays.restrictTo(metadata, minimum, maximum);

        List<VirtualFile> versionOutput = new ArrayList<>(files.size());
        for (var entry : files.entrySet()) {
            String path = entry.getKey();
            if (isPackMcmeta(path)) continue;
            int slash = path.indexOf('/');
            if (slash > 0 && excluded.contains(path.substring(0, slash))) continue;
            if (maximum < 46 && isModernItemAsset(path)) continue;
            if (minimum >= 46 && legacyOnly.contains(path)) continue;
            if (shouldExcludeGeneratedCoreShader(minecraftVersion, path, entry.getValue())) continue;
            versionOutput.add(PackMerger.virtualFile(path, entry.getValue()));
        }

        if (metadata != null) versionOutput.add(PackMcmetaUtils.toVirtualFile(metadata));
        else files.entrySet().stream().filter(entry -> isPackMcmeta(entry.getKey())).findFirst()
                .ifPresent(entry -> versionOutput.add(PackMerger.virtualFile("pack.mcmeta", entry.getValue())));

        TextureScrambler.applyIfEnabled(versionOutput, target);

        // Generate the zip file
        File packFile = packVersion.getPackFile();
        if (!ZipUtils.writeZipFile(packFile, versionOutput)) {
            throw new IllegalStateException("Failed to write " + packFile.getName());
        }

        Logs.logSuccess("The pack file <blue>" + packFile.getName() + "</blue> was created with a size of <blue>" + formatFileSize(packFile.length()) + "</blue>.");
    }

    private JsonObject readMetadata(Map<String, byte[]> files) {
        JsonObject metadata = null;
        for (var entry : files.entrySet()) {
            String path = entry.getKey();
            if (!isPackMcmeta(path)) continue;
            JsonObject parsed = PackMerger.object(entry.getValue());
            if (parsed == null) {
                Logs.logWarning("The pack.mcmeta file at <blue>" + path + "</blue> could not be read.");
            } else if (path.equals("pack.mcmeta")) {
                return parsed;
            } else if (metadata == null) {
                metadata = parsed;
            }
        }
        return metadata == null ? new JsonObject() : metadata;
    }

    private static boolean isModernItemAsset(String path) {
        PackPipeline.AssetPath asset = PackPipeline.splitAssetPath(path);
        if (asset == null) return false;
        String key = asset.path();
        int namespaceEnd = key.indexOf('/', "assets/".length());
        return key.equals("assets/minecraft/atlases/items.json")
                || namespaceEnd >= 0 && key.startsWith("items/", namespaceEnd + 1);
    }

    private boolean writeApiPack(Map<String, byte[]> files) {
        try {
            List<VirtualFile> apiOutput = PackMerger.virtualFiles(files);
            TextureScrambler.applyIfEnabled(apiOutput, PlatformCapabilities.currentVersion());
            if (ZipUtils.writeZipFile(apiPack, apiOutput)) return true;
            Logs.logWarning("Kept the previous <blue>" + apiPack.getName() + "</blue> in multi-version mode");
        } catch (Exception e) {
            Logs.logWarning("Failed to refresh <blue>" + apiPack.getName() + "</blue> in multi-version mode.");
            if (Settings.DEBUG.toBool()) {
                Logs.debug(e);
            }
        }
        return false;
    }

    private boolean isPackMcmeta(String path) {
        return "pack.mcmeta".equals(path) || path.endsWith("/pack.mcmeta");
    }

    private boolean shouldExcludeGeneratedCoreShader(MinecraftVersion minecraftVersion, String path, byte[] content) {
        if (generatedCoreShaderHashes.isEmpty()) {
            return false;
        }

        if (minecraftVersion.isAtLeast(GENERATED_CORE_SHADER_MIN_VERSION)) {
            return false;
        }

        String generatedHash = generatedCoreShaderHashes.get(path);
        return generatedHash != null && generatedHash.equals(HashUtils.sha256(content));
    }

    private boolean isMcmetaGenerationDisabled() {
        return !Boolean.TRUE.equals(Settings.GENERATE_MCMETA.getValue());
    }

    private void uploadAndSendPacks(boolean switchingFromSinglePack) {
        SchedulerUtil.runTask(() -> {
            io.th0rgal.oraxen.pack.upload.MultiVersionUploadManager uploadManager = OraxenPlugin.get().getMultiVersionUploadManager();
            // Detect reload: either the multi-version manager already existed (re-generation),
            // or we are switching from single-pack mode.
            boolean isReload = uploadManager != null || switchingFromSinglePack;
            if (uploadManager == null) {
                uploadManager = new io.th0rgal.oraxen.pack.upload.MultiVersionUploadManager(OraxenPlugin.get());
                OraxenPlugin.get().setMultiVersionUploadManager(uploadManager);
            }
            // Replaces the single-pack manager, which kept serving players during generation.
            OraxenPlugin.get().setUploadManager(null);
            uploadManager.uploadAndSendToPlayers(versionManager, isReload, isReload);
        });
    }

    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}

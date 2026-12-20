package io.th0rgal.oraxen.api;

import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.configs.Message;
import io.th0rgal.oraxen.fonts.FontManager;
import io.th0rgal.oraxen.pack.generation.PackVariant;
import io.th0rgal.oraxen.pack.generation.ResourcePack;
import io.th0rgal.oraxen.pack.upload.UploadManager;
import io.th0rgal.oraxen.sounds.SoundManager;
import io.th0rgal.oraxen.utils.AdventureUtils;
import io.th0rgal.oraxen.utils.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class OraxenPack {

    /**
     * Add files to the final resourcepack without adding them to the
     * folder-structure
     * Useful to avoid overwriting files
     * 
     * @param files The files to add to the final resourcepack
     */
    public static void addFilesToPack(File[] files) {
        for (File file : files) {
            try {
                if (!Files.isRegularFile(file.toPath())) throw new IOException("File does not exist");
                ResourcePack.addOutputFiles(VirtualFile.fromFile(file.getParent(), file.toPath()));
            } catch (IOException e) {
                Message.IO_ERROR_ADD_PACK_FILE.log(AdventureUtils.tagResolver("file", file.getName()));
            }
        }
    }

    /** Returns the default resource pack, which is the combined ZIP in multi-version mode. */
    public static File getPack() {
        return OraxenPlugin.get().getResourcePack().getFile();
    }

    /**
     * Returns the local ZIP generated for a client group, independent of upload status.
     *
     * @return the requested ZIP, or {@code null} in single-pack mode or if the ZIP is unavailable
     */
    @Nullable
    public static File getPack(@NotNull PackVariant variant) {
        return OraxenPlugin.get().getResourcePack().getFile(variant);
    }

    public static void uploadPack() {
        UploadManager uploadManager = new UploadManager(OraxenPlugin.get());
        OraxenPlugin.get().setUploadManager(uploadManager);
        uploadManager.uploadAsyncAndSendToPlayers(OraxenPlugin.get().getResourcePack(), true);
    }

    public static void reloadPack() {
        OraxenPlugin.get().setFontManager(new FontManager(OraxenPlugin.get().getConfigsManager()));
        OraxenPlugin.get().setSoundManager(new SoundManager(OraxenPlugin.get().getConfigsManager().getSound()));
        OraxenPlugin.get().getResourcePack().generate();
    }
}

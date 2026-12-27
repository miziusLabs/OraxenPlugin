package io.th0rgal.oraxen.pack.upload;

import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.api.events.OraxenPackPreUploadEvent;
import io.th0rgal.oraxen.api.events.OraxenPackUploadEvent;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.pack.dispatch.MultiVersionPackSender;
import io.th0rgal.oraxen.pack.dispatch.PackSender;
import io.th0rgal.oraxen.pack.dispatch.PlayerVersionDetector;
import io.th0rgal.oraxen.pack.generation.PackVersion;
import io.th0rgal.oraxen.pack.generation.PackVersionManager;
import io.th0rgal.oraxen.pack.receive.PackReceiver;
import io.th0rgal.oraxen.pack.upload.hosts.HostingProvider;
import io.th0rgal.oraxen.pack.upload.hosts.UploadedPack;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import io.th0rgal.oraxen.utils.logs.Logs;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.function.BooleanSupplier;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Manages uploading and distributing multiple pack versions to players.
 */
public class MultiVersionUploadManager {

    private final OraxenPlugin plugin;
    private volatile MultiVersionPackSender packSender;
    private PackReceiver receiver;
    private final UploadQueue uploads = new UploadQueue();
    private volatile PackVersionManager versionManager;

    private Map<String, String> previousSHA1s = Map.of();

    public MultiVersionUploadManager(OraxenPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Uploads all pack versions and sends appropriate packs to online players.
     *
     * @param versionManager Pack version manager with all pack versions
     * @param reload Whether this is a reload operation
     * @param sendToPlayers Whether to send packs to online players
     */
    public void uploadAndSendToPlayers(PackVersionManager versionManager, boolean reload, boolean sendToPlayers) {

        if (!Settings.UPLOAD.toBool()) {
            Logs.logWarning("Pack upload is disabled in settings");
            return;
        }

        if (isSelfHost()) {
            Logs.logError("SelfHost is incompatible with multi-version packs.");
            return;
        }

        PlayerVersionDetector.initialize();
        registerReceiverIfNeeded();

        uploads.submit(current -> {
            try {
                Map<String, String> hashes = uploadAllVersions(versionManager, current);
                if (hashes == null || hashes.isEmpty()) return null;
                return () -> {
                    boolean changed = !hashes.equals(previousSHA1s);
                    previousSHA1s = hashes;
                    this.versionManager = versionManager;
                    distributePacksToPlayers(versionManager, sendToPlayers, changed);
                };
            } catch (Exception e) {
                Logs.logError("Failed to upload and send multi-version packs");
                Logs.debug(e);
                return null;
            }
        });
    }

    private void registerReceiverIfNeeded() {
        if (Settings.RECEIVE_ENABLED.toBool() && receiver == null) {
            receiver = new PackReceiver();
            Bukkit.getPluginManager().registerEvents(receiver, plugin);
        }
    }

    private void distributePacksToPlayers(PackVersionManager vm, boolean sendToPlayers, boolean contentChanged) {
        if (packSender != null) {
            packSender.unregister();
        }
        packSender = new MultiVersionPackSender(vm);

        boolean shouldRegister = PackSender.isAnyDispatchEnabled();

        if (shouldRegister) {
            packSender.register();
            if (sendToPlayers && PackSender.isAnyDispatchEnabled() && contentChanged) {
                MultiVersionPackSender sender = packSender;
                for (Player player : Bukkit.getOnlinePlayers()) {
                    SchedulerUtil.runForEntity(player, () -> {
                        if (packSender == sender) sender.sendPack(player);
                    });
                }
            }
        }

        Logs.logSuccess("Multi-version pack upload and distribution complete");
    }

    /**
     * Uploads all pack versions and checks if any content changed since the last upload.
     * Versions whose pre-upload event is cancelled are skipped and keep no upload data.
     * Versions whose ZIP failed to build are not uploaded and keep their previous upload data.
     */
    private Map<String, String> uploadAllVersions(PackVersionManager next, BooleanSupplier current) {
        Collection<PackVersion> versions = next.getAllVersions();
        Map<String, String> hashes = new HashMap<>();
        HostingProvider provider = null;
        for (PackVersion version : versions) {
            if (!current.getAsBoolean()) return null;
            String name = version.getMinecraftVersion();
            try {
                if (version.isBuildFailed()) {
                    keepPreviousUpload(version);
                } else {
                    if (!new OraxenPackPreUploadEvent().callEvent()) continue;
                    if (provider == null || provider.requiresNewInstancePerUpload())
                        provider = HostingProviderFactory.createHostingProvider(false);
                    if (!provider.uploadPack(version.getPackFile(), name)) throw new IOException("Failed to upload pack");
                    UploadedPack pack = new UploadedPack(provider);
                    version.setPackURLSource(pack.getPackURLSource());
                    version.setPackSHA1(pack.getSHA1());
                    version.setPackUUID(pack.getPackUUID());
                    SchedulerUtil.runTask(() -> {
                        if (current.getAsBoolean()) new OraxenPackUploadEvent(pack).callEvent();
                    });
                    Logs.logSuccess("The pack for Minecraft <blue>" + name + "</blue> was uploaded to <blue>" + pack.getPackURL() + "</blue>.");
                }
            } catch (Exception e) {
                Logs.logError("Failed to upload pack for <blue>" + name + "</blue>");
                Logs.debug(e);
                keepPreviousUpload(version);
            }
            String hash = version.getPackSHA1Hex();
            if (hash != null) hashes.put(name, hash);
        }
        return hashes;
    }

    private void keepPreviousUpload(PackVersion version) {
        PackVersionManager active = versionManager;
        PackVersion previous = active == null ? null : active.getVersion(version.getMinecraftVersion());
        if (previous != null) version.copyUploadFrom(previous);
    }

    private boolean isSelfHost() {
        String uploadType = Settings.UPLOAD_TYPE.toString().toLowerCase(Locale.ROOT);
        return "self-host".equals(uploadType);
    }

    public MultiVersionPackSender getPackSender() {
        return packSender;
    }

    public PackVersionManager getVersionManager() {
        return versionManager;
    }

    public void unregister() {
        uploads.cancel();
        if (packSender != null) {
            packSender.unregister();
            packSender = null;
        }

        versionManager = null;

        if (receiver != null) {
            HandlerList.unregisterAll(receiver);
            receiver = null;
        }
    }
}

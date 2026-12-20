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
import io.th0rgal.oraxen.utils.SchedulerUtil;
import io.th0rgal.oraxen.utils.logs.Logs;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Manages uploading and distributing multiple pack versions to players.
 */
public class MultiVersionUploadManager {

    private final OraxenPlugin plugin;
    private PackReceiver receiver;
    private final AtomicLong generation = new AtomicLong();
    private volatile MultiVersionPackSender packSender;

    public MultiVersionUploadManager(OraxenPlugin plugin) {
        this.plugin = plugin;
    }

    @Deprecated
    public void uploadAndSendToPlayers(PackVersionManager versions, boolean reload, boolean sendToPlayers) {
        uploadAndSendToPlayers(versions, sendToPlayers);
    }

    public void uploadAndSendToPlayers(PackVersionManager versions, boolean sendToPlayers) {
        if (!Settings.UPLOAD.toBool() || isSelfHost()) {
            Logs.logWarning("Multi-version packs require upload to a provider other than self-host.");
            return;
        }

        PlayerVersionDetector.initialize();
        long request = generation.incrementAndGet();
        PackVersionManager previous = getVersionManager();
        SchedulerUtil.runTaskAsync(() -> {
            try {
                var uploads = uploadAllVersions(versions, previous, request);
                if (request != generation.get()) return;
                if (versions.getAllVersions().stream().noneMatch(version -> version.getPackSHA1() != null)) {
                    Logs.logWarning("No multi-version downloads are available, keeping the current pack");
                    return;
                }
                SchedulerUtil.runTask(() -> {
                    if (request != generation.get()) return;
                    publish(versions, sendToPlayers, uploads.changed());
                    for (var provider : uploads.completed()) {
                        if (request != generation.get()) return;
                        new OraxenPackUploadEvent(provider).callEvent();
                    }
                });
            } catch (Exception exception) {
                Logs.logError("Failed to upload multi-version packs");
                Logs.debug(exception);
            }
        });
    }

    private void registerReceiverIfNeeded() {
        if (Settings.RECEIVE_ENABLED.toBool() && receiver == null) {
            receiver = new PackReceiver();
            Bukkit.getPluginManager().registerEvents(receiver, plugin);
        }
    }

    private void publish(PackVersionManager versions, boolean sendToPlayers, Set<PackVersion> changed) {
        // API readers and player dispatch both get the versions from this one sender.
        MultiVersionPackSender previous = packSender;
        MultiVersionPackSender sender = new MultiVersionPackSender(versions);
        packSender = sender;
        if (previous != null) previous.unregister();
        plugin.setUploadManager(null);
        registerReceiverIfNeeded();
        if (!PackSender.isAnyDispatchEnabled()) return;
        sender.register();
        if (!sendToPlayers || changed.isEmpty()) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            SchedulerUtil.runForEntity(player, () -> {
                if (packSender == sender) sender.sendIfChanged(player, changed);
            });
        }
    }

    private record Uploads(Set<PackVersion> changed, List<HostingProvider> completed) {}

    private Uploads uploadAllVersions(PackVersionManager versions, PackVersionManager previous, long request) {
        Set<PackVersion> changed = new HashSet<>();
        List<HostingProvider> completed = new ArrayList<>();
        HostingProvider provider = null;
        for (PackVersion version : versions.getAllVersions()) {
            if (request != generation.get()) break;
            String name = version.getMinecraftVersion();
            PackVersion prior = previous == null ? null : previous.getVersion(name);
            if (version.isBuildFailed()) {
                if (prior != null) version.copyUploadFrom(prior);
                continue;
            }
            try {
                if (!new OraxenPackPreUploadEvent().callEvent()) {
                    Logs.logWarning("Skipped pack upload for Minecraft <blue>" + name + "</blue>, cancelled by a plugin");
                    continue;
                }
                if (request != generation.get()) break;
                if (provider == null || provider.requiresNewInstancePerUpload())
                    provider = HostingProviderFactory.createHostingProvider(false);
                if (!provider.uploadPack(version.getPackFile(), name)) throw new IOException("Upload failed");
                if (request != generation.get()) break;

                // A shared provider may overwrite its state on the next upload.
                Supplier<String> url = provider.getPackURLSource();
                byte[] hash = provider.getSHA1();
                UUID id = provider.getPackUUID();
                if (url == null || url.get() == null || hash == null || id == null)
                    throw new IOException("Incomplete upload data");
                HostingProvider snapshot = new HostingProviderSnapshot(url, hash.clone(), provider.getOriginalSHA1(), id);
                version.setPackURLSource(url);
                version.setPackSHA1(hash.clone());
                version.setPackUUID(id);
                if (prior == null || !Arrays.equals(hash, prior.getPackSHA1())) changed.add(version);
                completed.add(snapshot);
            } catch (Exception exception) {
                if (prior != null) version.copyUploadFrom(prior);
                Logs.logError("Failed to upload pack for <blue>" + name + "</blue>");
                Logs.debug(exception);
            }
        }
        return new Uploads(changed, completed);
    }

    /** Immutable snapshot of a {@link HostingProvider}'s state at a point in time. */
    private record HostingProviderSnapshot(Supplier<String> packURL, byte[] sha1, String originalSHA1,
                                           UUID packUUID) implements HostingProvider {
        @Override public boolean uploadPack(File resourcePack) {
            throw new UnsupportedOperationException("Snapshot provider is read-only");
        }
        @Override public String getPackURL() { return packURL.get(); }
        @Override public Supplier<String> getPackURLSource() { return packURL; }
        @Override public byte[] getSHA1() { return sha1.clone(); }
        @Override public String getOriginalSHA1() { return originalSHA1; }
        @Override public UUID getPackUUID() { return packUUID; }
    }

    private boolean isSelfHost() {
        String uploadType = Settings.UPLOAD_TYPE.toString().toLowerCase(Locale.ROOT);
        return "self-host".equals(uploadType);
    }

    public MultiVersionPackSender getPackSender() {
        return packSender;
    }

    public PackVersionManager getVersionManager() {
        var sender = packSender;
        return sender == null ? null : sender.getVersionManager();
    }

    public void unregister() {
        generation.incrementAndGet();
        if (packSender != null) {
            packSender.unregister();
            packSender = null;
        }

        if (receiver != null) {
            HandlerList.unregisterAll(receiver);
            receiver = null;
        }
    }
}

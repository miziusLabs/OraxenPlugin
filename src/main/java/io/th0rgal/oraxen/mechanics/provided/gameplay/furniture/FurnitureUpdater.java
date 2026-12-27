package io.th0rgal.oraxen.mechanics.provided.gameplay.furniture;

import com.jeff_media.morepersistentdatatypes.DataType;
import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.api.OraxenFurniture;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.mechanics.provided.gameplay.furniture.text.FurnitureTextRegistry;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.persistence.PersistentDataType;

import static io.th0rgal.oraxen.mechanics.provided.gameplay.furniture.FurnitureMechanic.ORIENTATION_KEY;
import static io.th0rgal.oraxen.mechanics.provided.gameplay.furniture.FurnitureMechanic.ROOT_KEY;

public class FurnitureUpdater implements Listener {

    public FurnitureUpdater() {
        Bukkit.getPluginManager().registerEvent(EntitiesLoadEvent.class, this, EventPriority.NORMAL, (listener, event) ->
                {
                    if (!FurnitureFactory.isEnabled()) return;
                    ((EntitiesLoadEvent) event).getEntities().stream().filter(OraxenFurniture::isBaseEntity).forEach(entity ->
                            SchedulerUtil.runForEntity(entity, () -> {
                                if (!entity.isValid()) return;
                                if (Settings.UPDATE_FURNITURE.toBool() && Settings.UPDATE_FURNITURE_ON_LOAD.toBool()) {
                                    OraxenFurniture.updateFurniture(entity);
                                }
                                if (entity.isValid()) FurnitureFactory.registerTextEntity(entity);
                            }));
                }
                , OraxenPlugin.get());

        Bukkit.getPluginManager().registerEvent(EntitiesUnloadEvent.class, this, EventPriority.NORMAL, (listener, event) ->
                {
                    if (!FurnitureFactory.isEnabled()) return;
                    ((EntitiesUnloadEvent) event).getEntities().stream()
                            .filter(OraxenFurniture::isBaseEntity)
                            .forEach(entity -> FurnitureTextRegistry.unregister(entity.getUniqueId(), entity.getEntityId()));
                }
                , OraxenPlugin.get());

        if (Settings.UPDATE_FURNITURE.toBool() && Settings.EXPERIMENTAL_FIX_BROKEN_FURNITURE.toBool()) {
            Bukkit.getPluginManager().registerEvent(EntitiesLoadEvent.class, this, EventPriority.NORMAL, ((listener, event) -> {
                if (!FurnitureFactory.isEnabled()) return;
                var chunk = ((EntitiesLoadEvent) event).getChunk();
                SchedulerUtil.runAtLocationLater(chunk.getBlock(0, 0, 0).getLocation(), 1L, () -> {
                    if (!chunk.isLoaded() || !chunk.isEntitiesLoaded() || !FurnitureFactory.isEnabled()) return;
                    for (Block block : BlockHelpers.getBlocksWithCustomData(OraxenPlugin.get(), chunk)) {
                        FurnitureMechanic mechanic = OraxenFurniture.getFurnitureMechanic(block);
                        if (mechanic != null) repair(block, mechanic);
                        else if (OraxenFurniture.hasFurnitureBlockMarker(block)) OraxenFurniture.remove(block.getLocation(), null);
                    }
                });
            }), OraxenPlugin.get());
        }
    }

    public static void repair(Block block, FurnitureMechanic mechanic) {
        var data = BlockHelpers.getPDC(block);
        BlockLocation root = BlockLocation.parseOrNull(data.get(ROOT_KEY, DataType.STRING));
        if (root == null) return;
        Location origin = root.toLocation(block.getWorld());
        if (!origin.isChunkLoaded() || !Bukkit.isOwnedByCurrentRegion(origin)) return;
        // A barrier can belong to furniture rooted in a different chunk.
        if (!origin.getChunk().isEntitiesLoaded() || mechanic.getBaseEntity(block) != null) return;

        float yaw = data.getOrDefault(ORIENTATION_KEY, PersistentDataType.FLOAT, 0f);
        var barriers = mechanic.getLocations(yaw, origin, mechanic.getBarriers());
        for (Location location : barriers) {
            if (!location.isChunkLoaded() || !Bukkit.isOwnedByCurrentRegion(location)) return;
            Block target = location.getBlock();
            if (target.getType() == Material.BARRIER) {
                if (OraxenFurniture.getFurnitureMechanic(target) != mechanic
                        || !root.toString().equals(BlockHelpers.getPDC(target).get(ROOT_KEY, DataType.STRING))) return;
            } else if (!BlockHelpers.isReplaceable(target)) return;
        }
        for (Location location : barriers) {
            if (location.getBlock().getType() != Material.BARRIER) continue;
            location.getBlock().setType(Material.AIR);
            BlockHelpers.removePDC(location.getBlock());
        }
        mechanic.place(origin, yaw, BlockFace.UP);
    }
}

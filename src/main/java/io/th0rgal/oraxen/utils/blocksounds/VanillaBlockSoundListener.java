package io.th0rgal.oraxen.utils.blocksounds;

import io.th0rgal.oraxen.api.OraxenBlocks;
import io.th0rgal.oraxen.api.OraxenFurniture;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import org.bukkit.GameEvent;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.block.Block;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.world.GenericGameEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static io.th0rgal.oraxen.utils.blocksounds.BlockSounds.*;

public final class VanillaBlockSoundListener implements Listener {
    private final Map<UUID, SchedulerUtil.ScheduledTask> hits = new ConcurrentHashMap<>();

    private static String alias(Sound sound) {
        return replacement(sound.getKey().getKey());
    }

    private static boolean custom(Block block) {
        return OraxenBlocks.isOraxenBlock(block)
                || block.getType() == Material.BARRIER && OraxenFurniture.isFurniture(block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        String sound = alias(block.getBlockData().getSoundGroup().getPlaceSound());
        if (sound == null || custom(block)) return;
        // Nearby players receive the server's placement packet. The placer predicts it locally.
        event.getPlayer().playSound(block.getLocation().toCenterLocation(), sound, SoundCategory.BLOCKS,
                VANILLA_PLACE_VOLUME, VANILLA_PLACE_PITCH);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        stop(event.getPlayer().getUniqueId());
        if (event.isCancelled()) return;
        Block block = event.getBlock();
        String sound = alias(block.getBlockData().getSoundGroup().getBreakSound());
        if (sound != null && !custom(block))
            BlockHelpers.playCustomBlockSound(block.getLocation(), sound, VANILLA_BREAK_VOLUME, VANILLA_BREAK_PITCH);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(BlockDamageEvent event) {
        var player = event.getPlayer();
        UUID id = player.getUniqueId();
        stop(id);
        if (event.getInstaBreak()) return;
        Block block = event.getBlock();
        String sound = alias(block.getBlockData().getSoundGroup().getHitSound());
        if (sound == null || custom(block)) return;
        Material type = block.getType();
        var task = SchedulerUtil.runForEntityTimer(player, 1L, 4L, () -> {
            if (!block.equals(player.getTargetBlockExact(8)) || block.getType() != type) {
                stop(id);
                return;
            }
            player.playSound(block.getLocation().toCenterLocation(), sound, SoundCategory.BLOCKS,
                    VANILLA_HIT_VOLUME, VANILLA_HIT_PITCH);
        }, () -> hits.remove(id));
        if (task != null) hits.put(id, task);
    }

    @EventHandler
    public void onAbort(BlockDamageAbortEvent event) {
        stop(event.getPlayer().getUniqueId());
    }

    private void stop(UUID id) {
        var task = hits.remove(id);
        if (task != null) task.cancel();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMovement(GenericGameEvent event) {
        boolean step = event.getEvent() == GameEvent.STEP;
        if (!step && event.getEvent() != GameEvent.HIT_GROUND) return;
        if (!(event.getEntity() instanceof LivingEntity entity)) return;
        Block block = BlockHelpers.getBlockStandingOn(entity);
        if (block == null || block.getType().isAir()) return;
        var group = block.getBlockData().getSoundGroup();
        String sound = alias(step ? group.getStepSound() : group.getFallSound());
        if (sound == null || custom(block)) return;
        BlockHelpers.playCustomBlockSound(entity.getLocation(), sound, SoundCategory.PLAYERS,
                step ? VANILLA_STEP_VOLUME : VANILLA_FALL_VOLUME, step ? VANILLA_STEP_PITCH : VANILLA_FALL_PITCH);
    }
}

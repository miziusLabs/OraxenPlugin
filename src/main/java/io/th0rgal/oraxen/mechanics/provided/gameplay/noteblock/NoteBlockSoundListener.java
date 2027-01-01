package io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock;

import io.th0rgal.oraxen.api.OraxenBlocks;
import io.th0rgal.oraxen.api.events.noteblock.OraxenNoteBlockBreakEvent;
import io.th0rgal.oraxen.api.events.noteblock.OraxenNoteBlockPlaceEvent;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import io.th0rgal.oraxen.utils.blocksounds.BlockAudioEngine;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.world.GenericGameEvent;

import static io.th0rgal.oraxen.utils.blocksounds.BlockSounds.*;

public class NoteBlockSoundListener implements Listener {
    private final Map<UUID, SchedulerUtil.ScheduledTask> hits = new ConcurrentHashMap<>();

    // The timer-based breaker cancels damage events and handles its own hit sounds.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHitWood(BlockDamageEvent event) {
        if (event.getInstaBreak()) return;
        var player = event.getPlayer();
        UUID id = player.getUniqueId();
        stopHits(id);
        Block block = event.getBlock();
        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
        if (mechanic == null) return;
        if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
            mechanic = mechanic.getDirectional().getParentMechanic();
        if (mechanic == null) return;
        var sounds = mechanic.getBlockSounds();
        boolean custom = sounds != null && sounds.hasHitSound();
        String sound = custom ? sounds.getHitSound() : replacement("block.wood.hit");
        if (sound == null) return;

        var task = SchedulerUtil.runForEntityTimer(player, 1L, 4L, () -> {
            if (!block.equals(player.getTargetBlockExact(8)) || !OraxenBlocks.isOraxenNoteBlock(block)) {
                stopHits(id);
                return;
            }
            BlockHelpers.playCustomBlockSound(block.getLocation(), sound,
                    custom ? sounds.getHitVolume() : VANILLA_HIT_VOLUME, custom ? sounds.getHitPitch() : VANILLA_HIT_PITCH);
        }, () -> hits.remove(id));
        if (task != null) hits.put(id, task);
    }

    private void stopHits(UUID id) {
        var task = hits.remove(id);
        if (task != null) task.cancel();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAbort(BlockDamageAbortEvent event) {
        stopHits(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        stopHits(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onStepFall(final GenericGameEvent event) {
        if (!NoteBlockMechanicFactory.isEnabled() || !NoteBlockMechanicFactory.areCustomSoundsEnabled()) return;
        Entity entity = event.getEntity();
        if (!(entity instanceof LivingEntity)) return;
        GameEvent gameEvent = event.getEvent();
        if (gameEvent == null) return;
        Location eventLoc = event.getLocation();
        if (eventLoc == null) return;

        // The event is posted by the region ticking the entity, so it is already owned by this thread
        Location entityLoc = entity.getLocation();
        if (entityLoc == null || eventLoc.getWorld() == null || entityLoc.getWorld() == null) return;
        if (!eventLoc.getWorld().equals(entityLoc.getWorld()) || !eventLoc.isChunkLoaded()) return;

        Block block = BlockHelpers.getBlockStandingOn(entity);
        EntityDamageEvent cause = entity.getLastDamageCause();

        if (gameEvent == GameEvent.HIT_GROUND && cause != null && cause.getCause() != EntityDamageEvent.DamageCause.FALL)
            return;
        if (block == null || block.getType().isAir() || block.getBlockData().getSoundGroup().getStepSound() != Sound.BLOCK_WOOD_STEP)
            return;

        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
        if (mechanic != null && mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
            mechanic = mechanic.getDirectional().getParentMechanic();

        if (mechanic == null) return;
        String sound;
        float volume;
        float pitch;
        if (gameEvent == GameEvent.STEP) {
            boolean custom = mechanic.hasBlockSounds() && mechanic.getBlockSounds().hasStepSound();
            sound = custom ? mechanic.getBlockSounds().getStepSound() : replacement("block.wood.step");
            volume = custom ? mechanic.getBlockSounds().getStepVolume() : VANILLA_STEP_VOLUME;
            pitch = custom ? mechanic.getBlockSounds().getStepPitch() : VANILLA_STEP_PITCH;
        } else if (gameEvent == GameEvent.HIT_GROUND) {
            boolean custom = mechanic.hasBlockSounds() && mechanic.getBlockSounds().hasFallSound();
            sound = custom ? mechanic.getBlockSounds().getFallSound() : replacement("block.wood.fall");
            volume = custom ? mechanic.getBlockSounds().getFallVolume() : VANILLA_FALL_VOLUME;
            pitch = custom ? mechanic.getBlockSounds().getFallPitch() : VANILLA_FALL_PITCH;
        } else return;

        if (sound != null) BlockHelpers.playCustomBlockSound(entityLoc, sound, SoundCategory.PLAYERS, volume, pitch);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlacing(final OraxenNoteBlockPlaceEvent event) {
        if (!NoteBlockMechanicFactory.isEnabled() || !NoteBlockMechanicFactory.areCustomSoundsEnabled()) return;
        NoteBlockMechanic mechanic = event.getMechanic();
        if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
            mechanic = mechanic.getDirectional().getParentMechanic();
        if (mechanic == null) return;

        if (mechanic.hasBlockSounds() && mechanic.getBlockSounds().hasPlaceSound())
            BlockAudioEngine.playPlaceSound(event.getBlock().getLocation(), mechanic.getBlockSounds());
        else if (replacement("block.wood.place") != null)
            BlockHelpers.playCustomBlockSound(event.getBlock().getLocation(), VANILLA_WOOD_PLACE, VANILLA_PLACE_VOLUME, VANILLA_PLACE_PITCH);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreaking(final OraxenNoteBlockBreakEvent event) {
        if (!NoteBlockMechanicFactory.isEnabled() || !NoteBlockMechanicFactory.areCustomSoundsEnabled()) return;
        NoteBlockMechanic mechanic = event.getMechanic();
        if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
            mechanic = mechanic.getDirectional().getParentMechanic();
        if (mechanic == null) return;

        if (mechanic.hasBlockSounds() && mechanic.getBlockSounds().hasBreakSound())
            BlockAudioEngine.playBreakSound(event.getBlock().getLocation(), mechanic.getBlockSounds());
        else if (replacement("block.wood.break") != null)
            BlockHelpers.playCustomBlockSound(event.getBlock().getLocation(), VANILLA_WOOD_BREAK, VANILLA_BREAK_VOLUME, VANILLA_BREAK_PITCH);
    }
}

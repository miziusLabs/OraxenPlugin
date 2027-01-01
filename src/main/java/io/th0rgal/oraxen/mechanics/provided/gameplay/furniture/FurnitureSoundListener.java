package io.th0rgal.oraxen.mechanics.provided.gameplay.furniture;

import io.th0rgal.oraxen.api.OraxenFurniture;
import io.th0rgal.oraxen.api.events.furniture.OraxenFurnitureBreakEvent;
import io.th0rgal.oraxen.api.events.furniture.OraxenFurniturePlaceEvent;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.utils.blocksounds.BlockSounds;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.world.GenericGameEvent;

public class FurnitureSoundListener implements Listener {

    @EventHandler(priority = EventPriority.LOWEST)
    public void onStepFall(final GenericGameEvent event) {
        if (!FurnitureFactory.isEnabled() || !FurnitureFactory.areCustomSoundsEnabled()) return;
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

        Block blockStandingOn = BlockHelpers.getBlockStandingOn(entity);
        EntityDamageEvent cause = entity.getLastDamageCause();

        if (blockStandingOn == null || blockStandingOn.getType().isAir()) return;
        SoundGroup soundGroup = blockStandingOn.getBlockData().getSoundGroup();

        if (soundGroup.getStepSound() != Sound.BLOCK_STONE_STEP) return;
        if (gameEvent == GameEvent.HIT_GROUND && cause != null && cause.getCause() != EntityDamageEvent.DamageCause.FALL) return;
        if (blockStandingOn.getType() == Material.TRIPWIRE) return;
        FurnitureMechanic mechanic = OraxenFurniture.getFurnitureMechanic(blockStandingOn);

        if (mechanic == null || !mechanic.hasBlockSounds()) return;
        String sound;
        float volume;
        float pitch;
        if (gameEvent == GameEvent.STEP) {
            if (!mechanic.getBlockSounds().hasStepSound()) return;
            sound = mechanic.getBlockSounds().getStepSound();
            volume = mechanic.getBlockSounds().getStepVolume();
            pitch = mechanic.getBlockSounds().getStepPitch();
        } else if (gameEvent == GameEvent.HIT_GROUND) {
            if (!mechanic.getBlockSounds().hasFallSound()) return;
            sound = mechanic.getBlockSounds().getFallSound();
            volume = mechanic.getBlockSounds().getFallVolume();
            pitch = mechanic.getBlockSounds().getFallPitch();
        } else return;

        BlockHelpers.playCustomBlockSound(entityLoc, sound, SoundCategory.PLAYERS, volume, pitch);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlacingFurniture(final OraxenFurniturePlaceEvent event) {
        if (!FurnitureFactory.isEnabled() || !FurnitureFactory.areCustomSoundsEnabled()) return;
        final FurnitureMechanic mechanic = event.getMechanic();
        if (!mechanic.hasBlockSounds()) return;
        BlockSounds blockSounds = mechanic.getBlockSounds();
        if (blockSounds.hasPlaceSound())
            BlockHelpers.playCustomBlockSound(event.getBaseEntity().getLocation(), blockSounds.getPlaceSound(), blockSounds.getPlaceVolume(), blockSounds.getPlacePitch());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakingFurniture(final OraxenFurnitureBreakEvent event) {
        if (!FurnitureFactory.isEnabled() || !FurnitureFactory.areCustomSoundsEnabled()) return;
        Location loc = event.getBlock() != null ? event.getBlock().getLocation() : event.getBaseEntity().getLocation();
        final FurnitureMechanic mechanic = event.getMechanic();
        if (!mechanic.hasBlockSounds()) return;
        BlockSounds blockSounds = mechanic.getBlockSounds();
        if (blockSounds.hasBreakSound())
            BlockHelpers.playCustomBlockSound(loc, blockSounds.getBreakSound(), blockSounds.getBreakVolume(), blockSounds.getBreakPitch());
    }
}

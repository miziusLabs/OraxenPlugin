package io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.th0rgal.oraxen.api.OraxenBlocks;
import io.th0rgal.oraxen.api.OraxenItems;
import io.th0rgal.oraxen.api.events.noteblock.OraxenNoteBlockInteractEvent;
import io.th0rgal.oraxen.api.events.noteblock.OraxenNoteBlockPlaceEvent;
import io.th0rgal.oraxen.mechanics.provided.gameplay.block.PlacedBlockIndex;
import io.th0rgal.oraxen.mechanics.provided.gameplay.limitedplacing.LimitedPlacing;
import io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock.directional.DirectionalBlock;
import io.th0rgal.oraxen.mechanics.provided.gameplay.storage.StorageMechanic;
import io.th0rgal.oraxen.nms.NMSHandlers;
import io.th0rgal.oraxen.protection.AntiGriefLib;
import io.th0rgal.oraxen.utils.*;
import io.th0rgal.oraxen.utils.breaker.AdjacentNoteBlockUpdateHelper;
import io.th0rgal.oraxen.utils.breaker.BreakerSystem;
import io.th0rgal.oraxen.utils.breaker.HardnessModifier;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;

public class NoteBlockMechanicListener implements Listener {

    public NoteBlockMechanicListener() {
        // BreakerSystem drives break animations through Paper's BlockDamageEvent and
        // Player#sendBlockDamage, so hardness no longer requires a packet library.
        BreakerSystem.registerModifier(NoteBlockMechanicListener.class, getHardnessModifier());
    }

    private HardnessModifier getHardnessModifier() {
        return new HardnessModifier() {
            @Override
            public boolean isTriggered(final Player player, final Block block, final ItemStack tool) {
                if (block.getType() != Material.NOTE_BLOCK) return false;
                NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
                if (mechanic == null) return false;
                if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
                    mechanic = mechanic.getDirectional().getParentMechanic();
                return mechanic.hasHardness(tool);
            }

            @Override
            public void breakBlock(final Player player, final Block block, final ItemStack tool) {
                block.setType(Material.AIR);
            }

            @Override
            public long getPeriod(final Player player, final Block block, final ItemStack tool) {
                NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
                if (mechanic == null) return 0;
                if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
                    mechanic = mechanic.getDirectional().getParentMechanic();
                final double hardness = mechanic.getHardness(tool);
                long period = Math.round(hardness * 0.4D / mechanic.getPacketSpeedMultiplier(tool, block.getType()));
                return period == 0 && mechanic.hasHardness(tool) ? 1 : period;
            }
        };
    }

    public static class NoteBlockMechanicPaperListener implements Listener {

        @EventHandler
        public void onFallingBlockLandOnCarpet(EntityRemoveFromWorldEvent event) {
            if (!(event.getEntity() instanceof FallingBlock fallingBlock)) return;
            NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(fallingBlock.getBlockData());
            if (mechanic == null || Objects.equals(OraxenBlocks.getOraxenBlock(fallingBlock.getLocation()), mechanic))
                return;
            if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
                mechanic = mechanic.getDirectional().getParentMechanic();

            ItemStack itemStack = OraxenItems.getItemById(mechanic.getItemID()).build();
            fallingBlock.setDropItem(false);
            fallingBlock.getWorld().dropItemNaturally(fallingBlock.getLocation(), itemStack);
        }
    }

    public static class NoteBlockMechanicPhysicsListener implements Listener {
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onPistonPush(BlockPistonExtendEvent event) {
            if (event.getBlocks().stream().anyMatch(OraxenBlocks::isOraxenNoteBlock))
                event.setCancelled(true);
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onPistonPull(BlockPistonRetractEvent event) {
            if (event.getBlocks().stream().anyMatch(OraxenBlocks::isOraxenNoteBlock))
                event.setCancelled(true);
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onBlockPhysics(final BlockPhysicsEvent event) {
            if (OraxenBlocks.isOraxenNoteBlock(event.getBlock())) event.setCancelled(true);
        }

        @EventHandler
        public void onPower(BlockRedstoneEvent event) {
            if (OraxenBlocks.isOraxenNoteBlock(event.getBlock())) event.setNewCurrent(event.getOldCurrent());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void callInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || (event.getAction() != Action.LEFT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_BLOCK)) return;
        if (event.getClickedBlock().getType() != Material.NOTE_BLOCK) return;
        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
        if (mechanic == null) return;
        if (!new OraxenNoteBlockInteractEvent(mechanic, event.getPlayer(), event.getItem(), event.getHand(), block, event.getBlockFace(), event.getAction()).callEvent())
            event.setUseInteractedBlock(Event.Result.DENY);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onLimitedPlacing(final PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        BlockFace blockFace = event.getBlockFace();
        ItemStack item = event.getItem();

        if (item == null || block == null || event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(OraxenItems.getIdByItem(item));
        if (mechanic == null || !mechanic.hasLimitedPlacing()) return;
        if (!event.getPlayer().isSneaking() && BlockHelpers.isInteractable(block)) return;

        LimitedPlacing limitedPlacing = mechanic.getLimitedPlacing();
        Block belowPlaced = block.getRelative(blockFace).getRelative(BlockFace.DOWN);

        if (limitedPlacing.isNotPlacableOn(block, blockFace)) event.setCancelled(true);
        else if (limitedPlacing.isRadiusLimited()) {
            LimitedPlacing.RadiusLimitation radiusLimitation = limitedPlacing.getRadiusLimitation();
            int rad = radiusLimitation.getRadius();
            int amount = radiusLimitation.getAmount();
            int count = 0;
            for (int x = -rad; x <= rad; x++) for (int y = -rad; y <= rad; y++) for (int z = -rad; z <= rad; z++) {
                NoteBlockMechanic relativeMechanic = OraxenBlocks.getNoteBlockMechanic(block.getRelative(x, y, z));
                if (relativeMechanic == null || !relativeMechanic.getItemID().equals(mechanic.getItemID())) continue;
                count++;
            }
            if (count >= amount) event.setCancelled(true);
        } else if (limitedPlacing.getType() == LimitedPlacing.LimitedPlacingType.ALLOW) {
            if (!limitedPlacing.checkLimitedMechanic(belowPlaced))
                event.setCancelled(true);
        } else if (limitedPlacing.getType() == LimitedPlacing.LimitedPlacingType.DENY) {
            if (limitedPlacing.checkLimitedMechanic(belowPlaced))
                event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractNoteBlock(OraxenNoteBlockInteractEvent event) {
        Player player = event.getPlayer();
        Block block = event.getBlock();
        NoteBlockMechanic mechanic = event.getMechanic();
        if (!AntiGriefLib.canInteract(player, block.getLocation())) return;

        if (!player.isSneaking()) {
            if (mechanic.isStorage()) {
                StorageMechanic storageMechanic = mechanic.getStorage();
                switch (storageMechanic.getStorageType()) {
                    case STORAGE, SHULKER -> storageMechanic.openStorage(block, player);
                    case PERSONAL -> storageMechanic.openPersonalStorage(player, block.getLocation(), null);
                    case DISPOSAL -> storageMechanic.openDisposal(player, block.getLocation(), null);
                    case ENDERCHEST -> player.openInventory(player.getEnderChest());
                }
                event.setCancelled(true);
            }
        }
    }

    // Avoid handling this together with the preceding listener when placing a custom block against another custom block.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlaceAgainstNoteBlock(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || block == null || !OraxenBlocks.isOraxenNoteBlock(block)) return;

        event.setUseInteractedBlock(Event.Result.DENY);
        if (event.useItemInHand() == Event.Result.DENY) return;
        event.setUseItemInHand(Event.Result.DENY);
        ItemStack item = event.getItem();
        if (item == null || event.getHand() == null || OraxenBlocks.isOraxenNoteBlock(item)) return;

        Player player = event.getPlayer();
        BlockFace face = event.getBlockFace();
        Material type = item.getType();
        if (type.isBlock() && !AntiGriefLib.canBuild(player, block.getRelative(face).getLocation())) return;
        if (!NMSHandlers.getHandler().useBlockItem(player, event.getHand(), block, face))
            makePlayerPlaceBlock(player, event.getHand(), item, block, face, type.isBlock() ? type.createBlockData() : null);
        finishAdjacentBlockChange(player, block.getRelative(face), block.getLocation());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlaceVanillaBlockNextToCustomNoteBlock(final PlayerInteractEvent event) {
        final Block placedAgainst = event.getClickedBlock();
        final ItemStack item = event.getItem();
        final EquipmentSlot hand = event.getHand();
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || placedAgainst == null || item == null || hand == null)
            return;
        if (OraxenBlocks.isOraxenNoteBlock(placedAgainst) || OraxenBlocks.isOraxenNoteBlock(item)) return;
        if (!item.getType().isBlock()) return;
        if (!event.getPlayer().isSneaking() && BlockHelpers.isInteractable(placedAgainst)
                && !BlockHelpers.isReplaceable(placedAgainst.getType())) return;

        final Block target = BlockHelpers.isReplaceable(placedAgainst.getType())
                ? placedAgainst
                : placedAgainst.getRelative(event.getBlockFace());
        if (!BlockHelpers.isReplaceable(target.getType())) return;
        if (!AdjacentNoteBlockUpdateHelper.hasCustomVerticalNeighbor(target)) return;

        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        makePlayerPlaceBlock(event.getPlayer(), hand, item, placedAgainst, event.getBlockFace(), item.getType().createBlockData());
        finishAdjacentBlockChange(event.getPlayer(), target, placedAgainst.getLocation());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPrePlacingCustomBlock(final PlayerInteractEvent event) {
        final ItemStack item = event.getItem();
        final String itemID = OraxenItems.getIdByItem(item);
        final Player player = event.getPlayer();
        final Block placedAgainst = event.getClickedBlock();

        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || placedAgainst == null) return;
        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(itemID);
        if (mechanic == null) return;
        if (!player.isSneaking() && BlockHelpers.isInteractable(placedAgainst)) return;

        // determines the new block data of the block
        int customVariation = mechanic.getCustomVariation();
        BlockFace face = event.getBlockFace();

        if (mechanic.isDirectional()) {
            DirectionalBlock directional = mechanic.getDirectional();
            if (!directional.isParentBlock()) {
                directional = directional.getParentMechanic().getDirectional();
            }

            customVariation = directional.getDirectionVariation(face, player);
        }

        BlockData data = NoteBlockMechanicFactory.createNoteBlockData(customVariation);
        Block target = BlockHelpers.isReplaceable(placedAgainst.getType())
                ? placedAgainst
                : placedAgainst.getRelative(face);
        if (placeBlock(player, event.getHand(), event.getItem(), placedAgainst, face, data)) {
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.DENY);
        }
        finishAdjacentBlockChange(player, target, placedAgainst.getLocation());
    }

    @EventHandler
    public void onNotePlayed(NotePlayEvent event) {
        if (OraxenBlocks.isOraxenNoteBlock(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreakingCustomBlock(final BlockBreakEvent event) {
        if (!OraxenBlocks.isOraxenNoteBlock(event.getBlock())) return;

        event.setDropItems(false);
        if (!OraxenBlocks.remove(event.getBlock().getLocation(), event.getPlayer()))
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplosion(EntityExplodeEvent event) {
        if (VersionUtil.atOrAbove("1.21")) {
            ExplosionResult result = event.getExplosionResult();
            if (result != ExplosionResult.DESTROY && result != ExplosionResult.DESTROY_WITH_DECAY) return;
        }
        for (Block block : new HashSet<>(event.blockList())) {
            NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
            if (mechanic == null) continue;
            if (mechanic.isBlastResistant()) {
                event.blockList().remove(block);
            } else {
                OraxenBlocks.remove(block.getLocation(), null);
                event.blockList().remove(block);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplosion(BlockExplodeEvent event) {
        if (VersionUtil.atOrAbove("1.21")) {
            ExplosionResult result = event.getExplosionResult();
            if (result != ExplosionResult.DESTROY && result != ExplosionResult.DESTROY_WITH_DECAY) return;
        }
        for (Block block : new HashSet<>(event.blockList())) {
            NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
            if (mechanic == null) continue;
            if (mechanic.isBlastResistant()) {
                event.blockList().remove(block);
            } else {
                OraxenBlocks.remove(block.getLocation(), null);
                event.blockList().remove(block);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFallingOraxenBlock(EntityChangeBlockEvent event) {
        if (event.getEntity() instanceof FallingBlock fallingBlock) {
            BlockData blockData = fallingBlock.getBlockData();
            NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(blockData);
            if (mechanic == null) return;
            OraxenBlocks.place(mechanic.getItemID(), event.getBlock().getLocation());
            fallingBlock.setDropItem(false);
        }
    }

    // Runs at MONITOR with ignoreCancelled so falling blocks above are only handled
    // once the break has succeeded (e.g. not cancelled by onBreakingCustomBlock at HIGHEST)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakBeneathFallingOraxenBlock(BlockBreakEvent event) {
        handleFallingOraxenBlockAbove(event.getBlock());
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onSetFire(final PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        ItemStack item = event.getItem();
        if (block == null || block.getType() != Material.NOTE_BLOCK) return;
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getBlockFace() != BlockFace.UP) return;
        if (item == null) return;

        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
        if (mechanic == null) return;
        if (!mechanic.canIgnite()) return;
        if (item.getType() != Material.FLINT_AND_STEEL && item.getType() != Material.FIRE_CHARGE) return;

        new BlockIgniteEvent(block, BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, event.getPlayer()).callEvent();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCatchFire(final BlockIgniteEvent event) {
        Block block = event.getBlock();
        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
        if (mechanic == null) return;
        if (!mechanic.canIgnite()) event.setCancelled(true);
        else {
            block.getWorld().playSound(block.getLocation(), Sound.ITEM_FLINTANDSTEEL_USE, 1, 1);
            block.getRelative(BlockFace.UP).setType(Material.FIRE);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlacingUnsupportedBlockAboveOraxenNoteBlock(final BlockPlaceEvent event) {
        Block placed = event.getBlockPlaced();
        if (!isUnsupportedBlockAboveNoteBlock(placed.getType())) return;
        if (OraxenBlocks.getNoteBlockMechanic(placed.getRelative(BlockFace.DOWN)) == null) return;

        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlacingBlock(final BlockPlaceEvent event) {
        Block placed = event.getBlockPlaced();
        if (placed.getType() != Material.NOTE_BLOCK) return;
        if (OraxenBlocks.isOraxenNoteBlock(OraxenItems.getIdByItem(event.getItemInHand()))) return;

        if (PlacedBlockIndex.variation(placed) >= 0) PlacedBlockIndex.remove(placed);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMiddleClick(final InventoryCreativeEvent event) {
        if (event.getClick() != ClickType.CREATIVE) return;
        final Player player = (Player) event.getInventory().getHolder();
        if (player == null) return;
        if (event.getCursor().getType() == Material.NOTE_BLOCK) {
            final RayTraceResult rayTraceResult = player.rayTraceBlocks(6.0);
            if (rayTraceResult == null) return;
            final Block block = rayTraceResult.getHitBlock();
            if (block == null) return;
            NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(block);
            if (mechanic == null) return;

            ItemStack item;
            if (mechanic.isDirectional() && !mechanic.getDirectional().isParentBlock())
                item = OraxenItems.getItemById(mechanic.getDirectional().getParentBlock()).build();
            else
                item = OraxenItems.getItemById(mechanic.getItemID()).build();
            for (int i = 0; i <= 8; i++) {
                if (player.getInventory().getItem(i) == null) continue;
                if (Objects.equals(OraxenItems.getIdByItem(player.getInventory().getItem(i)), OraxenItems.getIdByItem(item))) {
                    player.getInventory().setHeldItemSlot(i);
                    event.setCancelled(true);
                    return;
                }
            }
            event.getView().setCursor(item);
        }
    }

    //TODO Also trigger for attached blocks
    /* Make Falling Oraxen Blocks above the given block trigger causing physics changes*/
    private void handleFallingOraxenBlockAbove(Block block) {
        Block blockAbove = block.getRelative(BlockFace.UP);
        NoteBlockMechanic mechanic = OraxenBlocks.getNoteBlockMechanic(blockAbove);
        if (mechanic == null || !mechanic.isFalling()) return;
        Location fallingLocation = BlockHelpers.toCenterBlockLocation(blockAbove.getLocation());
        BlockData fallingData = OraxenBlocks.getOraxenBlockData(mechanic.getItemID());
        if (fallingData == null) return;
        OraxenBlocks.remove(blockAbove.getLocation(), null);
        blockAbove.getWorld().spawn(fallingLocation, FallingBlock.class, entity -> entity.setBlockData(fallingData));
        handleFallingOraxenBlockAbove(blockAbove);
    }

    public void makePlayerPlaceBlock(final Player player, final EquipmentSlot hand, final ItemStack item,
                                     final Block placedAgainst, final BlockFace face, final BlockData newData) {
        placeBlock(player, hand, item, placedAgainst, face, newData);
    }

    private boolean placeBlock(final Player player, final EquipmentSlot hand, final ItemStack item,
                               final Block placedAgainst, final BlockFace face, final BlockData newData) {
        final Block target;
        final Material type = placedAgainst.getType();

        if (BlockHelpers.isReplaceable(type)) target = placedAgainst;
        else target = placedAgainst.getRelative(face);
        if (!BlockHelpers.isReplaceable(target.getType())) return false;

        NoteBlockMechanic targetOraxen = OraxenBlocks.isOraxenNoteBlock(item) ? OraxenBlocks.getNoteBlockMechanic(newData) : null;
        if (targetOraxen != null && !targetOraxen.canPlaceOn(face, placedAgainst)) return false;

        final NoteBlockMechanic againstMechanic = OraxenBlocks.getNoteBlockMechanic(placedAgainst);
        // Store oldData incase event(s) is cancelled, set the target blockData
        // newData might be null in some scenarios
        final var replaced = target.getState();
        final BlockData oldData = replaced.getBlockData();
        if (newData != null) {
            if (targetOraxen != null) PlacedBlockIndex.mark(target, Material.NOTE_BLOCK, targetOraxen.getCustomVariation());
            target.setBlockData(newData, targetOraxen == null);
            final BlockPlaceEvent blockPlaceEvent = new BlockPlaceEvent(target, replaced, placedAgainst, item, player, true, hand);
            final Material material = newData.getMaterial();

            if (!player.isSneaking() && againstMechanic != null
                    && (againstMechanic.isStorage() || againstMechanic.hasClickEvents()))
                blockPlaceEvent.setCancelled(true);
            if (BlockHelpers.isStandingInside(player, target) || !AntiGriefLib.canBuild(player, target.getLocation()))
                blockPlaceEvent.setCancelled(true);
            if (!BlockHelpers.isInBuildHeight(target))
                blockPlaceEvent.setCancelled(true);
            if (Tag.WOODEN_DOORS.isTagged(material) && (!target.canPlace(newData) || !target.getRelative(BlockFace.UP).isEmpty()))
                blockPlaceEvent.setCancelled(true);
            if (Tag.WOODEN_PRESSURE_PLATES.isTagged(material) && !target.canPlace(newData))
                blockPlaceEvent.setCancelled(true);

            // Call the event and check if it is cancelled, if so reset BlockData
            if (!blockPlaceEvent.callEvent() || !blockPlaceEvent.canBuild()) {
                if (targetOraxen != null) PlacedBlockIndex.remove(target);
                target.setBlockData(oldData);
                return false;
            }
        }

        // This method is run for placing on custom blocks aswell, so this should not be called for vanilla blocks
        if (targetOraxen != null) {

            OraxenNoteBlockPlaceEvent oraxenPlaceEvent = new OraxenNoteBlockPlaceEvent(targetOraxen, target, player, item, hand);
            if (!oraxenPlaceEvent.callEvent()) {
                PlacedBlockIndex.remove(target);
                target.setBlockData(oldData);
                return false;
            }
            OraxenBlocks.place(targetOraxen.getItemID(), target.getLocation());
            if (targetOraxen.isStorage()) targetOraxen.getStorage().loadStorageContent(target, item);

            if (targetOraxen.isFalling() && target.getRelative(BlockFace.DOWN).getType().isAir()) {
                Location fallingLocation = BlockHelpers.toCenterBlockLocation(target.getLocation());
                OraxenBlocks.remove(target.getLocation(), null);
                if(fallingLocation.getNearbyEntitiesByType(FallingBlock.class, 0.25).isEmpty())
                    target.getWorld().spawn(fallingLocation, FallingBlock.class, entity -> entity.setBlockData(newData));
                handleFallingOraxenBlockAbove(target);
            }

            if (player.getGameMode() != GameMode.CREATIVE) item.setAmount(item.getAmount() - 1);
            if (againstMechanic == null || player.isSneaking()) Utils.swingHand(player, hand);
            targetOraxen.runPlaceEvents(player);
        } else {
            target.setBlockData(oldData);
            BlockHelpers.correctAllBlockStates(placedAgainst, player, hand, face, item, newData);
        }
        target.getWorld().sendGameEvent(player, GameEvent.BLOCK_PLACE, target.getLocation().toVector());
        return true;
    }

    private void finishAdjacentBlockChange(final Player player, final Block changedBlock, final Location packetBlock) {
        if (!AdjacentNoteBlockUpdateHelper.hasCustomVerticalNeighbor(changedBlock)) return;
        SchedulerUtil.runOnOwningThread(player, () -> {
            player.sendBlockChange(changedBlock.getLocation(), changedBlock.getBlockData());
            AdjacentNoteBlockUpdateHelper.resendCustomVerticalNeighbors(changedBlock, player);
            NMSHandlers.getHandler().acknowledgeBlockChanges(player, packetBlock, true);
        });
    }

    private boolean isUnsupportedBlockAboveNoteBlock(Material material) {
        return material == Material.PISTON || material == Material.STICKY_PISTON
                || material == Material.SHULKER_BOX || material.name().endsWith("_SHULKER_BOX");
    }
}

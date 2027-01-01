package io.th0rgal.oraxen.mechanics.provided.farming.watering;

import io.th0rgal.oraxen.api.OraxenBlocks;
import io.th0rgal.oraxen.api.OraxenItems;
import io.th0rgal.oraxen.mechanics.MechanicFactory;
import io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock.NoteBlockMechanic;
import io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock.NoteBlockMechanicFactory;
import io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock.farmblock.FarmBlockDryout;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.utils.wrappers.ParticleWrapper;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.inventory.EquipmentSlot;
import io.th0rgal.oraxen.protection.AntiGriefLib;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import static io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock.NoteBlockMechanic.FARMBLOCK_KEY;

public class WateringMechanicListener implements Listener {

    private final MechanicFactory factory;

    public WateringMechanicListener(MechanicFactory factory) {
        this.factory = factory;
    }

    @EventHandler(ignoreCancelled = true)
    public void onUseCan(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK || block == null) return;
        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        WateringMechanic mechanic = (WateringMechanic) factory.getMechanic(OraxenItems.getIdByItem(item));
        if (mechanic == null || !AntiGriefLib.canInteract(player, block.getLocation())) return;

        var replacement = OraxenItems.getItemById(mechanic.isEmpty() ? mechanic.getFilledCanItem() : mechanic.getEmptyCanItem());
        if (replacement == null) return;

        if (mechanic.isEmpty()) {
            Block source = player.getTargetBlockExact(5, FluidCollisionMode.SOURCE_ONLY);
            if (block.getType() == Material.WATER_CAULDRON) {
                Levelled cauldron = (Levelled) block.getBlockData();
                if (cauldron.getLevel() == 1) block.setType(Material.CAULDRON);
                else {
                    cauldron.setLevel(cauldron.getLevel() - 1);
                    block.setBlockData(cauldron);
                }
            } else if (source == null || source.getType() != Material.WATER
                    || !AntiGriefLib.canInteract(player, source.getLocation())) return;
            replaceCan(player, item, replacement.build());
            player.getWorld().playSound(player.getLocation(), Sound.ITEM_BUCKET_FILL, 1.0f, 1.0f);
            event.setCancelled(true);
            return;
        }
        if (!mechanic.isFilled()) return;
        NoteBlockMechanic noteMechanic = OraxenBlocks.getNoteBlockMechanic(block);
        if (noteMechanic != null && noteMechanic.hasDryout() && !noteMechanic.getDryout().isMoistFarmBlock()) {
            FarmBlockDryout farmMechanic = noteMechanic.getDryout();
            NoteBlockMechanicFactory.setBlockModel(block, farmMechanic.getMoistFarmBlock());
            BlockHelpers.getPDC(block).set(FARMBLOCK_KEY, PersistentDataType.INTEGER, farmMechanic.getDryoutTime());
        } else if (block.getType() == Material.FARMLAND) {
            Farmland data = ((Farmland) block.getBlockData());
            if (data.getMoisture() == data.getMaximumMoisture()) return;
            data.setMoisture(data.getMaximumMoisture());
            block.setBlockData(data);
        } else return;

        event.setCancelled(true);
        replaceCan(player, item, replacement.build());
        player.getWorld().spawnParticle(ParticleWrapper.SPLASH, block.getLocation().add(0.5, 1, 0.5), 40);
        player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.0f);
    }

    private void replaceCan(Player player, ItemStack stack, ItemStack replacement) {
        if (stack.getAmount() == 1) player.getInventory().setItemInMainHand(replacement);
        else {
            stack.subtract();
            player.getInventory().addItem(replacement).values().forEach(item -> player.getWorld().dropItem(player.getLocation(), item));
        }
    }
}

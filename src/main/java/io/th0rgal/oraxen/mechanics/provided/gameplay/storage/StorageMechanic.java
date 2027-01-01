package io.th0rgal.oraxen.mechanics.provided.gameplay.storage;

import com.google.common.base.Joiner;
import com.jeff_media.morepersistentdatatypes.DataType;
import com.ticxo.modelengine.api.ModelEngineAPI;
import com.ticxo.modelengine.api.model.ActiveModel;
import com.ticxo.modelengine.api.model.ModeledEntity;
import dev.triumphteam.gui.guis.Gui;
import dev.triumphteam.gui.guis.StorageGui;
import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.api.OraxenBlocks;
import io.th0rgal.oraxen.api.OraxenItems;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.items.ItemBuilder;
import io.th0rgal.oraxen.items.ItemUpdater;
import io.th0rgal.oraxen.mechanics.Mechanic;
import io.th0rgal.oraxen.mechanics.provided.gameplay.furniture.FurnitureMechanic;
import io.th0rgal.oraxen.utils.AdventureUtils;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.utils.ItemUtils;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import io.th0rgal.oraxen.utils.logs.Logs;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class StorageMechanic {

    // Use thread-safe collections for Folia compatibility (concurrent region thread access)
    // Private to enforce all access goes through lock-aware methods and prevent external dupe vectors
    private static final Map<Player, StorageGui> playerStorages = new ConcurrentHashMap<>();
    private static final Map<Block, StorageGui> blockStorages = new ConcurrentHashMap<>();
    private static final Map<Entity, StorageGui> frameStorages = new ConcurrentHashMap<>();
    private static final Set<Block> lockedBlockStorages = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> lockedEntityStorages = ConcurrentHashMap.newKeySet();
    public static final NamespacedKey STORAGE_KEY = new NamespacedKey(OraxenPlugin.get(), "storage");
    public static final NamespacedKey PERSONAL_STORAGE_KEY = new NamespacedKey(OraxenPlugin.get(), "personal_storage");
    private final int rows;
    private final String title;
    private final StorageType type;
    private final String openSound;
    private final String closeSound;
    private final String openAnimation;
    private final String closeAnimation;
    private final float volume;
    private final float pitch;

    public static void clearRuntimeCaches() {
        // Leave each live GUI available until its owner can persist and detach it.
        blockStorages.forEach((block, gui) -> SchedulerUtil.runAtLocation(block.getLocation(), () -> {
            if (!blockStorages.remove(block, gui)) return;
            BlockHelpers.getPDC(block).set(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, gui.getInventory().getContents());
            closeGuiViewers(gui);
        }));
        frameStorages.forEach((entity, gui) -> SchedulerUtil.runOnOwningThread(entity, () -> {
            if (!frameStorages.remove(entity, gui)) return;
            entity.getPersistentDataContainer().set(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, gui.getInventory().getContents());
            closeGuiViewers(gui);
        }));
        playerStorages.forEach((player, gui) -> SchedulerUtil.runOnOwningThread(player, () -> {
            if (playerStorages.get(player) == gui) gui.close(player);
        }));
    }

    private static boolean isBlockStorageLocked(@Nullable Block block) {
        return block != null && lockedBlockStorages.contains(block);
    }

    private static boolean isEntityStorageLocked(@Nullable Entity entity) {
        return entity != null && lockedEntityStorages.contains(entity.getUniqueId());
    }

    private static boolean canPersistBlockStorage(@NotNull Block block, @Nullable StorageGui gui) {
        return gui != null && blockStorages.get(block) == gui && !isBlockStorageLocked(block);
    }

    private static boolean canPersistEntityStorage(@NotNull Entity entity, @Nullable StorageGui gui) {
        return gui != null && frameStorages.get(entity) == gui && !isEntityStorageLocked(entity);
    }

    private static void closeGuiViewers(@Nullable StorageGui gui) {
        if (gui == null) return;
        // Clear the inventory immediately after snapshot to prevent dupe exploits.
        // Without this, viewers could extract items between snapshot and async close.
        gui.getInventory().clear();
        HumanEntity[] viewers = gui.getInventory().getViewers().toArray(new HumanEntity[0]);
        for (HumanEntity viewer : viewers) {
            SchedulerUtil.runForEntity(viewer, () -> gui.close(viewer), () -> {});
        }
    }

    public StorageMechanic(ConfigurationSection section) {
        int configuredRows = section.getInt("rows", 6);
        rows = configuredRows >= 1 && configuredRows <= 6 ? configuredRows : 1;
        title = section.getString("title", "Storage");
        type = parseType(section);
        openSound = section.getString("open_sound", "minecraft:block.chest.open");
        closeSound = section.getString("close_sound", "minecraft:block.chest.close");
        openAnimation = section.getString("open_animation", null);
        closeAnimation = section.getString("close_animation", null);
        volume = (float) section.getDouble("volume", 0.5);
        pitch = (float) section.getDouble("pitch", 0.95f);
    }

    private static StorageType parseType(ConfigurationSection section) {
        String value = section.getString("type", "STORAGE");
        try {
            return StorageType.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            Logs.logWarning("Invalid storage type <blue>" + value + "</blue> in <blue>" + section.getCurrentPath() + "</blue>, using STORAGE");
            Logs.logWarning("The valid types are <blue>" + Joiner.on(", ").join(StorageType.values()) + "</blue>");
            return StorageType.STORAGE;
        }
    }

    public enum StorageType {
        STORAGE, PERSONAL, ENDERCHEST, DISPOSAL, SHULKER
    }

    public void openPersonalStorage(Player player, Location location, @Nullable Entity baseEntity) {
        if (type != StorageType.PERSONAL) return;
        StorageGui storageGui = createPersonalGui(player, baseEntity);
        storageGui.open(player);
        if (baseEntity != null)
            playOpenAnimation(baseEntity, openAnimation);
        if (hasOpenSound() && location.isWorldLoaded())
            AdventureUtils.playSound(location, openSound, Sound.Source.MASTER, volume, pitch);
    }

    public void openDisposal(Player player, Location location, @Nullable Entity baseEntity) {
        if (type != StorageType.DISPOSAL) return;
        StorageGui storageGui = createDisposalGui(location, baseEntity);
        storageGui.open(player);
        if (baseEntity != null)
            playOpenAnimation(baseEntity, openAnimation);
        if (hasOpenSound() && location.isWorldLoaded())
            AdventureUtils.playSound(location, openSound, Sound.Source.MASTER, volume, pitch);
    }

    public void openStorage(Block block, Player player) {
        Material blockType = block.getType();
        if (blockType != Material.NOTE_BLOCK && blockType != Material.TRIPWIRE && blockType != Material.CHORUS_PLANT) return;
        if (isBlockStorageLocked(block)) return;
        StorageGui storageGui = blockStorages.computeIfAbsent(block, this::createGui);
        if (storageGui == null) return;
        storageGui.open(player);
        if (hasOpenSound() && block.getLocation().isWorldLoaded())
            AdventureUtils.playSound(block.getLocation(), openSound, Sound.Source.MASTER, volume, pitch);
    }

    public void openStorage(Entity baseEntity, Player player) {
        if (isEntityStorageLocked(baseEntity)) return;
        StorageGui storageGui = frameStorages.computeIfAbsent(baseEntity, this::createGui);
        if (storageGui == null) return;
        storageGui.open(player);
        playOpenAnimation(baseEntity, openAnimation);
        if (hasOpenSound() && baseEntity.getLocation().isWorldLoaded())
            AdventureUtils.playSound(baseEntity.getLocation(), openSound, Sound.Source.MASTER, volume, pitch);
    }

    private void playOpenAnimation(Entity baseEntity, String animation) {
        if (baseEntity == null || animation == null) return;
        PersistentDataContainer pdc = baseEntity.getPersistentDataContainer();
        if (pdc.has(FurnitureMechanic.MODELENGINE_KEY, DataType.UUID)) {
            UUID uuid = pdc.get(FurnitureMechanic.MODELENGINE_KEY, DataType.UUID);
            if (uuid != null) {
                ModeledEntity modelEntity = ModelEngineAPI.getModeledEntity(uuid);
                if (modelEntity != null) {
                    for (ActiveModel model : modelEntity.getModels().values()) {
                        model.getAnimationHandler().forceStopAllAnimations();
                        model.getAnimationHandler().playAnimation(animation, 0, 0, 1, true);
                    }
                }
            }
        }
    }

    /**
     * Moves the contents a shulker item carries into the block it was placed as.
     *
     * @param block The placed storage block
     * @param item  The item the block was placed from
     */
    public void loadStorageContent(Block block, @Nullable ItemStack item) {
        loadStorageContent(BlockHelpers.getPDC(block), item);
    }

    /**
     * Moves the contents a shulker item carries into the given container, for example a falling block.
     *
     * @param pdc  The container that holds the storage contents
     * @param item The item the block was placed from
     */
    public void loadStorageContent(PersistentDataContainer pdc, @Nullable ItemStack item) {
        ItemMeta itemMeta = isShulker() && item != null ? item.getItemMeta() : null;
        if (itemMeta == null) return;
        ItemStack[] items = itemMeta.getPersistentDataContainer().get(STORAGE_KEY, DataType.ITEM_STACK_ARRAY);
        if (items != null) pdc.set(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, items);
    }

    public void dropStorageContent(Block block) {
        Mechanic mechanic = OraxenBlocks.getOraxenBlock(block.getLocation());
        dropStorageContent(block, mechanic != null ? mechanic.getItemID() : null);
    }

    /**
     * Drops the contents of a block storage. A shulker storage that holds items drops its item with the contents instead.
     *
     * @param block  The storage block
     * @param itemId The item a shulker storage drops, can be null
     * @return True if a shulker item holding the contents was dropped
     */
    public boolean dropStorageContent(Block block, @Nullable String itemId) {
        if (!lockedBlockStorages.add(block)) return false;
        try {
            ItemStack[] items = getStorageContents(block);
            closeGuiViewers(blockStorages.remove(block));
            BlockHelpers.getPDC(block).remove(STORAGE_KEY);
            return dropContents(block.getLocation(), itemId, items, null);
        } finally {
            // blockStorages.remove() already called at start of try block
            lockedBlockStorages.remove(block);
        }
    }

    public void dropStorageContent(FurnitureMechanic mechanic, Entity baseEntity) {
        dropFurnitureStorage(mechanic, baseEntity);
    }

    public boolean dropFurnitureStorage(FurnitureMechanic mechanic, Entity baseEntity) {
        UUID entityId = baseEntity.getUniqueId();
        if (!lockedEntityStorages.add(entityId)) return false;
        try {
            ItemStack[] items = getStorageContents(baseEntity);
            closeGuiViewers(frameStorages.remove(baseEntity));
            baseEntity.getPersistentDataContainer().remove(STORAGE_KEY);
            return dropContents(baseEntity.getLocation(), mechanic.getItemID(), items, baseEntity);
        } finally {
            lockedEntityStorages.remove(entityId);
        }
    }

    private boolean dropContents(Location location, @Nullable String itemId, ItemStack[] items, @Nullable Entity entity) {
        ItemBuilder builder = isShulker() && itemId != null ? OraxenItems.getItemById(itemId) : null;
        for (ItemStack item : items) {
            if (item == null || item.getType().isAir()) continue;
            if (builder != null) {
                ItemStack shulker = builder.build();
                if (entity != null) shulker = FurnitureMechanic.getDropItem(entity, itemId, shulker);
                ItemUtils.editItemMeta(shulker, meta ->
                        meta.getPersistentDataContainer().set(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, items));
                location.getWorld().dropItemNaturally(location, shulker);
                return true;
            }
            location.getWorld().dropItemNaturally(location, item);
        }
        return false;
    }

    public int getRows() {
        return rows;
    }

    public String getTitle() {
        return title;
    }

    public StorageType getStorageType() {
        return type;
    }

    public boolean isStorage() {
        return type == StorageType.STORAGE;
    }

    public boolean isPersonal() {
        return type == StorageType.PERSONAL;
    }

    public boolean isEnderchest() {
        return type == StorageType.ENDERCHEST;
    }

    public boolean isDisposal() {
        return type == StorageType.DISPOSAL;
    }

    public boolean isShulker() {
        return type == StorageType.SHULKER;
    }

    public boolean hasOpenSound() {
        return openSound != null;
    }

    public String getOpenSound() {
        return openSound;
    }

    /**
     * Gets the stored items for an entity-based furniture storage without requiring player interaction.
     * Reads directly from the entity's PersistentDataContainer.
     *
     * @param baseEntity The furniture base entity
     * @return The stored items, or an empty array if no items are stored
     */
    public ItemStack[] getStorageContents(Entity baseEntity) {
        StorageGui gui = frameStorages.get(baseEntity);
        if (gui != null) {
            return gui.getInventory().getContents();
        }
        PersistentDataContainer pdc = baseEntity.getPersistentDataContainer();
        if (pdc.has(STORAGE_KEY, DataType.ITEM_STACK_ARRAY)) {
            return pdc.getOrDefault(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, new ItemStack[]{});
        }
        if (isShulker()) {
            ItemStack furnitureItem = FurnitureMechanic.getFurnitureItem(baseEntity);
            if (furnitureItem != null) {
                ItemMeta itemMeta = furnitureItem.getItemMeta();
                if (itemMeta != null) {
                    PersistentDataContainer shulkerPDC = itemMeta.getPersistentDataContainer();
                    return shulkerPDC.getOrDefault(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, new ItemStack[]{});
                }
            }
        }
        return pdc.getOrDefault(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, new ItemStack[]{});
    }

    /**
     * Gets the stored items for a block-based storage without requiring player interaction.
     * Reads directly from the block's PersistentDataContainer.
     *
     * @param block The storage block
     * @return The stored items, or an empty array if no items are stored
     */
    public ItemStack[] getStorageContents(Block block) {
        StorageGui gui = blockStorages.get(block);
        if (gui != null) {
            return gui.getInventory().getContents();
        }
        PersistentDataContainer pdc = BlockHelpers.getPDC(block);
        return pdc.getOrDefault(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, new ItemStack[]{});
    }

    public boolean hasCloseSound() {
        return closeSound != null;
    }

    public String getCloseSound() {
        return closeSound;
    }

    public float getPitch() {
        return pitch;
    }

    public float getVolume() {
        return volume;
    }

    public static StorageGui storageGui(String title, int rows, @Nullable ItemStack[] contents) {
        // Keep occupied rows accessible after a resize until the owner empties them.
        int size = contents == null ? 0 : contents.length;
        while (size > rows * 9 && (contents[size - 1] == null || contents[size - 1].getType().isAir())) size--;
        int visibleRows = Math.max(rows, (size + 8) / 9);
        StorageGui gui = Gui.storage().title(AdventureUtils.MINI_MESSAGE.deserialize(title)).rows(visibleRows).create();
        if (size > 0) {
            ItemStack[] stored = Arrays.copyOf(contents, size);
            for (int slot = 0; slot < size; slot++) {
                if (!OraxenItems.exists(stored[slot])) continue;
                if (!Settings.UPDATE_ITEMS.toBool()) break;
                stored[slot] = ItemUpdater.updateItem(stored[slot]);
            }
            gui.getInventory().setContents(stored);
        }
        return gui;
    }

    private StorageGui createDisposalGui(Location location, @Nullable Entity baseEntity) {
        StorageGui gui = Gui.storage().title(AdventureUtils.MINI_MESSAGE.deserialize(title)).rows(rows).create();

        gui.setOpenGuiAction(event -> {
            gui.getInventory().clear();
        });

        gui.setCloseGuiAction(event -> {
            gui.getInventory().clear();
            if (hasCloseSound() && location.isWorldLoaded())
                AdventureUtils.playSound(location, closeSound, Sound.Source.MASTER, volume, pitch);
            if (baseEntity != null) playOpenAnimation(baseEntity, closeAnimation);
        });
        return gui;
    }

    private StorageGui createPersonalGui(Player player, @Nullable Entity baseEntity) {
        PersistentDataContainer storagePDC = player.getPersistentDataContainer();
        StorageGui gui = storageGui(title, rows,
                storagePDC.get(PERSONAL_STORAGE_KEY, DataType.ITEM_STACK_ARRAY));

        // Slight delay to catch stacks sometimes moving too fast
        gui.setDefaultClickAction(event -> {
            if (event.getCursor() != null && event.getCursor().getType() != Material.AIR || event.getCurrentItem() != null) {
                SchedulerUtil.runForEntityLater(player, 3L, () -> {
                    if (!gui.getInventory().getViewers().contains(player)) return;
                    storagePDC.set(PERSONAL_STORAGE_KEY, DataType.ITEM_STACK_ARRAY, gui.getInventory().getContents());
                }, () -> {});
            }
        });

        gui.setOpenGuiAction(event -> playerStorages.put(player, gui));

        gui.setCloseGuiAction(event -> {
            playerStorages.remove(player, gui);
            storagePDC.set(PERSONAL_STORAGE_KEY, DataType.ITEM_STACK_ARRAY, gui.getInventory().getContents());
            if (hasCloseSound() && player.getLocation().isWorldLoaded())
                AdventureUtils.playSound(player.getLocation(), closeSound, Sound.Source.MASTER, volume, pitch);
            if (baseEntity != null) playOpenAnimation(baseEntity, closeAnimation);
        });

        return gui;
    }

    private StorageGui createGui(Block block) {
        Location location = block.getLocation();
        StorageGui gui = storageGui(title, rows, getStorageContents(block));
        Runnable persist = () -> {
            if (canPersistBlockStorage(block, gui))
                BlockHelpers.getPDC(block).set(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, gui.getInventory().getContents());
        };
        gui.setDefaultClickAction(event -> SchedulerUtil.runAtLocationLater(location, 3L, persist));
        gui.setCloseGuiAction(event -> {
            Runnable close = () -> {
                if (!canPersistBlockStorage(block, gui)) return;
                persist.run();
                if (gui.getInventory().getViewers().stream().allMatch(event.getPlayer()::equals))
                    blockStorages.remove(block, gui);
                if (hasCloseSound() && location.isChunkLoaded())
                    AdventureUtils.playSound(location, closeSound, Sound.Source.MASTER, volume, pitch);
            };
            if (Bukkit.isOwnedByCurrentRegion(location)) close.run();
            else SchedulerUtil.runAtLocation(location, close);
        });
        return gui;
    }

    private StorageGui createGui(Entity entity) {
        StorageGui gui = storageGui(title, rows, getStorageContents(entity));
        Runnable persist = () -> {
            if (canPersistEntityStorage(entity, gui))
                entity.getPersistentDataContainer().set(STORAGE_KEY, DataType.ITEM_STACK_ARRAY, gui.getInventory().getContents());
        };
        gui.setDefaultClickAction(event -> SchedulerUtil.runForEntityLater(entity, 3L, persist, () -> {}));
        gui.setCloseGuiAction(event -> SchedulerUtil.runOnOwningThread(entity, () -> {
            if (!canPersistEntityStorage(entity, gui)) return;
            persist.run();
            if (gui.getInventory().getViewers().stream().allMatch(event.getPlayer()::equals))
                frameStorages.remove(entity, gui);
            Location location = entity.getLocation();
            if (hasCloseSound() && location.isChunkLoaded())
                AdventureUtils.playSound(location, closeSound, Sound.Source.MASTER, volume, pitch);
            playOpenAnimation(entity, closeAnimation);
        }));
        return gui;
    }
}

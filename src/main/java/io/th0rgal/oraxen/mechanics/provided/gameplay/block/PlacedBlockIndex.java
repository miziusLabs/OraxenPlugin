package io.th0rgal.oraxen.mechanics.provided.gameplay.block;

import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.utils.BlockHelpers;
import io.th0rgal.oraxen.mechanics.provided.gameplay.shaped.ShapedBlockMechanic;
import io.th0rgal.oraxen.mechanics.provided.gameplay.shaped.ShapedBlockMechanicListener;
import io.th0rgal.oraxen.mechanics.provided.gameplay.shaped.ShapedBlockType;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.type.NoteBlock;
import org.bukkit.block.data.type.Tripwire;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Only the region thread reads chunk data. Packet writers consult the loaded position index. */
public final class PlacedBlockIndex implements Listener {
    private static final NamespacedKey key = NamespacedKey.fromString("oraxen:placed_block");
    private static final NamespacedKey migrated = NamespacedKey.fromString("oraxen:placed_blocks_migrated");
    private final boolean migrateLegacy;

    public PlacedBlockIndex(boolean migrateLegacy) {
        this.migrateLegacy = migrateLegacy;
    }

    private record ChunkKey(UUID world, int x, int z) {}
    public record Model(int variation, BlockData data) {}
    private static final Map<Integer, Model> models = new ConcurrentHashMap<>();
    private static final Map<ChunkKey, Map<Integer, Model>> loaded = new ConcurrentHashMap<>();

    private static int position(int x, int y, int z) {
        return (y << 8) | ((z & 15) << 4) | (x & 15);
    }

    private static ChunkKey chunkKey(Block block) {
        return new ChunkKey(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4);
    }

    public static Model model(UUID world, int x, int y, int z) {
        var entries = loaded.get(new ChunkKey(world, x >> 4, z >> 4));
        return entries == null ? null : entries.get(position(x, y, z));
    }

    public static boolean hasNearbyBlocks(org.bukkit.Location location, int reach) {
        if (loaded.isEmpty()) return false;
        UUID world = location.getWorld().getUID();
        int x = location.getBlockX(), z = location.getBlockZ();
        for (int cx = (x - reach) >> 4; cx <= (x + reach) >> 4; cx++) {
            for (int cz = (z - reach) >> 4; cz <= (z + reach) >> 4; cz++) {
                var entries = loaded.get(new ChunkKey(world, cx, cz));
                if (entries != null && !entries.isEmpty()) return true;
            }
        }
        return false;
    }

    public static Model model(Block block) {
        if (loaded.isEmpty()) return null;
        Model model = model(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        return model != null && model.data().getMaterial() == block.getType() ? model : null;
    }

    public static int variation(Block block) {
        Model model = model(block);
        return model == null ? -1 : model.variation();
    }

    // Encode the carrier too, so replacing one kind of block with another cannot reuse its marker.
    private static int encode(Material type, int variation) {
        return switch (type) {
            case NOTE_BLOCK -> variation;
            case TRIPWIRE -> 0x1000 | variation;
            case CHORUS_PLANT -> 0x2000 | variation;
            default -> throw new IllegalArgumentException("Invalid block type " + type);
        };
    }

    private static Model decode(int code) {
        int id = code & 0xfff;
        BlockData data = switch (code >>> 12) {
            case 0 -> BlockStateCodec.isValidNoteBlockVariation(id) ? BlockStateCodec.encodeNoteBlockVariation(id) : null;
            case 1 -> BlockStateCodec.isValidTripwireVariation(id) ? BlockStateCodec.encodeTripwireVariation(id) : null;
            case 2 -> BlockStateCodec.isValidChorusVariation(id) ? BlockStateCodec.encodeChorusVariation(id) : null;
            default -> null;
        };
        return data == null ? null : new Model(id, data);
    }

    private static void index(Block block, Model model) {
        loaded.computeIfAbsent(chunkKey(block), ignored -> new ConcurrentHashMap<>())
                .put(position(block.getX(), block.getY(), block.getZ()), model);
    }

    public static void mark(Block block, Material type, int variation) {
        int code = encode(type, variation);
        Model model = models.computeIfAbsent(code, PlacedBlockIndex::decode);
        if (model == null) throw new IllegalArgumentException("Invalid variation " + variation);
        BlockHelpers.getPDC(block).set(key, PersistentDataType.INTEGER, code);
        index(block, model);
    }

    // Shaped blocks store their item ID separately. Their pose always comes from the live packet.
    public static void markShaped(Block block) {
        index(block, new Model(-1, block.getBlockData()));
    }

    public static void forget(Block block) {
        if (loaded.isEmpty()) return;
        var entries = loaded.get(chunkKey(block));
        if (entries != null) entries.remove(position(block.getX(), block.getY(), block.getZ()));
    }

    public static void remove(Block block) {
        forget(block);
        BlockHelpers.getPDC(block).remove(key);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void load(ChunkLoadEvent event) {
        Chunk chunk = event.getChunk();
        load(chunk);
        if (!migrateLegacy || chunk.getPersistentDataContainer().has(migrated, PersistentDataType.BYTE)) return;
        if (!event.isNewChunk()) migrate(chunk);
        chunk.getPersistentDataContainer().set(migrated, PersistentDataType.BYTE, (byte) 1);
    }

    // Old worlds only stored a carrier state. An administrator must opt in because a matching
    // vanilla block cannot be distinguished from an old placement.
    private static void migrate(Chunk chunk) {
        var snapshot = chunk.getChunkSnapshot(false, false, false);
        int min = chunk.getWorld().getMinHeight();
        for (int base = min; base < chunk.getWorld().getMaxHeight(); base += 16) {
            if (snapshot.isSectionEmpty((base - min) >> 4)) continue;
            for (int i = 0; i < 4096; i++) {
                int x = i & 15, z = (i >> 4) & 15, y = base + (i >> 8);
                Material type = snapshot.getBlockType(x, y, z);
                if (type != Material.NOTE_BLOCK && type != Material.TRIPWIRE && type != Material.CHORUS_PLANT) continue;
                Block block = chunk.getBlock(x, y, z);
                if (model(block) != null) continue;
                BlockData data = snapshot.getBlockData(x, y, z);
                if (CustomBlockService.getCustomBlockMechanic(data) == null) continue;
                int id = switch (type) {
                    case NOTE_BLOCK -> BlockStateCodec.decodeNoteBlockVariation((NoteBlock) data);
                    case TRIPWIRE -> BlockStateCodec.decodeTripwireVariation((Tripwire) data);
                    case CHORUS_PLANT -> BlockStateCodec.decodeChorusVariation((MultipleFacing) data);
                    default -> throw new IllegalStateException();
                };
                if (type != Material.NOTE_BLOCK || id <= 773) mark(block, type, id);
            }
        }
    }

    private static void load(Chunk chunk) {
        for (Block block : BlockHelpers.getBlocksWithCustomData(OraxenPlugin.get(), chunk)) {
            var data = BlockHelpers.getPDC(block);
            if (ShapedBlockType.isWaxedCopper(block.getType()) && ShapedBlockMechanic.getItemId(data) != null) {
                markShaped(block);
                continue;
            }
            if (ShapedBlockType.isVanillaCopper(block.getType()) && ShapedBlockMechanicListener.isVanillaWaxed(block)) {
                Material waxed = ShapedBlockType.toWaxed(block.getType());
                if (waxed != null) {
                    var restored = waxed.createBlockData();
                    block.getBlockData().copyTo(restored);
                    block.setBlockData(restored, false);
                    ShapedBlockMechanicListener.setVanillaWaxed(block, false);
                }
            }
            Integer id = data.get(key, PersistentDataType.INTEGER);
            if (id == null) continue;
            Model model = models.computeIfAbsent(id, PlacedBlockIndex::decode);
            if (model != null && block.getType() == model.data().getMaterial()) index(block, model);
            else data.remove(key);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void unload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        loaded.remove(new ChunkKey(event.getWorld().getUID(), chunk.getX(), chunk.getZ()));
    }
}

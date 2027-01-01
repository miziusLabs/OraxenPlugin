package io.th0rgal.oraxen.nms.handler.shared;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.th0rgal.oraxen.mechanics.provided.gameplay.block.PlacedBlockIndex;
import io.th0rgal.oraxen.mechanics.provided.gameplay.chorusblock.ChorusBlockMechanicFactory;
import io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock.NoteBlockMechanicFactory;
import io.th0rgal.oraxen.mechanics.provided.gameplay.shaped.ShapedBlockMechanicFactory;
import io.th0rgal.oraxen.mechanics.provided.gameplay.stringblock.StringBlockMechanicFactory;
import it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap;
import java.lang.reflect.Method;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.HoneycombItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.bukkit.craftbukkit.block.data.CraftBlockData;

/** Keep the server instrument, pitch and redstone state independent of the model sent to players. */
final class BlockModelPackets {
    private static final class ChunkAccess {
        private static final Method x = accessor("getX", "x");
        private static final Method z = accessor("getZ", "z");
        private static final Method data = accessor("getChunkData", "chunkData");
    }

    private static Method accessor(String getter, String component) {
        try {
            Class<?> type = ClientboundLevelChunkWithLightPacket.class;
            return type.getMethod(type.isRecord() ? component : getter);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static boolean carrier(BlockState state) {
        return state.is(Blocks.NOTE_BLOCK) || state.is(Blocks.TRIPWIRE) || state.is(Blocks.CHORUS_PLANT)
                || HoneycombItem.WAX_OFF_BY_BLOCK.get().containsKey(state.getBlock());
    }

    private static BlockState model(BlockState state, UUID world, int x, int y, int z) {
        var entry = PlacedBlockIndex.model(world, x, y, z);
        if (entry != null) {
            BlockState custom = ((CraftBlockData) entry.data()).getState();
            if (custom.getBlock() == state.getBlock()) return entry.variation() < 0 ? state : custom;
        }
        if (state.is(Blocks.NOTE_BLOCK) && NoteBlockMechanicFactory.isEnabled()) {
            return ((CraftBlockData) NoteBlockMechanicFactory.vanillaModel(
                    (org.bukkit.block.data.type.NoteBlock) CraftBlockData.createData(state))).getState();
        }
        if (state.is(Blocks.TRIPWIRE) && StringBlockMechanicFactory.isEnabled()) {
            return ((CraftBlockData) StringBlockMechanicFactory.vanillaModel(CraftBlockData.createData(state))).getState();
        }
        if (state.is(Blocks.CHORUS_PLANT) && ChorusBlockMechanicFactory.isEnabled()) {
            return ((CraftBlockData) ChorusBlockMechanicFactory.vanillaModel(CraftBlockData.createData(state))).getState();
        }
        var unwaxed = HoneycombItem.WAX_OFF_BY_BLOCK.get().get(state.getBlock());
        if (unwaxed != null && ShapedBlockMechanicFactory.isEnabled()
                && ShapedBlockMechanicFactory.getInstance().isCustomShapedBlock(CraftBlockData.createData(state).getMaterial()))
            return unwaxed.withPropertiesOf(state);
        return state;
    }

    static boolean handles(Object packet) {
        return packet instanceof ClientboundBlockUpdatePacket || packet instanceof ClientboundSectionBlocksUpdatePacket
                || packet instanceof ClientboundLevelChunkWithLightPacket;
    }

    static Object transform(Object packet, Entity viewer) throws ReflectiveOperationException {
        if (packet instanceof ClientboundBlockUpdatePacket update && carrier(update.getBlockState())) {
            BlockPos pos = update.getPos();
            BlockState state = model(update.getBlockState(), viewer.level().getWorld().getUID(), pos.getX(), pos.getY(), pos.getZ());
            if (state != update.getBlockState()) return new ClientboundBlockUpdatePacket(pos, state);
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket chunk) return chunk(chunk, viewer);
        if (packet instanceof ClientboundSectionBlocksUpdatePacket section) {
            UUID world = viewer.level().getWorld().getUID();
            var states = new Short2ObjectOpenHashMap<BlockState>();
            section.runUpdates((pos, state) -> {
                if (!carrier(state)) return;
                BlockState replacement = model(state, world, pos.getX(), pos.getY(), pos.getZ());
                if (state != replacement) states.put(SectionPos.sectionRelativePos(pos), replacement);
            });
            if (states.isEmpty()) return packet;
            SectionPos[] origin = new SectionPos[1];
            section.runUpdates((pos, state) -> {
                if (origin[0] == null) origin[0] = SectionPos.of(pos);
                states.putIfAbsent(SectionPos.sectionRelativePos(pos), state);
            });
            return new ClientboundSectionBlocksUpdatePacket(origin[0], states);
        }
        return packet;
    }

    private static LevelChunkSection emptySection(Level level) throws ReflectiveOperationException {
        // Before 1.21.9 the section constructor accepted a biome registry.
        if (io.th0rgal.oraxen.utils.VersionUtil.atOrAbove("1.21.9"))
            return new LevelChunkSection(level.palettedContainerFactory());
        return LevelChunkSection.class.getConstructor(Registry.class)
                .newInstance(level.registryAccess().lookupOrThrow(Registries.BIOME));
    }

    private static Object chunk(ClientboundLevelChunkWithLightPacket packet, Entity viewer) throws ReflectiveOperationException {
        var level = viewer.level();
        var world = level.getWorld().getUID();
        int x = (int) ChunkAccess.x.invoke(packet);
        int z = (int) ChunkAccess.z.invoke(packet);
        var input = ((ClientboundLevelChunkPacketData) ChunkAccess.data.invoke(packet)).getReadBuffer();
        var section = emptySection(level);
        FriendlyByteBuf output = null;
        int copied = 0;
        try {
            // Read only the packet snapshot, never a live chunk on the network thread.
            for (int y = level.getMinY(); input.isReadable(); y += 16) {
                int start = input.readerIndex();
                section.read(input);
                if (!section.maybeHas(BlockModelPackets::carrier)) continue;
                boolean changed = false;
                for (int i = 0; i < 4096; i++) {
                    int dx = i & 15, dz = (i >> 4) & 15, dy = i >> 8;
                    var state = section.getBlockState(dx, dy, dz);
                    if (!carrier(state)) continue;
                    var replacement = model(state, world, x * 16 + dx, y + dy, z * 16 + dz);
                    if (replacement == state) continue;
                    section.getStates().set(dx, dy, dz, replacement);
                    changed = true;
                }
                if (!changed) continue;
                if (output == null) output = new FriendlyByteBuf(Unpooled.buffer(input.writerIndex()));
                output.writeBytes(input, copied, start - copied);
                section.write(output);
                copied = input.readerIndex();
            }
            if (output == null) return packet;
            output.writeBytes(input, copied, input.writerIndex() - copied);
            input.readerIndex(0);
            return replaceSections(packet, viewer, input, output);
        } finally {
            if (output != null) output.release();
            input.release();
        }
    }

    // Keep heightmaps, block entities and lighting intact. The original packet can be shared by viewers.
    private static Object replaceSections(ClientboundLevelChunkWithLightPacket packet, Entity viewer,
                                          FriendlyByteBuf original, FriendlyByteBuf sections) {
        var encoded = new RegistryFriendlyByteBuf(Unpooled.buffer(), viewer.registryAccess());
        var result = new RegistryFriendlyByteBuf(Unpooled.buffer(), viewer.registryAccess());
        try {
            var codec = ClientboundLevelChunkWithLightPacket.STREAM_CODEC;
            codec.encode(encoded, packet);
            int start = ByteBufUtil.indexOf(original, encoded);
            int prefix = start - VarInt.getByteSize(original.readableBytes());
            if (prefix < 8 || encoded.readerIndex(prefix).readVarInt() != original.readableBytes()
                    || encoded.readerIndex() != start) return packet;
            result.writeBytes(encoded, 0, prefix);
            result.writeVarInt(sections.readableBytes());
            result.writeBytes(sections);
            encoded.skipBytes(original.readableBytes());
            result.writeBytes(encoded);
            var copy = codec.decode(result);
            if (packet.getExtraPackets() != null && !packet.getExtraPackets().isEmpty())
                copy.getExtraPackets().addAll(packet.getExtraPackets());
            return copy;
        } finally {
            encoded.release();
            result.release();
        }
    }
}

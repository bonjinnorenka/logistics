package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.pipe.TravelingItem;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

/**
 * Compact visual transit state for item pipes, batched by chunk at the server-tick boundary.
 * Unlike persistence NBT this carries only the fields the client needs to render cargo; delivery
 * accounting stays server-side. Entries are deltas during normal operation and full snapshots
 * when a player starts tracking a chunk.
 */
public record PipeTransitSyncPacket(List<PipeBatch> pipes) implements CustomPacketPayload {

    /** Logical decode/dispatch budget. Valid cargo respects pipe capacity and stays far below it. */
    public static final int MAX_ENTRIES_PER_PACKET = 4096;
    public static final int MAX_ENTRIES_PER_PIPE = 1024;
    public static final int MAX_PIPES_PER_PACKET = 256;

    public static final CustomPacketPayload.Type<PipeTransitSyncPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("pipe_transit_sync").toIdentifier());

    public record PipeBatch(BlockPos pos, boolean full, List<Entry> upserted, List<Integer> removed) {}

    private record PaletteKey(net.minecraft.world.item.Item item, DataComponentMap components) {
        static PaletteKey of(ItemStack stack) {
            return new PaletteKey(stack.getItem(), stack.getComponents());
        }
    }

    public record Entry(
            int id,
            ItemStack stack,
            Direction direction,
            float speed,
            float progress,
            boolean routed,
            long insertedAtGameTime) {

        public static Entry from(TravelingItem item) {
            return from(item, true);
        }

        /**
         * Creates an entry. An empty stack marks a direction/progress update for cargo the client
         * already knows; real traveling stacks are never empty, so this avoids reserializing the
         * item components for a mid-pipe turn.
         */
        public static Entry from(TravelingItem item, boolean includeStack) {
            return new Entry(
                    item.getSyncId(),
                    includeStack ? item.getStack().copy() : ItemStack.EMPTY,
                    item.getDirection(),
                    item.getSpeed(),
                    item.getProgress(),
                    item.isRouted(),
                    item.getInsertedAtGameTime());
        }
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, PipeTransitSyncPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                // Dense networks move the same few stack types through thousands of pipe hops. Encode
                // distinct item/component identities once per chunk packet; count stays per entry.
                List<ItemStack> palette = new ArrayList<>();
                Map<PaletteKey, Integer> paletteIndices = new HashMap<>();
                for (PipeBatch pipe : packet.pipes()) {
                    for (Entry entry : pipe.upserted()) {
                        ItemStack stack = entry.stack();
                        if (stack.isEmpty()) continue;
                        PaletteKey key = PaletteKey.of(stack);
                        if (!paletteIndices.containsKey(key)) {
                            paletteIndices.put(key, palette.size());
                            palette.add(stack.copyWithCount(1));
                        }
                    }
                }
                buf.writeVarInt(palette.size());
                for (ItemStack stack : palette) {
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, stack);
                }

                buf.writeVarInt(packet.pipes().size());
                for (PipeBatch pipe : packet.pipes()) {
                    buf.writeBlockPos(pipe.pos());
                    buf.writeBoolean(pipe.full());
                    buf.writeVarInt(pipe.upserted().size());
                    for (Entry entry : pipe.upserted()) {
                        buf.writeVarInt(entry.id());
                        ItemStack entryStack = entry.stack();
                        if (entryStack.isEmpty()) {
                            buf.writeVarInt(0);
                        } else {
                            Integer paletteIndex = paletteIndices.get(PaletteKey.of(entryStack));
                            if (paletteIndex == null) {
                                throw new IllegalStateException("Transit sync stack missing from packet palette");
                            }
                            buf.writeVarInt(paletteIndex + 1);
                            buf.writeVarInt(entryStack.getCount());
                        }
                        // Direction needs three bits. Bit 3 is routed and bit 4 marks an explicit
                        // non-zero progress float. Speed is pipe-derived on the client before the
                        // first visual tick, and insertion time is client-local render state, so
                        // neither is worth four to nine bytes on every pipe hop.
                        // Metadata-only turn updates also omit progress: the client already has the
                        // cargo and preserves the further position when applying that direction.
                        boolean explicitProgress = !entryStack.isEmpty() && entry.progress() != 0.0F;
                        int meta = entry.direction().get3DDataValue()
                                | (entry.routed() ? 0x08 : 0)
                                | (explicitProgress ? 0x10 : 0);
                        buf.writeByte(meta);
                        if ((meta & 0x10) != 0) {
                            buf.writeFloat(entry.progress());
                        }
                    }
                    buf.writeVarInt(pipe.removed().size());
                    for (int id : pipe.removed()) {
                        buf.writeVarInt(id);
                    }
                }
            },
            buf -> {
                int paletteSize = readBoundedCount(buf, MAX_ENTRIES_PER_PACKET, "palette entries");
                List<ItemStack> palette = new ArrayList<>(paletteSize);
                for (int i = 0; i < paletteSize; i++) {
                    palette.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf));
                }

                int pipeCount = readBoundedCount(buf, MAX_PIPES_PER_PACKET, "pipe batches");
                int remainingEntries = MAX_ENTRIES_PER_PACKET;
                List<PipeBatch> pipes = new ArrayList<>(pipeCount);
                for (int pipeIndex = 0; pipeIndex < pipeCount; pipeIndex++) {
                    BlockPos pos = buf.readBlockPos();
                    boolean full = buf.readBoolean();
                    int upsertCount = readBoundedCount(buf, Math.min(MAX_ENTRIES_PER_PIPE, remainingEntries), "transit upserts");
                    remainingEntries -= upsertCount;
                    List<Entry> upserted = new ArrayList<>(upsertCount);
                    for (int i = 0; i < upsertCount; i++) {
                        int id = buf.readVarInt();
                        int stackReference = buf.readVarInt();
                        ItemStack stack = ItemStack.EMPTY;
                        if (stackReference > 0) {
                            if (stackReference > palette.size()) {
                                throw new IllegalStateException("Transit sync palette reference out of range");
                            }
                            stack = palette.get(stackReference - 1).copyWithCount(buf.readVarInt());
                        }
                        int meta = buf.readByte();
                        float progress = (meta & 0x10) != 0 ? buf.readFloat() : 0.0F;
                        upserted.add(new Entry(
                                id,
                                stack,
                                Direction.from3DDataValue(meta & 0x07),
                                0.0F,
                                progress,
                                (meta & 0x08) != 0,
                                -1L));
                    }
                    int removedCount = readBoundedCount(buf, Math.min(MAX_ENTRIES_PER_PIPE, remainingEntries), "transit removals");
                    remainingEntries -= removedCount;
                    List<Integer> removed = new ArrayList<>(removedCount);
                    for (int i = 0; i < removedCount; i++) {
                        removed.add(buf.readVarInt());
                    }
                    pipes.add(new PipeBatch(pos, full, upserted, removed));
                }
                return new PipeTransitSyncPacket(pipes);
            });

    private static int readBoundedCount(RegistryFriendlyByteBuf buf, int maximum, String field) {
        int count = buf.readVarInt();
        if (count < 0 || count > maximum) {
            throw new DecoderException("Transit sync " + field + " count " + count + " exceeds limit " + maximum);
        }
        return count;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

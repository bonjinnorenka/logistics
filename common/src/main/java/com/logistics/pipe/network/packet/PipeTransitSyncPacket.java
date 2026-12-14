package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.pipe.TravelingItem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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

    public static final CustomPacketPayload.Type<PipeTransitSyncPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("pipe_transit_sync").toIdentifier());

    public record PipeBatch(BlockPos pos, boolean full, List<Entry> upserted, List<Integer> removed) {}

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
                buf.writeVarInt(packet.pipes().size());
                for (PipeBatch pipe : packet.pipes()) {
                    buf.writeBlockPos(pipe.pos());
                    buf.writeBoolean(pipe.full());
                    buf.writeVarInt(pipe.upserted().size());
                    for (Entry entry : pipe.upserted()) {
                        buf.writeVarInt(entry.id());
                        ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, entry.stack());
                        buf.writeByte(entry.direction().get3DDataValue());
                        buf.writeFloat(entry.speed());
                        buf.writeFloat(entry.progress());
                        buf.writeBoolean(entry.routed());
                        buf.writeVarLong(entry.insertedAtGameTime());
                    }
                    buf.writeVarInt(pipe.removed().size());
                    for (int id : pipe.removed()) {
                        buf.writeVarInt(id);
                    }
                }
            },
            buf -> {
                int pipeCount = buf.readVarInt();
                List<PipeBatch> pipes = new ArrayList<>(pipeCount);
                for (int pipeIndex = 0; pipeIndex < pipeCount; pipeIndex++) {
                    BlockPos pos = buf.readBlockPos();
                    boolean full = buf.readBoolean();
                    int upsertCount = buf.readVarInt();
                    List<Entry> upserted = new ArrayList<>(upsertCount);
                    for (int i = 0; i < upsertCount; i++) {
                        upserted.add(new Entry(
                                buf.readVarInt(),
                                ItemStack.OPTIONAL_STREAM_CODEC.decode(buf),
                                Direction.from3DDataValue(buf.readByte()),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readBoolean(),
                                buf.readVarLong()));
                    }
                    int removedCount = buf.readVarInt();
                    List<Integer> removed = new ArrayList<>(removedCount);
                    for (int i = 0; i < removedCount; i++) {
                        removed.add(buf.readVarInt());
                    }
                    pipes.add(new PipeBatch(pos, full, upserted, removed));
                }
                return new PipeTransitSyncPacket(pipes);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Server-authoritative snapshot of the orders visible in one logistics network. */
public record SyncOrderMonitorPacket(int containerId, BlockPos pos, boolean powered, List<Row> rows)
        implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<SyncOrderMonitorPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("sync_order_monitor").toIdentifier());

    public record Row(
            String orderId,
            ItemStack item,
            long ordered,
            long delivered,
            long queued,
            long inTransit,
            long reserved,
            BlockPos source,
            BlockPos requester,
            boolean remote,
            long remoteArrived,
            long remoteOutstanding,
            List<ItemStack> missing,
            String state,
            long createdAt,
            long updatedAt,
            long failed,
            long interrupted) {}

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncOrderMonitorPacket> CODEC =
            StreamCodec.of(
                    (buf, packet) -> {
                        buf.writeVarInt(packet.containerId());
                        buf.writeBlockPos(packet.pos());
                        buf.writeBoolean(packet.powered());
                        buf.writeVarInt(packet.rows().size());
                        for (Row row : packet.rows()) {
                            buf.writeUtf(row.orderId());
                            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, row.item());
                            buf.writeVarLong(row.ordered());
                            buf.writeVarLong(row.delivered());
                            buf.writeVarLong(row.queued());
                            buf.writeVarLong(row.inTransit());
                            buf.writeVarLong(row.reserved());
                            buf.writeBlockPos(row.source());
                            buf.writeBlockPos(row.requester());
                            buf.writeBoolean(row.remote());
                            buf.writeVarLong(row.remoteArrived());
                            buf.writeVarLong(row.remoteOutstanding());
                            buf.writeVarInt(row.missing().size());
                            for (ItemStack missing : row.missing()) {
                                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, missing);
                            }
                            buf.writeUtf(row.state());
                            buf.writeVarLong(row.createdAt());
                            buf.writeVarLong(row.updatedAt());
                            buf.writeVarLong(row.failed());
                            buf.writeVarLong(row.interrupted());
                        }
                    },
                    buf -> {
                        int containerId = buf.readVarInt();
                        BlockPos pos = buf.readBlockPos();
                        boolean powered = buf.readBoolean();
                        int count = buf.readVarInt();
                        List<Row> rows = new ArrayList<>(count);
                        for (int i = 0; i < count; i++) {
                            String orderId = buf.readUtf();
                            ItemStack item = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                            long ordered = buf.readVarLong();
                            long delivered = buf.readVarLong();
                            long queued = buf.readVarLong();
                            long inTransit = buf.readVarLong();
                            long reserved = buf.readVarLong();
                            BlockPos source = buf.readBlockPos();
                            BlockPos requester = buf.readBlockPos();
                            boolean remote = buf.readBoolean();
                            long remoteArrived = buf.readVarLong();
                            long remoteOutstanding = buf.readVarLong();
                            int missingCount = buf.readVarInt();
                            List<ItemStack> missing = new ArrayList<>(missingCount);
                            for (int j = 0; j < missingCount; j++) {
                                missing.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf));
                            }
                            String state = buf.readUtf();
                            long createdAt = buf.readVarLong();
                            long updatedAt = buf.readVarLong();
                            long failed = buf.readVarLong();
                            long interrupted = buf.readVarLong();
                            rows.add(new Row(orderId, item, ordered, delivered, queued, inTransit,
                                    reserved, source, requester, remote, remoteArrived, remoteOutstanding, missing,
                                    state, createdAt, updatedAt, failed, interrupted));
                        }
                        return new SyncOrderMonitorPacket(containerId, pos, powered, rows);
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Per-line server result for a single or batch requester order. */
public record RequesterOrderResultPacket(int containerId, BlockPos pipePos, long nonce, List<LineResult> results)
        implements CustomPacketPayload {
    public static final Type<RequesterOrderResultPacket> TYPE =
            new Type<>(LogisticsPipe.resource("requester_order_result").toIdentifier());

    public record Missing(ItemStack item, long amount) {}
    public record LineResult(ItemStack item, int amount, String status, long available, List<Missing> missing) {}

    public static final StreamCodec<RegistryFriendlyByteBuf, RequesterOrderResultPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.containerId());
                buf.writeBlockPos(packet.pipePos());
                buf.writeVarLong(packet.nonce());
                buf.writeVarInt(packet.results().size());
                for (LineResult result : packet.results()) {
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, result.item());
                    buf.writeVarInt(result.amount());
                    buf.writeUtf(result.status());
                    buf.writeVarLong(result.available());
                    buf.writeVarInt(result.missing().size());
                    for (Missing missing : result.missing()) {
                        ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, missing.item());
                        buf.writeVarLong(missing.amount());
                    }
                }
            },
            buf -> {
                int containerId = buf.readVarInt();
                BlockPos pos = buf.readBlockPos();
                long nonce = buf.readVarLong();
                int count = buf.readVarInt();
                List<LineResult> results = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    ItemStack item = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                    int amount = buf.readVarInt();
                    String status = buf.readUtf();
                    long available = buf.readVarLong();
                    int missingCount = buf.readVarInt();
                    List<Missing> missing = new ArrayList<>(missingCount);
                    for (int j = 0; j < missingCount; j++) {
                        missing.add(new Missing(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarLong()));
                    }
                    results.add(new LineResult(item, amount, status, available, missing));
                }
                return new RequesterOrderResultPacket(containerId, pos, nonce, results);
            });

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

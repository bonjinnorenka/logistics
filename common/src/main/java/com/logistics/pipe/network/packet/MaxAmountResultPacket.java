package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

/** Clientbound result of a server-side maximum-order dry run. */
public record MaxAmountResultPacket(
        int containerId,
        BlockPos pipePos,
        long nonce,
        ItemStack item,
        long amount,
        long inventoryRevision,
        String status) implements CustomPacketPayload {
    public static final String STATUS_EXACT = "EXACT";
    public static final String STATUS_UNCERTAIN = "UNCERTAIN";
    public static final String STATUS_UNAVAILABLE = "UNAVAILABLE";

    public static final Type<MaxAmountResultPacket> TYPE =
            new Type<>(LogisticsPipe.resource("max_amount_result").toIdentifier());

    public static final StreamCodec<RegistryFriendlyByteBuf, MaxAmountResultPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.containerId());
                buf.writeBlockPos(packet.pipePos());
                buf.writeVarLong(packet.nonce());
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, packet.item());
                buf.writeVarLong(packet.amount());
                buf.writeVarLong(packet.inventoryRevision());
                buf.writeUtf(packet.status(), 16);
            },
            buf -> new MaxAmountResultPacket(buf.readVarInt(), buf.readBlockPos(), buf.readVarLong(),
                    ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarLong(), buf.readVarLong(), buf.readUtf(16)));

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

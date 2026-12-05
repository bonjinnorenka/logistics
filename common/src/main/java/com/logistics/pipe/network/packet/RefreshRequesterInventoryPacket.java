package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** Requests a complete requester inventory resync for the currently open menu. */
public record RefreshRequesterInventoryPacket(int containerId, BlockPos pipePos) implements CustomPacketPayload {
    public static final Type<RefreshRequesterInventoryPacket> TYPE =
            new Type<>(LogisticsPipe.resource("refresh_requester_inventory").toIdentifier());
    public static final StreamCodec<RegistryFriendlyByteBuf, RefreshRequesterInventoryPacket> CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, RefreshRequesterInventoryPacket::containerId,
                    BlockPos.STREAM_CODEC, RefreshRequesterInventoryPacket::pipePos,
                    RefreshRequesterInventoryPacket::new);

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public void handle(ServerPlayer player) {
        var menu = RequesterPacketSecurity.validateMenu(player, containerId, pipePos);
        if (menu != null && menu.allowRefreshRequest()) menu.forceFullSync();
    }
}

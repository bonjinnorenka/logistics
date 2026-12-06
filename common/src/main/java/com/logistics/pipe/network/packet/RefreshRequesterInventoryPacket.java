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
        if (menu == null || !menu.allowRefreshRequest()) return;
        // Manual Refresh is a user-visible guarantee, not merely a network packet re-send. Force
        // providers in the connected graph to rescan their inventories once before the full sync,
        // while keeping the scan rate-limited and outside the normal per-tick cost when no GUI is open.
        if (com.logistics.pipe.network.NetworkRegistry.getOrCreateNetwork(player.level(), pipePos)
                instanceof com.logistics.pipe.network.PipeNetwork network) {
            for (net.minecraft.core.BlockPos pos : network.getMembers()) {
                if (player.level().getBlockEntity(pos) instanceof com.logistics.pipe.block.entity.PipeBlockEntity pipe) {
                    com.logistics.pipe.ui.PipeModuleHelper.withModule(pipe, com.logistics.pipe.modules.ProviderModule.class,
                            (ctx, module) -> module.refreshSupply(ctx));
                }
            }
        }
        menu.invalidateSupplySnapshotCache();
        menu.forceFullSync();
    }
}

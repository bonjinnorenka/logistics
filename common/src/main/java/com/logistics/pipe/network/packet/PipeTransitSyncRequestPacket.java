package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/** Client request for a full visual cargo snapshot after detecting an inconsistent compact delta. */
public record PipeTransitSyncRequestPacket(BlockPos pos) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<PipeTransitSyncRequestPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("pipe_transit_sync_request").toIdentifier());

    public static final StreamCodec<RegistryFriendlyByteBuf, PipeTransitSyncRequestPacket> CODEC = StreamCodec.of(
            (buf, packet) -> buf.writeBlockPos(packet.pos()),
            buf -> new PipeTransitSyncRequestPacket(buf.readBlockPos()));

    public void handle(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel level)
                || !(level.getBlockEntity(pos) instanceof PipeBlockEntity pipe)
                || !ServerNetworking.canSend(player, PipeTransitSyncPacket.TYPE)) {
            return;
        }
        ChunkPos chunk = new ChunkPos(pos);
        if (!level.getChunkSource().chunkMap.getPlayers(chunk, false).contains(player)) {
            return;
        }
        ServerNetworking.send(player, pipe.createFullTransitSyncPacket());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

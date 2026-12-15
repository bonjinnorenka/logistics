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
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Client request for a full visual cargo snapshot after detecting an inconsistent compact delta. */
public record PipeTransitSyncRequestPacket(BlockPos pos) implements CustomPacketPayload {
    private static final int POSITION_COOLDOWN_TICKS = 20;
    private static final int RATE_WINDOW_TICKS = 20;
    private static final int MAX_REQUESTS_PER_WINDOW = 4;
    private static final long PLAYER_STATE_TTL_TICKS = 72_000L;
    private static final Map<Object, Map<UUID, PlayerRateLimit>> SERVER_RATE_LIMITS = new WeakHashMap<>();
    public static final CustomPacketPayload.Type<PipeTransitSyncRequestPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("pipe_transit_sync_request").toIdentifier());

    public static final StreamCodec<RegistryFriendlyByteBuf, PipeTransitSyncRequestPacket> CODEC = StreamCodec.of(
            (buf, packet) -> buf.writeBlockPos(packet.pos()),
            buf -> new PipeTransitSyncRequestPacket(buf.readBlockPos()));

    public void handle(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel level)
                || !ServerNetworking.canSend(player, PipeTransitSyncPacket.TYPE)) {
            return;
        }
        ChunkPos chunk = new ChunkPos(pos);
        if (!level.getChunkSource().chunkMap.getPlayers(chunk, false).contains(player)
                || !level.hasChunkAt(pos)
                || !tryAcquireResync(player.getServer(), player.getUUID(), pos, level.getGameTime())
                || !(level.getBlockEntity(pos) instanceof PipeBlockEntity pipe)) {
            return;
        }
        ServerNetworking.send(player, pipe.createFullTransitSyncPacket());
    }

    /**
     * Bounds full-snapshot generation per tracked pipe and per player. A rejected request is safe:
     * the client retries pending resyncs until an authoritative full snapshot clears them.
     */
    static synchronized boolean tryAcquireResync(Object server, UUID playerId, BlockPos pos, long gameTime) {
        Map<UUID, PlayerRateLimit> players = SERVER_RATE_LIMITS.computeIfAbsent(server, unused -> new HashMap<>());
        players.values().removeIf(state -> gameTime - state.lastSeenGameTime > PLAYER_STATE_TTL_TICKS);
        PlayerRateLimit state = players.computeIfAbsent(playerId, unused -> new PlayerRateLimit());
        state.lastSeenGameTime = gameTime;
        if (!state.windowInitialized
                || gameTime < state.windowStartGameTime
                || gameTime - state.windowStartGameTime >= RATE_WINDOW_TICKS) {
            state.windowInitialized = true;
            state.windowStartGameTime = gameTime;
            state.requestsInWindow = 0;
        }

        BlockPos key = pos.immutable();
        Long lastForPosition = state.lastRequestByPosition.get(key);
        if (lastForPosition != null && gameTime - lastForPosition < POSITION_COOLDOWN_TICKS) {
            return false;
        }
        if (state.requestsInWindow >= MAX_REQUESTS_PER_WINDOW) {
            return false;
        }

        state.requestsInWindow++;
        state.lastRequestByPosition.put(key, gameTime);
        if (state.lastRequestByPosition.size() > 1024) {
            state.lastRequestByPosition.values().removeIf(time -> gameTime - time >= POSITION_COOLDOWN_TICKS);
        }
        return true;
    }

    private static final class PlayerRateLimit {
        private boolean windowInitialized;
        private long windowStartGameTime;
        private int requestsInWindow;
        private long lastSeenGameTime;
        private final Map<BlockPos, Long> lastRequestByPosition = new HashMap<>();
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

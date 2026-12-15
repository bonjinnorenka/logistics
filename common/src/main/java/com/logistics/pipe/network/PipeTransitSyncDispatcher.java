package com.logistics.pipe.network;

import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/**
 * Collects per-pipe visual deltas during block-entity ticking and sends one payload per populated
 * chunk at the end of the server tick. Cargo still syncs in the same tick; only packet framing is coalesced.
 */
public final class PipeTransitSyncDispatcher {
    private static final Map<ServerLevel, Map<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>>> PENDING =
            new IdentityHashMap<>();

    private PipeTransitSyncDispatcher() {}

    public static void queue(ServerLevel level, PipeTransitSyncPacket.PipeBatch batch) {
        PENDING.computeIfAbsent(level, unused -> new LinkedHashMap<>())
                .computeIfAbsent(new ChunkPos(batch.pos()), unused -> new ArrayList<>())
                .add(batch);
    }

    /**
     * Queue an authoritative empty snapshot for a pipe whose block is being removed, discarding any
     * cargo deltas the vanished block entity queued earlier in the same tick.
     */
    public static void queuePipeRemoved(ServerLevel level, BlockPos pos) {
        List<PipeTransitSyncPacket.PipeBatch> batches = PENDING
                .computeIfAbsent(level, unused -> new LinkedHashMap<>())
                .computeIfAbsent(new ChunkPos(pos), unused -> new ArrayList<>());
        batches.removeIf(batch -> batch.pos().equals(pos));
        batches.add(new PipeTransitSyncPacket.PipeBatch(pos, true, List.of(), List.of()));
    }

    public static void flushAll(MinecraftServer server) {
        if (PENDING.isEmpty()) {
            return;
        }
        for (Map.Entry<ServerLevel, Map<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>>> levelEntry : PENDING.entrySet()) {
            ServerLevel level = levelEntry.getKey();
            for (Map.Entry<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>> chunkEntry : levelEntry.getValue().entrySet()) {
                sendBatched(level, chunkEntry.getKey(), chunkEntry.getValue());
            }
        }
        PENDING.clear();
    }


    private static void sendBatched(ServerLevel level, ChunkPos chunk, List<PipeTransitSyncPacket.PipeBatch> batches) {
        sendBatches(batches, packet -> ServerNetworking.sendToTrackingChunk(level, chunk, packet));
    }

    /** Send a full chunk snapshot to one player using the same logical packet bounds as live flushing. */
    public static void sendBatchesToPlayer(
            ServerPlayer player, ChunkPos chunk, List<PipeTransitSyncPacket.PipeBatch> batches) {
        sendBatches(batches, packet -> ServerNetworking.send(player, packet));
    }

    private static void sendBatches(
            List<PipeTransitSyncPacket.PipeBatch> batches, Consumer<PipeTransitSyncPacket> sender) {
        List<PipeTransitSyncPacket.PipeBatch> current = new ArrayList<>();
        int entryCount = 0;
        for (PipeTransitSyncPacket.PipeBatch batch : batches) {
            int batchEntries = batch.upserted().size() + batch.removed().size();
            if (!current.isEmpty()
                    && (current.size() >= PipeTransitSyncPacket.MAX_PIPES_PER_PACKET
                            || entryCount + batchEntries > PipeTransitSyncPacket.MAX_ENTRIES_PER_PACKET)) {
                sender.accept(new PipeTransitSyncPacket(List.copyOf(current)));
                current.clear();
                entryCount = 0;
            }
            current.add(batch);
            entryCount += batchEntries;
        }
        if (!current.isEmpty()) {
            sender.accept(new PipeTransitSyncPacket(List.copyOf(current)));
        }
    }

    public static void clearLevel(ServerLevel level) {
        PENDING.remove(level);
    }

    public static void clear() {
        PENDING.clear();
    }
}

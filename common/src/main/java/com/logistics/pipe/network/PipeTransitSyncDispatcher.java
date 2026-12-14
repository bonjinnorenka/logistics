package com.logistics.pipe.network;

import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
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

    public static void flushAll(MinecraftServer server) {
        if (PENDING.isEmpty()) {
            return;
        }
        for (Map.Entry<ServerLevel, Map<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>>> levelEntry : PENDING.entrySet()) {
            ServerLevel level = levelEntry.getKey();
            for (Map.Entry<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>> chunkEntry : levelEntry.getValue().entrySet()) {
                ServerNetworking.sendToTrackingChunk(
                        level, chunkEntry.getKey(), new PipeTransitSyncPacket(List.copyOf(chunkEntry.getValue())));
            }
        }
        PENDING.clear();
    }

    public static void clearLevel(ServerLevel level) {
        PENDING.remove(level);
    }

    public static void clear() {
        PENDING.clear();
    }
}

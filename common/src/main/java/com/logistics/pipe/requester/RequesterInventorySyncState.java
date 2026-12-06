package com.logistics.pipe.requester;

import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import net.minecraft.world.item.ItemStack;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Client-side revisioned requester inventory state with stale/gap detection. */
public final class RequesterInventorySyncState {
    public enum Result { APPLIED, RECEIVING, STALE, RESYNC_NEEDED }

    private final LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> entries = new LinkedHashMap<>();
    private final LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> pendingFull = new LinkedHashMap<>();
    private long revision = -1;
    private long pendingRevision = -1;
    private int expectedChunk;
    private int expectedChunkCount;

    public long revision() { return revision; }

    public Collection<RequesterItemEntry> entries() { return List.copyOf(entries.values()); }

    public RequesterItemEntry get(RequesterItemIdentity identity) { return entries.get(identity); }

    public Result apply(SyncRequesterInventoryPacket packet) {
        if (packet.revision() <= revision && !packet.full()) return Result.STALE;
        if (packet.full()) return applyFull(packet);
        if (revision < 0 || packet.revision() != revision + 1) return Result.RESYNC_NEEDED;
        for (ItemStack removed : packet.removed()) entries.remove(RequesterItemIdentity.of(removed));
        for (SyncRequesterInventoryPacket.Entry entry : packet.entries()) {
            entries.put(RequesterItemIdentity.of(entry.item()),
                    new RequesterItemEntry(entry.item(), entry.stock(), entry.craftable()));
        }
        revision = packet.revision();
        return Result.APPLIED;
    }

    private Result applyFull(SyncRequesterInventoryPacket packet) {
        if (packet.chunkCount() <= 0 || packet.chunkIndex() < 0 || packet.chunkIndex() >= packet.chunkCount()) {
            pendingFull.clear();
            pendingRevision = -1;
            expectedChunk = 0;
            expectedChunkCount = 0;
            return Result.RESYNC_NEEDED;
        }
        if (packet.chunkIndex() == 0) {
            if (packet.revision() <= revision) return Result.STALE;
            pendingFull.clear();
            pendingRevision = packet.revision();
            expectedChunk = 0;
            expectedChunkCount = packet.chunkCount();
        }
        if (pendingRevision != packet.revision() || packet.chunkIndex() != expectedChunk
                || packet.chunkCount() != expectedChunkCount) {
            pendingFull.clear();
            pendingRevision = -1;
            expectedChunk = 0;
            expectedChunkCount = 0;
            return Result.RESYNC_NEEDED;
        }
        for (SyncRequesterInventoryPacket.Entry entry : packet.entries()) {
            pendingFull.put(RequesterItemIdentity.of(entry.item()),
                    new RequesterItemEntry(entry.item(), entry.stock(), entry.craftable()));
        }
        expectedChunk++;
        if (packet.chunkIndex() + 1 < packet.chunkCount()) return Result.RECEIVING;
        entries.clear();
        entries.putAll(pendingFull);
        pendingFull.clear();
        revision = packet.revision();
        pendingRevision = -1;
        expectedChunk = 0;
        expectedChunkCount = 0;
        return Result.APPLIED;
    }

    public Map<RequesterItemIdentity, RequesterItemEntry> asMap() {
        return new LinkedHashMap<>(entries);
    }
}

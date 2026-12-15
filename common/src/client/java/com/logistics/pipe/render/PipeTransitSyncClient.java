package com.logistics.pipe.render;

import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import com.logistics.pipe.network.packet.PipeTransitSyncRequestPacket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** Applies compact server transit deltas to the client-side render list. */
public final class PipeTransitSyncClient {
    private static final int RESYNC_REQUEST_COOLDOWN_TICKS = 20;
    private static final Map<BlockPos, Long> LAST_RESYNC_REQUEST = new HashMap<>();

    private PipeTransitSyncClient() {}


    public static void handle(PipeTransitSyncPacket packet) {
        for (PipeTransitSyncPacket.PipeBatch batch : packet.pipes()) {
            handleBatch(batch);
        }
    }


    /** Retries requests dropped by the server's rate limiter until a full snapshot acknowledges them. */
    public static void onClientTick(Level level) {
        if (level == null || LAST_RESYNC_REQUEST.isEmpty()) {
            return;
        }
        long gameTime = level.getGameTime();
        List<BlockPos> retry = new ArrayList<>();
        LAST_RESYNC_REQUEST.keySet().removeIf(pos ->
                !(level.getBlockEntity(pos) instanceof PipeBlockEntity));
        for (Map.Entry<BlockPos, Long> entry : LAST_RESYNC_REQUEST.entrySet()) {
            if (gameTime - entry.getValue() >= RESYNC_REQUEST_COOLDOWN_TICKS) {
                retry.add(entry.getKey());
            }
        }
        for (BlockPos pos : retry) {
            requestFullSync(pos, gameTime);
        }
    }

    public static void clear() {
        LAST_RESYNC_REQUEST.clear();
    }

    private static void requestFullSync(BlockPos pos, long gameTime) {
        BlockPos key = pos.immutable();
        Long last = LAST_RESYNC_REQUEST.get(key);
        if (last != null && gameTime - last < RESYNC_REQUEST_COOLDOWN_TICKS) {
            return;
        }
        LAST_RESYNC_REQUEST.put(key, gameTime);
        com.logistics.core.lib.platform.ClientNetworking.send(new PipeTransitSyncRequestPacket(pos));
    }

    private static void handleBatch(PipeTransitSyncPacket.PipeBatch packet) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null
                || !(minecraft.level.getBlockEntity(packet.pos()) instanceof PipeBlockEntity pipe)) {
            return;
        }

        List<TravelingItem> items = pipe.getTravelingItems();
        if (packet.full()) {
            items.clear();
            LAST_RESYNC_REQUEST.remove(packet.pos());
        }
        if (!packet.removed().isEmpty()) {
            items.removeIf(item -> packet.removed().contains(item.getSyncId()));
        }
        for (PipeTransitSyncPacket.Entry entry : packet.upserted()) {
            int existingIndex = -1;
            float existingProgress = -1.0F;
            long existingInsertedAt = -1L;
            net.minecraft.world.item.ItemStack stack = entry.stack();
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).getSyncId() == entry.id()) {
                    existingIndex = i;
                    existingProgress = items.get(i).getProgress();
                    existingInsertedAt = items.get(i).getInsertedAtGameTime();
                    if (stack.isEmpty()) {
                        stack = items.get(i).getStack();
                    }
                    break;
                }
            }
            if (stack.isEmpty()) {
                // Metadata-only turns normally refer to cargo inserted by an earlier ordered packet.
                // If that precondition is violated, ignore the corrupt delta and ask the server for
                // this pipe's authoritative snapshot instead of fabricating a placeholder item.
                requestFullSync(packet.pos(), minecraft.level.getGameTime());
                continue;
            }

            // Wire entries omit speed and insertion time: speed is replaced by the carrying pipe on
            // the first client tick, and insertion time only prevents a same-tick double advance.
            float speed = entry.speed() > 0.0F ? entry.speed() : 0.16F;
            TravelingItem synced = new TravelingItem(stack, entry.direction(), speed);
            synced.setSyncId(entry.id());
            synced.setRouted(entry.routed());
            long insertedAt = entry.insertedAtGameTime() >= 0
                    ? entry.insertedAtGameTime()
                    : existingInsertedAt >= 0
                            ? existingInsertedAt
                            : minecraft.level.getGameTime();
            synced.setInsertedAtGameTime(insertedAt);
            float progress = packet.full() || existingProgress < 0.0F
                    ? entry.progress()
                    : Math.max(existingProgress, entry.progress());
            synced.setProgress(progress);
            if (existingIndex >= 0) {
                items.set(existingIndex, synced);
            } else {
                items.add(synced);
            }
        }
    }
}

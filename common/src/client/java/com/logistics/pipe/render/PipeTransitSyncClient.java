package com.logistics.pipe.render;

import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import java.util.List;
import net.minecraft.client.Minecraft;

/** Applies compact server transit deltas to the client-side render list. */
public final class PipeTransitSyncClient {
    private PipeTransitSyncClient() {}

    public static void handle(PipeTransitSyncPacket packet) {
        for (PipeTransitSyncPacket.PipeBatch batch : packet.pipes()) {
            handleBatch(batch);
        }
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

package com.logistics.pipe.modules;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pure-Java dispatch queue for {@link ProviderModule}.
 *
 * <p>Decouples the network's dispatch command from physical extraction: when the network
 * requests a delivery, the request is enqueued here; extraction happens later at a
 * controlled rate ({@code ITEMS_PER_EXTRACT} items per scan cycle).
 *
 * <p>Tracks per-item reservation totals so the supply scan can subtract committed-but-
 * not-yet-extracted amounts, preventing double-counting.
 *
 * <p>Zero Minecraft API coupling — 100% testable with pure Java.
 */
public class ProviderDispatchQueue {

    /**
     * A single pending dispatch request.
     *
     * @param itemId     registry key of the item (e.g. "minecraft:iron_ingot")
     * @param itemTag    full serialized ItemStack tag preserving data components (null = bare item)
     * @param remaining  items still to be extracted and injected into the pipe
     * @param requester  destination pipe position
     * @param deliveryId delivery correlation UUID (may be null)
     */
    public record Entry(
            String itemId,
            @Nullable CompoundTag itemTag,
            long remaining,
            BlockPos requester,
            @Nullable UUID deliveryId) {}

    private final Deque<Entry> entries = new ArrayDeque<>();
    private boolean dirty;

    // ===== Mutation =====

    /**
     * Add a new dispatch request to the tail of the queue.
     *
     * @param itemTag serialized ItemStack tag preserving data components; null for bare items
     */
    public void enqueue(String itemId, @Nullable CompoundTag itemTag, long amount, BlockPos requester, @Nullable UUID deliveryId) {
        if (amount <= 0) return;
        entries.addLast(new Entry(itemId, itemTag, amount, requester, deliveryId));
        dirty = true;
    }

    /** Add a bare-item dispatch request (no data components). */
    public void enqueue(String itemId, long amount, BlockPos requester, @Nullable UUID deliveryId) {
        enqueue(itemId, null, amount, requester, deliveryId);
    }

    /**
     * Record that {@code consumed} items were extracted from the head entry.
     * Reduces {@code remaining} by {@code consumed}; removes the head entry when exhausted.
     */
    public void consumeFromHead(long consumed) {
        Entry head = entries.peekFirst();
        if (head == null || consumed <= 0) return;
        entries.pollFirst();
        long newRemaining = head.remaining() - consumed;
        if (newRemaining > 0) {
            entries.addFirst(new Entry(head.itemId(), head.itemTag(), newRemaining, head.requester(), head.deliveryId()));
        }
        dirty = true;
    }

    /**
     * Remove the head entry unconditionally (e.g. when extraction fails permanently).
     */
    public void removeHead() {
        if (entries.pollFirst() != null) {
            dirty = true;
        }
    }

    /**
     * Returns and clears the mutation flag. Queue instances are rebuilt from NBT on every
     * provider operation, so this flag only covers mutations made since that load.
     */
    public boolean consumeDirty() {
        boolean result = dirty;
        dirty = false;
        return result;
    }

    // ===== Query =====

    /**
     * Return the head entry without removing it, or {@code null} if the queue is empty.
     */
    @Nullable
    public Entry peekHead() {
        return entries.peekFirst();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    /**
     * Return total reserved amounts per item ID across all queued entries.
     * Used by the supply scan to subtract committed-but-not-yet-extracted items
     * so the network doesn't double-count them as available stock.
     */
    public Map<String, Long> getReservations() {
        Map<String, Long> result = new HashMap<>();
        for (Entry e : entries) {
            result.merge(reservationKey(e.itemId(), e.itemTag()), e.remaining(), Long::sum);
        }
        return result;
    }

    /**
     * Exact item-variant reservation key. Entries written before data-component preservation have
     * no tag and intentionally retain the legacy bare-item key; scans subtract that legacy bucket
     * only from bare variants.
     */
    public static String reservationKey(String itemId, @Nullable CompoundTag itemTag) {
        if (itemTag == null) return itemId;
        return itemId + "#" + canonicalNbt(itemTag);
    }

    private static String canonicalNbt(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            List<String> keys = new ArrayList<>(compound.getAllKeys());
            Collections.sort(keys);
            StringBuilder out = new StringBuilder("{");
            for (String key : keys) {
                if (out.length() > 1) out.append(',');
                out.append(key.length()).append(':').append(key).append('=').append(canonicalNbt(compound.get(key)));
            }
            return out.append('}').toString();
        }
        if (tag instanceof ListTag list) {
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) out.append(',');
                out.append(canonicalNbt(list.get(i)));
            }
            return out.append(']').toString();
        }
        return tag.getId() + ":" + tag;
    }

    /**
     * Return a snapshot of all entries (for NBT serialisation).
     */
    public List<Entry> entries() {
        return new ArrayList<>(entries);
    }

    /**
     * Compute the effective available amount for an item after subtracting queue reservations.
     *
     * @param rawAmount  raw amount from inventory scan
     * @param reservations reservation map from {@link #getReservations()}
     * @param itemId     item to look up in the reservation map
     * @return effective available amount (≥ 0)
     */
    public static long subtractReservation(long rawAmount, Map<String, Long> reservations, String itemKey) {
        long reserved = reservations.getOrDefault(itemKey, 0L);
        String bareItemId = itemKey.contains("#") ? itemKey.substring(0, itemKey.indexOf('#')) : itemKey;
        if (!bareItemId.equals(itemKey)) {
            // Pre-component queues cannot name their variant. Treat them as bare-item reservations
            // rather than losing the protection entirely when an old world is loaded.
            reserved += reservations.getOrDefault(bareItemId, 0L);
        }
        return Math.max(0L, rawAmount - reserved);
    }
}

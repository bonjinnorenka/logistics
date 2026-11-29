package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * The bounded store of items in flight between a gateway and its partner.
 *
 * <h2>Invariants this type exists to hold</h2>
 * <ul>
 *   <li><b>Every item has exactly one owner.</b> An entry is held by the gateway whose position
 *       {@link TransferEntry#owner()} names. {@link #takeOwnedBy} is the only way an entry leaves the
 *       buffer for delivery, and {@link #handOver} puts it back under the receiver's position. A
 *       second take of the same entry is impossible because it is no longer present.</li>
 *   <li><b>Nothing is destroyed by a full buffer.</b> {@link #offer} refuses rather than evicting;
 *       a refused entry stays with the caller, which still owns the item.</li>
 *   <li><b>Nothing is destroyed by timeout.</b> There is deliberately no expiry here: an item that
 *       cannot cross yet waits, and is only ever recovered at the owner or dropped with it.</li>
 * </ul>
 *
 * <p>Not thread-safe; gateways are driven from the server thread only.
 */
public final class GatewayTransferBuffer {

    /** Upper bound on entries, and on total items, so a stuck link cannot grow without limit. */
    public static final int DEFAULT_MAX_ENTRIES = 512;
    public static final long DEFAULT_MAX_ITEMS = 65_536L;

    private static final String TAG_ENTRIES = "entries";

    private final int maxEntries;
    private final long maxItems;
    private final List<TransferEntry> entries = new ArrayList<>();

    public GatewayTransferBuffer() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_ITEMS);
    }

    public GatewayTransferBuffer(int maxEntries, long maxItems) {
        if (maxEntries <= 0) throw new IllegalArgumentException("maxEntries must be positive");
        if (maxItems <= 0) throw new IllegalArgumentException("maxItems must be positive");
        this.maxEntries = maxEntries;
        this.maxItems = maxItems;
    }

    // ==================== Capacity ====================

    public long totalItems() {
        long total = 0;
        for (TransferEntry entry : entries) total += entry.count();
        return total;
    }

    /**
     * Room left for this stack, in items, without changing anything.
     *
     * <p>Bounded by the item cap, and — when the stack would merge into a waiting entry — by what
     * that entry's stack can still take. A fresh entry can take a whole stack, provided an entry slot
     * is free; with no slot free the answer is 0 even when the item cap has room, because nothing
     * could hold it.
     */
    public long roomFor(ItemStack stack, GatewayPos destination) {
        if (stack.isEmpty()) return 0;

        long roomByItems = maxItems - totalItems();
        if (roomByItems <= 0) return 0;

        Optional<TransferEntry> mergeTarget = findMergeTarget(stack, destination);
        if (mergeTarget.isPresent()) {
            long roomInTarget = mergeTarget.get().stack().getMaxStackSize() - mergeTarget.get().count();
            return Math.max(0, Math.min(roomByItems, roomInTarget));
        }

        if (entries.size() >= maxEntries) return 0;
        return Math.min(roomByItems, stack.getMaxStackSize());
    }

    public boolean isFull() {
        return entries.size() >= maxEntries || totalItems() >= maxItems;
    }

    // ==================== Offer / take ====================

    /**
     * Add {@code amount} of {@code stack} toward {@code destination}, owned by {@code owner}.
     *
     * @return how many items were accepted (0 when the buffer is full); never more than
     *         {@code amount} nor than a single stack's worth, so a caller with a larger batch
     *         makes progress in stack-sized steps
     */
    /**
     * Add up to {@code amount} of {@code stack} toward {@code destination}, owned by {@code owner}.
     *
     * <p>Fills any waiting entry for the same cargo first, then opens new entries while slots remain,
     * so a request larger than one stack is accepted in full rather than one stack per call.
     *
     * @return how many items were accepted (0 when the buffer is full); never more than {@code amount}
     */
    public long offer(ItemStack stack, int amount, GatewayPos owner, GatewayPos destination) {
        if (amount <= 0 || stack.isEmpty()) return 0;

        int remaining = amount;
        int accepted = 0;

        // Top up existing entries first: that is free of slot pressure and keeps one item type in
        // as few entries as possible.
        while (remaining > 0) {
            Optional<TransferEntry> mergeTarget = findMergeTarget(stack, destination);
            if (mergeTarget.isEmpty()) break;

            TransferEntry target = mergeTarget.get();
            int roomInTarget = target.stack().getMaxStackSize() - target.count();
            long roomByItems = maxItems - totalItems();
            int take = (int) Math.min(Math.min(remaining, roomInTarget), roomByItems);
            if (take <= 0) break;

            entries.set(entries.indexOf(target), new TransferEntry(
                    target.localId(), target.stack().copyWithCount(target.count() + take),
                    target.owner(), target.destination()));
            remaining -= take;
            accepted += take;
        }

        // Then a fresh entry at a time while the entry cap allows.
        while (remaining > 0 && entries.size() < maxEntries) {
            long roomByItems = maxItems - totalItems();
            if (roomByItems <= 0) break;
            int take = (int) Math.min(Math.min(remaining, stack.getMaxStackSize()), roomByItems);
            entries.add(new TransferEntry(UUID.randomUUID(), stack.copyWithCount(take), owner, destination));
            remaining -= take;
            accepted += take;
        }

        return accepted;
    }

    /** Entries held by {@code here}, oldest first — the only ones this end may try to deliver. */
    public List<TransferEntry> outboundFrom(GatewayPos here) {
        List<TransferEntry> out = new ArrayList<>();
        for (TransferEntry entry : entries) {
            if (entry.isOutboundFrom(here)) out.add(entry);
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Remove the entry from this buffer so the caller can attempt delivery.
     *
     * <p>The caller now owns the items outright: if the insert fails it must call
     * {@link #handOver(TransferEntry, GatewayPos)} to put them back, or drop them. Nothing here can
     * hand the same entry out twice, which is what makes a double transfer impossible.
     *
     * @param localId the entry to take
     * @param holder  the gateway taking it; must be the current owner
     * @return the taken entry, or empty when it is gone or not owned by {@code holder}
     */
    public Optional<TransferEntry> takeOwnedBy(UUID localId, GatewayPos holder) {
        for (int i = 0; i < entries.size(); i++) {
            TransferEntry entry = entries.get(i);
            if (!entry.localId().equals(localId) || !entry.isOutboundFrom(holder)) continue;
            entries.remove(i);
            return Optional.of(entry);
        }
        return Optional.empty();
    }

    /**
     * Put {@code entry} back into this buffer owned by {@code newOwner} (typically because delivery to
     * the partner failed). When the buffer has no room for it, it is refused and the caller keeps it.
     *
     * @return {@code true} when the entry is back in the buffer
     */
    public boolean handOver(TransferEntry entry, GatewayPos newOwner) {
        if (entry.isEmpty()) return true;

        long room = roomFor(entry.stack(), entry.destination());
        if (room < entry.count()) {
            // Partial room is still worth taking: the kept remainder stays with the caller, and
            // neither half is lost because both halves have an owner.
            if (room <= 0) return false;
            int kept = (int) room;
            insertRaw(entry.split(kept).withOwner(newOwner));
            return false;
        }
        insertRaw(entry.withOwner(newOwner));
        return true;
    }

    /** Insert without a capacity check, for an entry whose room the caller already established. */
    private void insertRaw(TransferEntry entry) {
        Optional<TransferEntry> mergeTarget = findMergeTarget(entry.stack(), entry.destination());
        if (mergeTarget.isPresent()) {
            TransferEntry target = mergeTarget.get();
            int capacity = target.stack().getMaxStackSize();
            int merged = Math.min(capacity - target.count(), entry.count());
            entries.set(entries.indexOf(target), new TransferEntry(
                    target.localId(), target.stack().copyWithCount(target.count() + merged),
                    target.owner(), target.destination()));
            int leftover = entry.count() - merged;
            if (leftover > 0) {
                entries.add(new TransferEntry(entry.localId(), entry.stack().copyWithCount(leftover),
                        entry.owner(), entry.destination()));
            }
            return;
        }
        // A fresh entry needs a slot of its own; without one it is refused rather than pushed over
        // the entry cap, which is the bound that keeps a stuck link from growing without limit.
        if (entries.size() >= maxEntries) return;
        entries.add(entry);
    }

    // ==================== Queries ====================

    /** Everything currently in flight, in insertion order. */
    public List<TransferEntry> entries() {
        return Collections.unmodifiableList(entries);
    }

    public int entryCount() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Total of {@code key} held by {@code here} — what this end has committed but not delivered. */
    public long heldBy(GatewayPos here, IItemKey key) {
        long total = 0;
        for (TransferEntry entry : entries) {
            if (entry.isOutboundFrom(here) && entry.key().equals(key)) total += entry.count();
        }
        return total;
    }

    /** Remove everything, returning it so the caller can drop it in the world. */
    public List<TransferEntry> drainAll() {
        List<TransferEntry> out = new ArrayList<>(entries);
        entries.clear();
        return out;
    }

    // ==================== Internals ====================

    private Optional<TransferEntry> findMergeTarget(ItemStack stack, GatewayPos destination) {
        for (TransferEntry entry : entries) {
            if (!entry.holdsSameAs(stack, destination)) continue;
            if (entry.count() >= entry.stack().getMaxStackSize()) continue;
            return Optional.of(entry);
        }
        return Optional.empty();
    }

    // ==================== NBT ====================

    public void save(CompoundTag parent, HolderLookup.Provider registries) {
        parent.put(TAG_ENTRIES, TransferEntry.saveAll(entries, registries));
    }

    /**
     * Restore from NBT, replacing current contents.
     *
     * @return the number of saved entries that could not be read or did not fit; the caller should
     *         report these rather than silently discard them
     */
    public int load(@Nullable CompoundTag parent, HolderLookup.Provider registries) {
        entries.clear();
        if (parent == null || !parent.contains(TAG_ENTRIES)) return 0;

        ListTag list = parent.getList(TAG_ENTRIES, CompoundTag.TAG_COMPOUND);
        List<TransferEntry> parsed = TransferEntry.loadAll(list, registries);

        int skipped = list.size() - parsed.size();
        for (TransferEntry entry : parsed) {
            if (entries.size() >= maxEntries || totalItems() >= maxItems) {
                skipped++;
                continue;
            }
            insertRaw(entry);
        }
        return skipped;
    }
}

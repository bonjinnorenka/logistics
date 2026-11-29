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

    /** Tags from a save that could not be read, kept verbatim so the next save does not erase them. */
    private static final String TAG_UNREADABLE = "unreadable";

    private final int maxEntries;
    private final long maxItems;
    private final List<TransferEntry> entries = new ArrayList<>();
    private final List<CompoundTag> unreadable = new ArrayList<>();
    private Runnable changeListener = () -> {};

    public GatewayTransferBuffer() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_ITEMS);
    }

    public GatewayTransferBuffer(int maxEntries, long maxItems) {
        if (maxEntries <= 0) throw new IllegalArgumentException("maxEntries must be positive");
        if (maxItems <= 0) throw new IllegalArgumentException("maxItems must be positive");
        this.maxEntries = maxEntries;
        this.maxItems = maxItems;
    }

    /**
     * Called after every mutation, so the owner can mark itself dirty.
     *
     * <p>The buffer cannot reach the block entity by itself, and a change that never reaches
     * {@code setChanged} is a change that is not saved — which shows up much later as items that
     * quietly revert after a restart.
     */
    public void onChange(Runnable listener) {
        this.changeListener = listener == null ? () -> {} : listener;
    }

    private void notifyChanged() {
        changeListener.run();
    }

    // ==================== Capacity ====================

    public long totalItems() {
        long total = 0;
        for (TransferEntry entry : entries) total += entry.count();
        return total;
    }

    /**
     * How much of {@code key} is already crossing from {@code here} to {@code destination}.
     *
     * <p>Used so an order is not reserved twice: goods in flight are already spoken for.
     */
    public long totalFor(GatewayPos here, GatewayPos destination, com.logistics.core.lib.storage.IItemKey key) {
        long total = 0;
        for (TransferEntry entry : entries) {
            if (!entry.owner().equals(here)) continue;
            if (!entry.destination().equals(destination)) continue;
            if (!entry.key().equals(key)) continue;
            total += entry.count();
        }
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

        if (accepted > 0) notifyChanged();
        return accepted;
    }

    /** Whether {@code holder} still owns the entry — checked before any item leaves for good. */
    public boolean isHeldBy(UUID localId, GatewayPos holder) {
        for (TransferEntry entry : entries) {
            if (entry.localId().equals(localId)) return entry.isOutboundFrom(holder);
        }
        return false;
    }

    /** How many entries are waiting at all, whichever end owns them. */
    public int outboundCount() {
        return entries.size();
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
     * Subtract {@code amount} from an entry held by {@code holder}, in place.
     *
     * <p>This is the only way items leave the buffer, and it is deliberately a partial decrement
     * rather than take-then-return. Taking the whole entry and handing the remainder back can lose
     * the remainder: the buffer may refuse it (full, or the entry cap reached), or its merge target
     * may have vanished, and the items are gone with nothing owning them. Decrementing in place has
     * no such window — the entry keeps its identity, its owner and its destination throughout, and
     * the count only ever falls by what the caller confirms actually moved.
     *
     * @param localId the entry to draw down
     * @param holder  the gateway drawing it down; must currently own the entry
     * @param amount  how many items actually left, as reported by the insert
     * @return how many were subtracted (0 when the entry is gone, not owned by {@code holder}, or
     *         {@code amount} is not positive); never more than the entry held
     */
    public int consume(UUID localId, GatewayPos holder, int amount) {
        if (amount <= 0) return 0;

        for (int i = 0; i < entries.size(); i++) {
            TransferEntry entry = entries.get(i);
            if (!entry.localId().equals(localId) || !entry.isOutboundFrom(holder)) continue;

            int taken = Math.min(amount, entry.count());
            int remaining = entry.count() - taken;
            if (remaining <= 0) {
                entries.remove(i);
            } else {
                // Same id, same owner, same destination: only the count moves.
                entries.set(i, new TransferEntry(
                        entry.localId(), entry.stack().copyWithCount(remaining), entry.owner(), entry.destination()));
            }
            notifyChanged();
            return taken;
        }
        return 0;
    }

    /**
     * Remove the entry entirely so the caller owns it outright.
     *
     * <p>Prefer {@link #consume} for delivery: this leaves the caller responsible for putting back
     * whatever does not fit. It is kept for callers that move whole entries (a break, a migration).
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
            notifyChanged();
            return Optional.of(entry);
        }
        return Optional.empty();
    }

    /**
     * Put a whole entry back under {@code newOwner} (re-homing during a break or a pair change).
     *
     * <p>Refused, and left with the caller, when there is no room. Unlike the delivery path this is
     * not used for partial results — {@link #consume} avoids the problem entirely there.
     *
     * @return {@code true} when the entry is back in the buffer
     */
    public boolean handOver(TransferEntry entry, GatewayPos newOwner) {
        if (entry.isEmpty()) return true;
        if (roomFor(entry.stack(), entry.destination()) < entry.count()) return false;
        insertRaw(entry.withOwner(newOwner));
        notifyChanged();
        return true;
    }

    /**
     * Add an entry exactly, bypassing the capacity checks.
     *
     * <p>For re-adding a remainder that was never removed from the world, such as an entry restored
     * from a save that did not fit. Such a call must never silently drop the stack.
     */
    public void forceInsert(TransferEntry entry) {
        if (entry.isEmpty()) return;
        insertRaw(entry);
        notifyChanged();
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
        if (out.isEmpty()) return out;
        entries.clear();
        notifyChanged();
        return out;
    }

    /** How many saved tags are being carried without being understood. */
    public int unreadableCount() {
        return unreadable.size();
    }

    // ==================== Internals ====================

    /**
     * Add an entry, merging into a waiting one when possible.
     *
     * <p>Callers have already established that {@link #roomFor} fits the whole entry, so this never
     * has to refuse part of it. When the stack does not fit its merge target, the remainder becomes
     * its own entry rather than being dropped.
     */
    private void insertRaw(TransferEntry entry) {
        Optional<TransferEntry> mergeTarget = findMergeTarget(entry.stack(), entry.destination());
        if (mergeTarget.isEmpty()) {
            entries.add(entry);
            return;
        }

        TransferEntry target = mergeTarget.get();
        int capacity = target.stack().getMaxStackSize();
        int merged = Math.min(capacity - target.count(), entry.count());
        entries.set(entries.indexOf(target), new TransferEntry(
                target.localId(), target.stack().copyWithCount(target.count() + merged),
                target.owner(), target.destination()));

        int leftover = entry.count() - merged;
        if (leftover > 0) {
            // Same id and owner: only what did not fit the target moves into its own slot.
            entries.add(new TransferEntry(entry.localId(), entry.stack().copyWithCount(leftover),
                    entry.owner(), entry.destination()));
        }
    }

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
        if (!unreadable.isEmpty()) {
            // Written back verbatim. A tag this build could not parse may be readable by a later one
            // (a newer item format, a mod removed and re-added), so dropping it on save would destroy
            // the player's items in a way nothing reports.
            ListTag preserved = new ListTag();
            for (CompoundTag tag : unreadable) preserved.add(tag.copy());
            parent.put(TAG_UNREADABLE, preserved);
        }
    }

    /**
     * Restore from NBT, replacing current contents.
     *
     * <p>Entries that do not fit, and entries whose tags cannot be read, are counted in the return
     * value and kept, so {@link #save} writes them straight back.
     *
     * @return the number of saved entries that could not be restored into the buffer
     */
    public int load(@Nullable CompoundTag parent, HolderLookup.Provider registries) {
        entries.clear();
        unreadable.clear();
        if (parent == null) return 0;

        ListTag carried = parent.getList(TAG_UNREADABLE, CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < carried.size(); i++) {
            if (carried.get(i) instanceof CompoundTag compound) unreadable.add(compound.copy());
        }

        int problems = 0;
        ListTag list = parent.getList(TAG_ENTRIES, CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof CompoundTag compound)) {
                problems++;
                continue;
            }
            TransferEntry entry = TransferEntry.load(compound, registries);
            if (entry == null || entries.size() >= maxEntries || totalItems() >= maxItems) {
                // Kept as unreadable rather than dropped: it is still real cargo, just more than this
                // buffer is configured to hold, and the next save must not erase it.
                unreadable.add(compound.copy());
                problems++;
                continue;
            }
            insertRaw(entry);
        }
        return problems;
    }
}

package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Items an edge has been handed for the central network, waiting to be carried to its hub.
 *
 * <p>This is deliberately a separate store from the transport buffer and from the received slots:
 * <ul>
 *   <li><b>Send queue</b> — produced locally, addressed at the hub, not yet accepted by it.</li>
 *   <li><b>Transport buffer</b> — owned by one end while it crosses.</li>
 *   <li><b>Received slots</b> — arrived from the partner and waiting for a pipe to take them.</li>
 * </ul>
 * Merging any two of these would make "did my item reach the hub yet" unanswerable, and would let a
 * returned item be mistaken for a freshly sent one.
 *
 * <p>The queue is unbounded in contents per entry but bounded in entries, and refuses rather than
 * evicts: the sink that feeds it is the upstream, and refusing is how backpressure reaches it.
 */
public final class EdgeSendQueue {

    public static final int DEFAULT_MAX_ENTRIES = 256;

    /** One stack waiting to be carried to the hub. */
    public record Entry(ItemStack stack) {
        public Entry {
            if (stack == null || stack.isEmpty()) throw new IllegalArgumentException("stack must not be empty");
        }

        public IItemKey key() {
            return com.logistics.core.lib.storage.ItemStorageLookup.of(stack);
        }
    }

    private static final String TAG_ENTRIES = "entries";
    private static final String TAG_UNREADABLE = "unreadable";

    private final int maxEntries;
    private final List<Entry> entries = new ArrayList<>();
    private final List<CompoundTag> unreadable = new ArrayList<>();
    private Runnable changeListener = () -> {};

    public EdgeSendQueue() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public EdgeSendQueue(int maxEntries) {
        if (maxEntries <= 0) throw new IllegalArgumentException("maxEntries must be positive");
        this.maxEntries = maxEntries;
    }

    public void onChange(Runnable listener) {
        this.changeListener = listener == null ? () -> {} : listener;
    }

    // ==================== Offer ====================

    /** Room for this stack right now, in items, without changing anything. */
    public long roomFor(ItemStack stack) {
        if (stack.isEmpty()) return 0;

        Entry merge = findMergeTarget(stack);
        if (merge != null) {
            return Math.max(0, merge.stack().getMaxStackSize() - merge.stack().getCount());
        }
        if (entries.size() >= maxEntries) return 0;
        return stack.getMaxStackSize();
    }

    public boolean isFull() {
        if (entries.size() >= maxEntries) return true;
        for (Entry entry : entries) {
            if (entry.stack().getCount() < entry.stack().getMaxStackSize()) return false;
        }
        return false;
    }

    /**
     * Accept up to {@code amount} for the hub.
     *
     * @return how many were accepted; 0 means the queue is full and the caller must keep the items
     */
    public long offer(ItemStack stack, int amount) {
        if (amount <= 0 || stack.isEmpty()) return 0;

        int remaining = amount;
        long accepted = 0;

        while (remaining > 0) {
            Entry merge = findMergeTarget(stack);
            if (merge == null) break;
            int room = merge.stack().getMaxStackSize() - merge.stack().getCount();
            int take = Math.min(remaining, room);
            if (take <= 0) break;
            entries.set(entries.indexOf(merge), new Entry(merge.stack().copyWithCount(merge.stack().getCount() + take)));
            remaining -= take;
            accepted += take;
        }

        while (remaining > 0 && entries.size() < maxEntries) {
            int take = Math.min(remaining, stack.getMaxStackSize());
            entries.add(new Entry(stack.copyWithCount(take)));
            remaining -= take;
            accepted += take;
        }

        if (accepted > 0) changeListener.run();
        return accepted;
    }

    // ==================== Take ====================

    /** The oldest waiting stack, or {@code null} when empty. */
    @Nullable
    public Entry peek() {
        return entries.isEmpty() ? null : entries.getFirst();
    }

    /**
     * Subtract from the head entry by {@code amount}, in place.
     *
     * <p>Same reasoning as the transport buffer: the caller has already handed the items to the hub,
     * so only that much comes off, and nothing has to be put back.
     */
    public int consumeHead(int amount) {
        if (amount <= 0 || entries.isEmpty()) return 0;
        Entry head = entries.getFirst();
        int taken = Math.min(amount, head.stack().getCount());
        int remaining = head.stack().getCount() - taken;
        if (remaining <= 0) {
            entries.removeFirst();
        } else {
            entries.set(0, new Entry(head.stack().copyWithCount(remaining)));
        }
        changeListener.run();
        return taken;
    }

    public int entryCount() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public long totalItems() {
        long total = 0;
        for (Entry entry : entries) total += entry.stack().getCount();
        return total;
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /** Remove everything, returning it so the caller can drop it. */
    public List<Entry> drainAll() {
        List<Entry> out = new ArrayList<>(entries);
        if (out.isEmpty()) return out;
        entries.clear();
        changeListener.run();
        return out;
    }

    public int unreadableCount() {
        return unreadable.size();
    }

    @Nullable
    private Entry findMergeTarget(ItemStack stack) {
        for (Entry entry : entries) {
            if (!ItemStack.isSameItemSameComponents(entry.stack(), stack)) continue;
            if (entry.stack().getCount() >= entry.stack().getMaxStackSize()) continue;
            return entry;
        }
        return null;
    }

    // ==================== NBT ====================

    public void save(CompoundTag parent, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Entry entry : entries) {
            CompoundTag tag = new CompoundTag();
            ItemStack.CODEC.encodeStart(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), entry.stack())
                    .result()
                    .ifPresent(encoded -> tag.put("stack", encoded));
            list.add(tag);
        }
        parent.put(TAG_ENTRIES, list);

        if (!unreadable.isEmpty()) {
            ListTag preserved = new ListTag();
            for (CompoundTag tag : unreadable) preserved.add(tag.copy());
            parent.put(TAG_UNREADABLE, preserved);
        }
    }

    /**
     * Restore, keeping unreadable tags so the next save does not erase them.
     *
     * @return how many saved entries could not be restored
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
            if (!(list.get(i) instanceof CompoundTag compound) || !compound.contains("stack")) {
                problems++;
                continue;
            }
            ItemStack stack = ItemStack.CODEC
                    .parse(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), compound.get("stack"))
                    .result()
                    .orElse(ItemStack.EMPTY);
            if (stack.isEmpty() || entries.size() >= maxEntries) {
                unreadable.add(compound.copy());
                problems++;
                continue;
            }
            entries.add(new Entry(stack));
        }
        return problems;
    }
}

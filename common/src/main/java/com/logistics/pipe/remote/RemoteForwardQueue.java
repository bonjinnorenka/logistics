package com.logistics.pipe.remote;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Edge-side register of promises made to the edge network by the remote proxy provider.
 *
 * <p>The key is the edge network's delivery/order id. A single edge order may be filled by several
 * hub-side sourcing attempts, but they all deliver identical goods into this FIFO allocation. The
 * entry survives restarts because the edge network has already promised these goods; forgetting it
 * would either duplicate or strand them.
 */
public final class RemoteForwardQueue {
    private static final String TAG_ENTRIES = "entries";
    private static final String TAG_ORDER = "order";
    private static final String TAG_ITEM = "item";
    private static final String TAG_REMAINING = "remaining";
    private static final String TAG_REQUESTER = "requester";
    private static final String TAG_ARRIVED = "arrived";

    public record Entry(UUID orderId, IItemKey item, long remaining, long arrived, BlockPos requester) {}

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    private Runnable changeListener = () -> {};

    public void onChange(Runnable listener) {
        changeListener = listener == null ? () -> {} : listener;
    }

    /** Add another promised amount to an edge-network order. Repeated dispatch portions aggregate. */
    public void add(UUID orderId, IItemKey item, long amount, BlockPos requester) {
        if (amount <= 0) return;
        Entry old = entries.get(orderId);
        if (old == null) {
            entries.put(orderId, new Entry(orderId, item, amount, 0, requester));
        } else if (old.item().equals(item) && old.requester().equals(requester)) {
            entries.put(orderId, new Entry(orderId, item, old.remaining() + amount, old.arrived(), requester));
        } else {
            throw new IllegalStateException("edge delivery id reused for a different item or requester");
        }
        changeListener.run();
    }

    /** Oldest open promise for this item, used because identical goods are fungible. */
    @Nullable
    public Entry firstFor(IItemKey item) {
        for (Entry entry : entries.values()) {
            if (entry.item().equals(item) && entry.remaining() > 0) return entry;
        }
        return null;
    }

    /** Outstanding amount for one order id, or zero when the promise is absent. */
    public long remainingFor(UUID orderId) {
        Entry entry = entries.get(orderId);
        return entry == null ? 0 : entry.remaining();
    }

    public long outstandingFor(IItemKey item) {
        long total = 0;
        for (Entry entry : entries.values()) {
            if (entry.item().equals(item)) total += entry.remaining();
        }
        return total;
    }

    /** Outstanding goods that have not yet physically arrived at the edge. */
    public long unarrivedOutstandingFor(IItemKey item) {
        long total = 0;
        for (Entry entry : entries.values()) {
            if (entry.item().equals(item)) total += Math.max(0, entry.remaining() - entry.arrived());
        }
        return total;
    }

    /** Goods physically held at the edge and already allocated to live promises. */
    public long arrivedFor(IItemKey item) {
        long total = 0;
        for (Entry entry : entries.values()) {
            if (entry.item().equals(item)) total += entry.arrived();
        }
        return total;
    }

    /**
     * Allocate physically arrived goods to open promises for {@code item}, oldest first.
     * Allocation is only bookkeeping: the stacks themselves stay in the edge's forwarding slots.
     */
    public void recordArrived(IItemKey item, long amount) {
        long left = amount;
        for (UUID id : new ArrayList<>(entries.keySet())) {
            if (left <= 0) break;
            Entry entry = entries.get(id);
            if (!entry.item().equals(item)) continue;
            long take = Math.min(left, Math.max(0, entry.remaining() - entry.arrived()));
            if (take <= 0) continue;
            entries.put(id, new Entry(id, entry.item(), entry.remaining(), entry.arrived() + take, entry.requester()));
            left -= take;
        }
        if (left != amount) changeListener.run();
    }

    /** Remove a promise whose owning network no longer tracks it. Physical goods become unassigned. */
    public void remove(UUID orderId) {
        if (entries.remove(orderId) != null) changeListener.run();
    }

    /** Mark goods as handed to the edge network. */
    public void consume(UUID orderId, long amount) {
        Entry old = entries.get(orderId);
        if (old == null || amount <= 0) return;
        long left = Math.max(0, old.remaining() - amount);
        if (left == 0) entries.remove(orderId);
        else entries.put(orderId, new Entry(orderId, old.item(), left, Math.max(0, old.arrived() - amount), old.requester()));
        changeListener.run();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries.values()));
    }

    public void save(CompoundTag parent, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Entry entry : entries.values()) {
            CompoundTag tag = new CompoundTag();
            tag.putString(TAG_ORDER, entry.orderId().toString());
            ItemStack.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), entry.item().toStack(1))
                    .result()
                    .ifPresent(encoded -> tag.put(TAG_ITEM, encoded));
            tag.putLong(TAG_REMAINING, entry.remaining());
            tag.putLong(TAG_ARRIVED, entry.arrived());
            tag.putLong(TAG_REQUESTER, entry.requester().asLong());
            list.add(tag);
        }
        parent.put(TAG_ENTRIES, list);
    }

    public int load(CompoundTag parent, HolderLookup.Provider registries) {
        entries.clear();
        int skipped = 0;
        for (int i = 0; i < parent.getList(TAG_ENTRIES, CompoundTag.TAG_COMPOUND).size(); i++) {
            CompoundTag tag = parent.getList(TAG_ENTRIES, CompoundTag.TAG_COMPOUND).getCompound(i);
            try {
                UUID orderId = UUID.fromString(tag.getString(TAG_ORDER));
                ItemStack stack = ItemStack.CODEC.parse(
                        registries.createSerializationContext(NbtOps.INSTANCE), tag.get(TAG_ITEM))
                        .result().orElse(ItemStack.EMPTY);
                if (stack.isEmpty()) {
                    skipped++;
                    continue;
                }
                entries.put(orderId, new Entry(orderId, ItemStorageLookup.of(stack),
                        tag.getLong(TAG_REMAINING), tag.getLong(TAG_ARRIVED), BlockPos.of(tag.getLong(TAG_REQUESTER))));
            } catch (IllegalArgumentException e) {
                skipped++;
            }
        }
        return skipped;
    }
}

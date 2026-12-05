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

    public record Entry(UUID orderId, IItemKey item, long remaining, BlockPos requester) {}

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
            entries.put(orderId, new Entry(orderId, item, amount, requester));
        } else if (old.item().equals(item) && old.requester().equals(requester)) {
            entries.put(orderId, new Entry(orderId, item, old.remaining() + amount, requester));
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

    public long outstandingFor(IItemKey item) {
        long total = 0;
        for (Entry entry : entries.values()) {
            if (entry.item().equals(item)) total += entry.remaining();
        }
        return total;
    }

    /** Mark goods as handed to the edge network. */
    public void consume(UUID orderId, long amount) {
        Entry old = entries.get(orderId);
        if (old == null || amount <= 0) return;
        long left = Math.max(0, old.remaining() - amount);
        if (left == 0) entries.remove(orderId);
        else entries.put(orderId, new Entry(orderId, old.item(), left, old.requester()));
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
                        tag.getLong(TAG_REMAINING), BlockPos.of(tag.getLong(TAG_REQUESTER))));
            } catch (IllegalArgumentException e) {
                skipped++;
            }
        }
        return skipped;
    }
}

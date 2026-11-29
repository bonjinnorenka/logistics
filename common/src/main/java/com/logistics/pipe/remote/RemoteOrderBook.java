package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/**
 * The hub's register of remote orders, keyed by the edge's request id.
 *
 * <h2>What counts as a duplicate</h2>
 * Only the same {@code requestId} sent twice. Two separate requests for ten diamonds are two orders
 * — a player may genuinely want twenty — so item and amount are never used as identity. This is the
 * opposite of the local Requester's "already ordered this much" heuristic, which is safe there
 * because it is one player behind one pipe, and wrong here because several branches share one hub.
 *
 * <p>An entry is kept after completion only long enough to answer "did my request go through", then
 * pruned by {@link #pruneCompleted(int)} so a long-lived hub does not accumulate history.
 */
public final class RemoteOrderBook {

    /** Completed orders remembered, so a retried request gets its answer rather than a new order. */
    public static final int DEFAULT_HISTORY = 64;

    private static final String TAG_ORDERS = "orders";

    private final Map<UUID, RemoteOrder> orders = new LinkedHashMap<>();
    private final Map<UUID, Long> completedAt = new LinkedHashMap<>();
    private Runnable changeListener = () -> {};

    public void onChange(Runnable listener) {
        this.changeListener = listener == null ? () -> {} : listener;
    }

    /**
     * Record a new request, or return the existing one for a repeated request id.
     *
     * @return the order now associated with {@code requestId}; the caller must check
     *         {@link RemoteOrder#state()} to decide whether it needs placing
     */
    public RemoteOrder submitOrGet(UUID requestId, IItemKey item, long requested) {
        RemoteOrder existing = orders.get(requestId);
        if (existing != null) return existing;

        RemoteOrder created = new RemoteOrder(requestId, item, requested, RemoteOrder.State.PLACED, 0, 0, null);
        orders.put(requestId, created);
        changeListener.run();
        return created;
    }

    public RemoteOrder put(RemoteOrder order) {
        orders.put(order.requestId(), order);
        if (!order.isOpen()) completedAt.put(order.requestId(), 0L);
        changeListener.run();
        return order;
    }

    public RemoteOrder get(UUID requestId) {
        return orders.get(requestId);
    }

    /** Every open order, oldest first — the hub's work list. */
    public List<RemoteOrder> open() {
        List<RemoteOrder> out = new ArrayList<>();
        for (RemoteOrder order : orders.values()) {
            if (order.isOpen()) out.add(order);
        }
        return Collections.unmodifiableList(out);
    }

    public List<RemoteOrder> all() {
        return Collections.unmodifiableList(new ArrayList<>(orders.values()));
    }

    public boolean isEmpty() {
        return orders.isEmpty();
    }

    /** How much of {@code item} is still owed across every open order. */
    public long outstandingFor(IItemKey item) {
        long total = 0;
        for (RemoteOrder order : orders.values()) {
            if (!order.isOpen()) continue;
            if (order.item().equals(item)) total += order.outstanding();
        }
        return total;
    }

    /**
     * Record goods that reached the hub for {@code item}, oldest order first.
     *
     * <p>Advances {@code receivedAtHub} only. The goods are at the centre; the branch does not have
     * them yet, so no order is completed here.
     *
     * @return how much was recorded (never more than is owed at the hub)
     */
    public long recordArrivedAtHub(IItemKey item, long amount) {
        long remaining = amount;
        long recorded = 0;
        for (UUID id : new ArrayList<>(orders.keySet())) {
            if (remaining <= 0) break;
            RemoteOrder order = orders.get(id);
            if (order == null || !order.isOpen() || !order.item().equals(item)) continue;

            long take = Math.min(remaining, order.outstandingAtHub());
            if (take <= 0) continue;
            RemoteOrder updated = order.withReceivedAtHub(take);
            orders.put(id, updated);
            if (!updated.isOpen()) completedAt.put(id, 0L);
            remaining -= take;
            recorded += take;
        }
        if (recorded > 0) changeListener.run();
        return recorded;
    }

    /**
     * Record goods the edge accepted for {@code item}, oldest order first.
     *
     * <p>The only path to {@code ARRIVED_AT_EDGE}: an order is complete when the branch holds the
     * goods, never when the hub merely has them queued.
     *
     * @return how much was recorded
     */
    public long recordDeliveredToEdge(IItemKey item, long amount) {
        long remaining = amount;
        long recorded = 0;
        for (UUID id : new ArrayList<>(orders.keySet())) {
            if (remaining <= 0) break;
            RemoteOrder order = orders.get(id);
            if (order == null || !order.isOpen() || !order.item().equals(item)) continue;

            long take = Math.min(remaining, order.outstandingToEdge());
            if (take <= 0) continue;
            RemoteOrder updated = order.withDeliveredToEdge(take);
            orders.put(id, updated);
            if (!updated.isOpen()) completedAt.put(id, 0L);
            remaining -= take;
            recorded += take;
        }
        if (recorded > 0) changeListener.run();
        return recorded;
    }

    /** How much of {@code item} is owed to the branch, across open orders. */
    public long outstandingToEdgeFor(IItemKey item) {
        long total = 0;
        for (RemoteOrder order : orders.values()) {
            if (order.isOpen() && order.item().equals(item)) total += order.outstandingToEdge();
        }
        return total;
    }

    /** How much of {@code item} is still owed by the central network to the hub. */
    public long outstandingAtHubFor(IItemKey item) {
        long total = 0;
        for (RemoteOrder order : orders.values()) {
            if (order.isOpen() && order.item().equals(item)) total += order.outstandingAtHub();
        }
        return total;
    }

    /** Whether any order is still waiting on delivery, which makes a pair change unsafe. */
    public boolean hasPendingWork() {
        for (RemoteOrder order : orders.values()) {
            if (order.isOpen()) return true;
        }
        return false;
    }

    /**
     * Drop the oldest finished orders once more than {@code keep} have completed.
     *
     * <p>Open orders are never pruned: they are still owed goods. Finished ones are kept long enough
     * that a retried request still gets "already handled" rather than a fresh order, which is why
     * pruning is bounded rather than immediate.
     */
    public void pruneCompleted(int keep) {
        while (completedAt.size() > keep) {
            UUID oldest = completedAt.keySet().iterator().next();
            completedAt.remove(oldest);
            RemoteOrder order = orders.get(oldest);
            if (order == null || order.isOpen()) continue;
            orders.remove(oldest);
        }
    }

    // ==================== NBT ====================

    public void save(CompoundTag parent, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (RemoteOrder order : orders.values()) {
            list.add(order.save(registries));
        }
        parent.put(TAG_ORDERS, list);
    }

    /**
     * @return how many saved orders could not be restored
     */
    public int load(CompoundTag parent, HolderLookup.Provider registries) {
        orders.clear();
        completedAt.clear();
        if (parent == null || !parent.contains(TAG_ORDERS)) return 0;

        ListTag list = parent.getList(TAG_ORDERS, CompoundTag.TAG_COMPOUND);
        int problems = 0;
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof CompoundTag tag)) {
                problems++;
                continue;
            }
            RemoteOrder order = RemoteOrder.load(tag, registries);
            if (order == null) {
                problems++;
                continue;
            }
            orders.put(order.requestId(), order);
        }
        return problems;
    }
}

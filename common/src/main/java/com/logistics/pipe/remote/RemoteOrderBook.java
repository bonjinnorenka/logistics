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
    private static final String TAG_HISTORY = "history";
    private static final String TAG_REQUEST = "request";
    private static final String TAG_COMPLETED_AT = "completedAt";

    private final Map<UUID, RemoteOrder> orders = new LinkedHashMap<>();
    private final Map<UUID, Long> completedAt = new LinkedHashMap<>();
    private Runnable changeListener = () -> {};
    /** Where "when did this finish" numbers come from; {@code 0} keeps tests free of a level. */
    private java.util.function.LongSupplier clock = () -> 0L;

    /** Keep completion timestamps meaningful when the book lives inside a block entity. */
    public void setClock(java.util.function.LongSupplier clock) {
        this.clock = clock == null ? () -> 0L : clock;
    }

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
        if (!order.isOpen()) completedAt.putIfAbsent(order.requestId(), clock.getAsLong());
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
            if (!updated.isOpen()) completedAt.putIfAbsent(id, clock.getAsLong());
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
            if (!updated.isOpen()) completedAt.putIfAbsent(id, clock.getAsLong());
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
        pruneCompleted(keep, id -> false);
    }

    /**
     * Drop the oldest finished orders once more than {@code keep} have completed, sparing any the
     * caller still needs.
     *
     * <p>An edge holds the id of the order it is waiting for; pruning that id would turn a live
     * order into "unknown", which is exactly the state the player then has to clear by hand. The
     * predicate is how the hub says "these are still referenced here".
     */
    public void pruneCompleted(int keep, java.util.function.Predicate<UUID> referenced) {
        if (completedAt.size() <= keep) return;
        java.util.Iterator<Map.Entry<UUID, Long>> it = completedAt.entrySet().iterator();
        while (completedAt.size() > keep && it.hasNext()) {
            UUID oldest = it.next().getKey();
            if (referenced.test(oldest)) continue;
            RemoteOrder order = orders.get(oldest);
            if (order != null && order.isOpen()) continue;
            it.remove();
            orders.remove(oldest);
        }
    }

    /** When an order finished, or {@code -1} while it is still open. */
    public long completedAt(UUID requestId) {
        Long at = completedAt.get(requestId);
        return at == null ? -1L : at;
    }

    /** How many finished orders are remembered. */
    public int historySize() {
        return completedAt.size();
    }

    // ==================== NBT ====================

    public void save(CompoundTag parent, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (RemoteOrder order : orders.values()) {
            list.add(order.save(registries));
        }
        parent.put(TAG_ORDERS, list);

        // The history index has to travel with the orders: restoring the orders without it would
        // make every finished order look like it had just completed, and pruning would then keep
        // the wrong ones.
        ListTag history = new ListTag();
        for (Map.Entry<UUID, Long> entry : completedAt.entrySet()) {
            CompoundTag tag = new CompoundTag();
            tag.putString(TAG_REQUEST, entry.getKey().toString());
            tag.putLong(TAG_COMPLETED_AT, entry.getValue());
            history.add(tag);
        }
        parent.put(TAG_HISTORY, history);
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
            if (!order.isOpen()) completedAt.putIfAbsent(order.requestId(), 0L);
        }

        if (parent.contains(TAG_HISTORY)) {
            ListTag history = parent.getList(TAG_HISTORY, CompoundTag.TAG_COMPOUND);
            for (int i = 0; i < history.size(); i++) {
                if (!(history.get(i) instanceof CompoundTag tag)) {
                    problems++;
                    continue;
                }
                UUID id;
                try {
                    id = UUID.fromString(tag.getString(TAG_REQUEST));
                } catch (IllegalArgumentException malformed) {
                    problems++;
                    continue;
                }
                // Only a finished order belongs in the index; a stale entry for an open order
                // would make it look prunable.
                RemoteOrder order = orders.get(id);
                if (order != null && !order.isOpen()) {
                    completedAt.put(id, tag.getLong(TAG_COMPLETED_AT));
                }
            }
        }
        return problems;
    }
}

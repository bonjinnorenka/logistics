package com.logistics.pipe.network;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Tracks soft and hard reservations against provider supply.
 *
 * <p>Replaces the implicit {@code SupplyEntry.available} decrement pattern with an explicit
 * reservation lifecycle: {@code RESERVED → IN_TRANSIT → DELIVERED} (or {@code INVALIDATED}).
 *
 * <p>Effective availability for a provider/item pair is:
 * <pre>  raw - sum(amount of active reservations for (provider, item))</pre>
 *
 * <p>Invariant: only <em>active</em> reservations are stored. A reservation that reaches a
 * terminal state is dropped, so the map does not accumulate dead entries that every
 * availability scan would then have to walk.
 *
 * <p>Zero Minecraft API coupling — 100% testable with pure Java.
 */
public class ReservationManager {

    // Primary index: reservationId → reservation
    private final Map<ReservationId, ItemReservation> byId = new LinkedHashMap<>();

    // ===== Reservation Lifecycle =====

    /**
     * Create a new reservation against a specific provider.
     *
     * @param orderId   the order this reservation backs
     * @param provider  provider pipe holding the stock
     * @param requester requester pipe that placed the order
     * @param item      item being reserved
     * @param amount    amount to reserve
     * @param hard      true = committed; false = can be bumped by higher-priority orders
     * @return a new {@link ReservationId} for this reservation
     */
    public ReservationId reserve(UUID orderId, BlockPos provider, BlockPos requester,
                                 IItemKey item, long amount, boolean hard) {
        ReservationId id = ReservationId.random();
        byId.put(id, new ItemReservation(id, orderId, provider, requester, item, amount, hard,
                AllocationState.RESERVED));
        return id;
    }

    /**
     * Transition a reservation to a new state by its ID.
     * No-op if the reservation does not exist. A transition into a terminal state
     * ({@code DELIVERED}/{@code INVALIDATED}) drops the reservation instead of storing it.
     */
    public void transition(ReservationId id, AllocationState newState) {
        if (!newState.isActive()) {
            byId.remove(id);
            return;
        }
        ItemReservation res = byId.get(id);
        if (res != null) res.state = newState;
    }

    /**
     * Transition every active reservation associated with an order to a new state.
     * An order filled by several partial dispatches is backed by one reservation per dispatch,
     * so transitioning only the first would strand the rest in {@code RESERVED} — a state
     * delivery acknowledgements never release — while their stock stays invisible forever.
     */
    public void transitionByOrder(UUID orderId, AllocationState newState) {
        for (var it = byId.values().iterator(); it.hasNext(); ) {
            ItemReservation res = it.next();
            if (!res.orderId.equals(orderId) || !res.state.isActive()) continue;
            if (newState.isActive()) {
                res.state = newState;
            } else {
                it.remove();
            }
        }
    }

    /**
     * Release (remove) a reservation entirely.
     * Use for cancellation — the reservation leaves no trace.
     */
    public void release(ReservationId id) {
        byId.remove(id);
    }

    /**
     * Release all reservations associated with an order (e.g. order cancelled).
     */
    public void releaseByOrder(UUID orderId) {
        byId.values().removeIf(r -> r.orderId.equals(orderId));
    }

    /** Release only not-yet-shipped reservations; in-flight cargo remains accounted for. */
    public void releaseReservedByOrder(UUID orderId) {
        byId.values().removeIf(r -> r.orderId.equals(orderId) && r.state == AllocationState.RESERVED);
    }

    /**
     * Invalidate a reservation that can no longer be fulfilled.
     * {@link AllocationState#INVALIDATED} is terminal, so the reservation is dropped rather
     * than kept as a dead entry: it stops counting against effective availability and stops
     * being walked by every subsequent availability scan.
     */
    public void invalidate(ReservationId id) {
        byId.remove(id);
    }

    /**
     * Invalidate all active reservations for a provider that became unavailable.
     * Called when a provider returned 0 items during dispatch.
     */
    public void invalidateByProvider(BlockPos provider) {
        byId.values().removeIf(r -> r.provider.equals(provider) && r.state.isActive());
    }

    /**
     * Mark reservations superseded by a fresh provider scan. That scan is already net of the
     * unextracted dispatch queue, and extracted cargo is no longer in the chest, so it must not be
     * subtracted again. The reservation itself remains until delivery/failure resolves it.
     */
    public void markSupersededByNetScan(BlockPos provider) {
        for (ItemReservation reservation : byId.values()) {
            if (reservation.provider.equals(provider) && reservation.state.isActive()) {
                reservation.supersededByNetScan = true;
            }
        }
    }

    /**
     * Release {@code amount} units of the in-flight reservation backing {@code orderId},
     * oldest reservations first so per-provider remainder tracks the physical pipeline order.
     *
     * <p>Called when part of a shipment is resolved — delivered or lost. The reservation shrinks
     * by exactly that much and is removed only at zero, so the undelivered remainder of a partial
     * delivery stays committed against the provider.
     */
    public void releaseInFlight(UUID orderId, IItemKey item, long amount) {
        releaseInFlight(res -> res.orderId.equals(orderId) && res.item.equals(item), amount);
    }

    /**
     * Release {@code amount} units in flight to {@code requester}, for a delivery that carries no
     * order id and so can only be matched on where it arrived.
     */
    public void releaseInFlight(BlockPos requester, IItemKey item, long amount) {
        releaseInFlight(res -> res.requester.equals(requester) && res.item.equals(item), amount);
    }

    private void releaseInFlight(Predicate<ItemReservation> match, long amount) {
        if (amount <= 0) return;
        long remaining = amount;
        for (var it = byId.entrySet().iterator(); it.hasNext() && remaining > 0; ) {
            ItemReservation res = it.next().getValue();
            if (res.state != AllocationState.IN_TRANSIT || !match.test(res)) continue;
            if (res.amount > remaining) {
                res.amount -= remaining;
                return;
            }
            remaining -= res.amount;
            it.remove();
        }
    }

    // ===== Availability Query =====

    /**
     * Compute effective available stock for a provider/item pair.
     * Deducts the sum of all active reservations from the raw registered amount.
     *
     * @param provider provider pipe position
     * @param item     item variant to query
     * @param raw      raw registered supply amount (from {@code SupplyEntry.available})
     * @return max(0, raw − sum of active reservations)
     */
    public long effectiveAvailable(BlockPos provider, IItemKey item, long raw) {
        long reserved = 0;
        for (ItemReservation res : byId.values()) {
            if (res.provider.equals(provider) && res.item.equals(item) && res.state.isActive()
                    && !res.supersededByNetScan) {
                reserved += res.amount;
            }
        }
        return Math.max(0L, raw - reserved);
    }

    // ===== Query =====

    /** Active reserved amount backing one order, across every provider. */
    public long amountForOrder(UUID orderId) {
        long total = 0;
        for (ItemReservation res : byId.values()) {
            if (res.orderId.equals(orderId) && res.state.isActive()) total += res.amount;
        }
        return total;
    }

    /** Total active reservation amount for one exact item key; diagnostics and conservation tests use this. */
    public long activeAmountFor(IItemKey item) {
        long total = 0;
        for (ItemReservation res : byId.values()) {
            if (res.item.equals(item) && res.state.isActive()) total += res.amount;
        }
        return total;
    }

    /** Active reserved amounts backing one order, indexed by provider in one pass. */
    public Map<BlockPos, Long> activeAmountsByProviderForOrder(UUID orderId) {
        Map<BlockPos, Long> totals = new HashMap<>();
        for (ItemReservation res : byId.values()) {
            if (res.orderId.equals(orderId) && res.state.isActive()) {
                totals.merge(res.provider, res.amount, Long::sum);
            }
        }
        return totals;
    }

    /** Provider positions backing one order, in first-seen order. */
    public List<BlockPos> providersForOrder(UUID orderId) {
        List<BlockPos> result = new ArrayList<>();
        for (ItemReservation res : byId.values()) {
            if (res.orderId.equals(orderId) && res.state.isActive() && !result.contains(res.provider)) {
                result.add(res.provider);
            }
        }
        return result;
    }

    /**
     * Return all reservations (in any state) for a given provider, for diagnostics.
     */
    public List<ItemReservation> getReservations(BlockPos provider) {
        List<ItemReservation> result = new ArrayList<>();
        for (ItemReservation res : byId.values()) {
            if (res.provider.equals(provider)) result.add(res);
        }
        return result;
    }

    /**
     * Move active reservations for an order into another manager when a network split moves that
     * order. Reservations backed by a provider outside the surviving component are dropped: their
     * provider will re-publish only its actual remaining stock, and keeping the cross-component
     * reservation would hide nothing there while permanently binding the moved order.
     */
    public void transferByOrder(UUID orderId, ReservationManager target, java.util.Set<BlockPos> component) {
        for (var it = byId.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            ItemReservation res = entry.getValue();
            if (!res.orderId.equals(orderId)) continue;
            it.remove();
            if (component.contains(res.provider)) {
                target.byId.put(entry.getKey(), res);
            }
        }
    }

    // ===== Merge =====

    /**
     * Absorb all reservations from another manager (used when two networks join).
     * Both sides hold only active reservations, so no dead entries cross over.
     */
    public void merge(ReservationManager other) {
        byId.putAll(other.byId);
    }
}

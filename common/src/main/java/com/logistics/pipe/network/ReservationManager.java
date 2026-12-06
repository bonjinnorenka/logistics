package com.logistics.pipe.network;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Tracks soft and hard reservations against provider supply.
 *
 * <p>Replaces the implicit {@code SupplyEntry.available} decrement pattern with an explicit
 * reservation lifecycle: {@code RESERVED → EXTRACTING → IN_TRANSIT → DELIVERED} (or
 * {@code INVALIDATED}). A reservation's unresolved amount is split into an unextracted portion,
 * which still holds provider stock, and an in-transit portion, which does not.
 *
 * <p>Effective availability for a provider/item pair is:
 * <pre>  raw - sum(unextracted amount of active reservations for (provider, item))</pre>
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
        return reserve(orderId, provider, requester, item, amount, hard, Set.of());
    }

    /** Create a reservation whose physical extraction must avoid particular source inventories. */
    public ReservationId reserve(UUID orderId, BlockPos provider, BlockPos requester,
                                 IItemKey item, long amount, boolean hard,
                                 Set<BlockPos> forbiddenSourceInventories) {
        ReservationId id = ReservationId.random();
        byId.put(id, new ItemReservation(id, orderId, provider, requester, item, amount, hard,
                AllocationState.RESERVED, forbiddenSourceInventories));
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
        if (res == null) return;
        res.state = newState;
        if (newState == AllocationState.IN_TRANSIT) {
            res.inTransitAmount = res.amount;
        }
    }

    /**
     * Transition the reservation associated with an order to a new state.
     * Affects the first active reservation found for the given order.
     */
    public void transitionByOrder(UUID orderId, AllocationState newState) {
        for (var it = byId.values().iterator(); it.hasNext(); ) {
            ItemReservation res = it.next();
            if (!res.orderId.equals(orderId) || !res.state.isActive()) continue;
            if (!newState.isActive()) {
                it.remove();
            } else {
                res.state = newState;
                if (newState == AllocationState.IN_TRANSIT) {
                    res.inTransitAmount = res.amount;
                }
            }
            return;
        }
    }

    /**
     * Mark up to {@code amount} of a reservation's unextracted portion as physically extracted.
     * The extracted portion remains tracked as in-flight until delivery or failure, but stops
     * counting against provider stock immediately.
     *
     * @return the amount actually moved to in-transit
     */
    public long markExtracted(BlockPos provider, UUID orderId, IItemKey item, long amount) {
        if (amount <= 0) return 0;
        long remaining = amount;
        for (ItemReservation res : byId.values()) {
            if (remaining <= 0) break;
            if (!matches(res, provider, orderId, item)) continue;
            long take = Math.min(remaining, res.unextractedAmount());
            if (take <= 0) continue;
            res.inTransitAmount += take;
            remaining -= take;
            refreshState(res);
        }
        return amount - remaining;
    }

    /**
     * Release up to {@code amount} of the unextracted portion without moving it in-flight.
     * Used when extraction itself fails or a queued dispatch is invalidated before extraction.
     *
     * @return the unextracted amount actually released
     */
    public long releaseUnextracted(BlockPos provider, UUID orderId, IItemKey item, long amount) {
        if (amount <= 0) return 0;
        long remaining = amount;
        for (var it = byId.values().iterator(); it.hasNext() && remaining > 0; ) {
            ItemReservation res = it.next();
            if (!matches(res, provider, orderId, item)) continue;
            long take = Math.min(remaining, res.unextractedAmount());
            if (take <= 0) continue;
            res.amount -= take;
            remaining -= take;
            if (res.amount == 0) {
                it.remove();
            } else {
                refreshState(res);
            }
        }
        return amount - remaining;
    }

    /**
     * Release up to {@code amount} of one reservation's unextracted portion. Unlike the
     * provider/order/item variant, this cannot consume an earlier reservation made by another
     * dispatch attempt to the same provider for the same order.
     *
     * @return the unextracted amount actually released
     */
    public long releaseUnextracted(ReservationId id, long amount) {
        if (amount <= 0) return 0;
        ItemReservation res = byId.get(id);
        if (res == null) return 0;
        long released = Math.min(amount, res.unextractedAmount());
        if (released <= 0) return 0;
        res.amount -= released;
        if (res.amount == 0) {
            byId.remove(id);
        } else {
            refreshState(res);
        }
        return released;
    }

    private static boolean matches(ItemReservation res, BlockPos provider, UUID orderId, IItemKey item) {
        return res.provider.equals(provider) && res.orderId.equals(orderId) && res.item.equals(item);
    }

    private static void refreshState(ItemReservation res) {
        if (res.unextractedAmount() == 0) {
            res.state = AllocationState.IN_TRANSIT;
        } else if (res.inTransitAmount > 0 || res.state != AllocationState.RESERVED) {
            res.state = AllocationState.EXTRACTING;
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
     * Release {@code amount} units of the in-flight reservation backing {@code orderId}.
     *
     * <p>Called when part of a shipment is resolved — delivered or lost. The reservation shrinks
     * by exactly that much and is removed only when neither an extracted nor an unextracted
     * portion remains.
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
        for (var it = byId.values().iterator(); it.hasNext() && remaining > 0; ) {
            ItemReservation res = it.next();
            if (!match.test(res)) continue;
            long take = Math.min(remaining, res.inTransitAmount);
            if (take <= 0) continue;
            res.inTransitAmount -= take;
            res.amount -= take;
            remaining -= take;
            if (res.amount == 0) {
                it.remove();
            } else {
                refreshState(res);
            }
        }
    }

    // ===== Availability Query =====

    /**
     * Compute effective available stock for a provider/item pair.
     * Deducts only unextracted reservation amounts from the raw registered amount: once items
     * physically leave the inventory they no longer hold provider stock even though they remain
     * tracked in flight for delivery accounting.
     *
     * @param provider provider pipe position
     * @param item     item variant to query
     * @param raw      raw registered supply amount (from {@code SupplyEntry.available})
     * @return max(0, raw − sum of unextracted active reservations)
     */
    public long effectiveAvailable(BlockPos provider, IItemKey item, long raw) {
        long reserved = 0;
        for (ItemReservation res : byId.values()) {
            if (res.provider.equals(provider) && res.item.equals(item) && res.state.isActive()) {
                reserved += res.unextractedAmount();
            }
        }
        return Math.max(0L, raw - reserved);
    }

    /**
     * In-flight amount tracked for an order, or {@code -1} when the order has no active
     * provider reservation at all. The sentinel distinguishes provider-backed dispatches from
     * stray/legacy deliveries that were already physical before the order book learned about them.
     */
    public long inTransitAmountForOrder(UUID orderId, IItemKey item) {
        long amount = 0;
        boolean found = false;
        for (ItemReservation res : byId.values()) {
            if (!res.orderId.equals(orderId) || !res.item.equals(item) || !res.state.isActive()) continue;
            found = true;
            amount += res.inTransitAmount;
        }
        return found ? amount : -1;
    }

    /** Number of active reservations currently retained. */
    int activeReservationCount() {
        return byId.size();
    }

    /** Whether this exact reservation is still active. */
    boolean hasReservation(ReservationId id) {
        return byId.containsKey(id);
    }

    /** Whether an order still holds unextracted provider stock. */
    public boolean hasActiveReservationForOrder(UUID orderId) {
        for (ItemReservation res : byId.values()) {
            if (res.orderId.equals(orderId) && res.state.isActive() && res.unextractedAmount() > 0) return true;
        }
        return false;
    }

    /** Active reservations for one provider/item in creation order. */
    public List<ItemReservation> getActiveReservations(BlockPos provider, IItemKey item) {
        List<ItemReservation> result = new ArrayList<>();
        for (ItemReservation res : byId.values()) {
            if (res.provider.equals(provider) && res.item.equals(item) && res.state.isActive()) {
                result.add(res);
            }
        }
        return result;
    }

    // ===== Query =====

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

    // ===== Merge =====

    /**
     * Absorb all reservations from another manager (used when two networks join).
     * Both sides hold only active reservations, so no dead entries cross over.
     */
    public void merge(ReservationManager other) {
        byId.putAll(other.byId);
    }
}

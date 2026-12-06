package com.logistics.pipe.network;

import com.logistics.LogisticsMod;
import com.logistics.core.lib.network.*;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Predicate;

/**
 * Core network dispatch logic. Replaces RequestMatcher.
 *
 * <p>Manages a supply table (what providers have), a standing order queue (what requesters want),
 * and per-requester ordered-amount tracking (how much is already on the way).
 *
 * <p>Dispatch is synchronous: the network calls {@link #nextDispatchable()} each tick,
 * then calls the provider's {@code onDispatch()} directly via {@link com.logistics.core.lib.network.IWorldView IWorldView}.
 * Supply is immediately updated after extraction so subsequent orders in the same tick see accurate stock.
 *
 * <p>Before dispatching to a dynamic provider (crafter, etc.), a dry-run ingredient-chain check
 * validates that all required raw materials are actually available. The check uses a shared
 * "claimed" scratch-pad so that sibling branches that need the same ingredient see the combined
 * deduction. Orders whose chain cannot be satisfied are cancelled and the failure listener is
 * notified.
 *
 * <p>Zero Minecraft API coupling — 100% testable with pure Java.
 */
public class NetworkController implements PlanningView {

    /** Mutable supply entry for a single provider position. */
    private static class SupplyEntry {
        final BlockPos pos;
        long available;
        final int priority;
        final Map<BlockPos, Long> sourceInventoryAmounts;

        SupplyEntry(BlockPos pos, long available, int priority, Map<BlockPos, Long> sourceInventoryAmounts) {
            this.pos = pos;
            this.available = available;
            this.priority = priority;
            this.sourceInventoryAmounts = Collections.unmodifiableMap(new LinkedHashMap<>(sourceInventoryAmounts));
        }

        SupplyEntry copy() {
            return new SupplyEntry(pos, available, priority, sourceInventoryAmounts);
        }
    }

    /**
     * Command returned by {@link #nextDispatchable()} describing what the network wants dispatched.
     * {@code stockBacked} identifies provider inventory whose acceptance is only a promise until
     * extraction. Dynamic producers likewise become physical only when they report output, while
     * stray items are already physical when claimed. Stock-backed commands carry the exact
     * {@link ReservationId} created for that attempt, so retry/failure cleanup cannot consume an
     * earlier reservation to the same provider for the same order.
     */
    public record DispatchCommand(
            UUID orderId,
            BlockPos provider,
            BlockPos requester,
            IItemKey item,
            long amount,
            Set<BlockPos> forbiddenSourceInventories,
            boolean stockBacked,
            @Nullable ReservationId reservationId) {
        public DispatchCommand {
            forbiddenSourceInventories = forbiddenSourceInventories == null ? Set.of() : Set.copyOf(forbiddenSourceInventories);
            if (stockBacked && reservationId == null) {
                throw new IllegalArgumentException("stock-backed dispatch commands require a reservation id");
            }
        }
    }

    /**
     * Accounting for one accepted dispatch route within an order. {@code accepted} is the amount
     * still assigned to this route before extraction failure or invalidation, {@code extracted} is
     * the portion that has become physical pipe cargo, and {@code resolvedPhysical} is the portion
     * of that cargo settled by delivery or delivery failure. Delivery allocation never changes
     * {@code accepted - extracted}, so unextracted provider stock remains independent of arrival order.
     */
    private static final class DispatchPart {
        final BlockPos provider; // null for stray items that were already physical when claimed
        final boolean stockBacked;
        long accepted;
        long extracted;
        long resolvedPhysical;

        DispatchPart(BlockPos provider, boolean stockBacked, long accepted) {
            this.provider = provider;
            this.stockBacked = stockBacked;
            this.accepted = accepted;
            this.extracted = !stockBacked && provider == null ? accepted : 0;
        }

        long unextracted() {
            return Math.max(0, accepted - extracted);
        }

        long physical() {
            return Math.max(0, extracted - resolvedPhysical);
        }

        boolean settled() {
            return accepted <= resolvedPhysical;
        }
    }

    /**
     * Listener notified when an order is cancelled because its ingredient chain cannot be
     * satisfied. Called synchronously inside {@link #nextDispatchable()}.
     */
    @FunctionalInterface
    public interface OrderFailureListener {
        void onOrderFailed(UUID orderId, BlockPos requester, IItemKey item,
                           long amount, List<IItemKey> missing);
    }

    // Per-item supply entries, held in the priority-then-position base order below. The base order
    // is what makes the table independent of registration order; the distance tier can only be
    // applied per dispatch, since it is measured from the requester (see orderedFor).
    private final Map<IItemKey, List<SupplyEntry>> supplyTable = new HashMap<>();

    /**
     * Base order for the supply table: priority ascending (1 = real stock first, 5 = crafter
     * fallback), then the most positive position. Registration order never leaks into the result.
     */
    private static final Comparator<SupplyEntry> BASE_ORDER =
            Comparator.comparingInt((SupplyEntry e) -> e.priority)
                    .thenComparing(e -> e.pos, RoutingPreference::mostPositiveFirst);

    // Routed distance oracle used to break priority ties in favour of the nearer provider.
    private final HopDistance hopDistance;

    // Standing orders in insertion order (FIFO)
    private final Map<UUID, Order> orderQueue = new LinkedHashMap<>();

    // Dispatched orders that are physically traveling and can be retried if delivery fails.
    private final Map<UUID, Order> inTransitOrders = new HashMap<>();

    // Accepted dispatch routes inside each in-transit order. The aggregate Order above remains the
    // delivery-id bookkeeping; these parts keep provider extraction separate from dynamic/stray cargo.
    private final Map<UUID, List<DispatchPart>> dispatchParts = new HashMap<>();

    // How many items each requester has outstanding (ordered but not yet delivered)
    private final Map<BlockPos, Map<IItemKey, Long>> orderedForRequester = new HashMap<>();

    // Fulfillment-check callbacks for dynamic providers (crafters, machines, etc.)
    private final Map<BlockPos, ProviderCanFulfill> providerChecks = new HashMap<>();

    // Explicit reservation tracking: replaces implicit SupplyEntry.available mutation
    private final ReservationManager reservationManager = new ReservationManager();

    // Crafter buffer snapshots registered by CraftingModule each scan cycle
    private final Map<BlockPos, CrafterSnapshot> crafterSnapshots = new HashMap<>();

    // Orders whose remaining queued dispatch must not extract because their delivery constraints
    // were explicitly invalidated. In-transit bookkeeping stays until the physically extracted
    // portion resolves, so this set is the difference between explicit invalidation and an
    // unknown delivery id after a network rebuild.
    private final Set<UUID> explicitlyInvalidatedOrders = new HashSet<>();

    // Providers skipped this tick because they returned a deferred result (e.g. buffer full).
    // Cleared at the start of each network tick via clearDeferredProviders().
    private final Set<BlockPos> deferredProviders = new HashSet<>();

    // True between beginDispatchDrain() and endDispatchDrain(), i.e. while dispatch commands handed
    // out by nextDispatchable() are still being executed. See claimStray.
    private boolean draining;

    @Nullable
    private OrderFailureListener failureListener;

    // ===== Provider Check Registration =====

    /** Creates a controller with no distance knowledge; priority ties fall through to position. */
    public NetworkController() {
        this(HopDistance.UNKNOWN);
    }

    /**
     * @param hopDistance routed-distance oracle, normally the owning network's graph
     */
    public NetworkController(HopDistance hopDistance) {
        this.hopDistance = hopDistance;
    }

    public void registerProviderCheck(BlockPos pos, ProviderCanFulfill check) {
        providerChecks.put(pos, check);
    }

    public void unregisterProviderCheck(BlockPos pos) {
        providerChecks.remove(pos);
    }

    public void setOrderFailureListener(@Nullable OrderFailureListener listener) {
        this.failureListener = listener;
    }

    // ===== Supply Registration =====

    /**
     * Register (or replace) supply for a provider position.
     * Replaces all previous supply entries for this position with the new inventory snapshot.
     *
     * @param pos      provider position
     * @param items    current available items (IItemKey → amount)
     * @param priority dispatch priority (lower = preferred; 1 = real stock, 5 = crafter)
     */
    public void registerSupply(BlockPos pos, Map<IItemKey, Long> items, int priority) {
        registerSupply(pos, items, priority, Map.of());
    }

    /**
     * Register supply with the inventory positions each item was scanned from. The provenance is
     * per item rather than per provider so a multi-inventory provider remains eligible for items
     * that did not come from an order's forbidden inventory.
     */
    public void registerSupply(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventories) {
        // Remove all existing entries for this position
        for (List<SupplyEntry> entries : supplyTable.values()) {
            entries.removeIf(e -> e.pos.equals(pos));
        }
        supplyTable.entrySet().removeIf(e -> e.getValue().isEmpty());

        // Add fresh entries, keeping the list in the priority-then-position base order
        for (Map.Entry<IItemKey, Long> entry : items.entrySet()) {
            if (entry.getValue() < 0) continue;
            List<SupplyEntry> list = supplyTable.computeIfAbsent(entry.getKey(), k -> new ArrayList<>());
            list.add(new SupplyEntry(
                    pos,
                    entry.getValue(),
                    priority,
                    sourceInventories.getOrDefault(entry.getKey(), Map.of())));
            list.sort(BASE_ORDER);
        }
    }

    /**
     * Remove all supply entries for a position (e.g., when a provider pipe is removed).
     */
    public void removeSupply(BlockPos pos) {
        for (List<SupplyEntry> entries : supplyTable.values()) {
            entries.removeIf(e -> e.pos.equals(pos));
        }
        supplyTable.entrySet().removeIf(e -> e.getValue().isEmpty());
    }

    // ===== Order Management =====

    /**
     * Place a standing order with explicit fulfillment mode. Increments orderedForRequester immediately.
     *
     * @return UUID of the new order (store for later cancellation)
     */
    public UUID placeOrder(IItemKey item, long amount, BlockPos requester, FulfillmentMode fulfillmentMode) {
        return placeOrder(item, amount, requester, fulfillmentMode, Set.of());
    }

    /**
     * Place a standing order that real-stock providers must not fill from {@code forbiddenSourceInventories}.
     * Dynamic providers (crafters/processes) remain eligible: they produce the ordered item rather
     * than circulating stock already present in the destination inventory.
     */
    public UUID placeOrder(
            IItemKey item,
            long amount,
            BlockPos requester,
            FulfillmentMode fulfillmentMode,
            Set<BlockPos> forbiddenSourceInventories) {
        if (amount <= 0) throw new IllegalArgumentException("Order amount must be positive, got: " + amount);
        UUID id = UUID.randomUUID();
        orderQueue.put(id, new Order(id, item, amount, requester, fulfillmentMode, forbiddenSourceInventories));
        orderedForRequester
                .computeIfAbsent(requester, k -> new HashMap<>())
                .merge(item, amount, Long::sum);
        NetDbg.out("Order placed: {} | {}x {} → {} (requester)",
                id.toString().substring(0, 8), amount, item.toStack(1).getItem(), requester);
        return id;
    }

    /** Place a standing order with default {@link FulfillmentMode#PARTIAL} fulfillment. */
    public UUID placeOrder(IItemKey item, long amount, BlockPos requester) {
        return placeOrder(item, amount, requester, FulfillmentMode.PARTIAL);
    }

    /**
     * Cancel a standing order by ID. Decrements orderedForRequester.
     */
    public void cancelOrder(UUID id) {
        Order order = orderQueue.remove(id);
        if (order != null) {
            NetDbg.out("Order cancelled: {}", id.toString().substring(0, 8));
            decrementOrdered(order.requester(), order.item(), order.amount());
            reservationManager.releaseByOrder(id);
        }
        Order inTransit = inTransitOrders.remove(id);
        if (inTransit != null) {
            decrementOrdered(inTransit.requester(), inTransit.item(), inTransit.amount());
            reservationManager.releaseByOrder(id);
            dispatchParts.remove(id);
        }
    }

    /**
     * Cancel all standing orders for a requester and clear their orderedForRequester entries.
     * Used when a pipe is removed from the network.
     */
    public void cancelOrdersFor(BlockPos requester) {
        orderQueue.entrySet().removeIf(e -> {
            if (e.getValue().requester().equals(requester)) {
                reservationManager.releaseByOrder(e.getKey());
                return true;
            }
            return false;
        });
        inTransitOrders.entrySet().removeIf(e -> {
            if (e.getValue().requester().equals(requester)) {
                reservationManager.releaseByOrder(e.getKey());
                dispatchParts.remove(e.getKey());
                return true;
            }
            return false;
        });
        orderedForRequester.remove(requester);
    }

    /**
     * Invalidate only orders that were placed with {@code forbiddenSourceInventory} in their
     * forbidden-source set. Undispatched portions are cancelled immediately. Amounts already
     * accepted by a provider stay in the in-transit books until the provider reports how much of
     * its physical queue was still unextracted, because some of the accepted amount may already
     * be traveling and must continue to count as pending.
     */
    public void invalidateOrdersForForbiddenSource(BlockPos requester, BlockPos forbiddenSourceInventory) {
        orderQueue.entrySet().removeIf(e -> {
            Order order = e.getValue();
            if (!usesForbiddenSource(order, requester, forbiddenSourceInventory)) return false;
            decrementOrdered(order.requester(), order.item(), order.amount());
            return true;
        });

        for (Order order : inTransitOrders.values()) {
            if (usesForbiddenSource(order, requester, forbiddenSourceInventory)) {
                explicitlyInvalidatedOrders.add(order.id());
            }
        }
    }

    private static boolean usesForbiddenSource(Order order, BlockPos requester, BlockPos forbiddenSourceInventory) {
        return order.requester().equals(requester)
                && order.forbiddenSourceInventories().contains(forbiddenSourceInventory);
    }

    /** Whether this order's remaining queued dispatch was explicitly invalidated. */
    public boolean isOrderExplicitlyInvalidated(UUID orderId) {
        return explicitlyInvalidatedOrders.contains(orderId);
    }

    /**
     * Settle the unextracted portion of an explicitly invalidated provider queue entry. The rest of
     * the in-transit amount is already physically extracted, so it remains pending until delivery or
     * delivery failure resolves it.
     */
    public void notifyQueuedDispatchInvalidated(BlockPos provider, UUID orderId, BlockPos requester, IItemKey item, long unextractedAmount) {
        if (!explicitlyInvalidatedOrders.contains(orderId) || unextractedAmount <= 0) return;
        Order tracked = inTransitOrders.get(orderId);
        if (tracked == null || !tracked.requester().equals(requester) || !tracked.item().equals(item)) {
            LogisticsMod.LOGGER.warn(
                    "Rejected invalidated-queue acknowledgement for delivery {} (requester={}, item={}, amount={})",
                    orderId, requester, item.toStack(1).getItem(), unextractedAmount);
            return;
        }

        DispatchPart part = findDispatchPart(orderId, provider);
        long unextracted = part == null ? 0 : part.unextracted();
        long resolved = Math.min(Math.min(unextractedAmount, unextracted), tracked.amount());
        if (resolved <= 0) {
            LogisticsMod.LOGGER.warn(
                    "Rejected invalidated-queue acknowledgement for delivery {}: no unextracted dispatch remains",
                    orderId);
            return;
        }
        part.accepted -= resolved;
        releaseInTransit(orderId, resolved);
        decrementOrdered(tracked.requester(), tracked.item(), resolved);
        reservationManager.releaseUnextracted(provider, orderId, tracked.item(), resolved);
        cleanupDispatchParts(orderId);
        clearInvalidationIfResolved(orderId);
    }

    private void clearInvalidationIfResolved(UUID orderId) {
        if (!orderQueue.containsKey(orderId) && !inTransitOrders.containsKey(orderId)) {
            explicitlyInvalidatedOrders.remove(orderId);
        }
    }

    // ===== Dispatch =====

    /**
     * Mark a provider as deferred for the rest of this tick (e.g. crafter buffer is full).
     * Deferred providers are skipped in {@link #nextDispatchable()} but remain in the supply
     * table so the item stays visible in the network UI. Call {@link #clearDeferredProviders()}
     * at the start of each tick to reset this state.
     */
    public void deferProvider(BlockPos provider) {
        deferredProviders.add(provider);
    }

    /** Reset the deferred-provider set; must be called at the start of each network tick. */
    public void clearDeferredProviders() {
        deferredProviders.clear();
    }

    /**
     * Open the dispatch drain: commands handed out by {@link #nextDispatchable()} are about to be
     * executed. Must be paired with {@link #endDispatchDrain()} in a {@code finally}.
     */
    public void beginDispatchDrain() {
        draining = true;
    }

    /** Close the dispatch drain opened by {@link #beginDispatchDrain()}. */
    public void endDispatchDrain() {
        draining = false;
    }

    /**
     * Find the next dispatchable order. Performs a pre-validation ingredient-chain check before
     * dispatching to any dynamic provider (crafter) or when real stock is only a partial fill
     * and a crafter would be needed for the remainder.
     *
     * <p>If the chain check fails the order is cancelled and the failure listener is notified.
     *
     * @return dispatch command, or null if no order can be fulfilled right now
     */
    public DispatchCommand nextDispatchable() {
        Iterator<Map.Entry<UUID, Order>> orderIt = orderQueue.entrySet().iterator();
        while (orderIt.hasNext()) {
            Order order = orderIt.next().getValue();
            List<SupplyEntry> entries = supplyTable.get(order.item());
            if (entries == null || entries.isEmpty()) continue;
            // Skip orders whose only available provider was deferred this tick (buffer full)
            if (entries.stream().allMatch(e -> deferredProviders.contains(e.pos))) continue;
            DispatchCommand cmd = tryDispatch(orderIt, order, entries);
            if (cmd != null) return cmd;
        }
        return null;
    }

    /**
     * Attempt to create a dispatch command for a single order given its current supply entries.
     * Providers are considered in {@link #orderedFor} order — priority first, so real stock
     * (priority 1) always precedes crafters (priority 5), then nearest to the requester.
     * Validates the ingredient chain before committing to any crafter or partial-stock dispatch.
     *
     * @return a dispatch command if ready, or null if the order cannot be dispatched now
     *         (either no matching supply, or the order was cancelled due to a missing ingredient)
     */
    @Nullable
    private DispatchCommand tryDispatch(
            Iterator<Map.Entry<UUID, Order>> orderIt, Order order, List<SupplyEntry> entries) {
        // Walk every entry rather than committing to the first: a provider that is deferred this
        // tick, or whose stock is entirely reserved by earlier orders, must not hide the ones
        // behind it — including the crafter, which always sorts last.
        for (SupplyEntry supply : orderedFor(order.requester(), entries)) {
            if (deferredProviders.contains(supply.pos)) continue;
            if (supply.available > 0 && eligibleAmount(order, supply) == 0) continue;

            DispatchCommand cmd = tryDispatchFrom(orderIt, order, entries, supply);
            if (cmd != null) return cmd;
            if (!orderQueue.containsKey(order.id())) return null; // cancelled for missing ingredients
        }
        return null;
    }

    /**
     * Rank this order's providers: priority first, then {@link RoutingPreference} — fewer routed
     * hops from the requester, then most positive position.
     *
     * <p>Distance cannot live in the stored table because it is measured from the requester, which
     * differs per order, so the ranking is built per dispatch attempt. It costs a sort of a short
     * list; {@code thenComparing} means {@link HopDistance#hops} is only consulted for entries that
     * actually tie on priority, and the graph answers those from a cached per-source BFS table.
     *
     * <p>Returns a copy — the caller may remove from the live {@code entries} list while iterating.
     */
    private List<SupplyEntry> orderedFor(BlockPos requester, List<SupplyEntry> entries) {
        if (entries.size() < 2) return List.copyOf(entries);
        List<SupplyEntry> ordered = new ArrayList<>(entries);
        ordered.sort(Comparator.comparingInt((SupplyEntry e) -> e.priority)
                .thenComparing(e -> e.pos, RoutingPreference.among(requester, hopDistance)));
        return ordered;
    }

    private static long eligibleAmount(Order order, SupplyEntry supply) {
        return eligibleAmount(
                order.requester(), order.forbiddenSourceInventories(), supply.pos, supply.available,
                supply.sourceInventoryAmounts);
    }

    /**
     * Real stock forbidden by an order excludes only the quantity scanned from the forbidden
     * inventories, not unrelated stock the same provider exposes. The position equality fallback
     * covers older/zero-provenance registrations; dynamic providers ({@code available == 0}) are
     * producers, not stock sources, and stay eligible.
     */
    private static long eligibleAmount(
            BlockPos requester,
            Set<BlockPos> forbiddenSourceInventories,
            BlockPos provider,
            long available,
            Map<BlockPos, Long> sourceInventoryAmounts) {
        if (available == 0 || forbiddenSourceInventories.isEmpty()) return available;
        if (sourceInventoryAmounts.isEmpty()) return provider.equals(requester) ? 0 : available;
        long forbidden = 0;
        for (Map.Entry<BlockPos, Long> source : sourceInventoryAmounts.entrySet()) {
            if (forbiddenSourceInventories.contains(source.getKey())) forbidden += source.getValue();
        }
        return Math.max(0, available - forbidden);
    }

    private long eligibleAfterReservations(Order order, SupplyEntry supply) {
        return eligibleAfterReservations(
                order.requester(), order.forbiddenSourceInventories(), order.item(), supply);
    }

    /**
     * Eligible stock after replaying active reservations against the same source-inventory order
     * the Provider scans and extracts. Reservation order matters: an unrestricted order may consume
     * cache stock first, while a Supplier order skips that cache and consumes upstream stock first.
     */
    private long eligibleAfterReservations(
            BlockPos requester, Set<BlockPos> forbiddenSourceInventories, IItemKey item, SupplyEntry supply) {
        long rawEligible = eligibleAmount(
                requester, forbiddenSourceInventories, supply.pos, supply.available, supply.sourceInventoryAmounts);
        if (rawEligible == 0) return 0;
        List<ItemReservation> reservations = reservationManager.getActiveReservations(supply.pos, item);
        if (reservations.isEmpty()) return rawEligible;

        if (supply.sourceInventoryAmounts.isEmpty()) {
            long reserved = 0;
            for (ItemReservation reservation : reservations) reserved += reservation.unextractedAmount();
            return Math.max(0, rawEligible - reserved);
        }

        Map<BlockPos, Long> remainingBySource = new LinkedHashMap<>(supply.sourceInventoryAmounts);
        long attributedTotal = 0;
        for (long amount : remainingBySource.values()) attributedTotal += amount;
        long unallocatedReserved = 0;

        for (ItemReservation reservation : reservations) {
            long left = reservation.unextractedAmount();
            for (var it = remainingBySource.entrySet().iterator(); it.hasNext() && left > 0; ) {
                Map.Entry<BlockPos, Long> source = it.next();
                if (reservation.forbiddenSourceInventories.contains(source.getKey())) continue;
                long take = Math.min(left, source.getValue());
                if (take <= 0) continue;
                left -= take;
                if (take == source.getValue()) it.remove();
                else source.setValue(source.getValue() - take);
            }
            unallocatedReserved += left;
        }

        long eligibleRemaining = 0;
        for (Map.Entry<BlockPos, Long> source : remainingBySource.entrySet()) {
            if (!forbiddenSourceInventories.contains(source.getKey())) eligibleRemaining += source.getValue();
        }

        // Provenance-free surplus is legacy stock: allocate reservation leftovers against it, and
        // keep the same-position safe fallback used by eligibleAmount.
        long unattributed = Math.max(0, supply.available - attributedTotal);
        long unattributedRemaining = Math.max(0, unattributed - unallocatedReserved);
        if (!supply.pos.equals(requester) || forbiddenSourceInventories.isEmpty()) {
            eligibleRemaining += unattributedRemaining;
        }
        return Math.min(rawEligible, eligibleRemaining);
    }

    /**
     * Attempt a dispatch from one supply entry. Returns {@code null} when this entry cannot serve
     * the order, leaving the caller free to try the next one.
     */
    @Nullable
    private DispatchCommand tryDispatchFrom(
            Iterator<Map.Entry<UUID, Order>> orderIt, Order order, List<SupplyEntry> entries,
            SupplyEntry supply) {
        if (supply.available == 0) {
            // On-demand supply (crafter): validate ingredient chain before dispatching
            List<IItemKey> missing = getMissingIngredients(
                    order.item(), order.amount(), order.requester(), order.forbiddenSourceInventories());
            if (!missing.isEmpty()) {
                cancelAndNotify(orderIt, order, missing);
                return null;
            }
            return new DispatchCommand(
                    order.id(), supply.pos, order.requester(), order.item(), order.amount(),
                    order.forbiddenSourceInventories(), false, null);
        }

        // Real stock: compute effective availability (raw minus active reservations)
        long effective = eligibleAfterReservations(order, supply);

        // Fully reserved by other in-flight orders; the caller moves on to the next entry.
        if (effective == 0) return null;

        if (effective >= order.amount()) {
            // Full fill from real stock: create a hard reservation
            ReservationId reservationId = reservationManager.reserve(order.id(), supply.pos, order.requester(),
                    order.item(), order.amount(), true, order.forbiddenSourceInventories());
            if (reservationManager.effectiveAvailable(supply.pos, order.item(), supply.available) == 0) {
                entries.remove(supply);
                if (entries.isEmpty()) supplyTable.remove(order.item());
            }
            return new DispatchCommand(
                    order.id(), supply.pos, order.requester(), order.item(), order.amount(),
                    order.forbiddenSourceInventories(), true, reservationId);
        }

        // Partial fill from real stock — pre-check only when a crafter also covers this item
        // (the crafter will be needed to fill the remainder on a subsequent tick)
        boolean crafterExists = entries.stream().anyMatch(e -> e.available == 0);

        // FULL mode: block partial dispatch only when total available supply is insufficient.
        // getAvailableAmount sums real stock across all providers (returns Long.MAX_VALUE when
        // a crafter covers the item), so combined providers or a crafter can together satisfy
        // the order. !crafterExists alone was too narrow: it would stall when stock is split
        // across multiple providers even though their combined total is sufficient.
        if (order.fulfillmentMode() == FulfillmentMode.FULL
                && getAvailableAmount(order.item(), order.requester(), order.forbiddenSourceInventories())
                        < order.amount()) return null;
        if (crafterExists) {
            List<IItemKey> missing = getMissingIngredients(
                    order.item(), order.amount(), order.requester(), order.forbiddenSourceInventories());
            if (!missing.isEmpty()) {
                cancelAndNotify(orderIt, order, missing);
                return null;
            }
        }

        // Pre-check passed (or no crafter covers this item): dispatch partial stock now
        ReservationId reservationId = reservationManager.reserve(order.id(), supply.pos, order.requester(),
                order.item(), effective, true, order.forbiddenSourceInventories());
        if (reservationManager.effectiveAvailable(supply.pos, order.item(), supply.available) == 0) {
            entries.remove(supply);
            if (entries.isEmpty()) supplyTable.remove(order.item());
        }
        return new DispatchCommand(
                order.id(), supply.pos, order.requester(), order.item(), effective,
                order.forbiddenSourceInventories(), true, reservationId);
    }

    /**
     * Record that a provider accepted a dispatch. Removes or reduces the standing order and records
     * the accepted route separately, because one order can be split across real stock, dynamic
     * producers, and stray cargo. Does NOT touch orderedForRequester — that only decrements on
     * physical delivery via notifyDelivery.
     *
     * @param command  the dispatch command that was attempted
     * @param accepted amount the provider accepted for asynchronous extraction or transport
     */
    public void recordDispatched(DispatchCommand command, long accepted) {
        Order order = orderQueue.get(command.orderId());
        if (order == null) return;

        long acceptedAmount = Math.min(accepted, Math.min(command.amount(), order.amount()));
        if (acceptedAmount < accepted) {
            LogisticsMod.LOGGER.warn(
                    "Dispatch {} reported {} accepted but only {} was outstanding for this command -- clamping",
                    command.orderId(), accepted, acceptedAmount);
        }

        long unaccepted = command.amount() - Math.max(0, acceptedAmount);
        if (unaccepted > 0) releaseCommandReservation(command, unaccepted);
        if (acceptedAmount <= 0) return;

        NetDbg.out("Recorded dispatch: {} | {} items accepted", command.orderId().toString().substring(0, 8), acceptedAmount);
        settleFromQueue(order, acceptedAmount);
        addDispatchPart(command.orderId(), command.provider(), command.stockBacked(), acceptedAmount);
    }

    private void addDispatchPart(UUID orderId, BlockPos provider, boolean stockBacked, long accepted) {
        List<DispatchPart> parts = dispatchParts.computeIfAbsent(orderId, id -> new ArrayList<>());
        for (DispatchPart part : parts) {
            if (Objects.equals(part.provider, provider) && part.stockBacked == stockBacked) {
                part.accepted += accepted;
                if (!stockBacked && provider == null) part.extracted += accepted;
                return;
            }
        }
        parts.add(new DispatchPart(provider, stockBacked, accepted));
    }

    /**
     * Move {@code amount} of a queued order into the tracked-dispatch books: the queued entry shrinks
     * (or goes away when nothing is left to fill) and the same amount starts being tracked against
     * the order id, which is what later extraction, delivery, or failure acknowledgements resolve against.
     *
     * <p>Deliberately the single path for this, shared by {@link #recordDispatched} and
     * {@link #claimStray}: a queued amount can only ever leave the queue through here, so exactly one
     * of the two settles any given unit. {@code orderedForRequester} is untouched — the requester is
     * still owed the items either way; the dispatch is merely accepted rather than pending.
     */
    private void settleFromQueue(Order order, long amount) {
        trackInTransit(order, amount);
        if (amount >= order.amount()) {
            orderQueue.remove(order.id());
        } else {
            orderQueue.put(order.id(), new Order(order.id(), order.item(), order.amount() - amount,
                    order.requester(), order.fulfillmentMode(), order.forbiddenSourceInventories()));
        }
    }

    /**
     * Re-home a stray stack onto the best live standing order for it, so a packet that would
     * otherwise be dropped is delivered instead.
     *
     * <p>Candidates are the <em>queued</em> orders for this exact item whose requester passes
     * {@code routable}. Ranking is the network's usual {@link RoutingPreference}: fewest routed hops
     * from {@code strandedAt}, then the most positive position, and an exact tie keeps the earlier
     * order — so the fallback is the queue's FIFO order and the winner is a pure function of
     * positions, not of map iteration.
     *
     * <p>{@link FulfillmentMode#FULL} is not consulted. That mode exists to stop provider stock being
     * committed to a partial fill; these items are already extracted and in flight, so the choice is
     * between delivering part of an order and destroying the stack.
     *
     * <p>Never races the dispatch drain. The claim only takes from {@code orderQueue}, through the
     * same {@link #settleFromQueue} both paths share, and is refused outright while a drain is open
     * ({@link #beginDispatchDrain()}) — the one window in which {@link #nextDispatchable()} has
     * already committed an order to a provider but {@link #recordDispatched} has not yet reduced it.
     *
     * @param item       item the stray stack holds
     * @param amount     how many of it are stranded
     * @param strandedAt where the stack is stuck; distances are measured from here
     * @param routable   accepts requesters the stack can actually reach from {@code strandedAt}
     * @return the claimed order's requester and id, or {@code null} if no order wants this item
     */
    @Nullable
    public StrayClaim claimStray(IItemKey item, long amount, BlockPos strandedAt, Predicate<BlockPos> routable) {
        if (amount <= 0 || draining) return null;

        Comparator<BlockPos> preference = RoutingPreference.among(strandedAt, hopDistance);
        Order best = null;
        for (Order order : orderQueue.values()) {
            if (!order.item().equals(item) || !routable.test(order.requester())) continue;
            if (best == null || preference.compare(order.requester(), best.requester()) < 0) best = order;
        }
        if (best == null) return null;

        long claimed = Math.min(amount, best.amount());
        NetDbg.out("Stray {}x {} at {} claimed by order {} → {}", claimed, item.toStack(1).getItem(),
                strandedAt, best.id().toString().substring(0, 8), best.requester());
        settleFromQueue(best, claimed);
        addDispatchPart(best.id(), null, false, claimed);
        return new StrayClaim(best.requester(), best.id());
    }

    /**
     * Release the unextracted reservation created for one dispatch attempt that was never accepted.
     * Scoped to the attempt's {@link ReservationId} so a deferred or failed attempt cannot destroy
     * an earlier accepted reservation for the same provider and order.
     */
    public void releaseDispatchReservation(DispatchCommand command) {
        releaseCommandReservation(command, command.amount());
    }

    private void releaseCommandReservation(DispatchCommand command, long amount) {
        if (!command.stockBacked() || amount <= 0) return;
        reservationManager.releaseUnextracted(command.reservationId(), amount);
    }

    /**
     * Remove all supply entries for a provider that returned 0 items this tick.
     * Prevents repeated dispatch attempts to a provider that can't currently extract.
     * Reservations for already accepted dispatches deliberately stay intact: the provider may still
     * have those items queued or physically extracted. The caller releases the unaccepted attempt's
     * own reservation separately via {@link #releaseDispatchReservation}.
     */
    public void markSupplyUnavailable(BlockPos provider) {
        for (List<SupplyEntry> entries : supplyTable.values()) {
            entries.removeIf(e -> e.pos.equals(provider));
        }
        supplyTable.entrySet().removeIf(e -> e.getValue().isEmpty());
    }

    /**
     * Record that queued provider stock physically left the source inventory. The extracted
     * amount stops counting against provider supply immediately but remains part of the
     * in-transit order until delivery or failure.
     */
    public void notifyItemExtraction(BlockPos provider, UUID orderId, BlockPos requester, IItemKey item, long amount) {
        if (amount <= 0) return;
        Order tracked = inTransitOrders.get(orderId);
        if (tracked == null) return; // a persisted queue entry can outlive the in-memory order book
        if (!tracked.requester().equals(requester) || !tracked.item().equals(item)) {
            LogisticsMod.LOGGER.warn(
                    "Rejected extraction acknowledgement for delivery {} (requester={}, item={}, amount={}) against tracked {}",
                    orderId, requester, item.toStack(1).getItem(), amount, tracked);
            return;
        }

        DispatchPart part = findDispatchPart(orderId, provider);
        long capacity = part == null ? 0 : part.unextracted();
        long extracted = Math.min(amount, capacity);
        if (part != null && extracted > 0) {
            part.extracted += extracted;
        }
        long reserved = part != null && part.stockBacked
                ? reservationManager.markExtracted(provider, orderId, item, extracted)
                : extracted;
        if (extracted < amount || reserved < extracted) {
            LogisticsMod.LOGGER.warn(
                    "Extraction acknowledgement for delivery {} reported {}x {} but only {} was unextracted -- clamping",
                    orderId, amount, item.toStack(1).getItem(), Math.min(extracted, reserved));
        }
    }

    @Nullable
    private DispatchPart findDispatchPart(UUID orderId, BlockPos provider) {
        List<DispatchPart> parts = dispatchParts.get(orderId);
        if (parts == null) return null;
        for (DispatchPart part : parts) {
            if (Objects.equals(part.provider, provider)) return part;
        }
        return null;
    }

    /**
     * Record that the unextracted remainder of a queued dispatch failed extraction and requeue it.
     * Unlike {@link #notifyDeliveryFailed}, this releases provider stock that never physically
     * left the inventory rather than resolving already traveling cargo.
     *
     * @return replacement order id, or {@code null} when the acknowledgement was rejected
     */
    @Nullable
    public UUID notifyItemExtractionFailed(BlockPos provider, UUID orderId, BlockPos requester, IItemKey item, long amount) {
        if (amount <= 0) return null;
        DispatchPart part = findDispatchPart(orderId, provider);
        long unextracted = part == null ? 0 : part.unextracted();
        if (unextracted <= 0) {
            LogisticsMod.LOGGER.warn(
                    "Rejected extraction failure for delivery {} ({}x {}) because no unextracted dispatch remains",
                    orderId, amount, item.toStack(1).getItem());
            return null;
        }
        long failed = Math.min(amount, unextracted);
        if (failed < amount) {
            LogisticsMod.LOGGER.warn(
                    "Extraction failure for delivery {} reported {}x {} but only {} was unextracted -- clamping",
                    orderId, amount, item.toStack(1).getItem(), failed);
        }

        Order resolved = resolveInTransit(orderId, requester, item, failed, false);
        if (resolved == null) return null;
        part.accepted -= resolved.amount();
        reservationManager.releaseUnextracted(provider, orderId, resolved.item(), resolved.amount());
        cleanupDispatchParts(orderId);

        NetDbg.out("Extraction failed: {} could not provide {}x {}",
                provider, resolved.amount(), resolved.item().toStack(1).getItem());
        if (explicitlyInvalidatedOrders.contains(orderId)) {
            clearInvalidationIfResolved(orderId);
            return null;
        }
        return placeOrder(resolved.item(), resolved.amount(), resolved.requester(), resolved.fulfillmentMode(),
                resolved.forbiddenSourceInventories());
    }

    /**
     * Record physical delivery of items to a requester. Decrements orderedForRequester.
     * Called by PipeRuntime when a TravelingItem enters an inventory.
     */
    public void notifyDelivery(BlockPos requester, IItemKey item, long amount) {
        if (amount <= 0) return;
        NetDbg.out("Delivery notified: {} received {}x {}", requester, amount, item.toStack(1).getItem());
        decrementOrdered(requester, item, amount);
        reservationManager.releaseInFlight(requester, item, amount);
    }

    /**
     * Record physical delivery for a tracked dispatch. Validated against the in-transit record
     * before any total moves — see {@link #resolveInTransit}.
     *
     * @return the amount actually accepted and settled from this acknowledgement
     */
    public long notifyDelivery(UUID orderId, BlockPos requester, IItemKey item, long amount) {
        long inFlight = clampToPhysicallyInFlight(orderId, item, amount, true);
        if (inFlight <= 0) return 0;
        Order resolved = resolveInTransit(orderId, requester, item, inFlight, true);
        if (resolved == null) return 0;
        boolean orderResolved = !inTransitOrders.containsKey(orderId);
        long stockBacked = consumePhysicallyInFlight(orderId, resolved.amount());
        if (stockBacked > 0) reservationManager.releaseInFlight(orderId, item, stockBacked);
        if (orderResolved) dispatchParts.remove(orderId);
        else cleanupDispatchParts(orderId);
        NetDbg.out("Delivery notified: {} received {}x {}",
                requester, resolved.amount(), item.toStack(1).getItem());
        clearInvalidationIfResolved(orderId);
        return resolved.amount();
    }

    /**
     * Record failed delivery for a tracked dispatch and requeue the missing amount. Same validation
     * as {@link #notifyDelivery(UUID, BlockPos, IItemKey, long)}.
     *
     * @return replacement order id, or {@code null} when the acknowledgement was rejected
     */
    @Nullable
    public UUID notifyDeliveryFailed(UUID orderId, BlockPos requester, IItemKey item, long amount) {
        long inFlight = clampToPhysicallyInFlight(orderId, item, amount, false);
        if (inFlight <= 0) return null;
        Order resolved = resolveInTransit(orderId, requester, item, inFlight, false);
        if (resolved == null) return null;
        boolean orderResolved = !inTransitOrders.containsKey(orderId);
        long stockBacked = consumePhysicallyInFlight(orderId, resolved.amount());
        if (stockBacked > 0) reservationManager.releaseInFlight(orderId, item, stockBacked);
        if (orderResolved) dispatchParts.remove(orderId);
        else cleanupDispatchParts(orderId);

        NetDbg.out("Delivery failed: {} lost {}x {}",
                resolved.requester(), resolved.amount(), resolved.item().toStack(1).getItem());
        if (explicitlyInvalidatedOrders.contains(orderId)) {
            clearInvalidationIfResolved(orderId);
            return null;
        }
        return placeOrder(resolved.item(), resolved.amount(), resolved.requester(), resolved.fulfillmentMode(),
                resolved.forbiddenSourceInventories());
    }

    /**
     * Clamp a tracked delivery acknowledgement to the portion that has physically entered the
     * pipe network across every route belonging to the order: extracted provider stock, dynamic
     * producer output, and already-physical stray cargo. Orders accepted before route tracking
     * existed have no parts and keep the historical whole-order clamp inside {@link #resolveInTransit}.
     *
     * @return the physically in-flight amount to resolve, or {@code 0} to reject the acknowledgement
     */
    private long clampToPhysicallyInFlight(UUID orderId, IItemKey item, long amount, boolean delivered) {
        List<DispatchPart> parts = dispatchParts.get(orderId);
        if (parts == null || parts.isEmpty() || amount <= 0) return amount;
        long inFlight = 0;
        for (DispatchPart part : parts) inFlight += part.physical();
        if (amount <= inFlight) return amount;
        LogisticsMod.LOGGER.warn(
                "Item {} acknowledgement for delivery {} reported {} but only {} was physically in flight -- {}",
                delivered ? "delivery" : "failure", orderId, amount, inFlight,
                inFlight == 0 ? "rejecting" : "clamping");
        return Math.max(0, inFlight);
    }

    /**
     * Consume physical cargo regardless of which route originally produced it. Items of the same
     * type are fungible once traveling under one delivery id, so arrival order cannot be attributed
     * back to a route; crucially, this consumes only {@code extracted - resolvedPhysical} and never
     * mutates the unextracted {@code accepted - extracted} split.
     *
     * @return how much of the consumed cargo belonged to stock-backed provider extraction
     */
    private long consumePhysicallyInFlight(UUID orderId, long amount) {
        List<DispatchPart> parts = dispatchParts.get(orderId);
        if (parts == null) return 0;
        long remaining = amount;
        long stockBacked = 0;
        for (boolean preferStock : new boolean[]{true, false}) {
            for (DispatchPart part : parts) {
                if (remaining <= 0) break;
                if (part.stockBacked != preferStock) continue;
                long take = Math.min(remaining, part.physical());
                if (take <= 0) continue;
                part.resolvedPhysical += take;
                remaining -= take;
                if (part.stockBacked) stockBacked += take;
            }
        }
        if (remaining > 0) {
            LogisticsMod.LOGGER.warn(
                    "Delivery accounting for {} consumed {} less than the resolved amount", orderId, remaining);
        }
        return stockBacked;
    }

    private void cleanupDispatchParts(UUID orderId) {
        List<DispatchPart> parts = dispatchParts.get(orderId);
        if (parts == null) return;
        parts.removeIf(DispatchPart::settled);
        if (parts.isEmpty()) dispatchParts.remove(orderId);
    }

    /**
     * Shared validated release-then-decrement behind both delivery and failure acknowledgement.
     * Rejects — logs, mutates nothing — when the delivery id is unknown or already fully resolved
     * (a duplicate acknowledgement), when the requester or item doesn't match the tracked order, or
     * when the amount is not positive. An amount larger than what remains unresolved is clamped
     * rather than rejected, so an over-report settles its own order without reaching into a
     * concurrent order to the same requester for the same item.
     *
     * @return the portion resolved from the tracked order, or {@code null} if rejected
     */
    @Nullable
    private Order resolveInTransit(
            UUID orderId, BlockPos requester, IItemKey item, long amount, boolean delivered) {
        Order tracked = inTransitOrders.get(orderId);
        if (tracked == null) {
            LogisticsMod.LOGGER.warn(
                    "Rejected item {} acknowledgement for unknown/already-resolved delivery {} -- ignoring",
                    delivered ? "delivery" : "failure", orderId);
            return null;
        }

        if (amount <= 0 || !tracked.requester().equals(requester) || !tracked.item().equals(item)) {
            LogisticsMod.LOGGER.warn(
                    "Rejected invalid item {} acknowledgement for delivery {} (requester={}, item={}, amount={}) "
                            + "against tracked {}", delivered ? "delivery" : "failure", orderId, requester,
                    item.toStack(1).getItem(), amount, tracked);
            return null;
        }

        long resolved = Math.min(amount, tracked.amount());
        if (resolved < amount) {
            LogisticsMod.LOGGER.warn(
                    "Item {} acknowledgement for delivery {} reported {} but only {} was unresolved -- clamping",
                    delivered ? "delivery" : "failure", orderId, amount, tracked.amount());
        }

        Order released = releaseInTransit(orderId, resolved);
        decrementOrdered(tracked.requester(), tracked.item(), resolved);
        return released;
    }

    /**
     * Record failed delivery for a dispatch without an id. This only releases requester
     * accounting because there is no reliable in-flight order to retry or reservation to match.
     */
    public void notifyDeliveryFailedNoId(BlockPos requester, IItemKey item, long amount) {
        if (amount <= 0) return;
        NetDbg.out("Untracked delivery failed: {} lost {}x {}", requester, amount, item.toStack(1).getItem());
        decrementOrdered(requester, item, amount);
    }

    // ===== Ingredient Chain Validation =====

    /**
     * Dry-run check: returns empty list if the network can satisfy {@code amount} of {@code item}
     * (from real stock + dynamic providers, recursively). Otherwise returns the terminal missing
     * ingredient(s). Creates a fresh shared-reservation context for the whole validation tree.
     */
    public List<IItemKey> getMissingIngredients(IItemKey item, long amount) {
        return getMissingIngredients(item, amount, null, Set.of());
    }

    /**
     * Dry-run check for an order whose root item must not come from forbidden source inventories.
     * The exclusion is intentionally root-only: ingredients of a different type already inside the
     * destination inventory may legitimately be transformed into the requested stock.
     */
    public List<IItemKey> getMissingIngredients(
            IItemKey item, long amount, @Nullable BlockPos requester, Set<BlockPos> forbiddenSourceInventories) {
        Map<IItemKey, Long> claimed = new HashMap<>();
        Set<IItemKey> visited = new HashSet<>();
        return collectMissing(item, amount, claimed, visited, requester, forbiddenSourceInventories, true);
    }

    /**
     * Recursive dry-run that walks the ingredient tree.
     *
     * <p>{@code claimed} is a shared scratch-pad: as each branch "uses" stock during the check,
     * the amounts are deducted from effective availability so sibling branches that need the same
     * material see reduced stock. It is never written back to the real supply table.
     *
     * <p>{@code visited} is a DFS path guard against ingredient cycles. Items are removed on
     * exit from the {@code finally} block so they can appear in separate branches.
     */
    private List<IItemKey> collectMissing(
            IItemKey item, long amount,
            Map<IItemKey, Long> claimed, Set<IItemKey> visited,
            @Nullable BlockPos rootRequester, Set<BlockPos> rootForbiddenSources, boolean excludeRootStock) {
        if (!visited.add(item)) return List.of(); // cycle guard: optimistically assume satisfiable

        try {
            // Sum real stock across all provider entries for this item
            long realStock = 0;
            List<SupplyEntry> entries = supplyTable.get(item);
            if (entries != null) {
                for (SupplyEntry e : entries) {
                    if (e.available <= 0) continue;
                    if (excludeRootStock
                            && rootRequester != null
                            && eligibleAmount(rootRequester, rootForbiddenSources, e.pos, e.available, e.sourceInventoryAmounts) == 0) {
                        continue;
                    }
                    realStock += eligibleAfterReservations(rootRequester, rootForbiddenSources, item, e);
                }
            }

            long alreadyClaimed = claimed.getOrDefault(item, 0L);
            long effectiveStock = Math.max(0L, realStock - alreadyClaimed);

            if (effectiveStock >= amount) {
                // Enough real stock: reserve in the dry-run and succeed
                claimed.merge(item, amount, Long::sum);
                return List.of();
            }

            // Partially covered by real stock: consume what's available and check providers for rest
            long remaining = amount - effectiveStock;
            if (effectiveStock > 0) {
                claimed.merge(item, effectiveStock, Long::sum);
            }

            // Try the first dynamic provider (crafter) that covers this item
            if (entries != null) {
                for (SupplyEntry e : entries) {
                    if (e.available != 0) continue; // skip real-stock entries
                    ProviderCanFulfill check = providerChecks.get(e.pos);
                    if (check == null) {
                        // Provider registered supply with available=0 but never registered a
                        // ProviderCanFulfill check — treat as unfulfillable so we don't silently
                        // dispatch to a provider that cannot prove it can satisfy the request.
                        LogisticsMod.LOGGER.warn("No ProviderCanFulfill registered for provider at {} — "
                                + "treating as missing (missing registerProviderCheck call?)", e.pos);
                        return List.of(item);
                    }
                    IngredientChecker checker = (ing, amt) ->
                            collectMissing(ItemStorageLookup.of(ing), amt, claimed, visited, null, Set.of(), false);
                    List<IItemKey> missing = check.getMissing(remaining, checker);
                    if (missing.isEmpty()) return List.of();
                    return missing; // return first failure; only one provider is tried
                }
            }

            // No dynamic provider can cover the remainder
            return List.of(item);
        } finally {
            visited.remove(item); // allow item to be revisited in sibling branches
        }
    }

    // ===== Crafter Snapshot Registration =====

    public void registerCrafterSnapshot(BlockPos pos, CrafterSnapshot snapshot) {
        crafterSnapshots.put(pos, snapshot);
    }

    public void unregisterCrafterSnapshot(BlockPos pos) {
        crafterSnapshots.remove(pos);
    }

    // ===== Order Query =====

    /** {@code true} if the order is still pending in the queue (not yet fully dispatched). */
    public boolean hasOrder(UUID orderId) {
        return orderQueue.containsKey(orderId);
    }

    /** {@code true} while the order is either queued or has an unresolved provider dispatch. */
    public boolean hasActiveOrder(UUID orderId) {
        return orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId);
    }

    /** {@code true} while provider stock is still reserved for this order/delivery id. */
    public boolean hasActiveReservation(UUID orderId) {
        return reservationManager.hasActiveReservationForOrder(orderId);
    }

    /** Number of active provider reservations currently retained. */
    int activeReservationCount() {
        return reservationManager.activeReservationCount();
    }

    /** Whether this exact provider reservation is still active. */
    boolean hasReservation(ReservationId reservationId) {
        return reservationManager.hasReservation(reservationId);
    }

    // ===== PlanningView =====

    /**
     * Return supply entries for an item as immutable {@link PlanningView.SupplyPoint} records.
     * Entries are in priority order (same as the internal supply table).
     */
    @Override
    public List<PlanningView.SupplyPoint> getSupply(IItemKey item) {
        List<SupplyEntry> entries = supplyTable.get(item);
        if (entries == null || entries.isEmpty()) return List.of();
        List<PlanningView.SupplyPoint> result = new ArrayList<>(entries.size());
        for (SupplyEntry e : entries) {
            result.add(new PlanningView.SupplyPoint(e.pos, e.available, e.priority));
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Return the registered {@link ProviderCanFulfill} check for a dynamic provider, or
     * {@code null} if none is registered.
     */
    @Override
    @Nullable
    public ProviderCanFulfill getCrafterCheck(BlockPos provider) {
        return providerChecks.get(provider);
    }

    /**
     * Return the most recent {@link CrafterSnapshot} for a crafter position, or {@code null}
     * if none has been registered yet.
     */
    @Override
    @Nullable
    public CrafterSnapshot getCrafterSnapshot(BlockPos provider) {
        return crafterSnapshots.get(provider);
    }

    // ===== Query =====

    /**
     * Get how many items are currently ordered (in-flight or pending) for a requester.
     * Used by suppliers/requesters to avoid placing duplicate orders.
     */
    public long getOrderedAmountFor(BlockPos requester, IItemKey item) {
        Map<IItemKey, Long> map = orderedForRequester.get(requester);
        return map == null ? 0L : map.getOrDefault(item, 0L);
    }

    /**
     * Get total available supply for an item across all providers.
     * Returns Long.MAX_VALUE if any crafter entry (available == 0) can produce it on demand,
     * since the item can always be crafted. Otherwise returns the sum of real-stock amounts.
     */
    public long getAvailableAmount(IItemKey item) {
        return getAvailableAmount(item, null, Set.of());
    }

    /**
     * Total supply visible to an order that forbids particular source inventories. Dynamic
     * providers still make the amount effectively unlimited because they produce new items.
     */
    public long getAvailableAmount(
            IItemKey item, @Nullable BlockPos requester, Set<BlockPos> forbiddenSourceInventories) {
        List<SupplyEntry> entries = supplyTable.get(item);
        if (entries == null || entries.isEmpty()) return 0L;
        long total = 0;
        for (SupplyEntry e : entries) {
            if (e.available == 0) return Long.MAX_VALUE; // crafter: on-demand, effectively unlimited
            if (requester != null
                    && eligibleAmount(requester, forbiddenSourceInventories, e.pos, e.available, e.sourceInventoryAmounts) == 0) {
                continue;
            }
            total += eligibleAfterReservations(requester, forbiddenSourceInventories, item, e);
        }
        return total;
    }

    /**
     * Get all items with available supply, for UI/network display.
     */
    public Map<ItemStack, Long> getAllAvailableItems() {
        Map<ItemStack, Long> result = new HashMap<>();
        for (Map.Entry<IItemKey, List<SupplyEntry>> entry : supplyTable.entrySet()) {
            long total = 0;
            for (SupplyEntry e : entry.getValue()) {
                total += e.available; // 0 for crafters; positive for real stock
            }
            result.merge(entry.getKey().toStack(1), total, Long::sum);
        }
        return result;
    }

    // ===== Merge =====

    /**
     * Merge another NetworkController into this one (used when two networks join).
     */
    public void merge(NetworkController other) {
        // Merge supply tables (re-sort by priority after combining)
        for (Map.Entry<IItemKey, List<SupplyEntry>> entry : other.supplyTable.entrySet()) {
            List<SupplyEntry> myList = supplyTable.computeIfAbsent(entry.getKey(), k -> new ArrayList<>());
            for (SupplyEntry e : entry.getValue()) {
                myList.add(e.copy());
            }
            myList.sort(Comparator.comparingInt(e -> e.priority));
        }

        // Merge order queues (preserve FIFO; skip duplicates by UUID)
        for (Map.Entry<UUID, Order> entry : other.orderQueue.entrySet()) {
            orderQueue.putIfAbsent(entry.getKey(), entry.getValue());
        }

        // Merge in-transit orders (preserve local entries on UUID collision)
        for (Map.Entry<UUID, Order> entry : other.inTransitOrders.entrySet()) {
            inTransitOrders.putIfAbsent(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<UUID, List<DispatchPart>> entry : other.dispatchParts.entrySet()) {
            dispatchParts.putIfAbsent(entry.getKey(), new ArrayList<>(entry.getValue()));
        }

        // Merge orderedForRequester
        for (Map.Entry<BlockPos, Map<IItemKey, Long>> entry : other.orderedForRequester.entrySet()) {
            Map<IItemKey, Long> myMap =
                    orderedForRequester.computeIfAbsent(entry.getKey(), k -> new HashMap<>());
            entry.getValue().forEach((variant, amount) -> myMap.merge(variant, amount, Long::sum));
        }

        // Merge provider checks
        providerChecks.putAll(other.providerChecks);

        // Merge explicit invalidations
        explicitlyInvalidatedOrders.addAll(other.explicitlyInvalidatedOrders);

        // Merge reservations
        reservationManager.merge(other.reservationManager);

        // Merge crafter snapshots
        crafterSnapshots.putAll(other.crafterSnapshots);
    }

    // ===== Helpers =====

    private void cancelAndNotify(
            Iterator<Map.Entry<UUID, Order>> orderIt, Order order, List<IItemKey> missing) {
        orderIt.remove();
        decrementOrdered(order.requester(), order.item(), order.amount());
        reservationManager.releaseByOrder(order.id());
        NetDbg.out("Order failed (missing ingredients): {} | {}x {} → {} | missing: {}",
                order.id().toString().substring(0, 8), order.amount(),
                order.item().toStack(1).getItem(), order.requester(), missing);
        if (failureListener != null) {
            failureListener.onOrderFailed(
                    order.id(), order.requester(), order.item(), order.amount(), missing);
        }
    }

    private void decrementOrdered(BlockPos requester, IItemKey item, long amount) {
        Map<IItemKey, Long> map = orderedForRequester.get(requester);
        if (map != null) {
            long remaining = map.merge(item, -amount, Long::sum);
            if (remaining <= 0) map.remove(item);
            if (map.isEmpty()) orderedForRequester.remove(requester);
        }
    }

    private void trackInTransit(Order order, long shipped) {
        if (shipped <= 0) return;
        inTransitOrders.merge(
                order.id(),
                new Order(order.id(), order.item(), shipped, order.requester(), order.fulfillmentMode(),
                        order.forbiddenSourceInventories()),
                (existing, added) -> new Order(
                        existing.id(),
                        existing.item(),
                        existing.amount() + added.amount(),
                        existing.requester(),
                        existing.fulfillmentMode(),
                        existing.forbiddenSourceInventories()));
    }

    @Nullable
    private Order releaseInTransit(UUID orderId, long amount) {
        Order tracked = inTransitOrders.get(orderId);
        if (tracked == null || amount <= 0) return tracked;

        if (amount >= tracked.amount()) {
            inTransitOrders.remove(orderId);
            return tracked;
        }

        inTransitOrders.put(orderId, new Order(
                tracked.id(),
                tracked.item(),
                tracked.amount() - amount,
                tracked.requester(),
                tracked.fulfillmentMode(),
                tracked.forbiddenSourceInventories()));
        return new Order(tracked.id(), tracked.item(), amount, tracked.requester(), tracked.fulfillmentMode(),
                tracked.forbiddenSourceInventories());
    }
}

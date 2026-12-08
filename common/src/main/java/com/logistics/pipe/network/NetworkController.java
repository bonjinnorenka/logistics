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

        SupplyEntry(BlockPos pos, long available, int priority) {
            this.pos = pos;
            this.available = available;
            this.priority = priority;
        }

        SupplyEntry copy() {
            return new SupplyEntry(pos, available, priority);
        }
    }

    /**
     * Command returned by {@link #nextDispatchable()} describing what the network wants dispatched.
     */
    public record DispatchCommand(
            UUID orderId, BlockPos provider, BlockPos requester, IItemKey item, long amount) {}

    /**
     * Listener notified when an order is cancelled because its ingredient chain cannot be
     * satisfied. Called synchronously inside {@link #nextDispatchable()}.
     */
    @FunctionalInterface
    public interface OrderFailureListener {
        void onOrderFailed(UUID orderId, BlockPos requester, IItemKey item,
                           long amount, List<IItemKey> missing);
    }

    /** Listener notified once an order is archived in a terminal state. */
    @FunctionalInterface
    public interface TerminalOrderListener {
        void onTerminalOrder(UUID orderId, String state);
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

    // How many items each requester has outstanding (ordered but not yet delivered)
    private final Map<BlockPos, Map<IItemKey, Long>> orderedForRequester = new HashMap<>();

    // Delivered portions of active orders, plus bounded terminal evidence for the GUI order monitor.
    private final Map<UUID, Long> deliveredForOrder = new HashMap<>();
    private final Map<UUID, Long> failedForOrder = new HashMap<>();
    private final Map<UUID, Long> interruptedForOrder = new HashMap<>();
    private final Map<UUID, Long> originalOrderAmounts = new HashMap<>();
    private final Map<UUID, Long> orderCreatedAt = new HashMap<>();
    private final Map<UUID, Long> orderUpdatedAt = new HashMap<>();
    private final Map<UUID, IItemKey> terminalItems = new HashMap<>();
    private final Map<UUID, BlockPos> terminalRequesters = new HashMap<>();
    private final LinkedHashMap<UUID, OrderSnapshot> terminalOrders = new LinkedHashMap<>();

    // Fulfillment-check callbacks for dynamic providers (crafters, machines, etc.)
    private final Map<BlockPos, ProviderCanFulfill> providerChecks = new HashMap<>();

    // Explicit reservation tracking: replaces implicit SupplyEntry.available mutation
    private final ReservationManager reservationManager = new ReservationManager();

    // Crafter buffer snapshots registered by CraftingModule each scan cycle
    private final Map<BlockPos, CrafterSnapshot> crafterSnapshots = new HashMap<>();

    // Providers skipped this tick because they returned a deferred result (e.g. buffer full).
    // Cleared at the start of each network tick via clearDeferredProviders().
    private final Set<BlockPos> deferredProviders = new HashSet<>();

    // True between beginDispatchDrain() and endDispatchDrain(), i.e. while dispatch commands handed
    // out by nextDispatchable() are still being executed. See claimStray.
    private boolean draining;

    // Orders restored from the persistent ledger on this server boot. Physical cargo reconciliation
    // must not add their counts a second time when the pipe carrying them chunks in.
    private final Set<UUID> ledgerRestoredOrders = new HashSet<>();

    @Nullable
    private OrderFailureListener failureListener;

    @Nullable
    private TerminalOrderListener terminalOrderListener;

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


    public void setTerminalOrderListener(@Nullable TerminalOrderListener listener) {
        this.terminalOrderListener = listener;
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
        clearSupplyEntries(pos);

        // Add fresh entries, keeping the list in the priority-then-position base order
        for (Map.Entry<IItemKey, Long> entry : items.entrySet()) {
            if (entry.getValue() < 0) continue;
            addSupplyEntry(entry.getKey(), pos, entry.getValue(), priority);
        }
    }

    /**
     * Register physical stock and crafting capability as independent facts for one provider.
     *
     * <p>A mixed capability creates at most two entries: the positive stock entry is inserted first
     * so it is preferred at equal priority, while the zero entry remains the network's established
     * dynamic-provider marker. Neither fact is collapsed into the other's display semantics.
     */
    public void registerSupplyCapabilities(
            BlockPos pos, Map<IItemKey, SupplyCapability> items, int priority) {
        clearSupplyEntries(pos);
        for (Map.Entry<IItemKey, SupplyCapability> entry : items.entrySet()) {
            SupplyCapability capability = entry.getValue();
            if (capability.stock() > 0) {
                addSupplyEntry(entry.getKey(), pos, capability.stock(), priority);
            }
            if (capability.craftable()) {
                addSupplyEntry(entry.getKey(), pos, 0L, priority);
            }
        }
    }

    private void clearSupplyEntries(BlockPos pos) {
        for (List<SupplyEntry> entries : supplyTable.values()) {
            entries.removeIf(e -> e.pos.equals(pos));
        }
        supplyTable.entrySet().removeIf(e -> e.getValue().isEmpty());
    }

    private void addSupplyEntry(IItemKey item, BlockPos pos, long amount, int priority) {
        List<SupplyEntry> list = supplyTable.computeIfAbsent(item, k -> new ArrayList<>());
        list.add(new SupplyEntry(pos, amount, priority));
        list.sort(BASE_ORDER);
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
        if (amount <= 0) throw new IllegalArgumentException("Order amount must be positive, got: " + amount);
        UUID id = UUID.randomUUID();
        orderQueue.put(id, new Order(id, item, amount, requester, fulfillmentMode));
        originalOrderAmounts.put(id, amount);
        terminalItems.put(id, item);
        terminalRequesters.put(id, requester);
        long now = System.currentTimeMillis();
        orderCreatedAt.put(id, now);
        orderUpdatedAt.put(id, now);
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
        }
        if (order != null || inTransit != null) {
            archiveTerminal(id, "cancelled", List.of());
        }
        deliveredForOrder.remove(id);
        failedForOrder.remove(id);
        interruptedForOrder.remove(id);
    }

    /**
     * Cancel all standing orders for a requester and clear their orderedForRequester entries.
     * Used when a pipe is removed from the network.
     */
    public void cancelOrdersFor(BlockPos requester) {
        orderQueue.entrySet().removeIf(e -> {
            if (e.getValue().requester().equals(requester)) {
                reservationManager.releaseByOrder(e.getKey());
                archiveTerminal(e.getKey(), "interrupted", List.of());
                deliveredForOrder.remove(e.getKey());
                failedForOrder.remove(e.getKey());
                interruptedForOrder.remove(e.getKey());
                return true;
            }
            return false;
        });
        inTransitOrders.entrySet().removeIf(e -> {
            if (e.getValue().requester().equals(requester)) {
                reservationManager.releaseByOrder(e.getKey());
                archiveTerminal(e.getKey(), "interrupted", List.of());
                deliveredForOrder.remove(e.getKey());
                failedForOrder.remove(e.getKey());
                interruptedForOrder.remove(e.getKey());
                return true;
            }
            return false;
        });
        orderedForRequester.remove(requester);
    }

    /**
     * Move an unextracted in-flight amount back to the open queue so another provider can fulfill it.
     * Requester accounting is unchanged because the order is still owed; only the provider reservation
     * is released. Returns the amount actually requeued.
     */
    public long requeueInTransitOrder(UUID orderId, long amount) {
        Order tracked = inTransitOrders.get(orderId);
        if (tracked == null || amount <= 0) return 0;

        long requeued = Math.min(amount, tracked.amount());
        Order released = releaseInTransit(orderId, requeued);
        if (released == null) return 0;

        Order queued = orderQueue.get(orderId);
        if (queued == null) {
            orderQueue.put(orderId, released);
        } else {
            orderQueue.put(orderId, new Order(
                    queued.id(), queued.item(), queued.amount() + released.amount(),
                    queued.requester(), queued.fulfillmentMode()));
        }
        reservationManager.releaseInFlight(orderId, tracked.item(), requeued);
        orderUpdatedAt.put(orderId, System.currentTimeMillis());
        NetDbg.out("Requeued unextracted dispatch: {} | {}x {} → {}",
                orderId.toString().substring(0, 8), requeued,
                tracked.item().toStack(1).getItem(), tracked.requester());
        return requeued;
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
            List<IItemKey> missing = getMissingIngredients(order.item(), order.amount());
            if (!missing.isEmpty()) {
                cancelAndNotify(orderIt, order, missing);
                return null;
            }
            return new DispatchCommand(
                    order.id(), supply.pos, order.requester(), order.item(), order.amount());
        }

        // Real stock: compute effective availability (raw minus active reservations)
        long effective = reservationManager.effectiveAvailable(supply.pos, order.item(), supply.available);

        // Fully reserved by other in-flight orders; the caller moves on to the next entry.
        if (effective == 0) return null;

        if (effective >= order.amount()) {
            // Full fill from real stock: create a hard reservation
            reservationManager.reserve(order.id(), supply.pos, order.requester(),
                    order.item(), order.amount(), true);
            if (effective - order.amount() == 0) {
                entries.remove(supply);
                if (entries.isEmpty()) supplyTable.remove(order.item());
            }
            return new DispatchCommand(
                    order.id(), supply.pos, order.requester(), order.item(), order.amount());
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
                && getAvailableAmount(order.item()) < order.amount()) return null;
        if (crafterExists) {
            List<IItemKey> missing = getMissingIngredients(order.item(), order.amount());
            if (!missing.isEmpty()) {
                cancelAndNotify(orderIt, order, missing);
                return null;
            }
        }

        // Pre-check passed (or no crafter covers this item): dispatch partial stock now
        reservationManager.reserve(order.id(), supply.pos, order.requester(),
                order.item(), effective, true);
        entries.remove(supply);
        if (entries.isEmpty()) supplyTable.remove(order.item());
        return new DispatchCommand(
                order.id(), supply.pos, order.requester(), order.item(), effective);
    }

    /**
     * Record that a dispatch was completed. Removes or reduces the standing order.
     * Does NOT touch orderedForRequester — that only decrements on physical delivery via notifyDelivery.
     *
     * @param orderId UUID of the order that was dispatched
     * @param shipped actual amount dispatched (≤ order amount)
     */
    public void recordDispatched(UUID orderId, long shipped) {
        if (shipped <= 0) return;
        Order order = orderQueue.get(orderId);
        if (order == null) return;
        NetDbg.out("Recorded dispatch: {} | {} items shipped", orderId.toString().substring(0, 8), shipped);
        reservationManager.transitionByOrder(orderId, AllocationState.IN_TRANSIT);
        settleFromQueue(order, shipped);
    }

    /**
     * Move {@code amount} of a queued order into the in-transit books: the queued entry shrinks (or
     * goes away when nothing is left to fill) and the same amount starts being tracked against the
     * order id, which is what a later delivery or failure acknowledgement resolves against.
     *
     * <p>Deliberately the single path for this, shared by {@link #recordDispatched} and
     * {@link #claimStray}: a queued amount can only ever leave the queue through here, so exactly one
     * of the two settles any given unit. {@code orderedForRequester} is untouched — the requester is
     * still owed the items either way, they are merely in flight now rather than pending.
     */
    private void settleFromQueue(Order order, long amount) {
        trackInTransit(order, amount);
        if (amount >= order.amount()) {
            orderQueue.remove(order.id());
        } else {
            orderQueue.put(order.id(), new Order(order.id(), order.item(), order.amount() - amount,
                    order.requester(), order.fulfillmentMode()));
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
        return new StrayClaim(best.requester(), best.id());
    }

    /**
     * Release the reservations backing an order that was reserved but never shipped, so the
     * provider's stock is free again when the order is retried.
     */
    public void releaseReservations(UUID orderId) {
        reservationManager.releaseByOrder(orderId);
    }

    /**
     * Remove all supply entries for a provider that returned 0 items this tick.
     * Prevents repeated dispatch attempts to a provider that can't currently extract.
     * The provider will re-register supply on its next scan cycle.
     */
    public void markSupplyUnavailable(BlockPos provider) {
        for (List<SupplyEntry> entries : supplyTable.values()) {
            entries.removeIf(e -> e.pos.equals(provider));
        }
        supplyTable.entrySet().removeIf(e -> e.getValue().isEmpty());
        reservationManager.invalidateByProvider(provider);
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
     */
    public void notifyDelivery(UUID orderId, BlockPos requester, IItemKey item, long amount) {
        Order resolved = resolveInTransit(orderId, requester, item, amount, true);
        if (resolved == null) return;
        NetDbg.out("Delivery notified: {} received {}x {}",
                requester, resolved.amount(), item.toStack(1).getItem());
    }

    /**
     * Record failed delivery for a tracked dispatch and requeue the missing amount. Same validation
     * as {@link #notifyDelivery(UUID, BlockPos, IItemKey, long)}.
     *
     * @return replacement order id, or {@code null} when the acknowledgement was rejected
     */
    @Nullable
    public UUID notifyDeliveryFailed(UUID orderId, BlockPos requester, IItemKey item, long amount) {
        Order resolved = resolveInTransit(orderId, requester, item, amount, false);
        if (resolved == null) return null;

        NetDbg.out("Delivery failed: {} lost {}x {}",
                resolved.requester(), resolved.amount(), resolved.item().toStack(1).getItem());
        return placeOrder(resolved.item(), resolved.amount(), resolved.requester(), resolved.fulfillmentMode());
    }

    /**
     * Shared validated release-then-decrement behind both delivery and failure acknowledgement.
     * Rejects — logs, mutates nothing — when the delivery id is unknown or already fully resolved
     * (a duplicate acknowledgement), when the requester or item doesn't match the tracked order, or
     * when the amount is not positive. An amount larger than what is actually in flight is clamped
     * rather than rejected, so an over-report settles its own order without reaching into a
     * concurrent order to the same requester for the same item.
     *
     * @return the portion resolved (already released from in-transit), or {@code null} if rejected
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
                    "Item {} acknowledgement for delivery {} reported {} but only {} was in flight -- clamping",
                    delivered ? "delivery" : "failure", orderId, amount, tracked.amount());
        }

        Order released = releaseInTransit(orderId, resolved);
        if (delivered) {
            deliveredForOrder.merge(orderId, resolved, Long::sum);
        } else {
            failedForOrder.merge(orderId, resolved, Long::sum);
        }
        decrementOrdered(tracked.requester(), tracked.item(), resolved);
        // Released against the order, not the requester: two concurrent orders for the same item to
        // the same requester would otherwise resolve whichever the map iterated over first.
        reservationManager.releaseInFlight(orderId, tracked.item(), resolved);
        boolean terminal = !orderQueue.containsKey(orderId) && !inTransitOrders.containsKey(orderId);
        if (terminal) {
            long requested = originalOrderAmounts.getOrDefault(orderId, 0L);
            long deliveredTotal = deliveredForOrder.getOrDefault(orderId, 0L);
            long failedTotal = failedForOrder.getOrDefault(orderId, 0L);
            String terminalState;
            if (deliveredTotal >= requested && failedTotal == 0) terminalState = "completed";
            else if (deliveredTotal > 0 && failedTotal > 0) terminalState = "partially_failed";
            else terminalState = delivered ? "interrupted" : "failed";
            archiveTerminal(orderId, terminalState, List.of());
            deliveredForOrder.remove(orderId);
            failedForOrder.remove(orderId);
            interruptedForOrder.remove(orderId);
            // No part of the order is outstanding anywhere, so no provider stock may stay
            // committed to it. Anything left here is a partial-dispatch straggler that would
            // otherwise deduct from the provider's effective supply for the rest of the session.
            reservationManager.releaseByOrder(orderId);
        }
        if (!terminal) orderUpdatedAt.put(orderId, System.currentTimeMillis());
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
        Map<IItemKey, Long> claimed = new HashMap<>();
        Set<IItemKey> visited = new HashSet<>();
        return collectMissing(item, amount, claimed, visited);
    }

    /** Dry-run a new external order after reserving every order still waiting for dispatch. */
    public List<IItemKey> getMissingIngredientsAfterQueuedOrders(IItemKey item, long amount) {
        Map<IItemKey, Long> claimed = new HashMap<>();
        for (Order order : orderQueue.values()) {
            claimed.merge(order.item(), order.amount(), Long::sum);
        }
        Set<IItemKey> visited = new HashSet<>();
        return collectMissing(item, amount, claimed, visited);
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
            Map<IItemKey, Long> claimed, Set<IItemKey> visited) {
        if (!visited.add(item)) return List.of(); // cycle guard: optimistically assume satisfiable

        try {
            // Sum real stock across all provider entries for this item
            long realStock = 0;
            List<SupplyEntry> entries = supplyTable.get(item);
            if (entries != null) {
                for (SupplyEntry e : entries) {
                    if (e.available > 0) realStock += e.available;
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
                            collectMissing(ItemStorageLookup.of(ing), amt, claimed, visited);
                    List<IItemKey> missing = check.getMissingFor(item, remaining, checker);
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

    /** Side-effect-free recursive craft preview over the live supply/crafter view. */
    public com.logistics.pipe.network.CraftPreviewPlanner.Result previewCraft(IItemKey item, long amount) {
        Map<IItemKey, Long> initialClaims = new HashMap<>();
        for (Order order : orderQueue.values()) {
            initialClaims.merge(order.item(), order.amount(), Long::sum);
        }
        return new com.logistics.pipe.network.CraftPreviewPlanner().preview(item, amount, this, initialClaims);
    }

    // ===== Crafter Snapshot Registration =====

    public void registerCrafterSnapshot(BlockPos pos, CrafterSnapshot snapshot) {
        crafterSnapshots.put(pos, snapshot);
    }

    public void unregisterCrafterSnapshot(BlockPos pos) {
        crafterSnapshots.remove(pos);
    }


    /** Amount still in flight for {@code orderId}, or zero when the id is unknown or only queued. */
    public long getInTransitAmount(UUID orderId) {
        Order order = inTransitOrders.get(orderId);
        return order == null ? 0 : order.amount();
    }

    /**
     * Restore a delivery whose physical cargo already exists outside the network's control.
     *
     * <p>This is deliberately not a queued order: queueing it would dispatch replacement stock and
     * duplicate the surviving cargo. The requester accounting and in-transit record are restored
     * under the original id so the existing delivery acknowledgement can complete exactly once.
     * The provider reservation is restored as in-flight as well, preventing the surviving cargo
     * from being sold again while it is still owed.
     */
    public void restoreInTransitOrder(UUID orderId, IItemKey item, long amount, BlockPos requester,
            BlockPos provider, FulfillmentMode fulfillmentMode) {
        if (provider == null || amount <= 0) return;
        if (orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId)) return;
        restoreOrderState(orderId, item, 0, amount, requester, fulfillmentMode);
        if (!inTransitOrders.containsKey(orderId)) return;
        ReservationId reservation = reservationManager.reserve(
                orderId, provider, requester, item, amount, true);
        reservationManager.transition(reservation, AllocationState.IN_TRANSIT);
    }

    /**
     * Restore one interrupted order that may have both an undispatched and a physically committed
     * portion. The two portions share the original order id, but requester accounting is increased
     * only once by their sum. No provider reservation is recreated here: persisted provider dispatch
     * queues already subtract their unextracted goods from the supply table, and goods in pipes have
     * already left that table.
     */
    public void restoreOrderState(UUID orderId, IItemKey item, long queuedAmount, long inTransitAmount,
            BlockPos requester, FulfillmentMode fulfillmentMode) {
        if (orderId == null || item == null || requester == null) return;
        if (queuedAmount <= 0 && inTransitAmount <= 0) return;
        if (orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId)) return;
        if (queuedAmount > 0) {
            orderQueue.put(orderId, new Order(orderId, item, queuedAmount, requester, fulfillmentMode));
        }
        if (inTransitAmount > 0) {
            inTransitOrders.put(orderId, new Order(orderId, item, inTransitAmount, requester, fulfillmentMode));
        }
        originalOrderAmounts.putIfAbsent(orderId, queuedAmount + inTransitAmount);
        terminalItems.putIfAbsent(orderId, item);
        terminalRequesters.putIfAbsent(orderId, requester);
        long now = System.currentTimeMillis();
        orderCreatedAt.putIfAbsent(orderId, now);
        orderUpdatedAt.putIfAbsent(orderId, now);
        orderedForRequester
                .computeIfAbsent(requester, k -> new HashMap<>())
                .merge(item, queuedAmount + inTransitAmount, Long::sum);
        NetDbg.out("Restored order state: {} | queued={} inTransit={} {} → {}",
                orderId.toString().substring(0, 8), queuedAmount, inTransitAmount,
                item.toStack(1).getItem(), requester);
    }

    /**
     * Add one physically persisted packet's remaining amount to restored order accounting. Unlike
     * {@link #restoreOrderState}, this is additive because one order can be spread across several
     * pipe block entities, each of which reconciles only the cargo it physically holds.
     */
    public void addRestoredInTransit(UUID orderId, IItemKey item, long amount,
            BlockPos requester, FulfillmentMode fulfillmentMode) {
        if (orderId == null || item == null || requester == null || amount <= 0) return;
        if (isLedgerRestoredOrder(orderId)) return;
        Order existing = inTransitOrders.get(orderId);
        if (existing == null) {
            restoreOrderState(orderId, item, 0, amount, requester, fulfillmentMode);
            return;
        }
        inTransitOrders.put(orderId, new Order(orderId, item,
                existing.amount() + amount, requester, fulfillmentMode));
        orderedForRequester
                .computeIfAbsent(requester, k -> new HashMap<>())
                .merge(item, amount, Long::sum);
    }

    /** Allocation-free active-order traversal used by the per-tick persistence mirror. */
    @FunctionalInterface
    interface ActiveOrderVisitor {
        void visit(UUID orderId, IItemKey item, long queued, long inTransit,
                BlockPos requester, FulfillmentMode fulfillmentMode);
    }

    void forEachActiveOrder(ActiveOrderVisitor visitor) {
        for (Map.Entry<UUID, Order> entry : orderQueue.entrySet()) {
            Order queuedOrder = entry.getValue();
            Order transit = inTransitOrders.get(entry.getKey());
            visitor.visit(entry.getKey(), queuedOrder.item(), queuedOrder.amount(),
                    transit == null ? 0 : transit.amount(), queuedOrder.requester(), queuedOrder.fulfillmentMode());
        }
        for (Map.Entry<UUID, Order> entry : inTransitOrders.entrySet()) {
            if (orderQueue.containsKey(entry.getKey())) continue;
            Order transit = entry.getValue();
            visitor.visit(entry.getKey(), transit.item(), 0, transit.amount(),
                    transit.requester(), transit.fulfillmentMode());
        }
    }

    /** Restore one order loaded from the persistent ledger and mark it as ledger-owned for this boot. */
    void restorePersistedOrder(UUID orderId, IItemKey item, long queuedAmount, long inTransitAmount,
            BlockPos requester, FulfillmentMode fulfillmentMode) {
        if (orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId)) return;
        restoreOrderState(orderId, item, queuedAmount, inTransitAmount, requester, fulfillmentMode);
        ledgerRestoredOrders.add(orderId);
    }

    boolean isLedgerRestoredOrder(UUID orderId) {
        return ledgerRestoredOrders.contains(orderId);
    }

    // ===== Order Query =====

    /** {@code true} if the order is still pending in the queue (not yet fully dispatched). */
    public boolean hasOrder(UUID orderId) {
        return orderQueue.containsKey(orderId);
    }

    /** {@code true} while the order is either queued or in flight. */
    public boolean isOrderActive(UUID orderId) {
        return orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId);
    }

    /** Whether any queued or in-flight order still needs {@code item}. */
    public boolean hasActiveOrderFor(IItemKey item) {
        for (Order order : orderQueue.values()) {
            if (order.item().equals(item)) return true;
        }
        for (Order order : inTransitOrders.values()) {
            if (order.item().equals(item)) return true;
        }
        return false;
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

    /** Undispatched queued order amount for {@code item} across all requesters. */
    public long getUndispatchedOrderAmount(IItemKey item) {
        long total = 0;
        for (Order order : orderQueue.values()) {
            if (order.item().equals(item)) total += order.amount();
        }
        return total;
    }

    /**
     * Get total available supply for an item across all providers.
     * Returns Long.MAX_VALUE if any crafter entry (available == 0) can produce it on demand,
     * since the item can always be crafted. Otherwise returns the sum of real-stock amounts.
     */
    public long getAvailableAmount(IItemKey item) {
        List<SupplyEntry> entries = supplyTable.get(item);
        if (entries == null || entries.isEmpty()) return 0L;
        long total = 0;
        for (SupplyEntry e : entries) {
            if (e.available == 0) return Long.MAX_VALUE; // crafter: on-demand, effectively unlimited
            total += e.available;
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

    /**
     * Independent supply facts for remote proxies and diagnostics. Unlike the display-oriented
     * {@link #getAllAvailableItems()}, a positive physical stock total does not erase the separate
     * fact that a dynamic provider can craft the item.
     */
    public Map<IItemKey, SupplyCapability> getSupplyCapabilities() {
        Map<IItemKey, SupplyCapability> result = new HashMap<>();
        for (Map.Entry<IItemKey, List<SupplyEntry>> entry : supplyTable.entrySet()) {
            long stock = 0;
            boolean craftable = false;
            for (SupplyEntry supply : entry.getValue()) {
                if (supply.available == 0) craftable = true;
                else stock += supply.available;
            }
            if (stock > 0 || craftable) {
                result.put(entry.getKey(), new SupplyCapability(stock, craftable));
            }
        }
        return result;
    }

    /**
     * Bounded read-only snapshot of active orders for diagnostic viewers. The list preserves the
     * standing-order FIFO order where possible and never mutates booking state.
     */
    public List<OrderSnapshot> snapshotOrders(int limit) {
        return snapshotOrders(limit, true);
    }

    /** Snapshot orders; lightweight snapshots omit the recursive missing-ingredient calculation. */
    public List<OrderSnapshot> snapshotOrders(int limit, boolean includeMissing) {
        if (limit <= 0) return List.of();
        List<OrderSnapshot> result = new ArrayList<>();
        Set<UUID> ids = new LinkedHashSet<>(orderQueue.keySet());
        for (UUID id : inTransitOrders.keySet()) ids.add(id);
        for (UUID id : ids) {
            if (result.size() >= limit) break;
            Order queuedOrder = orderQueue.get(id);
            Order inTransit = inTransitOrders.get(id);
            Order basis = queuedOrder != null ? queuedOrder : inTransit;
            if (basis == null) continue;
            long queued = queuedOrder == null ? 0 : queuedOrder.amount();
            long transit = inTransit == null ? 0 : inTransit.amount();
            List<IItemKey> missing = includeMissing && queued > 0
                    ? getMissingIngredients(basis.item(), queued)
                    : List.of();
            result.add(new OrderSnapshot(
                    id,
                    basis.item(),
                    queued,
                    transit,
                    deliveredForOrder.getOrDefault(id, 0L),
                    reservationManager.amountForOrder(id),
                    reservationManager.providersForOrder(id),
                    basis.requester(),
                    missing,
                    includeMissing || queued == 0 ? "" : "unknown",
                    orderCreatedAt.getOrDefault(id, 0L),
                    orderUpdatedAt.getOrDefault(id, 0L),
                    originalOrderAmounts.getOrDefault(id, queued + transit + deliveredForOrder.getOrDefault(id, 0L)),
                    failedForOrder.getOrDefault(id, 0L),
                    interruptedForOrder.getOrDefault(id, 0L)));
        }
        for (OrderSnapshot terminal : terminalOrders.values()) {
            if (result.size() >= limit) break;
            result.add(terminal);
        }
        return result;
    }

    private void archiveTerminal(UUID id, String state, List<IItemKey> missing) {
        Long original = originalOrderAmounts.remove(id);
        if (original == null) return;
        ledgerRestoredOrders.remove(id);
        if (terminalOrderListener != null) {
            terminalOrderListener.onTerminalOrder(id, state);
        }
        long now = System.currentTimeMillis();
        long delivered = deliveredForOrder.getOrDefault(id, 0L);
        long failed = failedForOrder.getOrDefault(id, 0L);
        long interrupted = interruptedForOrder.getOrDefault(id, 0L);
        long unaccounted = Math.max(0L, original - delivered - failed - interrupted);
        if ("cancelled".equals(state) || "interrupted".equals(state) || "partially_failed".equals(state)) {
            interrupted += unaccounted;
        } else if ("failed".equals(state)) {
            failed += unaccounted;
        }
        terminalOrders.remove(id); // refresh insertion order for repeated synthetic ids in tests
        terminalOrders.put(id, new OrderSnapshot(
                id,
                itemForTerminal(id),
                0,
                0,
                delivered,
                0,
                List.of(),
                terminalRequester(id),
                missing,
                state,
                orderCreatedAt.getOrDefault(id, now),
                now,
                original,
                failed,
                interrupted));
        orderCreatedAt.remove(id);
        orderUpdatedAt.remove(id);
        terminalItems.remove(id);
        terminalRequesters.remove(id);
        while (terminalOrders.size() > 100) {
            UUID eldest = terminalOrders.keySet().iterator().next();
            terminalOrders.remove(eldest);
        }
    }

    private IItemKey itemForTerminal(UUID id) {
        Order queued = orderQueue.get(id);
        Order transit = inTransitOrders.get(id);
        Order basis = queued != null ? queued : transit;
        if (basis != null) return basis.item();
        // The live order records are removed before archiveTerminal in cancellation paths. Keep a
        // conservative unknown-looking snapshot rather than guessing; callers only use it when the
        // terminal item map below has been populated.
        IItemKey item = terminalItems.get(id);
        if (item != null) return item;
        throw new IllegalStateException("missing terminal item for order " + id);
    }

    private BlockPos terminalRequester(UUID id) {
        Order queued = orderQueue.get(id);
        Order transit = inTransitOrders.get(id);
        Order basis = queued != null ? queued : transit;
        BlockPos requester = terminalRequesters.get(id);
        return basis != null ? basis.requester() : requester != null ? requester : BlockPos.ZERO;
    }

    /**
     * Move every queued, in-flight, and terminal order whose requester belongs to a split-off
     * component into that component's controller. Reservations survive only when their provider is
     * in the same component; cross-component reservations are released because the provider side
     * will republish real stock independently after the topology split.
     */
    void transferOrdersForRequesters(java.util.Set<BlockPos> component, NetworkController target) {
        java.util.Set<UUID> movedOrders = new HashSet<>();

        for (var it = orderQueue.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getValue().requester())) continue;
            target.orderQueue.put(entry.getKey(), entry.getValue());
            movedOrders.add(entry.getKey());
            it.remove();
        }
        for (var it = inTransitOrders.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getValue().requester())) continue;
            target.inTransitOrders.put(entry.getKey(), entry.getValue());
            movedOrders.add(entry.getKey());
            it.remove();
        }
        for (BlockPos requester : component) {
            Map<IItemKey, Long> ordered = orderedForRequester.remove(requester);
            if (ordered != null) target.orderedForRequester.put(requester, ordered);
        }

        for (UUID orderId : movedOrders) {
            transferKey(deliveredForOrder, target.deliveredForOrder, orderId);
            transferKey(failedForOrder, target.failedForOrder, orderId);
            transferKey(interruptedForOrder, target.interruptedForOrder, orderId);
            transferKey(originalOrderAmounts, target.originalOrderAmounts, orderId);
            transferKey(orderCreatedAt, target.orderCreatedAt, orderId);
            transferKey(orderUpdatedAt, target.orderUpdatedAt, orderId);
            transferKey(terminalItems, target.terminalItems, orderId);
            transferKey(terminalRequesters, target.terminalRequesters, orderId);
            if (ledgerRestoredOrders.remove(orderId)) {
                target.ledgerRestoredOrders.add(orderId);
            }
            reservationManager.transferByOrder(orderId, target.reservationManager, component);
        }

        for (var it = terminalOrders.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getValue().requester())) continue;
            target.terminalOrders.put(entry.getKey(), entry.getValue());
            it.remove();
        }
    }

    private static <T> void transferKey(Map<UUID, T> source, Map<UUID, T> target, UUID key) {
        T value = source.remove(key);
        if (value != null) target.put(key, value);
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

        // Merge orderedForRequester
        for (Map.Entry<BlockPos, Map<IItemKey, Long>> entry : other.orderedForRequester.entrySet()) {
            Map<IItemKey, Long> myMap =
                    orderedForRequester.computeIfAbsent(entry.getKey(), k -> new HashMap<>());
            entry.getValue().forEach((variant, amount) -> myMap.merge(variant, amount, Long::sum));
        }

        // Merge order metadata; active order records were merged above and need the same identity
        // bookkeeping to leave terminal evidence after completion or cancellation.
        for (Map.Entry<UUID, Long> entry : other.originalOrderAmounts.entrySet()) {
            originalOrderAmounts.putIfAbsent(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<UUID, Long> entry : other.deliveredForOrder.entrySet()) {
            deliveredForOrder.merge(entry.getKey(), entry.getValue(), Long::sum);
        }
        for (Map.Entry<UUID, Long> entry : other.failedForOrder.entrySet()) {
            failedForOrder.merge(entry.getKey(), entry.getValue(), Long::sum);
        }
        for (Map.Entry<UUID, Long> entry : other.interruptedForOrder.entrySet()) {
            interruptedForOrder.merge(entry.getKey(), entry.getValue(), Long::sum);
        }
        for (Map.Entry<UUID, Long> entry : other.orderCreatedAt.entrySet()) {
            orderCreatedAt.putIfAbsent(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<UUID, Long> entry : other.orderUpdatedAt.entrySet()) {
            orderUpdatedAt.putIfAbsent(entry.getKey(), entry.getValue());
        }
        terminalItems.putAll(other.terminalItems);
        terminalRequesters.putAll(other.terminalRequesters);
        ledgerRestoredOrders.addAll(other.ledgerRestoredOrders);
        for (OrderSnapshot terminal : other.terminalOrders.values()) {
            terminalOrders.putIfAbsent(terminal.orderId(), terminal);
        }
        while (terminalOrders.size() > 100) {
            terminalOrders.remove(terminalOrders.keySet().iterator().next());
        }

        // Merge provider checks
        providerChecks.putAll(other.providerChecks);

        // Merge reservations
        reservationManager.merge(other.reservationManager);

        // Merge crafter snapshots
        crafterSnapshots.putAll(other.crafterSnapshots);
    }


    // Package-private diagnostic used by regression tests to prove terminal metadata is bounded.
    int terminalMetadataEntriesForTesting() {
        return orderUpdatedAt.size() + orderCreatedAt.size() + originalOrderAmounts.size()
                + deliveredForOrder.size() + failedForOrder.size() + interruptedForOrder.size()
                + terminalItems.size() + terminalRequesters.size();
    }

    int terminalOrderCountForTesting() {
        return terminalOrders.size();
    }

    // ===== Helpers =====

    private void cancelAndNotify(
            Iterator<Map.Entry<UUID, Order>> orderIt, Order order, List<IItemKey> missing) {
        archiveTerminal(order.id(), "failed", missing);
        orderIt.remove();
        decrementOrdered(order.requester(), order.item(), order.amount());
        reservationManager.releaseByOrder(order.id());
        deliveredForOrder.remove(order.id());
        failedForOrder.remove(order.id());
        interruptedForOrder.remove(order.id());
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
                new Order(order.id(), order.item(), shipped, order.requester(), order.fulfillmentMode()),
                (existing, added) -> new Order(
                        existing.id(),
                        existing.item(),
                        existing.amount() + added.amount(),
                        existing.requester(),
                        existing.fulfillmentMode()));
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
                tracked.fulfillmentMode()));
        return new Order(tracked.id(), tracked.item(), amount, tracked.requester(), tracked.fulfillmentMode());
    }
}

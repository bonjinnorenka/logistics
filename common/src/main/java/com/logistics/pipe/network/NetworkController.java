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
        final Set<BlockPos> sourceInventories;
        /** Amount each inventory can yield under the provider's mode, before queue netting. */
        final Map<BlockPos, Long> sourceInventoryAmounts;
        /** Total physical amount in each inventory, including slots the provider mode protects. */
        final Map<BlockPos, Long> sourceInventoryPhysicalAmounts;

        SupplyEntry(BlockPos pos, long available, int priority, Set<BlockPos> sourceInventories) {
            this(pos, available, priority, sourceInventories, Map.of(), Map.of());
        }

        SupplyEntry(BlockPos pos, long available, int priority, Map<BlockPos, Long> sourceInventoryAmounts) {
            this(pos, available, priority, sourceInventoryAmounts, sourceInventoryAmounts);
        }

        SupplyEntry(BlockPos pos, long available, int priority, Map<BlockPos, Long> sourceInventoryAmounts,
                Map<BlockPos, Long> sourceInventoryPhysicalAmounts) {
            this(pos, available, priority,
                    unionKeys(sourceInventoryAmounts, sourceInventoryPhysicalAmounts),
                    sourceInventoryAmounts, sourceInventoryPhysicalAmounts);
        }

        private SupplyEntry(BlockPos pos, long available, int priority, Set<BlockPos> sourceInventories,
                Map<BlockPos, Long> sourceInventoryAmounts, Map<BlockPos, Long> sourceInventoryPhysicalAmounts) {
            this.pos = pos;
            this.available = available;
            this.priority = priority;
            this.sourceInventories = Set.copyOf(sourceInventories);
            this.sourceInventoryAmounts = Map.copyOf(sourceInventoryAmounts);
            this.sourceInventoryPhysicalAmounts = Map.copyOf(sourceInventoryPhysicalAmounts);
        }

        private static Set<BlockPos> unionKeys(Map<BlockPos, Long> left, Map<BlockPos, Long> right) {
            Set<BlockPos> union = new HashSet<>(left.keySet());
            union.addAll(right.keySet());
            return union;
        }

        SupplyEntry copy() {
            return new SupplyEntry(pos, available, priority, sourceInventories,
                    sourceInventoryAmounts, sourceInventoryPhysicalAmounts);
        }
    }

    /**
     * Command returned by {@link #nextDispatchable()} describing what the network wants dispatched.
     */
    public record DispatchCommand(
            UUID orderId, BlockPos provider, BlockPos requester, IItemKey item, long amount,
            BlockPos destinationKey) {}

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

    /**
     * Real-time insertion probe for an order destination. Kept as an injected function so this
     * controller remains loader-independent; the owning network supplies the world-backed probe.
     */
    @FunctionalInterface
    public interface DestinationCapacityProbe {
        DestinationCapacity probe(BlockPos requester, @Nullable BlockPos inventory, IItemKey item);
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

    // Live destination-room probe used to separate logical demand from physical deliverability.
    private final DestinationCapacityProbe destinationCapacityProbe;

    private record DestinationProbeKey(BlockPos requester, @Nullable BlockPos inventory, IItemKey item) {}

    // Destination state cannot change during one synchronous dispatch drain. Memoizing probes there
    // prevents many blocked orders to one inventory from repeating the same storage simulation.
    private final Map<DestinationProbeKey, DestinationCapacity> destinationProbeCache = new HashMap<>();

    // A completely empty insertion result is stable until the destination block entity changes, but
    // inventories expose no loader-independent change event. Re-poll those endpoints at a low rate;
    // positive capacity is never cached across drains because overcommitting it would be unsafe.
    private static final long ZERO_CAPACITY_PROBE_INTERVAL_TICKS = 10;
    private static final long ZERO_CAPACITY_PROBE_PRUNE_INTERVAL_TICKS = 200;
    private record ZeroDestinationProbe(long tick, DestinationCapacity capacity) {}
    private final Map<DestinationProbeKey, ZeroDestinationProbe> zeroDestinationProbes = new HashMap<>();
    private long dispatchDrainGameTime = -1;

    // Standing orders in insertion order (FIFO)
    private final Map<UUID, Order> orderQueue = new LinkedHashMap<>();

    // Queued production inputs already committed to a craft/process job. This is explicit order
    // metadata because ingredient destinations can be satellites or crafters currently hidden by
    // blocking mode, neither of which is discoverable from the provider table.
    private final Set<UUID> committedIngredientOrders = new HashSet<>();

    // Dispatched orders that are physically traveling and can be retried if delivery fails.
    private final Map<UUID, Order> inTransitOrders = new HashMap<>();

    // Physical inventory key resolved when each in-flight order was committed. Two requester pipes
    // feeding the same inventory must share one capacity budget; unresolved destinations use the
    // requester pipe position as a conservative identity.
    private final Map<UUID, BlockPos> inTransitDestinationKeys = new HashMap<>();
    private final Map<UUID, BlockPos> inTransitProviders = new HashMap<>();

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

    // Inventory topology independent of whether a provider currently has positive stock for an item.
    private final Map<BlockPos, Set<BlockPos>> providerInventoryCoverage = new HashMap<>();
    private final Set<BlockPos> providerBackedInventories = new HashSet<>();
    // Gross per-inventory item scans, retained even when queue netting hides the aggregate supply entry.
    private final Map<BlockPos, Set<MaintenanceKey>> providerInventoryItemScans = new HashMap<>();
    private final Map<MaintenanceKey, BlockPos> canonicalInventoryScanProviders = new HashMap<>();

    private record MaintenanceKey(BlockPos inventory, IItemKey item) {}
    private record MaintenanceOwner(BlockPos supplier, String moduleKey) {}

    // Supplier module owner → item targets at its single supplied inventory. Several suppliers targeting
    // the same inventory are merged by maximum target, never summed.
    private final Map<MaintenanceOwner, Map<MaintenanceKey, Long>> supplierMaintenanceTargets = new HashMap<>();
    private final Map<MaintenanceKey, Long> maintenanceTargetCache = new HashMap<>();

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
        this(hopDistance, (requester, inventory, item) -> DestinationCapacity.unknown(inventory));
    }

    /**
     * @param hopDistance routed-distance oracle, normally the owning network's graph
     * @param destinationCapacityProbe live insertion probe for stock-maintenance destinations
     */
    public NetworkController(HopDistance hopDistance, DestinationCapacityProbe destinationCapacityProbe) {
        this.hopDistance = hopDistance;
        this.destinationCapacityProbe = Objects.requireNonNull(destinationCapacityProbe);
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
        registerSupply(pos, items, priority, Map.of());
    }

    /**
     * Register supply with the inventory positions each item was scanned from. Provenance is
     * item-specific so another item or another inventory behind the same provider is not restricted.
     */
    public void registerSupply(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Set<BlockPos>> sourceInventories) {
        clearSupplyEntries(pos);
        if (providerInventoryItemScans.remove(pos) != null) rebuildCanonicalInventoryScanProviders();

        // Add fresh entries, keeping the list in the priority-then-position base order
        for (Map.Entry<IItemKey, Long> entry : items.entrySet()) {
            if (entry.getValue() < 0) continue;
            addSupplyEntry(entry.getKey(), pos, entry.getValue(), priority,
                    sourceInventories.getOrDefault(entry.getKey(), Set.of()));
        }
    }

    /**
     * Register supply with exact per-inventory amounts. {@code sourceInventoryAmounts} is what the
     * provider can extract under its mode before dispatch-queue netting; the aggregate {@code items}
     * amount is net of that queue. Physical totals include mode-protected stock and are used only
     * to decide how much of that physical stock already satisfies a maintenance target.
     */
    public void registerSupplyWithInventoryAmounts(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventoryAmounts) {
        registerSupplyWithInventoryAmounts(
                pos, items, priority, sourceInventoryAmounts, sourceInventoryAmounts);
    }

    /** Register exact extractable and physical per-inventory scan amounts. */
    public void registerSupplyWithInventoryAmounts(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventoryAmounts,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventoryPhysicalAmounts) {
        clearSupplyEntries(pos);
        Set<MaintenanceKey> scanned = new HashSet<>();
        for (Map.Entry<IItemKey, Map<BlockPos, Long>> itemSources : sourceInventoryAmounts.entrySet()) {
            for (Map.Entry<BlockPos, Long> source : itemSources.getValue().entrySet()) {
                if (source.getValue() != null && source.getValue() > 0) {
                    scanned.add(new MaintenanceKey(source.getKey(), itemSources.getKey()));
                }
            }
        }
        if (scanned.isEmpty()) {
            if (providerInventoryItemScans.remove(pos) != null) rebuildCanonicalInventoryScanProviders();
        } else {
            Set<MaintenanceKey> immutableScan = Set.copyOf(scanned);
            Set<MaintenanceKey> previous = providerInventoryItemScans.put(pos, immutableScan);
            if (!immutableScan.equals(previous)) rebuildCanonicalInventoryScanProviders();
        }
        for (Map.Entry<IItemKey, Long> entry : items.entrySet()) {
            if (entry.getValue() < 0) continue;
            addSupplyEntry(entry.getKey(), pos, entry.getValue(), priority,
                    sourceInventoryAmounts.getOrDefault(entry.getKey(), Map.of()),
                    sourceInventoryPhysicalAmounts.getOrDefault(entry.getKey(), Map.of()));
        }
    }

    /** Register a physical-provider scan that is already net of its unextracted dispatch queue. */
    public void registerSupplyNetOfDispatchQueue(BlockPos pos, Map<IItemKey, Long> items, int priority) {
        registerSupplyNetOfDispatchQueue(pos, items, priority, Map.of());
    }

    /** Register a provenance-aware physical-provider scan already net of its dispatch queue. */
    public void registerSupplyNetOfDispatchQueue(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Set<BlockPos>> sourceInventories) {
        reservationManager.markSupersededByNetScan(pos);
        registerSupply(pos, items, priority, sourceInventories);
    }

    /** Register an amount-provenanced physical-provider scan already net of its dispatch queue. */
    public void registerSupplyNetOfDispatchQueueWithInventoryAmounts(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventoryAmounts) {
        registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                pos, items, priority, sourceInventoryAmounts, sourceInventoryAmounts);
    }

    /** Register an amount-provenanced scan with separate physical totals, net of its dispatch queue. */
    public void registerSupplyNetOfDispatchQueueWithInventoryAmounts(
            BlockPos pos,
            Map<IItemKey, Long> items,
            int priority,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventoryAmounts,
            Map<IItemKey, Map<BlockPos, Long>> sourceInventoryPhysicalAmounts) {
        reservationManager.markSupersededByNetScan(pos);
        registerSupplyWithInventoryAmounts(
                pos, items, priority, sourceInventoryAmounts, sourceInventoryPhysicalAmounts);
    }

    /** Record the inventories a provider can expose even when they contain none of a given item. */
    public void registerProviderInventoryCoverage(BlockPos pos, Set<BlockPos> inventoryPositions) {
        Set<BlockPos> updated = inventoryPositions == null ? Set.of() : Set.copyOf(inventoryPositions);
        Set<BlockPos> previous = providerInventoryCoverage.get(pos);
        if (java.util.Objects.equals(previous, updated) || previous == null && updated.isEmpty()) return;
        if (updated.isEmpty()) {
            providerInventoryCoverage.remove(pos);
        } else {
            providerInventoryCoverage.put(pos, updated);
        }
        rebuildProviderBackedInventoryIndex();
    }

    private void rebuildProviderBackedInventoryIndex() {
        providerBackedInventories.clear();
        for (Set<BlockPos> inventories : providerInventoryCoverage.values()) {
            providerBackedInventories.addAll(inventories);
        }
    }

    /** Replace all maintenance targets owned by one supplier pipe. */
    public void registerSupplierMaintenance(
            BlockPos supplier, BlockPos inventory, Map<IItemKey, Long> targets) {
        registerSupplierMaintenance(supplier, "", inventory, targets);
    }

    /** Replace all maintenance targets owned by one supplier module instance. */
    public void registerSupplierMaintenance(
            BlockPos supplier, String moduleKey, BlockPos inventory, Map<IItemKey, Long> targets) {
        if (supplier == null) return;
        MaintenanceOwner owner = new MaintenanceOwner(supplier, moduleKey == null ? "" : moduleKey);
        Map<MaintenanceKey, Long> owned = new HashMap<>();
        if (inventory != null && targets != null) {
            for (Map.Entry<IItemKey, Long> target : targets.entrySet()) {
                if (target.getKey() != null && target.getValue() != null && target.getValue() > 0) {
                    owned.put(new MaintenanceKey(inventory, target.getKey()), target.getValue());
                }
            }
        }
        if (owned.isEmpty()) {
            if (supplierMaintenanceTargets.remove(owner) != null) rebuildMaintenanceTargetCache();
            return;
        }
        Map<MaintenanceKey, Long> previous = supplierMaintenanceTargets.put(owner, owned);
        if (!owned.equals(previous)) rebuildMaintenanceTargetCache();
    }

    /** Remove all maintenance targets owned by supplier modules at one pipe position. */
    public void unregisterSupplierMaintenance(BlockPos supplier) {
        if (supplier == null) return;
        boolean removed = supplierMaintenanceTargets.keySet().removeIf(owner -> owner.supplier().equals(supplier));
        if (removed) rebuildMaintenanceTargetCache();
    }

    /** Remove the maintenance targets owned by one supplier module instance. */
    public void unregisterSupplierMaintenance(BlockPos supplier, String moduleKey) {
        if (supplier == null) return;
        if (supplierMaintenanceTargets.remove(new MaintenanceOwner(supplier, moduleKey == null ? "" : moduleKey)) != null) {
            rebuildMaintenanceTargetCache();
        }
    }

    private void rebuildMaintenanceTargetCache() {
        maintenanceTargetCache.clear();
        for (Map<MaintenanceKey, Long> owned : supplierMaintenanceTargets.values()) {
            owned.forEach((key, target) -> maintenanceTargetCache.merge(key, target, Math::max));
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
        if (providerInventoryItemScans.remove(pos) != null) rebuildCanonicalInventoryScanProviders();
        for (Map.Entry<IItemKey, SupplyCapability> entry : items.entrySet()) {
            SupplyCapability capability = entry.getValue();
            if (capability.stock() > 0) {
                addSupplyEntry(entry.getKey(), pos, capability.stock(), priority, Set.of());
            }
            if (capability.craftable()) {
                addSupplyEntry(entry.getKey(), pos, 0L, priority, Set.of());
            }
        }
    }

    private void clearSupplyEntries(BlockPos pos) {
        for (List<SupplyEntry> entries : supplyTable.values()) {
            entries.removeIf(e -> e.pos.equals(pos));
        }
        supplyTable.entrySet().removeIf(e -> e.getValue().isEmpty());
    }

    private void addSupplyEntry(
            IItemKey item, BlockPos pos, long amount, int priority, Set<BlockPos> sourceInventories) {
        List<SupplyEntry> list = supplyTable.computeIfAbsent(item, k -> new ArrayList<>());
        list.add(new SupplyEntry(pos, amount, priority, sourceInventories));
        list.sort(BASE_ORDER);
    }

    private void addSupplyEntry(
            IItemKey item, BlockPos pos, long amount, int priority, Map<BlockPos, Long> sourceInventoryAmounts,
            Map<BlockPos, Long> sourceInventoryPhysicalAmounts) {
        List<SupplyEntry> list = supplyTable.computeIfAbsent(item, k -> new ArrayList<>());
        list.add(new SupplyEntry(pos, amount, priority, sourceInventoryAmounts, sourceInventoryPhysicalAmounts));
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
        if (providerInventoryItemScans.remove(pos) != null) rebuildCanonicalInventoryScanProviders();
        if (providerInventoryCoverage.remove(pos) != null) rebuildProviderBackedInventoryIndex();
    }

    // ===== Order Management =====

    /**
     * Place a standing order with explicit fulfillment mode. Increments orderedForRequester immediately.
     *
     * @return UUID of the new order (store for later cancellation)
     */
    public UUID placeOrder(IItemKey item, long amount, BlockPos requester, FulfillmentMode fulfillmentMode) {
        return placeOrder(item, amount, requester, fulfillmentMode, OrderPurpose.REQUEST, null);
    }

    /** Place a standing order with explicit purpose and supplier destination metadata. */
    public UUID placeOrder(
            IItemKey item,
            long amount,
            BlockPos requester,
            FulfillmentMode fulfillmentMode,
            OrderPurpose purpose,
            @Nullable BlockPos destinationInventory) {
        if (amount <= 0) throw new IllegalArgumentException("Order amount must be positive, got: " + amount);
        UUID id = UUID.randomUUID();
        orderQueue.put(id, new Order(id, item, amount, requester, fulfillmentMode,
                purpose, destinationInventory));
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

    /** Place a production input order whose materials are already committed to a queued job. */
    public UUID placeIngredientOrder(IItemKey item, long amount, BlockPos requester) {
        UUID id = placeOrder(item, amount, requester, FulfillmentMode.PARTIAL,
                OrderPurpose.INGREDIENT, null);
        committedIngredientOrders.add(id);
        return id;
    }

    boolean isCommittedIngredientOrder(UUID id) {
        return committedIngredientOrders.contains(id);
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
        inTransitDestinationKeys.remove(id);
        inTransitProviders.remove(id);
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
                inTransitDestinationKeys.remove(e.getKey());
                inTransitProviders.remove(e.getKey());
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
            orderQueue.put(orderId, copyWithAmount(queued, queued.amount() + released.amount()));
        }
        reservationManager.releaseInFlight(orderId, tracked.item(), requeued);
        orderUpdatedAt.put(orderId, System.currentTimeMillis());
        NetDbg.out("Requeued unextracted dispatch: {} | {}x {} → {}",
                orderId.toString().substring(0, 8), requeued,
                tracked.item().toStack(1).getItem(), tracked.requester());
        return requeued;
    }

    // ===== Stock Maintenance =====

    private long maintenanceTarget(BlockPos inventory, IItemKey item) {
        return maintenanceTargetCache.getOrDefault(new MaintenanceKey(inventory, item), 0L);
    }

    /** Whether one inventory/item pair has a registered supplier maintenance target. */
    public boolean isMaintenanceInventoryItem(BlockPos inventory, IItemKey item) {
        return maintenanceTarget(inventory, item) > 0;
    }

    private boolean isProviderBackedInventory(BlockPos inventory) {
        return providerBackedInventories.contains(inventory);
    }

    /**
     * A supplier order is warehouse maintenance only while its target inventory is both configured
     * for that item and exposed by a provider. A supplier target without that provider-backed
     * inventory identity remains consumption traffic even though it uses the same module type.
     */
    private boolean isStockMaintenanceOrder(Order order) {
        return order.purpose() == OrderPurpose.SUPPLIER
                && order.destinationInventory() != null
                && maintenanceTarget(order.destinationInventory(), order.item()) > 0
                && isProviderBackedInventory(order.destinationInventory());
    }

    /** Whether a live order came from an active supplier module. */
    public boolean isSupplierOrder(UUID orderId) {
        Order order = inTransitOrders.get(orderId);
        if (order == null) order = orderQueue.get(orderId);
        return order != null && order.purpose() == OrderPurpose.SUPPLIER;
    }

    /** Supplier destination metadata for a live order, or null for ordinary orders. */
    @Nullable
    public BlockPos getOrderDestinationInventory(UUID orderId) {
        Order order = inTransitOrders.get(orderId);
        if (order == null) order = orderQueue.get(orderId);
        return order == null ? null : order.destinationInventory();
    }

    /** Provider pipe that committed the live in-flight cargo, when known. */
    @Nullable
    public BlockPos getOrderProvider(UUID orderId) {
        return inTransitProviders.get(orderId);
    }

    /** Whether a live order is warehouse stock maintenance. */
    public boolean isStockMaintenanceOrder(UUID orderId) {
        Order order = inTransitOrders.get(orderId);
        if (order == null) order = orderQueue.get(orderId);
        return order != null && isStockMaintenanceOrder(order);
    }

    /**
     * Stock visible to a maintenance order from one supply entry. Exact per-inventory scan amounts
     * are floor-adjusted independently. Queue-netted or newly reserved stock is then deducted from
     * the eligible portion once, conservatively assuming committed stock came from that portion.
     * Position-only legacy provenance cannot prove any surplus when a managed inventory is present,
     * so it is closed rather than allowing a possible floor violation.
     */
    private long maintenanceEligible(Order order, IItemKey item, SupplyEntry supply, long effective) {
        BlockPos destination = order.purpose() == OrderPurpose.SUPPLIER ? order.destinationInventory() : null;
        boolean includesDestination = destination != null && supply.sourceInventories.contains(destination);
        if (destination != null && supply.sourceInventories.isEmpty() && supply.pos.equals(order.requester())) return 0;
        boolean stockMaintenance = isStockMaintenanceOrder(order);
        if (!stockMaintenance) {
            if (!includesDestination || effective <= 0) return effective;
            if (supply.sourceInventoryAmounts.isEmpty()) return 0;
            long destinationAmount = Math.max(0, supply.sourceInventoryAmounts.getOrDefault(destination, 0L));
            return Math.max(0, effective - destinationAmount);
        }
        if (effective <= 0) return effective;
        if (supply.sourceInventories.isEmpty()) return effective;

        if (supply.sourceInventoryAmounts.isEmpty()) {
            if (includesDestination) return 0;
            for (BlockPos source : supply.sourceInventories) {
                if (maintenanceTarget(source, item) > 0) return 0;
            }
            return effective;
        }

        long extractable = 0;
        long rawEligible = 0;
        long destinationAmount = 0;
        long canonicallyOwnedElsewhere = 0;
        Set<BlockPos> sources = new HashSet<>(supply.sourceInventoryAmounts.keySet());
        sources.addAll(supply.sourceInventoryPhysicalAmounts.keySet());
        for (BlockPos source : sources) {
            long amount = Math.max(0, supply.sourceInventoryAmounts.getOrDefault(source, 0L));
            long physical = Math.max(amount,
                    Math.max(0, supply.sourceInventoryPhysicalAmounts.getOrDefault(source, 0L)));
            if (includesDestination && source.equals(destination)) {
                destinationAmount = saturatingAdd(destinationAmount, amount);
                continue;
            }
            if (!isCanonicalProviderForInventory(item, supply, source)) {
                canonicallyOwnedElsewhere = saturatingAdd(canonicallyOwnedElsewhere, amount);
                continue;
            }
            extractable = saturatingAdd(extractable, amount);
            long floor = maintenanceTarget(source, item);
            long visibleSurplus = floor <= 0 ? amount : Math.min(amount, Math.max(0, physical - floor));
            rawEligible = saturatingAdd(rawEligible, visibleSurplus);
        }
        long attributedExtractable = saturatingAdd(extractable, destinationAmount);
        long ownedAvailable = Math.max(0, supply.available - canonicallyOwnedElsewhere);
        if (ownedAvailable > attributedExtractable) {
            long unattributed = ownedAvailable - attributedExtractable;
            extractable = saturatingAdd(extractable, unattributed);
            rawEligible = saturatingAdd(rawEligible, unattributed);
        }

        // Reservations do not identify their source inventory. Subtracting the destination's
        // extractable stock first is the conservative lower bound for what other inventories can still
        // contribute; if committed stock actually came from the destination, this merely underuses
        // eligible stock for one scan cycle rather than risking the maintenance floor.
        long effectiveAfterSharedSources = Math.max(0, effective - canonicallyOwnedElsewhere);
        long effectiveWithoutDestination = includesDestination
                ? Math.max(0, effectiveAfterSharedSources - destinationAmount)
                : effectiveAfterSharedSources;
        long committed = Math.max(0, extractable - effectiveWithoutDestination);
        long eligible = Math.max(0, rawEligible - committed);
        return Math.min(effectiveWithoutDestination, eligible);
    }

    /**
     * Two provider pipes can scan the same physical inventory. For maintenance planning only the
     * deterministically lowest provider position owns that inventory's contribution, so parallel
     * scan entries cannot duplicate one physical surplus. Ordinary requester behavior is unchanged.
     */
    private boolean isCanonicalProviderForInventory(IItemKey item, SupplyEntry supply, BlockPos inventory) {
        BlockPos canonical = canonicalInventoryScanProviders.get(new MaintenanceKey(inventory, item));
        return canonical == null || canonical.equals(supply.pos);
    }

    private void rebuildCanonicalInventoryScanProviders() {
        canonicalInventoryScanProviders.clear();
        for (Map.Entry<BlockPos, Set<MaintenanceKey>> provider : providerInventoryItemScans.entrySet()) {
            for (MaintenanceKey scanned : provider.getValue()) {
                canonicalInventoryScanProviders.merge(scanned, provider.getKey(), (existing, candidate) ->
                        comparePositions(candidate, existing) < 0 ? candidate : existing);
            }
        }
    }

    private static int comparePositions(BlockPos left, BlockPos right) {
        int x = Integer.compare(left.getX(), right.getX());
        if (x != 0) return x;
        int y = Integer.compare(left.getY(), right.getY());
        if (y != 0) return y;
        return Integer.compare(left.getZ(), right.getZ());
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0) return left;
        return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right;
    }

    private boolean usesManagedMaintenanceStock(IItemKey item, SupplyEntry supply) {
        if (supply.available == 0) return false;
        if (!supply.sourceInventoryAmounts.isEmpty()) {
            boolean managed = false;
            for (Map.Entry<BlockPos, Long> source : supply.sourceInventoryAmounts.entrySet()) {
                if (source.getValue() <= 0) continue;
                if (maintenanceTarget(source.getKey(), item) <= 0) return false;
                managed = true;
            }
            return managed;
        }
        boolean managed = false;
        for (BlockPos source : supply.sourceInventories) {
            if (maintenanceTarget(source, item) <= 0) return false;
            managed = true;
        }
        return managed;
    }

    /** Amount currently extractable for one maintenance order after applying source inventory floors. */
    public long getMaintenanceExtractionLimit(
            UUID orderId, BlockPos inventory, IItemKey item, long requested, long extractable) {
        return getMaintenanceExtractionLimit(orderId, inventory, item, requested, extractable, extractable);
    }

    /**
     * Amount currently extractable for one maintenance order. Mode-protected stock still counts
     * toward the floor because it is physically present, but only {@code extractable} stock can leave.
     */
    public long getMaintenanceExtractionLimit(
            UUID orderId, BlockPos inventory, IItemKey item, long requested, long extractable, long physical) {
        Order order = inTransitOrders.get(orderId);
        if (order == null) order = orderQueue.get(orderId);
        if (order == null || order.purpose() != OrderPurpose.SUPPLIER) return requested;
        if (inventory.equals(order.destinationInventory())) return 0;
        if (!isStockMaintenanceOrder(order)) return requested;

        long floor = maintenanceTarget(inventory, item);
        if (floor <= 0) return requested;
        long surplus = floor >= physical ? 0 : physical - floor;
        return Math.min(requested, Math.min(extractable, surplus));
    }

    private record CapacityDecision(long amount, long probedAmount, BlockPos destinationKey) {}

    private static BlockPos fallbackDestinationKey(Order order) {
        return order.destinationInventory() != null ? order.destinationInventory() : order.requester();
    }

    private static BlockPos destinationKey(Order order, DestinationCapacity capacity) {
        return capacity.inventory() != null ? capacity.inventory() : fallbackDestinationKey(order);
    }

    private BlockPos inTransitDestinationKey(UUID orderId, Order order) {
        return inTransitDestinationKeys.getOrDefault(orderId, fallbackDestinationKey(order));
    }

    private boolean sharesDestination(Order order, BlockPos key, UUID inTransitId, Order inTransit) {
        // The requester comparison is deliberate: module retargeting can move the physical face
        // while already committed cargo is still routed to the same logical endpoint. The inventory
        // comparison coordinates independent pipes that feed one shared inventory.
        return order.requester().equals(inTransit.requester())
                || key.equals(inTransitDestinationKey(inTransitId, inTransit));
    }

    private long committedInbound(Order order, BlockPos key, long minimumSlotCapacity) {
        long sameItemCommitted = 0;
        Map<IItemKey, Long> foreignCommitted = new HashMap<>();
        for (Map.Entry<UUID, Order> entry : inTransitOrders.entrySet()) {
            if (!sharesDestination(order, key, entry.getKey(), entry.getValue())) continue;
            Order inTransit = entry.getValue();
            if (order.item().equals(inTransit.item())) {
                sameItemCommitted = saturatingAdd(sameItemCommitted, inTransit.amount());
            } else {
                foreignCommitted.merge(inTransit.item(), inTransit.amount(), NetworkController::saturatingAdd);
            }
        }

        // Different item types cannot share one inventory slot. A single committed foreign item
        // therefore consumes a whole slot even though it only subtracts one item of count capacity.
        // Use the destination's smallest exposed slot when known: a machine slot capped at 8 turns
        // 17 inbound items into three occupied slots even though the item itself stacks to 64.
        // Mixed-size storage is deliberately pessimistic; non-slotted storage falls back to item maxima
        // because the capability exposes no smaller slot geometry.
        long orderMaxStack = Math.max(1, order.item().toStack(1).getMaxStackSize());
        long destinationSlotCapacity = minimumSlotCapacity > 0 ? minimumSlotCapacity : orderMaxStack;
        long slotCapacity = Math.max(1, Math.min(orderMaxStack, destinationSlotCapacity));
        long foreignSlotCapacity = 0;
        for (Map.Entry<IItemKey, Long> foreign : foreignCommitted.entrySet()) {
            long itemMaxStack = Math.max(1, foreign.getKey().toStack(1).getMaxStackSize());
            long foreignPerSlot = Math.max(1, Math.min(itemMaxStack, destinationSlotCapacity));
            long amount = foreign.getValue();
            long slots = amount / foreignPerSlot + (amount % foreignPerSlot == 0 ? 0 : 1);
            long capacity = slots > Long.MAX_VALUE / slotCapacity ? Long.MAX_VALUE : slots * slotCapacity;
            foreignSlotCapacity = saturatingAdd(foreignSlotCapacity, capacity);
        }
        return saturatingAdd(sameItemCommitted, foreignSlotCapacity);
    }

    /**
     * Capacity an order may still use at its physical destination. Already dispatched cargo is
     * subtracted even before physical extraction finishes, so concurrent batches and replacement
     * orders cannot all spend the same free inventory space. Counts are item-agnostic because
     * inventory slots are shared; this is conservative for partial-stack room but never overcommits it.
     */
    private DestinationCapacity probeDestination(Order order) {
        DestinationProbeKey key = new DestinationProbeKey(
                order.requester(), order.destinationInventory(), order.item());
        DestinationCapacity probed = draining ? destinationProbeCache.get(key) : null;
        if (probed != null) return probed;

        ZeroDestinationProbe zero = draining ? zeroDestinationProbes.get(key) : null;
        if (zero != null && dispatchDrainGameTime >= 0
                && dispatchDrainGameTime - zero.tick() < ZERO_CAPACITY_PROBE_INTERVAL_TICKS) {
            return zero.capacity();
        }

        probed = destinationCapacityProbe.probe(key.requester(), key.inventory(), key.item());
        if (probed == null) probed = DestinationCapacity.unknown(order.destinationInventory());
        if (draining) {
            destinationProbeCache.put(key, probed);
            if (probed.insertableAmount() == 0 && dispatchDrainGameTime >= 0) {
                zeroDestinationProbes.put(key, new ZeroDestinationProbe(dispatchDrainGameTime, probed));
            } else {
                zeroDestinationProbes.remove(key);
            }
        }
        return probed;
    }

    private CapacityDecision destinationDispatchCapacity(Order order) {
        DestinationCapacity probed = probeDestination(order);
        BlockPos key = destinationKey(order, probed);
        long raw = probed.insertableAmount();
        if (raw <= 0) return new CapacityDecision(0, 0, key);
        return new CapacityDecision(
                Math.max(0, raw - committedInbound(order, key, probed.minimumSlotCapacity())), raw, key);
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
        beginDispatchDrain(-1);
    }

    /** Open a drain with the network tick used to rate-limit still-empty destination probes. */
    public void beginDispatchDrain(long gameTime) {
        draining = true;
        dispatchDrainGameTime = gameTime;
        destinationProbeCache.clear();
        if (gameTime >= 0 && gameTime % ZERO_CAPACITY_PROBE_PRUNE_INTERVAL_TICKS == 0) {
            pruneInactiveZeroCapacityProbes();
        }
    }

    /** Drop rate-limit entries for destinations no active order can still ask about. */
    private void pruneInactiveZeroCapacityProbes() {
        if (zeroDestinationProbes.isEmpty()) return;
        Set<DestinationProbeKey> active = new HashSet<>();
        for (Order order : orderQueue.values()) {
            active.add(new DestinationProbeKey(order.requester(), order.destinationInventory(), order.item()));
        }
        for (Order order : inTransitOrders.values()) {
            active.add(new DestinationProbeKey(order.requester(), order.destinationInventory(), order.item()));
        }
        zeroDestinationProbes.keySet().removeIf(key -> !active.contains(key));
    }

    /** Close the dispatch drain opened by {@link #beginDispatchDrain()}. */
    public void endDispatchDrain() {
        draining = false;
        dispatchDrainGameTime = -1;
        destinationProbeCache.clear();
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
        CapacityDecision destinationCapacity = destinationDispatchCapacity(order);
        if (destinationCapacity.amount() <= 0) return null;
        // For stock maintenance, FULL retains the PR #16 invariant that a warehouse batch waits
        // for simultaneous room. Ordinary FULL describes supply fulfillment, not physical storage
        // atomicity: large orders must be allowed to arrive in destination-sized slices.
        if (isStockMaintenanceOrder(order)
                && order.fulfillmentMode() == FulfillmentMode.FULL
                && destinationCapacity.amount() < order.amount()) return null;
        long dispatchAmount = Math.min(order.amount(), destinationCapacity.amount());

        // A capacity-constrained order is a stream of destination-sized slices, not one atomic
        // batch. Share each slice across the physical providers so one rate-limited extraction
        // queue does not serialize the whole stream while the other providers sit idle.
        boolean capacityConstrained = destinationCapacity.amount() < order.amount();
        long physicalProviders = entries.stream().filter(e -> e.available > 0).count();
        long providerSlice = capacityConstrained && physicalProviders > 1
                ? Math.max(1, (destinationCapacity.probedAmount() + physicalProviders - 1) / physicalProviders)
                : dispatchAmount;
        List<SupplyEntry> ordered = new ArrayList<>(orderedFor(order, entries));
        Map<BlockPos, Long> committedByProvider = capacityConstrained
                ? reservationManager.activeAmountsByProviderForOrder(order.id())
                : Map.of();
        if (capacityConstrained) {
            // Stable sort: equal backlogs retain the established priority/distance order, while
            // refills go to the provider with the least stock already committed to this order.
            ordered.sort(Comparator.comparingLong(
                    supply -> committedByProvider.getOrDefault(supply.pos, 0L)));
        }
        Set<BlockPos> alreadyCommitted = committedByProvider.keySet();
        boolean hasUncommittedProvider = ordered.stream()
                .anyMatch(candidate -> !alreadyCommitted.contains(candidate.pos));

        // Walk every entry rather than committing to the first: a provider that is deferred this
        // tick, or whose stock is entirely reserved by earlier orders, must not hide the ones
        // behind it — including the crafter, which always sorts last. During capacity slicing the
        // first pass prefers providers not already committed to this order; the fallback pass keeps
        // the established nearest-provider semantics when there is no alternative.
        int passes = capacityConstrained ? 2 : 1;
        for (int pass = 0; pass < passes; pass++) {
            boolean preferUncommitted = capacityConstrained && pass == 0;
            for (SupplyEntry supply : ordered) {
                if (deferredProviders.contains(supply.pos)) continue;
                if (preferUncommitted && hasUncommittedProvider && alreadyCommitted.contains(supply.pos)) {
                    continue;
                }

                // Extraction slices spread physical provider queues; production must keep the
                // destination-sized amount because recipes have their own batch granularity.
                long supplyDispatchAmount = supply.available == 0
                        ? dispatchAmount
                        : Math.min(dispatchAmount, providerSlice);
                DispatchCommand cmd = tryDispatchFrom(
                        orderIt, order, entries, supply, supplyDispatchAmount, destinationCapacity.destinationKey());
                if (cmd != null) return cmd;
                if (!orderQueue.containsKey(order.id())) return null; // cancelled for missing ingredients
            }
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
    private List<SupplyEntry> orderedFor(Order order, List<SupplyEntry> entries) {
        if (entries.size() < 2) return List.copyOf(entries);
        List<SupplyEntry> ordered = new ArrayList<>(entries);
        boolean maintenanceOrder = isStockMaintenanceOrder(order);
        Comparator<SupplyEntry> comparator = maintenanceOrder
                ? Comparator.comparingInt((SupplyEntry e) -> maintenanceRank(order.item(), e))
                        .thenComparingInt(e -> e.priority)
                : Comparator.comparingInt((SupplyEntry e) -> e.priority);
        ordered.sort(comparator.thenComparing((a, b) -> {
            // Dynamic-provider order must match the admission dry-run's base table order.
            // Distance is still used for physical stock, where allocation order cannot
            // change which ingredients a craft consumes.
            if (a.available == 0 && b.available == 0) {
                return RoutingPreference.mostPositiveFirst(a.pos, b.pos);
            }
            return RoutingPreference.among(order.requester(), hopDistance).compare(a.pos, b.pos);
        }));
        return ordered;
    }

    /** Maintenance replenishment order: unmanaged stock, then managed surplus, then production. */
    private int maintenanceRank(IItemKey item, SupplyEntry entry) {
        if (entry.available == 0) return 2;
        return usesManagedMaintenanceStock(item, entry) ? 1 : 0;
    }

    /**
     * Attempt a dispatch from one supply entry. Returns {@code null} when this entry cannot serve
     * the order, leaving the caller free to try the next one.
     */
    @Nullable
    private DispatchCommand tryDispatchFrom(
            Iterator<Map.Entry<UUID, Order>> orderIt, Order order, List<SupplyEntry> entries,
            SupplyEntry supply, long dispatchAmount, BlockPos destinationKey) {
        if (supply.available == 0) {
            // On-demand supply: validate this specific provider before committing the order to it.
            // Different crafters can expose the same output through different recipes; the globally
            // satisfiable chain does not imply that the first zero-marker provider is the one that
            // can produce the whole remainder.
            ProviderCanFulfill check = providerChecks.get(supply.pos);
            if (check == null) {
                cancelAndNotify(orderIt, order, List.of(order.item()));
                return null;
            }
            CrafterSnapshot crafterSnapshot = crafterSnapshots.get(supply.pos);
            if (crafterSnapshot != null
                    && crafterSnapshot.output().equals(order.item())
                    && order.amount() >= crafterSnapshot.outputCount()
                    && dispatchAmount < order.amount()) {
                // Capacity slicing must still respect recipe granularity. A six-item slice of a
                // four-output recipe otherwise consumes two batches while committing only six items
                // to the order. Full batches can use an aligned smaller slice; final remainders
                // smaller than a batch keep the established surplus-routing semantics.
                long batchSize = crafterSnapshot.outputCount();
                long alignedAmount = dispatchAmount / batchSize * batchSize;
                if (alignedAmount <= 0) return null;
                dispatchAmount = alignedAmount;
            }
            // Exclude the output order being dispatched, but keep prior orders and ingredient
            // orders already committed by earlier partial craft dispatches. Without those claims a
            // second crafter can be assigned output whose shared ingredients were already ordered.
            Map<IItemKey, Long> dispatchClaims = claimsForDispatch(order);
            // FULL is supply-side atomicity even when physical delivery is intentionally sliced by
            // destination capacity; validate the whole logical order before committing its first slice.
            long validationAmount = order.fulfillmentMode() == FulfillmentMode.FULL
                    ? order.amount() : dispatchAmount;
            Probe probe = probeProvider(check, order.item(), validationAmount, dispatchClaims, Set.of());
            if (!probe.missing().isEmpty()) {
                List<IItemKey> orderMissing = getMissingIngredientsForOrder(order);
                if (!orderMissing.isEmpty()
                        && (order.fulfillmentMode() == FulfillmentMode.FULL || !isStockMaintenanceOrder(order))) {
                    cancelAndNotify(orderIt, order, orderMissing);
                    return null;
                }
                dispatchAmount = Math.min(dispatchAmount,
                        maxProviderAmount(check, order.item(), validationAmount, dispatchClaims, Set.of()));
                if (dispatchAmount <= 0) return null; // another dynamic provider may cover the first slice
            }
            return new DispatchCommand(
                    order.id(), supply.pos, order.requester(), order.item(), dispatchAmount, destinationKey);
        }

        // Real stock: compute effective availability (raw minus active reservations), then apply
        // the additional source-inventory floor visible to stock-maintenance orders.
        long effective = reservationManager.effectiveAvailable(supply.pos, order.item(), supply.available);
        long eligible = maintenanceEligible(order, order.item(), supply, effective);

        // Fully reserved, or reserved down to a maintenance floor; the caller moves on to the next entry.
        if (eligible == 0) return null;

        // FULL mode is supply-side atomicity even when destination capacity slices physical
        // delivery. Check the whole logical order before any real-stock slice can reserve items;
        // otherwise the first provider that covers one slice can incorrectly ship a partial order.
        if (order.fulfillmentMode() == FulfillmentMode.FULL
                && getAvailableAmountForOrder(order) < order.amount()) return null;

        if (eligible >= dispatchAmount) {
            // Full fill from real stock: create a hard reservation
            reservationManager.reserve(order.id(), supply.pos, order.requester(),
                    order.item(), dispatchAmount, true);
            if (eligible == effective && effective - dispatchAmount == 0) {
                entries.remove(supply);
                if (entries.isEmpty()) supplyTable.remove(order.item());
            }
            return new DispatchCommand(
                    order.id(), supply.pos, order.requester(), order.item(), dispatchAmount, destinationKey);
        }

        // Partial fill from real stock — pre-check only when a crafter also covers this item
        // (the crafter will be needed to fill the remainder on a subsequent tick)
        boolean crafterExists = entries.stream().anyMatch(e -> e.available == 0);

        if (crafterExists) {
            List<IItemKey> missing = getMissingIngredientsForOrder(order);
            if (!missing.isEmpty()) {
                // Standing maintenance replenishment is opportunistic in PARTIAL modes: do not
                // cancel the order before the surplus that exists now can ship. Ordinary orders
                // keep the established missing-ingredient cancellation semantics.
                if (order.fulfillmentMode() == FulfillmentMode.FULL || !isStockMaintenanceOrder(order)) {
                    cancelAndNotify(orderIt, order, missing);
                    return null;
                }
            }
        }

        // Pre-check passed (or no crafter covers this item): dispatch eligible partial stock now.
        long partialAmount = Math.min(eligible, dispatchAmount);
        reservationManager.reserve(order.id(), supply.pos, order.requester(),
                order.item(), partialAmount, true);
        if (eligible == effective) {
            entries.remove(supply);
            if (entries.isEmpty()) supplyTable.remove(order.item());
        }
        return new DispatchCommand(
                order.id(), supply.pos, order.requester(), order.item(), partialAmount, destinationKey);
    }

    /**
     * Record that a dispatch was completed. Removes or reduces the standing order.
     * Does NOT touch orderedForRequester — that only decrements on physical delivery via notifyDelivery.
     *
     * @param orderId UUID of the order that was dispatched
     * @param shipped actual amount dispatched (≤ order amount)
     */
    public void recordDispatched(UUID orderId, long shipped) {
        recordDispatched(orderId, shipped, null);
    }

    /**
     * Record a dispatch using the physical destination key resolved when the command was created.
     * The key is accounting metadata only; it never changes the packet's routing destination.
     */
    public void recordDispatched(UUID orderId, long shipped, @Nullable BlockPos destinationKey) {
        recordDispatched(orderId, shipped, null, destinationKey);
    }

    /** Production dispatch recording additionally carries the provider pipe for safe return routing. */
    public void recordDispatched(UUID orderId, long shipped, @Nullable BlockPos provider,
            @Nullable BlockPos destinationKey) {
        if (shipped <= 0) return;
        Order order = orderQueue.get(orderId);
        if (order == null) return;
        NetDbg.out("Recorded dispatch: {} | {} items shipped", orderId.toString().substring(0, 8), shipped);
        reservationManager.transitionByOrder(orderId, AllocationState.IN_TRANSIT);
        settleFromQueue(order, shipped, provider, destinationKey);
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
        settleFromQueue(order, amount, null, null);
    }

    private void settleFromQueue(Order order, long amount, @Nullable BlockPos destinationKey) {
        settleFromQueue(order, amount, null, destinationKey);
    }

    private void settleFromQueue(Order order, long amount, @Nullable BlockPos provider,
            @Nullable BlockPos destinationKey) {
        trackInTransit(order, amount, provider, destinationKey);
        if (amount >= order.amount()) {
            orderQueue.remove(order.id());
        } else {
            orderQueue.put(order.id(), copyWithAmount(order, order.amount() - amount));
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
        CapacityDecision bestCapacity = null;
        for (Order order : orderQueue.values()) {
            if (!order.item().equals(item) || !routable.test(order.requester())) continue;
            CapacityDecision capacity = destinationDispatchCapacity(order);
            long needed = Math.min(amount, order.amount());
            if (capacity.amount() < needed) continue;
            if (best == null || preference.compare(order.requester(), best.requester()) < 0) {
                best = order;
                bestCapacity = capacity;
            }
        }
        if (best == null) return null;

        long claimed = Math.min(amount, best.amount());
        NetDbg.out("Stray {}x {} at {} claimed by order {} → {}", claimed, item.toStack(1).getItem(),
                strandedAt, best.id().toString().substring(0, 8), best.requester());
        settleFromQueue(best, claimed, bestCapacity.destinationKey());
        return new StrayClaim(best.requester(), best.id());
    }

    /**
     * Release the reservations backing an order that was reserved but never shipped, so the
     * provider's stock is free again when the order is retried.
     */
    public void releaseReservations(UUID orderId) {
        reservationManager.releaseReservedByOrder(orderId);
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
        boolean committedIngredient = committedIngredientOrders.contains(orderId);
        Order resolved = resolveInTransit(orderId, requester, item, amount, false);
        if (resolved == null) return null;

        NetDbg.out("Delivery failed: {} lost {}x {}",
                resolved.requester(), resolved.amount(), resolved.item().toStack(1).getItem());
        UUID replacement = placeOrder(resolved.item(), resolved.amount(), resolved.requester(),
                resolved.fulfillmentMode(), resolved.purpose(), resolved.destinationInventory());
        if (committedIngredient) committedIngredientOrders.add(replacement);
        return replacement;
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

    /** Root-order dry run whose own output stock obeys maintenance floors; ingredients do not. */
    private List<IItemKey> getMissingIngredientsForOrder(Order order) {
        Map<IItemKey, Long> claimed = new HashMap<>();
        Set<IItemKey> visited = new HashSet<>();
        return collectMissing(order.item(), order.amount(), claimed, visited,
                0, new int[] {0}, true, order, true);
    }

    /** Dry-run a new external order after reserving every order still waiting for dispatch. */
    public List<IItemKey> getMissingIngredientsAfterQueuedOrders(IItemKey item, long amount) {
        Map<IItemKey, Long> claimed = claimsAfterQueuedOrders();
        Set<IItemKey> visited = new HashSet<>();
        return collectMissing(item, amount, claimed, visited);
    }

    private Map<IItemKey, Long> claimsAfterQueuedOrders() {
        return claimsAfterQueuedOrders(null);
    }

    private Map<IItemKey, Long> claimsAfterQueuedOrders(@Nullable UUID excludedOrderId) {
        Map<IItemKey, Long> claimed = new HashMap<>();
        for (Order order : orderQueue.values()) {
            if (order.id().equals(excludedOrderId)) continue;
            // Simulate each queued order in FIFO order rather than claiming its target directly.
            // This distinguishes stock fulfillment from craft fulfillment and also claims the
            // ingredients that the earlier order will consume, so a shared raw material cannot be
            // sold twice to two independent manual orders.
            collectMissing(order.item(), order.amount(), claimed, new HashSet<>(),
                    0, new int[] {0}, true, order, true);
        }
        return claimed;
    }

    /**
     * Claims visible to one dispatch decision. Later external orders must not block FIFO progress,
     * while explicitly marked production-input orders constrain every sibling craft even though
     * they are queued behind the parent output order.
     */
    private Map<IItemKey, Long> claimsForDispatch(Order currentOrder) {
        Map<IItemKey, Long> claimed = new HashMap<>();
        boolean beforeCurrent = true;
        for (Order order : orderQueue.values()) {
            if (order.id().equals(currentOrder.id())) {
                beforeCurrent = false;
                continue;
            }
            if (beforeCurrent || committedIngredientOrders.contains(order.id())) {
                collectMissing(order.item(), order.amount(), claimed, new HashSet<>(),
                    0, new int[] {0}, true, order, true);
            }
        }
        return claimed;
    }

    /**
     * Largest amount, up to {@code cap}, whose supply chain remains satisfiable after all queued
     * orders. Fulfillment is monotone in the network model (larger requests never need fewer
     * resources), so the boundary is binary searched; every probe is a fresh dry run.
     */
    public long maxOrderAmountAfterQueuedOrders(IItemKey item, long cap) {
        if (cap <= 0) return 0;
        Map<IItemKey, Long> initialClaims = claimsAfterQueuedOrders();
        if (collectMissing(item, cap, new HashMap<>(initialClaims), new HashSet<>()).isEmpty()) return cap;
        long low = 0;
        long high = cap - 1;
        while (low < high) {
            long mid = (low + high + 1) >>> 1;
            if (collectMissing(item, mid, new HashMap<>(initialClaims), new HashSet<>()).isEmpty()) low = mid;
            else high = mid - 1;
        }
        return low;
    }

    private record Probe(List<IItemKey> missing, Map<IItemKey, Long> claims) {}

    /** Probe one dynamic provider with an isolated copy of the current claim and cycle state. */
    private Probe probeProvider(ProviderCanFulfill check, IItemKey item, long amount,
            Map<IItemKey, Long> baseClaims, Set<IItemKey> visited) {
        Map<IItemKey, Long> probeClaims = new HashMap<>(baseClaims);
        Set<IItemKey> probeVisited = new HashSet<>(visited);
        probeVisited.add(item); // the output cannot be raw material for its own production proof
        int[] probeNodes = new int[] {0};
        IngredientChecker checker = (ingredient, ingredientAmount) ->
                collectMissing(ItemStorageLookup.of(ingredient), ingredientAmount,
                        probeClaims, probeVisited, 0, probeNodes, false);
        return new Probe(check.getMissingFor(item, amount, checker), probeClaims);
    }

    /** Probe inside the current dry run, preserving its depth and node budget. */
    private Probe probeProviderWithin(ProviderCanFulfill check, IItemKey item, long amount,
            Map<IItemKey, Long> baseClaims, Set<IItemKey> visited, int depth, int[] nodes) {
        Map<IItemKey, Long> probeClaims = new HashMap<>(baseClaims);
        IngredientChecker checker = (ingredient, ingredientAmount) ->
                collectMissing(ItemStorageLookup.of(ingredient), ingredientAmount,
                        probeClaims, visited, depth + 1, nodes, false);
        return new Probe(check.getMissingFor(item, amount, checker), probeClaims);
    }

    /**
     * Largest slice this provider can prove feasible. Production inputs are monotone in output
     * amount for the supported recipe model (fewer outputs never need more ingredients), so the
     * boundary is binary searched with a fresh dry run for every probe.
     */
    private long maxProviderAmount(ProviderCanFulfill check, IItemKey item, long amount,
            Map<IItemKey, Long> baseClaims, Set<IItemKey> visited) {
        if (amount <= 0) return 0;
        if (probeProvider(check, item, amount, baseClaims, visited).missing().isEmpty()) return amount;
        long low = 0;
        long high = amount - 1;
        while (low < high) {
            long mid = (low + high + 1) >>> 1;
            if (probeProvider(check, item, mid, baseClaims, visited).missing().isEmpty()) low = mid;
            else high = mid - 1;
        }
        return low;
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
        return collectMissing(item, amount, claimed, visited, 0, new int[] {0}, true);
    }

    private List<IItemKey> collectMissing(
            IItemKey item, long amount,
            Map<IItemKey, Long> claimed, Set<IItemKey> visited, int depth, int[] nodes, boolean allowProviderSplit) {
        return collectMissing(item, amount, claimed, visited, depth, nodes, allowProviderSplit, null, false);
    }

    private List<IItemKey> collectMissing(
            IItemKey item, long amount,
            Map<IItemKey, Long> claimed, Set<IItemKey> visited, int depth, int[] nodes,
            boolean allowProviderSplit, @Nullable Order rootOrder, boolean applyRootMaintenance) {
        if (!visited.add(item)) return List.of(item); // cycles are conservatively unprovable in this dry run
        if (++nodes[0] > 512 || depth > 32) {
            visited.remove(item);
            return List.of(item);
        }

        try {
            // Sum real stock across all provider entries for this item
            long realStock = 0;
            List<SupplyEntry> entries = supplyTable.get(item);
            if (entries != null) {
                for (SupplyEntry e : entries) {
                    if (e.available > 0) {
                        long available = reservationManager.effectiveAvailable(e.pos, item, e.available);
                        if (applyRootMaintenance && rootOrder != null && item.equals(rootOrder.item())) {
                            available = maintenanceEligible(rootOrder, item, e, available);
                        }
                        realStock += available;
                    }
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

            // Try dynamic providers that cover this item. With one provider a whole-remainder probe
            // keeps deep craft chains linear. With several providers, allocate the largest feasible
            // slice from each in turn; crafting requirements are monotone in output amount, so the
            // slice boundary can be binary searched. Claims from an accepted slice remain visible to
            // the next provider, preventing shared materials from being counted twice.
            if (entries != null) {
                List<SupplyEntry> dynamic = new ArrayList<>();
                for (SupplyEntry e : entries) {
                    if (e.available == 0) dynamic.add(e);
                }
                if (!dynamic.isEmpty()) {
                    if (dynamic.size() == 1 || !allowProviderSplit) {
                        List<IItemKey> lastMissing = List.of(item);
                        boolean probed = false;
                        for (SupplyEntry e : dynamic) {
                            if (probed && !allowProviderSplit) break;
                            ProviderCanFulfill check = providerChecks.get(e.pos);
                            if (check == null) {
                                LogisticsMod.LOGGER.warn("No ProviderCanFulfill registered for provider at {} — "
                                        + "treating as missing (missing registerProviderCheck call?)", e.pos);
                                continue;
                            }
                            probed = true;
                            Probe probe = probeProviderWithin(check, item, remaining, claimed, visited, depth, nodes);
                            if (probe.missing().isEmpty()) {
                                claimed.clear();
                                claimed.putAll(probe.claims());
                                return List.of();
                            }
                            lastMissing = probe.missing();
                        }
                        return lastMissing;
                    }

                    long unallocated = remaining;
                    Map<IItemKey, Long> combinedClaims = new HashMap<>(claimed);
                    List<IItemKey> firstMissing = List.of(item);
                    for (SupplyEntry e : dynamic) {
                        if (unallocated <= 0) break;
                        ProviderCanFulfill check = providerChecks.get(e.pos);
                        if (check == null) {
                            LogisticsMod.LOGGER.warn("No ProviderCanFulfill registered for provider at {} — "
                                    + "treating as missing (missing registerProviderCheck call?)", e.pos);
                            firstMissing = List.of(item);
                            continue;
                        }
                        long slice = maxProviderAmount(check, item, unallocated, combinedClaims, visited);
                        if (slice <= 0) continue;
                        Probe probe = probeProvider(check, item, slice, combinedClaims, visited);
                        if (!probe.missing().isEmpty()) {
                            firstMissing = probe.missing();
                            continue;
                        }
                        combinedClaims = probe.claims();
                        unallocated -= slice;
                    }
                    if (unallocated <= 0) {
                        claimed.clear();
                        claimed.putAll(combinedClaims);
                        return List.of();
                    }
                    return firstMissing;
                }
            }

            // No dynamic provider can cover the remainder
            return List.of(item);
        } finally {
            visited.remove(item); // allow item to be revisited in sibling branches
        }
    }


    /** Total active provider reservation for one item; zero after all delivery lifecycle settlement. */
    public long activeReservedAmount(IItemKey item) {
        return reservationManager.activeAmountFor(item);
    }

    /** Side-effect-free recursive craft preview over the live supply/crafter view. */
    public com.logistics.pipe.network.CraftPreviewPlanner.Result previewCraft(IItemKey item, long amount) {
        return new com.logistics.pipe.network.CraftPreviewPlanner()
                .preview(item, amount, this, claimsAfterQueuedOrders());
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
        restoreInTransitOrder(orderId, item, amount, requester, provider,
                fulfillmentMode, OrderPurpose.REQUEST, null);
    }

    public void restoreInTransitOrder(UUID orderId, IItemKey item, long amount, BlockPos requester,
            BlockPos provider, FulfillmentMode fulfillmentMode, OrderPurpose purpose,
            @Nullable BlockPos destinationInventory) {
        if (provider == null || amount <= 0) return;
        if (orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId)) return;
        restoreOrderState(orderId, item, 0, amount, requester,
                fulfillmentMode, purpose, destinationInventory);
        if (!inTransitOrders.containsKey(orderId)) return;
        inTransitProviders.put(orderId, provider);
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
        restoreOrderState(orderId, item, queuedAmount, inTransitAmount, requester,
                fulfillmentMode, OrderPurpose.REQUEST, null);
    }

    public void restoreOrderState(UUID orderId, IItemKey item, long queuedAmount, long inTransitAmount,
            BlockPos requester, FulfillmentMode fulfillmentMode, OrderPurpose purpose,
            @Nullable BlockPos destinationInventory) {
        if (orderId == null || item == null || requester == null) return;
        if (queuedAmount <= 0 && inTransitAmount <= 0) return;
        if (orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId)) return;
        if (queuedAmount > 0) {
            orderQueue.put(orderId, new Order(orderId, item, queuedAmount, requester,
                    fulfillmentMode, purpose, destinationInventory));
        }
        if (inTransitAmount > 0) {
            Order restored = new Order(orderId, item, inTransitAmount, requester,
                    fulfillmentMode, purpose, destinationInventory);
            inTransitOrders.put(orderId, restored);
            inTransitDestinationKeys.put(orderId, destinationKey(restored, probeDestination(restored)));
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
                existing.amount() + amount, requester, fulfillmentMode,
                existing.purpose(), existing.destinationInventory()));
        orderedForRequester
                .computeIfAbsent(requester, k -> new HashMap<>())
                .merge(item, amount, Long::sum);
    }

    /** Allocation-free active-order traversal used by the per-tick persistence mirror. */
    @FunctionalInterface
    interface ActiveOrderVisitor {
        void visit(UUID orderId, IItemKey item, long queued, long inTransit,
                BlockPos requester, FulfillmentMode fulfillmentMode, boolean committedIngredient,
                OrderPurpose purpose, @Nullable BlockPos destinationInventory);
    }

    void forEachActiveOrder(ActiveOrderVisitor visitor) {
        for (Map.Entry<UUID, Order> entry : orderQueue.entrySet()) {
            Order queuedOrder = entry.getValue();
            Order transit = inTransitOrders.get(entry.getKey());
            visitor.visit(entry.getKey(), queuedOrder.item(), queuedOrder.amount(),
                    transit == null ? 0 : transit.amount(), queuedOrder.requester(), queuedOrder.fulfillmentMode(),
                    committedIngredientOrders.contains(entry.getKey()), queuedOrder.purpose(),
                    queuedOrder.destinationInventory());
        }
        for (Map.Entry<UUID, Order> entry : inTransitOrders.entrySet()) {
            if (orderQueue.containsKey(entry.getKey())) continue;
            Order transit = entry.getValue();
            visitor.visit(entry.getKey(), transit.item(), 0, transit.amount(),
                    transit.requester(), transit.fulfillmentMode(), committedIngredientOrders.contains(entry.getKey()),
                    transit.purpose(), transit.destinationInventory());
        }
    }

    /** Restore one order loaded from the persistent ledger and mark it as ledger-owned for this boot. */
    void restorePersistedOrder(UUID orderId, IItemKey item, long queuedAmount, long inTransitAmount,
            BlockPos requester, FulfillmentMode fulfillmentMode) {
        restorePersistedOrder(orderId, item, queuedAmount, inTransitAmount, requester, fulfillmentMode,
                false, OrderPurpose.REQUEST, null);
    }

    /** Restore one order loaded from the persistent ledger and mark it as ledger-owned for this boot. */
    void restorePersistedOrder(UUID orderId, IItemKey item, long queuedAmount, long inTransitAmount,
            BlockPos requester, FulfillmentMode fulfillmentMode, boolean committedIngredient) {
        restorePersistedOrder(orderId, item, queuedAmount, inTransitAmount, requester, fulfillmentMode,
                committedIngredient, committedIngredient ? OrderPurpose.INGREDIENT : OrderPurpose.REQUEST, null);
    }

    /** Restore one order loaded from the persistent ledger and mark it as ledger-owned for this boot. */
    void restorePersistedOrder(UUID orderId, IItemKey item, long queuedAmount, long inTransitAmount,
            BlockPos requester, FulfillmentMode fulfillmentMode, boolean committedIngredient,
            OrderPurpose purpose, @Nullable BlockPos destinationInventory) {
        if (orderQueue.containsKey(orderId) || inTransitOrders.containsKey(orderId)) {
            if (committedIngredient) committedIngredientOrders.add(orderId);
            return;
        }
        restoreOrderState(orderId, item, queuedAmount, inTransitAmount, requester,
                fulfillmentMode, purpose, destinationInventory);
        if (committedIngredient) committedIngredientOrders.add(orderId);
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
            long available = e.available > 0
                    ? reservationManager.effectiveAvailable(e.pos, item, e.available)
                    : e.available;
            // A fully reserved positive entry is not a dynamic-provider marker; omit it rather
            // than letting consumers mistake the zero for craft-on-demand capability.
            if (e.available > 0 && available == 0) continue;
            result.add(new PlanningView.SupplyPoint(e.pos, available, e.priority));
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
            total += reservationManager.effectiveAvailable(e.pos, item, e.available);
        }
        return total;
    }

    /** Total supply visible to one order after applying stock-maintenance source floors. */
    private long getAvailableAmountForOrder(Order order) {
        if (!isStockMaintenanceOrder(order)) return getAvailableAmount(order.item());
        List<SupplyEntry> entries = supplyTable.get(order.item());
        if (entries == null || entries.isEmpty()) return 0L;
        long total = 0;
        for (SupplyEntry e : entries) {
            if (e.available == 0) return Long.MAX_VALUE;
            long effective = reservationManager.effectiveAvailable(e.pos, order.item(), e.available);
            total += maintenanceEligible(order, order.item(), e, effective);
        }
        return total;
    }

    /** Total supply visible to a supplier replenishment order targeting {@code destinationInventory}. */
    public long getAvailableAmountForSupplier(IItemKey item, BlockPos destinationInventory) {
        Order probe = new Order(UUID.randomUUID(), item, 1, BlockPos.ZERO,
                FulfillmentMode.PARTIAL, OrderPurpose.SUPPLIER, destinationInventory);
        return getAvailableAmountForOrder(probe);
    }

    /**
     * Get all items with available supply, for UI/network display.
     */
    public Map<ItemStack, Long> getAllAvailableItems() {
        Map<ItemStack, Long> result = new HashMap<>();
        for (Map.Entry<IItemKey, List<SupplyEntry>> entry : supplyTable.entrySet()) {
            long total = 0;
            for (SupplyEntry e : entry.getValue()) {
                total += e.available == 0
                        ? 0
                        : reservationManager.effectiveAvailable(e.pos, entry.getKey(), e.available);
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
                else stock += reservationManager.effectiveAvailable(supply.pos, entry.getKey(), supply.available);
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
        committedIngredientOrders.remove(id);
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
            transferKey(inTransitDestinationKeys, target.inTransitDestinationKeys, orderId);
            transferKey(inTransitProviders, target.inTransitProviders, orderId);
            if (ledgerRestoredOrders.remove(orderId)) {
                target.ledgerRestoredOrders.add(orderId);
            }
            if (committedIngredientOrders.remove(orderId)) {
                target.committedIngredientOrders.add(orderId);
            }
            reservationManager.transferByOrder(orderId, target.reservationManager, component);
        }

        for (var it = terminalOrders.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getValue().requester())) continue;
            target.terminalOrders.put(entry.getKey(), entry.getValue());
            it.remove();
        }

        for (var it = supplierMaintenanceTargets.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getKey().supplier())) continue;
            target.supplierMaintenanceTargets.put(entry.getKey(), entry.getValue());
            it.remove();
        }
        for (var it = providerInventoryCoverage.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getKey())) continue;
            target.providerInventoryCoverage.put(entry.getKey(), entry.getValue());
            it.remove();
        }
        for (var it = providerInventoryItemScans.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!component.contains(entry.getKey())) continue;
            target.providerInventoryItemScans.put(entry.getKey(), entry.getValue());
            it.remove();
        }
        rebuildMaintenanceTargetCache();
        target.rebuildMaintenanceTargetCache();
        rebuildProviderBackedInventoryIndex();
        target.rebuildProviderBackedInventoryIndex();
        rebuildCanonicalInventoryScanProviders();
        target.rebuildCanonicalInventoryScanProviders();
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

        for (Map.Entry<UUID, BlockPos> entry : other.inTransitDestinationKeys.entrySet()) {
            inTransitDestinationKeys.putIfAbsent(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<UUID, BlockPos> entry : other.inTransitProviders.entrySet()) {
            inTransitProviders.putIfAbsent(entry.getKey(), entry.getValue());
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
        committedIngredientOrders.addAll(other.committedIngredientOrders);
        for (OrderSnapshot terminal : other.terminalOrders.values()) {
            terminalOrders.putIfAbsent(terminal.orderId(), terminal);
        }
        while (terminalOrders.size() > 100) {
            terminalOrders.remove(terminalOrders.keySet().iterator().next());
        }

        // Merge maintenance topology metadata. Pipe positions are unique across the merged networks,
        // so ownership cannot collide; target entries already merge per inventory by maximum.
        providerInventoryCoverage.putAll(other.providerInventoryCoverage);
        other.providerInventoryItemScans.forEach((pos, scanned) ->
                providerInventoryItemScans.put(pos, Set.copyOf(scanned)));
        supplierMaintenanceTargets.putAll(other.supplierMaintenanceTargets);
        rebuildMaintenanceTargetCache();
        rebuildProviderBackedInventoryIndex();
        rebuildCanonicalInventoryScanProviders();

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
        boolean hasInFlight = inTransitOrders.containsKey(order.id());
        if (hasInFlight) {
            // Only the queued remainder is unfulfillable. Cargo already accepted by a provider,
            // whether physically moving or still waiting in that provider's extraction queue, must
            // remain active so restart persistence and delivery accounting can settle it.
            failedForOrder.merge(order.id(), order.amount(), Long::sum);
            orderUpdatedAt.put(order.id(), System.currentTimeMillis());
        } else {
            archiveTerminal(order.id(), "failed", missing);
        }
        orderIt.remove();
        decrementOrdered(order.requester(), order.item(), order.amount());
        releaseReservations(order.id());
        if (!hasInFlight) {
            deliveredForOrder.remove(order.id());
            failedForOrder.remove(order.id());
            interruptedForOrder.remove(order.id());
        }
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

    private static Order copyWithAmount(Order order, long amount) {
        return new Order(order.id(), order.item(), amount, order.requester(), order.fulfillmentMode(),
                order.purpose(), order.destinationInventory());
    }

    private void trackInTransit(Order order, long shipped, @Nullable BlockPos provider,
            @Nullable BlockPos destinationKey) {
        if (shipped <= 0) return;
        inTransitOrders.merge(
                order.id(),
                copyWithAmount(order, shipped),
                (existing, added) -> copyWithAmount(existing, existing.amount() + added.amount()));
        inTransitDestinationKeys.put(
                order.id(), destinationKey != null ? destinationKey : fallbackDestinationKey(order));
        if (provider != null) inTransitProviders.put(order.id(), provider);
    }

    @Nullable
    private Order releaseInTransit(UUID orderId, long amount) {
        Order tracked = inTransitOrders.get(orderId);
        if (tracked == null || amount <= 0) return tracked;

        if (amount >= tracked.amount()) {
            inTransitOrders.remove(orderId);
            inTransitDestinationKeys.remove(orderId);
            inTransitProviders.remove(orderId);
            return tracked;
        }

        inTransitOrders.put(orderId, copyWithAmount(tracked, tracked.amount() - amount));
        return copyWithAmount(tracked, amount);
    }
}

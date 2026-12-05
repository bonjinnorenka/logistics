package com.logistics.pipe.remote.entity;

import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.NetworkInjection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Central end of a gateway pair.
 *
 * <h2>Three directions of traffic</h2>
 * <ul>
 *   <li><b>Outbound</b> (inherited): carry ordered goods across to the edge.</li>
 *   <li><b>Deposit</b>: items the edge sent for storage go into the central network, where the
 *       existing sinks and default route place them. The hub never picks a destination itself.</li>
 *   <li><b>Fulfilment</b> (Phase 4): orders the edge placed against the central stock. The hub asks
 *       its own network to source them, and forwards exactly the ordered goods to the edge.</li>
 * </ul>
 *
 * <p>Deposit and fulfilment share the received slots, so the rule that separates them is stated
 * once: an arrived stack is sent to the edge <em>only</em> when an open remote order for that item is
 * still owed goods, and never in any other case. Leftover stock is deposited centrally, so an
 * over-delivery cannot make the hub push unordered items at a branch.
 */
public class HubGatewayBlockEntity extends AbstractGatewayBlockEntity
        implements com.logistics.core.lib.network.NetworkOrderDispatchObserver,
        com.logistics.core.lib.network.NetworkDeliveryTerminal {

    /** How many received slots to try to drain per tick, so one busy slot cannot starve the rest. */
    private static final int DRAIN_PER_TICK = 9;

    private static final String TAG_ORDERS = "orders";
    private static final String TAG_DEPOSIT = "deposit";
    private static final String TAG_ORDER_STOCK = "orderStock";

    /** Slots for goods the edge sent to the central network. */
    public static final int DEPOSIT_SLOTS = 9;

    /** Slots for goods the central network delivered against remote orders. */
    public static final int ORDER_SLOTS = 9;

    private final com.logistics.core.lib.items.ItemInventoryComponent depositSlots =
            new com.logistics.core.lib.items.ItemInventoryComponent(DEPOSIT_SLOTS, this::setChanged);
    private final com.logistics.core.lib.items.ItemInventoryComponent orderSlots =
            new com.logistics.core.lib.items.ItemInventoryComponent(ORDER_SLOTS, this::setChanged);

    private final com.logistics.pipe.remote.RemoteOrderBook orders = new com.logistics.pipe.remote.RemoteOrderBook();

    public HubGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
        orders.onChange(this::setChanged);
        orders.setClock(() -> level == null ? 0L : level.getGameTime());
    }

    /** The hub-side order register; the authority on what the edge asked for. */
    public com.logistics.pipe.remote.RemoteOrderBook orderBook() {
        return orders;
    }

    /** The slots holding what the edge sent for central storage. */
    public com.logistics.core.lib.items.ItemInventoryComponent depositSlots() {
        return depositSlots;
    }

    /** The slots holding goods the central network delivered against remote orders. */
    public com.logistics.core.lib.items.ItemInventoryComponent orderSlots() {
        return orderSlots;
    }

    private final com.logistics.core.lib.storage.IItemStorage depositSlotStorage =
            new com.logistics.core.lib.storage.ContainerItemStorage(depositSlots);
    private final com.logistics.core.lib.storage.IItemStorage orderSlotStorage =
            new com.logistics.core.lib.storage.ContainerItemStorage(orderSlots);

    /**
     * Accept a stack the paired edge is sending for central storage.
     *
     * @return how many items were accepted into the deposit slots
     */
    public long acceptFromEdge(ItemStack stack) {
        if (stack.isEmpty() || !belongsToPartner()) return 0;
        return depositDirect(stack);
    }

    /**
     * Put stock into the deposit slots.
     *
     * <p>Separate from {@link #acceptFromEdge} because that one answers "did my paired edge's
     * delivery land" and must refuse an unpaired caller, while this one is plain storage that any
     * arrival may use.
     */
    public long depositDirect(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        long inserted = depositSlotStorage.insert(ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted > 0) markDirtyAndSync();
        return inserted;
    }

    /**
     * Accept goods the central network delivered against a remote order.
     *
     * <p>A pipe hands them over through {@link #itemStorage}, so this is where the generic insert
     * path lands. They must never enter the deposit slots: receipt at the hub is then a hub-side
     * fact, recorded here, and stays distinct from delivery to the branch.
     *
     * @return how many items were accepted (0 when the order slots are full)
     */
    public long acceptOrderedGoods(ItemStack stack) {
        if (stack.isEmpty()) return 0;

        var key = ItemStorageLookup.of(stack);
        // Only goods that a remote order is actually waiting for belong in the order slots. Anything
        // else arriving through a pipe is ordinary stock and goes to the deposit side, so an
        // unordered delivery can never be mistaken for an ordered one.
        if (orders.outstandingAtHubFor(key) <= 0) {
            return depositDirect(stack);
        }

        long inserted = orderSlotStorage.insert(key, stack.getCount(), false);
        if (inserted <= 0) return 0;

        orders.recordArrivedAtHub(key, inserted);
        markDirtyAndSync();
        return inserted;
    }

    /**
     * Ordered goods routed to the neighbouring pipe are owed to this hub. This terminal marker lets
     * the network router choose the hub face deliberately; without it arrival at the pipe degenerates
     * into ordinary random routing and some packets re-enter the network or the provider inventory.
     */
    @Override
    public boolean acceptsNetworkDelivery(BlockPos pipePos, ItemStack stack) {
        if (stack.isEmpty() || pipePos.distManhattan(worldPosition) != 1) return false;
        return orders.outstandingAtHubFor(ItemStorageLookup.of(stack)) > 0;
    }

    @Override
    public boolean hasRoomForNetworkDelivery(BlockPos pipePos, ItemStack stack) {
        if (!acceptsNetworkDelivery(pipePos, stack)) return false;
        return orderSlotStorage.insert(ItemStorageLookup.of(stack), stack.getCount(), true) >= stack.getCount();
    }

    /**
     * What a neighbouring pipe sees.
     *
     * <p>Insert accepts goods on their way to the branch. Extraction deliberately exposes <b>only
     * the deposit slots</b>: goods in the order slots are already promised to an edge, and letting a
     * local pipe pull them back would break that promise while the order still expects them.
     */
    @Override
    public @Nullable com.logistics.core.lib.storage.IItemStorage itemStorage(
            @Nullable net.minecraft.core.Direction side) {
        return externalStorage;
    }

    private final com.logistics.core.lib.storage.IItemStorage externalStorage =
            new com.logistics.core.lib.storage.IItemStorage() {
                /**
                 * Simulate and the real insert answer the same question: exactly what
                 * {@link #acceptOrderedGoods} will take. A simulate that disagrees makes callers
                 * plan transfers that then half-fail.
                 */
                @Override
                public long insert(com.logistics.core.lib.storage.IItemKey item, long maxAmount, boolean simulate) {
                    if (maxAmount <= 0) return 0;
                    var probe = item.toStack((int) Math.min(maxAmount, Integer.MAX_VALUE));
                    if (simulate) {
                        long capacity = orders.outstandingAtHubFor(item) > 0
                                ? orderSlotStorage.insert(item, maxAmount, true)
                                : depositSlotStorage.insert(item, maxAmount, true);
                        return Math.min(maxAmount, capacity);
                    }
                    return acceptOrderedGoods(probe);
                }

                @Override
                public long extract(com.logistics.core.lib.storage.IItemKey item, long maxAmount, boolean simulate) {
                    return depositSlotStorage.extract(item, maxAmount, simulate);
                }

                @Override
                public Iterable<com.logistics.core.lib.storage.IItemView> contents() {
                    return depositSlotStorage.contents();
                }
            };

    @Override
    public GatewayRole role() {
        return GatewayRole.HUB;
    }

    /**
     * Route received items: ordered goods to the edge, everything else into the central network.
     *
     * <p>Each stack is only removed from its slot once something actually took it, so a closed link
     * or a full network simply leaves it there to be retried.
     */
    @Override
    protected void serverTickExtra() {
        if (!(level instanceof ServerLevel serverLevel)) return;

        // Open-order restoration is deliberately retried rather than latched: after a restart the
        // adjacent pipe network may need a few ticks to reform, and a live object used in a chunk
        // reload test is not a fresh block entity.
        rehydrateOrders(serverLevel);

        // Housekeeping once a second: reclaim goods nobody is owed any more, and keep the finished
        // order history bounded so a long-lived hub does not grow a save forever.
        if (level.getGameTime() % 20 == 0) {
            releaseOrphanedOrderGoods();
            orders.pruneCompleted(com.logistics.pipe.remote.RemoteOrderBook.DEFAULT_HISTORY,
                    this::isReferencedByEdge);
            forgetFinishedOrderSessions(serverLevel);
        }


        int budget = DRAIN_PER_TICK;

        // Ordered goods go to the edge, never to central storage: a full branch must leave the
        // order waiting rather than quietly turning it into stock.
        for (int slot = 0; slot < orderSlots.getContainerSize() && budget > 0; slot++) {
            var stack = orderSlots.getItem(slot);
            if (stack.isEmpty()) continue;

            // offer() copies the stack into the buffer, so the slot must give up exactly what the
            // buffer took. Without this the same items exist in both places and every tick adds more.
            int moved = forwardToEdgeIfOrdered(stack);
            if (moved <= 0) continue;
            takeFromSlot(orderSlots, slot, moved);
            budget--;
        }

        // Deposits go into the central network. inject() hands over a copy, so subtract likewise.
        for (int slot = 0; slot < depositSlots.getContainerSize() && budget > 0; slot++) {
            var stack = depositSlots.getItem(slot);
            if (stack.isEmpty()) continue;

            NetworkInjection.Result result = NetworkInjection.inject(serverLevel, worldPosition, stack);
            if (!result.isSuccess()) continue; // no sink, no power, or backed up: hold and retry
            takeFromSlot(depositSlots, slot, result.injected());
            budget--;
        }
    }

    /**
     * Remove {@code amount} from a slot, emptying it when that takes everything.
     *
     * <p>The only way items leave a hub slot, so no path can hand a copy out while leaving the
     * original behind.
     */
    private void takeFromSlot(com.logistics.core.lib.items.ItemInventoryComponent slots, int slot, long amount) {
        if (amount <= 0) return;
        ItemStack stack = slots.getItem(slot);
        if (stack.isEmpty()) return;
        int taken = (int) Math.min(amount, stack.getCount());
        stack.shrink(taken);
        if (stack.isEmpty()) {
            slots.setItem(slot, ItemStack.EMPTY);
        } else {
            slots.setItem(slot, stack);
        }
        setChanged();
    }

    /**
     * Move {@code stack} toward the edge if, and only if, open remote orders still owe that item.
     *
     * <p>The quantity is capped by what is still owed, so an over-delivery never becomes an unordered
     * gift to the branch; the excess is left for the deposit path.
     *
     * @return how many items were accepted by the transfer buffer (0 when nothing is owed)
     */
    private int forwardToEdgeIfOrdered(ItemStack stack) {
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.EDGE) return 0;

        var key = ItemStorageLookup.of(stack);
        long owed = orders.outstandingToEdgeFor(key);
        if (owed <= 0) return 0;

        // Cargo already in the buffer is owed goods too. Counting it again would put more items in
        // flight than the order asked for, so only the remainder may be moved.
        long alreadyCrossing = getBuffer().totalFor(where(), partner.where(), key);
        long stillNeeded = owed - alreadyCrossing;
        if (stillNeeded <= 0) return 0;

        int amount = (int) Math.min(Math.min(stillNeeded, stack.getCount()), Integer.MAX_VALUE);
        long accepted = getBuffer().offer(stack, amount, where(), partner.where());
        if (accepted <= 0) return 0;

        // Holding it is not delivery: only the edge's acceptance completes the order.
        return (int) accepted;
    }

    /**
     * Reconcile restored orders with the network after a restart.
     *
     * <p>The hub persists exactly how much of each central order had been committed to provider
     * dispatch queues or travelling cargo. That committed remainder is restored as in flight under
     * its original delivery id; the never-committed remainder is restored as the queued portion of
     * the same order. This distinction is what lets a restart continue an order without either
     * duplicating cargo that already exists or forgetting stock that was never dispatched.
     *
     * @return {@code true} when no order is still waiting for its adjacent network to reform
     */
    private boolean rehydrateOrders(ServerLevel serverLevel) {
        boolean complete = true;
        for (var order : new java.util.ArrayList<>(orders.open())) {
            if (order.deliveredToEdge() >= order.requested()) continue;
            java.util.UUID networkOrderId = order.networkOrderId();
            if (networkOrderId == null) continue;

            var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
            var network = pipe == null ? null : pipe.getNetwork();
            if (network == null) {
                complete = false;
                continue;
            }

            if (network.isOrderActive(networkOrderId)) {
                com.logistics.pipe.remote.RemoteOrderSessions.remember(
                        serverLevel.getServer(), networkOrderId);
                continue;
            }

            long inTransit = order.outstandingCommittedToHub();
            long queued = order.outstandingUncommittedToHub();
            if (inTransit + queued <= 0) continue;

            network.restoreOrderState(networkOrderId, order.item(), queued, inTransit,
                    pipe.getBlockPos(), com.logistics.core.lib.network.FulfillmentMode.PARTIAL);
            com.logistics.pipe.remote.RemoteOrderSessions.remember(serverLevel.getServer(), networkOrderId);
            com.logistics.LogisticsMod.LOGGER.info(
                    "[Hub gateway @ {}] Restored interrupted order {} (queued={}, in transit={})",
                    worldPosition, order.requestId(), queued, inTransit);
        }

        // Goods already in the order slots still belong to their open orders. Only genuinely
        // unclaimed excess is returned to the deposit side.
        releaseOrphanedOrderGoods();
        return complete;
    }

    /**
     * Record that the central network committed part of one of this hub's orders to a persisted
     * provider queue or physical pipe cargo. The requester pipe is adjacent to the hub, so the
     * network's dispatch notification reaches here without making the pipe itself gateway-aware.
     */
    @Override
    public void onNetworkOrderDispatched(java.util.UUID orderId,
            com.logistics.core.lib.storage.IItemKey item, long amount) {
        if (orderId == null || amount <= 0) return;
        for (var order : orders.open()) {
            if (!orderId.equals(order.networkOrderId()) || !order.item().equals(item)) continue;
            orders.put(order.withCommittedAtCentral(order.committedAtCentral() + amount));
            markDirtyAndSync();
            return;
        }
    }

    /**
     * Let the session set forget orders that are finished.
     *
     * <p>Order ids are remembered so a chunk reload can tell "the network is still working on this"
     * from "the server that placed it is gone". A closed order will never be asked about again, so
     * keeping its id makes the set grow by one entry per order for as long as the server runs.
     */
    private void forgetFinishedOrderSessions(ServerLevel serverLevel) {
        for (var order : orders.all()) {
            if (!order.isOpen()) {
                com.logistics.pipe.remote.RemoteOrderSessions.forget(
                        serverLevel.getServer(), order.networkOrderId());
            }
        }
    }

    /** Move order-slot stock that no open order is waiting for into the deposit slots. */
    /**
     * Whether the paired edge still names this order in its restock table.
     *
     * <p>A finished order that the branch is still pointing at is not history to the player: the
     * screen shows it, and pruning it would turn a completed rule into an unknown one.
     */
    private boolean isReferencedByEdge(java.util.UUID requestId) {
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.EDGE) return false;
        var serverLevel = IItemStorageTarget.levelOn(level == null ? null : level.getServer(), partner.where());
        if (serverLevel == null) return false;
        if (!(serverLevel.getBlockEntity(partner.where().pos())
                instanceof EdgeGatewayBlockEntity edge)) {
            return false;
        }
        for (var setting : edge.restock().settings()) {
            if (requestId.equals(setting.requestId())) return true;
        }
        return false;
    }

    private void releaseOrphanedOrderGoods() {
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.EDGE) {
            // A pair id that does not resolve may simply mean the branch is unloaded. Releasing its
            // goods then would send them back to central storage and ship a second lot on reload, so
            // only an unpaired hub treats its order slots as unclaimed.
            if (getPairId().isEmpty()) releaseUnclaimed();
            return;
        }
        if (partnerIsUnreachable(partner)) return; // unloaded: the goods are still owed to it

        // Count what the EDGE is still owed, not what the hub has yet to receive: goods can arrive
        // here while the branch is full, and those are still owed to it. Cargo already in the
        // buffer counts too, or it would be released and then shipped as well.
        for (int slot = 0; slot < orderSlots.getContainerSize(); slot++) {
            ItemStack stack = orderSlots.getItem(slot);
            if (stack.isEmpty()) continue;

            var key = ItemStorageLookup.of(stack);
            long owedToEdge = orders.outstandingToEdgeFor(key);
            long alreadyCrossing = getBuffer().totalFor(where(), partner.where(), key);
            long stillOwed = Math.max(0, owedToEdge - alreadyCrossing);
            // Keep what is still owed; only the excess may go back to central storage.
            long excess = stack.getCount() - stillOwed;
            if (excess <= 0) continue;

            int release = (int) Math.min(excess, stack.getCount());
            long moved = depositSlotStorage.insert(
                    ItemStorageLookup.of(stack.copyWithCount(release)), release, false);
            takeFromSlot(orderSlots, slot, moved);
        }
    }

    /**
     * Whether the paired branch cannot be inspected right now.
     *
     * <p>True when its dimension is not loaded or the chunk holding it is not loaded. A loaded chunk
     * with no gateway in it is not "unreachable" — the branch is gone, and its goods may be released.
     */
    private boolean partnerIsUnreachable(GatewayPairRegistry.Endpoint partner) {
        if (!(level instanceof ServerLevel serverLevel)) return true;
        ServerLevel other = com.logistics.pipe.remote.IItemStorageTarget.levelOn(
                serverLevel.getServer(), partner.where());
        if (other == null) return true;
        return !other.isLoaded(partner.where().pos());
    }

    /** Release order-slot items that no order claims, for when no edge is paired. */
    private void releaseUnclaimed() {
        for (int slot = 0; slot < orderSlots.getContainerSize(); slot++) {
            ItemStack stack = orderSlots.getItem(slot);
            if (stack.isEmpty()) continue;
            var key = ItemStorageLookup.of(stack);
            long stillOwed = orders.outstandingToEdgeFor(key);
            long excess = stack.getCount() - stillOwed;
            if (excess <= 0) continue;
            int release = (int) Math.min(excess, stack.getCount());
            long moved = depositSlotStorage.insert(key, release, false);
            takeFromSlot(orderSlots, slot, moved);
        }
    }

    /**
     * Record goods the edge accepted, which is the only thing that completes an order.
     *
     * <p>Reported by the edge after its own insertion succeeded, so the count reflects what the
     * branch actually holds rather than what the hub hoped to send.
     *
     * @return how much was recorded
     */
    public long recordDeliveredToEdge(ItemStack stack, long accepted) {
        if (stack.isEmpty() || accepted <= 0) return 0;
        long recorded = orders.recordDeliveredToEdge(ItemStorageLookup.of(stack), accepted);
        if (recorded > 0) markDirtyAndSync();
        return recorded;
    }

    /**
     * Both hub stores are dropped when the block is broken.
     *
     * <p>The inherited drain only knows the shared received slots; a hub keeps its stock in two
     * dedicated components, and forgetting them would destroy whatever was waiting.
     */
    @Override
    protected java.util.List<ItemStack> drainRoleStores() {
        java.util.List<ItemStack> out = new java.util.ArrayList<>(super.drainRoleStores());
        drainComponentInto(orderSlots, out);
        drainComponentInto(depositSlots, out);
        return out;
    }

    private static void drainComponentInto(
            com.logistics.core.lib.items.ItemInventoryComponent slots, java.util.List<ItemStack> out) {
        for (int slot = 0; slot < slots.getContainerSize(); slot++) {
            ItemStack stack = slots.getItem(slot);
            if (stack.isEmpty()) continue;
            out.add(stack.copy());
            slots.setItem(slot, ItemStack.EMPTY);
        }
    }

    /** Items held in the hub-only stores, so diagnostics and drop totals see everything. */
    @Override
    protected long roleHeldTotal() {
        return super.roleHeldTotal() + countSlots(orderSlots) + countSlots(depositSlots);
    }

    private static long countSlots(com.logistics.core.lib.items.ItemInventoryComponent slots) {
        long total = 0;
        for (int slot = 0; slot < slots.getContainerSize(); slot++) total += slots.getItem(slot).getCount();
        return total;
    }

    /** Whether any order is still owed goods anywhere in the chain. */
    public boolean hasPendingOrders() {
        return orders.hasPendingWork();
    }

    /**
     * A pair change while an order is in flight would send the goods to the wrong branch.
     */
    @Override
    protected @Nullable String pairChangeBlockerKey() {
        String buffered = super.pairChangeBlockerKey();
        if (buffered != null) return buffered;
        if (orders.hasPendingWork()) return "gui.logistics.gateway.reason.orders_in_flight";
        // Cargo the edge has queued is owed to <em>this</em> hub. Re-pairing here would either strand
        // it or, worse, deliver it to whichever edge takes over the id.
        if (partnerEdgeHasQueued()) return "gui.logistics.gateway.reason.partner_cargo";
        return null;
    }

    @Override
    protected @Nullable String pairChangeBlocker() {
        String buffered = super.pairChangeBlocker();
        if (buffered != null) return buffered;
        if (orders.hasPendingWork()) {
            return orders.open().size() + " remote order(s) still being fulfilled";
        }
        if (partnerEdgeHasQueued()) {
            return "the edge still has cargo queued for this hub";
        }
        return null;
    }

    /** Whether the paired edge still has items queued to send here. */
    private boolean partnerEdgeHasQueued() {
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.EDGE) return false;
        var serverLevel = IItemStorageTarget.levelOn(level == null ? null : level.getServer(), partner.where());
        if (serverLevel == null) return false;
        return serverLevel.getBlockEntity(partner.where().pos())
                instanceof EdgeGatewayBlockEntity edge && edge.getSendQueue().totalItems() > 0;
    }

    // ==================== Phase 4: remote ordering ====================

    /**
     * Handle a request from the paired edge.
     *
     * <p>A repeated request id is answered with its existing order instead of ordering again, so a
     * retried message cannot double the goods. A genuinely new request for the same item and amount
     * is a new order.
     *
     * @return the order as the hub now sees it
     */
    public com.logistics.pipe.remote.RemoteOrder requestFromEdge(java.util.UUID requestId,
            ItemStack item, long amount) {
        // An order is only meaningful from a linked, unambiguous pair: accepting one while the link
        // is unsafe would promise goods that could never legally cross.
        var partner = counterpart();
        if (partner == null) return null;
        if (level instanceof ServerLevel gateLevel
                && !com.logistics.pipe.remote.RemoteLinkSafety.isSafeToTransfer(
                        gateLevel, worldPosition,
                        com.logistics.pipe.remote.IItemStorageTarget.levelOn(
                                gateLevel.getServer(), partner.where()),
                        partner.where().pos())) {
            return null;
        }

        var key = ItemStorageLookup.of(item);

        com.logistics.pipe.remote.RemoteOrder existing = orders.get(requestId);
        if (existing != null) return existing;

        com.logistics.pipe.remote.RemoteOrder created = orders.submitOrGet(requestId, key, amount);
        if (created.networkOrderId() != null || created.state() != com.logistics.pipe.remote.RemoteOrder.State.PLACED) {
            return created;
        }

        if (!(level instanceof ServerLevel serverLevel)) return created;

        var result = com.logistics.pipe.remote.RemoteOrderPlacement.place(serverLevel, worldPosition, item, amount);
        if (result.placed()) {
            return orders.put(created.withNetworkOrder(result.orderId()));
        }
        return orders.put(created.withState(com.logistics.pipe.remote.RemoteOrder.State.REJECTED));
    }

    /**
     * The hub's view of what it can offer, for the edge's search.
     *
     * <p>Computed from the live network, never from a cache: the edge's own copy is display only.
     */
    public com.logistics.pipe.remote.RemoteStockLookup stockLookup() {
        if (!(level instanceof ServerLevel serverLevel)) {
            return com.logistics.pipe.remote.RemoteStockLookup.unavailable("hub has no world");
        }
        var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        if (pipe == null || pipe.getNetwork() == null) {
            return com.logistics.pipe.remote.RemoteStockLookup.unavailable("hub is not attached to a network");
        }
        return com.logistics.pipe.remote.RemoteStockLookup.of(pipe.getNetwork());
    }

    // ==================== Persistence ====================

    @Override
    protected void saveLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveLogisticsData(tag, registries);
        CompoundTag orderTag = new CompoundTag();
        orders.save(orderTag, registries);
        tag.put(TAG_ORDERS, orderTag);
        tag.put(TAG_DEPOSIT, saveSlots(depositSlots, registries));
        tag.put(TAG_ORDER_STOCK, saveSlots(orderSlots, registries));
    }

    /** Serialise a slot component under its own key, so the two stores never merge in the save. */
    private static CompoundTag saveSlots(
            com.logistics.core.lib.items.ItemInventoryComponent slots, HolderLookup.Provider registries) {
        CompoundTag out = new CompoundTag();
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (int slot = 0; slot < slots.getContainerSize(); slot++) {
            ItemStack stack = slots.getItem(slot);
            CompoundTag entry = new CompoundTag();
            entry.putInt("Slot", slot);
            if (!stack.isEmpty()) {
                entry.put("Item", stack.save(registries));
            }
            list.add(entry);
        }
        out.put("slots", list);
        return out;
    }

    private static void loadSlots(
            com.logistics.core.lib.items.ItemInventoryComponent slots, CompoundTag tag,
            HolderLookup.Provider registries) {
        slots.clearContent();
        net.minecraft.nbt.ListTag list = tag.getList("slots", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getInt("Slot");
            if (slot < 0 || slot >= slots.getContainerSize()) continue;
            if (!entry.contains("Item")) continue;
            ItemStack stack = ItemStack.parseOptional(registries, entry.getCompound("Item"));
            if (!stack.isEmpty()) slots.setItem(slot, stack);
        }
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        loadSlots(depositSlots, tag.getCompound(TAG_DEPOSIT), registries);
        loadSlots(orderSlots, tag.getCompound(TAG_ORDER_STOCK), registries);
        int problems = orders.load(tag.getCompound(TAG_ORDERS), registries);
        if (problems > 0) {
            com.logistics.LogisticsMod.LOGGER.warn(
                    "[Hub gateway @ {}] {} remote order(s) could not be restored",
                    worldPosition, problems);
            setChanged();
        }
    }

    /** {@code true} when the caller is this hub's paired edge. */
    private boolean belongsToPartner() {
        GatewayPairRegistry.Endpoint partner = counterpart();
        return partner != null && partner.role() == GatewayRole.EDGE;
    }
}

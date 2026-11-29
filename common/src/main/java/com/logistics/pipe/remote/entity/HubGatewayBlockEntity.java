package com.logistics.pipe.remote.entity;

import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.NetworkInjection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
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
public class HubGatewayBlockEntity extends AbstractGatewayBlockEntity {

    /** How many received slots to try to drain per tick, so one busy slot cannot starve the rest. */
    private static final int DRAIN_PER_TICK = 9;

    private static final String TAG_ORDERS = "orders";

    private final com.logistics.pipe.remote.RemoteOrderBook orders = new com.logistics.pipe.remote.RemoteOrderBook();

    public HubGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
        orders.onChange(this::setChanged);
    }

    /** The hub-side order register; the authority on what the edge asked for. */
    public com.logistics.pipe.remote.RemoteOrderBook orderBook() {
        return orders;
    }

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

        rehydrateOrders(serverLevel);

        var inventory = receivedInventory();
        int budget = DRAIN_PER_TICK;
        for (int slot = 0; slot < inventory.getContainerSize() && budget > 0; slot++) {
            var stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;

            int moved = forwardToEdgeIfOrdered(stack);
            if (moved > 0) {
                stack.shrink(moved);
                if (stack.isEmpty()) inventory.setItem(slot, ItemStack.EMPTY);
                setChanged();
                budget--;
                continue;
            }

            NetworkInjection.Result result = NetworkInjection.inject(serverLevel, worldPosition, stack);
            if (!result.isSuccess()) {
                // No sink, no power, or the pipe is backed up. Hold and retry; do not drop.
                continue;
            }

            stack.shrink(result.injected());
            if (stack.isEmpty()) inventory.setItem(slot, ItemStack.EMPTY);
            setChanged();
            budget--;
        }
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
        long owed = orders.outstandingFor(key);
        if (owed <= 0) return 0;

        int amount = (int) Math.min(Math.min(owed, stack.getCount()), Integer.MAX_VALUE);
        long accepted = getBuffer().offer(stack, amount, where(), partner.where());
        if (accepted <= 0) return 0;

        orders.consumeOutstanding(key, accepted);
        return (int) accepted;
    }

    /**
     * Re-ask the network for orders that exist in the register but have no live network order.
     *
     * <p>That happens after a restart: the register is on disk, but {@code NetworkController}'s order
     * table is memory-only and starts empty. Re-placing restores the obligation instead of leaving a
     * restored order owed forever.
     */
    private void rehydrateOrders(ServerLevel serverLevel) {
        for (var order : orders.open()) {
            if (order.networkOrderId() != null) continue;

            ItemStack stack = order.item().toStack(1);
            var result = com.logistics.pipe.remote.RemoteOrderPlacement.place(
                    serverLevel, worldPosition, stack, order.outstanding());
            if (result.placed()) {
                orders.put(order.withNetworkOrder(result.orderId()).withState(
                        com.logistics.pipe.remote.RemoteOrder.State.PLACED));
            } else if (result.outcome() == com.logistics.pipe.remote.RemoteOrderPlacement.Outcome.UNSATISFIABLE) {
                // Nothing can fill it any more. Keep what already arrived and close the rest.
                orders.put(order.withState(com.logistics.pipe.remote.RemoteOrder.State.CANCELLED));
            }
        }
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
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        int problems = orders.load(tag.getCompound(TAG_ORDERS), registries);
        if (problems > 0) {
            com.logistics.LogisticsMod.LOGGER.warn(
                    "[Hub gateway @ {}] {} remote order(s) could not be restored",
                    worldPosition, problems);
            setChanged();
        }
    }

    // ==================== Phase 3: edge-side intake reaches here ====================

    /**
     * Accept a stack the paired edge is sending for central storage.
     *
     * <p>Called by the edge on the same server thread. Return of {@code 0} means the hub could not
     * take it and the edge must keep it — the two ends therefore agree on where every item is.
     *
     * @return how many items were accepted into the received slots
     */
    public long acceptFromEdge(net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty()) return 0;
        if (!belongsToPartner()) return 0;

        var storage = itemStorage(null);
        if (storage == null) return 0;

        long inserted = storage.insert(
                com.logistics.core.lib.storage.ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted > 0) {
            // Received items are marked dirty here rather than waiting for the drain, so a crash
            // between arrival and injection still finds them on disk.
            setChanged();
            markDirtyAndSync();
        }
        return inserted;
    }

    /** {@code true} when the caller is this hub's paired edge. */
    private boolean belongsToPartner() {
        GatewayPairRegistry.Endpoint partner = counterpart();
        return partner != null && partner.role() == GatewayRole.EDGE;
    }
}

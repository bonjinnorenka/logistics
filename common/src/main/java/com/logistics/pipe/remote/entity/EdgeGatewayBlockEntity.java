package com.logistics.pipe.remote.entity;

import com.logistics.pipe.remote.EdgeSendQueue;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.RemoteLinkSafety;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.IItemView;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/**
 * Branch end of a gateway pair.
 *
 * <p>Phase 3 gives the edge a <b>send port</b>: an inventory adjacent pipes can push into. Whatever
 * arrives there is queued for the central network and handed to the hub on the next tick, where the
 * hub's sinks store it.
 *
 * <h2>Why a separate queue</h2>
 * Received slots (items the hub sent us) and the send queue (items we are sending) are kept apart so
 * "has my item reached the centre?" has one answer, and so an item arriving from the hub is never
 * mistaken for one waiting to go back to it. Except for the explicit send port, nothing is sent to
 * the hub unprompted — in particular the hub never pushes unordered items here, and this end never
 * echoes back what it received.
 */
public class EdgeGatewayBlockEntity extends AbstractGatewayBlockEntity {

    private static final String TAG_SEND = "send";

    /** How many stacks may leave for the hub per tick. */
    private static final int SEND_PER_TICK = 4;

    private static final String TAG_RESTOCK = "restock";

    private final EdgeSendQueue sendQueue = new EdgeSendQueue();
    private final com.logistics.pipe.remote.RemoteRestockConfig restock =
            new com.logistics.pipe.remote.RemoteRestockConfig();

    /** Round-robin cursor so one setting is examined per interval, not all of them. */
    private int restockCursor;

    public EdgeGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
        sendQueue.onChange(this::setChanged);
        restock.onChange(this::setChanged);
    }

    @Override
    public GatewayRole role() {
        return GatewayRole.EDGE;
    }

    // ==================== Public storage contract ====================

    /**
     * What the outside world sees as this gateway's inventory.
     *
     * <p>One storage, two directions, stated once so no other path can disagree with it:
     * <ul>
     *   <li><b>insert</b> queues the item for the central network (the local network's produce).</li>
     *   <li><b>extract</b> and <b>contents</b> expose only items the hub has actually delivered here,
     *       so a local pipe pulling from an edge can never pull something that does not exist.</li>
     * </ul>
     *
     * <p>Items the hub sends are placed by the gateway itself through
     * {@link #acceptFromHub(ItemStack)}, never through {@code insert} — otherwise a delivery would be
     * queued straight back to the hub it came from.
     */
    @Override
    public @Nullable IItemStorage itemStorage(@Nullable Direction side) {
        return externalStorage;
    }

    /**
     * Push path used by adjacent pipes.
     *
     * <p>Routes through the same storage contract as everything else: a pipe handing an item over is
     * indistinguishable from any other insert, so it lands in the send queue.
     */
    @Override
    public boolean addItem(Direction from, ItemStack stack) {
        long inserted = externalStorage.insert(ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted <= 0) return false;
        stack.shrink((int) inserted);
        markDirtyAndSync();
        return true;
    }

    /** The send queue, for diagnostics, tests and the future supplier. */
    public EdgeSendQueue getSendQueue() {
        return sendQueue;
    }

    /** Queue items for the hub. Equivalent to an external insert; kept for callers that hold a stack. */
    public long enqueueForHub(ItemStack stack) {
        return externalStorage.insert(ItemStorageLookup.of(stack), stack.getCount(), false);
    }

    /**
     * Deliver a stack from the paired hub into this gateway's received slots.
     *
     * <p>This is the only way inbound items enter an edge. It is deliberately not the external
     * {@code insert}, which would send them back to the hub.
     *
     * @return how many items were accepted (0 when the received slots are full)
     */
    public long acceptFromHub(ItemStack stack) {
        return acceptInbound(stack);
    }

    /**
     * Record what landed here and tell the hub.
     *
     * <p>Only the branch's own acceptance completes a remote order, and this is the one place that
     * fact exists — every inbound path funnels through here.
     */
    @Override
    protected long acceptInbound(ItemStack stack) {
        long accepted = super.acceptInbound(stack);
        if (accepted > 0) {
            // The hub attributes the delivery to whichever of its orders is owed the item, so the
            // edge does not keep a parallel pending figure that a manual order could confuse.
            reportDeliveryToHub(stack, accepted);
        }
        return accepted;
    }

    /** Report an accepted delivery back to the paired hub, which keeps the order register. */
    private void reportDeliveryToHub(ItemStack stack, long accepted) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return;
        HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
        if (hub != null) hub.recordDeliveredToEdge(stack, accepted);
    }

    /** Storage for items the hub has delivered, as read by local pipes. */
    private IItemStorage receivedStorage() {
        return super.itemStorage(null);
    }

    /** The one storage this block entity exposes; see the class contract above. */
    private final IItemStorage externalStorage = new IItemStorage() {
        @Override
        public long insert(IItemKey item, long maxAmount, boolean simulate) {
            if (maxAmount <= 0) return 0;
            ItemStack stack = item.toStack((int) Math.min(maxAmount, Integer.MAX_VALUE));
            long room = Math.min(sendQueue.roomFor(stack), maxAmount);
            if (room <= 0) return 0;
            if (simulate) return room;
            return sendQueue.offer(stack, (int) room);
        }

        @Override
        public long extract(IItemKey item, long maxAmount, boolean simulate) {
            return receivedStorage().extract(item, maxAmount, simulate);
        }

        @Override
        public Iterable<IItemView> contents() {
            // Only real items physically present here. The send queue is not visible: its contents
            // are on their way out, and reporting them as extractable would let a local pipe pull
            // back what it just handed over.
            return receivedStorage().contents();
        }
    };

    // ==================== Tick ====================

    /**
     * Hand queued items to the hub.
     *
     * <p>Delivery is a direct same-thread call: no acknowledgement, no in-flight state. Only what the
     * hub actually accepted is removed from the queue, so the two ends always agree on the total.
     */
    @Override
    protected void serverTickExtra() {
        if (!(level instanceof ServerLevel serverLevel)) return;

        // Restocking runs first so an unusable link cannot also stop the outbound send loop from
        // being reached; both then return early for the same reason.
        tickRestock();

        GatewayPairRegistry.Endpoint partner = counterpart();
        if (partner == null) return;

        // A looped pair would hand the same item back and forth; an ambiguous edge cannot say which
        // network it serves. Either way nothing crosses until the wiring is unambiguous again.
        ServerLevel partnerLevel = IItemStorageTarget.levelOn(serverLevel.getServer(), partner.where());
        if (partnerLevel != null && !RemoteLinkSafety.isSafeToTransfer(
                serverLevel, worldPosition, partnerLevel, partner.where().pos())) {
            return;
        }

        int budget = SEND_PER_TICK;
        while (budget-- > 0) {
            EdgeSendQueue.Entry head = sendQueue.peek();
            if (head == null) break;

            HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
            if (hub == null) break;

            long accepted = hub.acceptFromEdge(head.stack());
            if (accepted <= 0) break; // hub full: hold the queue, retry next tick

            int moved = (int) Math.min(accepted, head.stack().getCount());
            sendQueue.consumeHead(moved);
        }
    }

    // ==================== Phase 5: automatic restocking ====================

    /** The stocking rules for this branch. */
    public com.logistics.pipe.remote.RemoteRestockConfig restock() {
        return restock;
    }

    /**
     * Examine at most one setting every {@link com.logistics.pipe.remote.RemoteRestocker#INTERVAL}
     * ticks, taking them in turn.
     *
     * <p>Round-robin rather than "all settings each tick" keeps the cost flat whatever the table
     * holds. The cursor only decides which setting is looked at; how long a refused setting waits is
     * a deadline in game ticks, so the table size never stretches the retry.
     */
    private void tickRestock() {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (!restock.isEnabled() || restock.size() == 0) return;
        if (serverLevel.getGameTime() % com.logistics.pipe.remote.RemoteRestocker.INTERVAL != 0) return;

        var all = restock.settings();
        restockCursor = Math.floorMod(restockCursor, all.size());
        var setting = all.get(restockCursor);
        restockCursor = (restockCursor + 1) % all.size();

        ItemStack item = setting.item().toStack(1);
        var received = receivedInventory();
        long local = com.logistics.pipe.remote.RemoteRestocker.localStock(received, item);
        long free = com.logistics.pipe.remote.RemoteRestocker.freeSpaceFor(received, item);
        var status = orderStatus(setting.requestId());

        var plan = com.logistics.pipe.remote.RemoteRestocker.plan(
                serverLevel.getGameTime(), setting, local, status, free);
        restock.put(plan.setting());

        switch (plan.action()) {
            case IDLE, IN_FLIGHT -> {}
            case WAITING -> logRestock(serverLevel, setting, plan);
            case UNRESOLVED -> logRestock(serverLevel, setting, plan);
            case ORDERED -> placeRestockOrder(setting, plan, item);
        }
    }

    /** Place the order a plan asked for, recording the id so it is never placed twice. */
    private void placeRestockOrder(com.logistics.pipe.remote.RemoteRestockConfig.Setting setting,
            com.logistics.pipe.remote.RemoteRestocker.Plan plan, ItemStack item) {
        var order = request(com.logistics.pipe.remote.RemoteRestocker.newRequestId(), item,
                (int) Math.min(plan.amount(), Integer.MAX_VALUE));
        if (order == null) return;

        if (order.state() == com.logistics.pipe.remote.RemoteOrder.State.REJECTED) {
            long retryAt = currentTick() + com.logistics.pipe.remote.RemoteRestocker.RETRY;
            restock.retryAt(setting.item(), retryAt);
            com.logistics.LogisticsMod.LOGGER.info(
                    "[Edge gateway @ {}] restock refused ({}); retrying at tick {}",
                    worldPosition, plan.detail(), retryAt);
            return;
        }
        restock.beginOrder(setting.item(), order.requestId());
        com.logistics.LogisticsMod.LOGGER.info(
                "[Edge gateway @ {}] restock ordered {} at tick {} ({}); request {}",
                worldPosition, plan.amount(), currentTick(), plan.detail(), order.requestId());
    }

    private long currentTick() {
        return level == null ? 0L : level.getGameTime();
    }

    /** Log a held or waiting setting once, so a stuck restock is diagnosable from the log. */
    private void logRestock(ServerLevel serverLevel, com.logistics.pipe.remote.RemoteRestockConfig.Setting setting,
            com.logistics.pipe.remote.RemoteRestocker.Plan plan) {
        if (serverLevel.getGameTime() % (com.logistics.pipe.remote.RemoteRestocker.INTERVAL * 6) != 0) return;
        com.logistics.LogisticsMod.LOGGER.info("[Edge gateway @ {}] restock {}: {}",
                worldPosition, plan.action(), plan.detail());
    }

    /**
     * What the hub says about an order, distinguishing "finished" from "cannot tell".
     *
     * <p>A hub that is not loaded, or a pair that is momentarily unresolvable, must not be read as
     * "the order is gone": that would both lose the record of it and free the setting to order the
     * same goods again.
     */
    private com.logistics.pipe.remote.RemoteRestocker.OrderStatus orderStatus(@Nullable UUID requestId) {
        if (requestId == null) return com.logistics.pipe.remote.RemoteRestocker.OrderStatus.NONE;
        if (!(level instanceof ServerLevel serverLevel)) {
            return com.logistics.pipe.remote.RemoteRestocker.OrderStatus.UNKNOWN;
        }
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) {
            return com.logistics.pipe.remote.RemoteRestocker.OrderStatus.UNKNOWN;
        }
        HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
        if (hub == null) return com.logistics.pipe.remote.RemoteRestocker.OrderStatus.UNKNOWN;
        return com.logistics.pipe.remote.RemoteRestocker.statusOf(hub.orderBook().get(requestId));
    }

    /**
     * Drop every restock order record.
     *
     * <p>Only for an explicit operator reset: while the link is merely interrupted the records are
     * kept, because the goods may still be on their way and forgetting them would order a second lot.
     */
    public void forgetRestockOrders() {
        for (var setting : restock.settings()) restock.clearOrder(setting.item());
    }

    // ==================== Persistence ====================

    @Override
    protected void saveLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveLogisticsData(tag, registries);
        CompoundTag sendTag = new CompoundTag();
        sendQueue.save(sendTag, registries);
        tag.put(TAG_SEND, sendTag);
        CompoundTag restockTag = new CompoundTag();
        restock.save(restockTag, registries);
        tag.put(TAG_RESTOCK, restockTag);
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        restock.load(tag.getCompound(TAG_RESTOCK), registries);
        int problems = sendQueue.load(tag.getCompound(TAG_SEND), registries);
        if (problems > 0) {
            com.logistics.LogisticsMod.LOGGER.warn(
                    "[Edge gateway @ {}] {} outgoing stack(s) could not be restored; kept in the save",
                    worldPosition, problems);
            setChanged();
        }
    }

    /** Test and diagnostics hook: what is waiting to leave. */
    @Nullable
    public ItemStack peekOutgoing() {
        EdgeSendQueue.Entry head = sendQueue.peek();
        return head == null ? null : head.stack();
    }

    // ==================== Phase 4: ordering from the centre ====================

    /**
     * Ask the paired hub for {@code amount} of {@code item}.
     *
     * <p>The public ordering surface. A caller (a command today, a Remote Supplier in Phase 5) only
     * needs an item, an amount and a request id; everything about feasibility, ordering and delivery
     * stays on the hub, which owns the central network.
     *
     * <p>Passing the same {@code requestId} again never places a second order — the hub returns the
     * existing one. Generating a fresh id is how a caller says "this is a new request", even if it is
     * for the same item and amount as the last one.
     *
     * @return the hub's view of the order, or {@code null} when there is no hub to ask
     */
    @Nullable
    public com.logistics.pipe.remote.RemoteOrder request(UUID requestId, ItemStack item, long amount) {
        if (item.isEmpty() || amount <= 0) return null;
        if (!(level instanceof ServerLevel serverLevel)) return null;

        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return null;

        HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
        if (hub == null) return null;

        return hub.requestFromEdge(requestId, item, amount);
    }

    /**
     * What the hub can currently supply, for the edge's stock search.
     *
     * <p>Display only: it is a view of another network's live state, and the hub re-decides every
     * order regardless of what this said.
     */
    @Nullable
    public com.logistics.pipe.remote.RemoteStockLookup stockLookup() {
        if (!(level instanceof ServerLevel serverLevel)) return null;
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return null;

        HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
        return hub == null ? null : hub.stockLookup();
    }

    // ==================== Lifecycle hooks ====================

    @Override
    protected List<ItemStack> drainRoleStores() {
        List<ItemStack> out = new ArrayList<>();
        for (EdgeSendQueue.Entry entry : sendQueue.drainAll()) {
            out.add(entry.stack().copy());
        }
        return out;
    }

    @Override
    protected long roleHeldTotal() {
        return sendQueue.totalItems();
    }

    /**
     * A pair change would leave queued produce with no destination, so it is refused while anything
     * is waiting — the same rule the transport buffer applies to its own cargo.
     */
    @Override
    protected @Nullable String pairChangeBlocker() {
        String buffered = super.pairChangeBlocker();
        if (buffered != null) return buffered;
        long queued = sendQueue.totalItems();
        if (queued > 0) {
            return queued + " item(s) still queued to be sent to the hub";
        }
        return null;
    }
}

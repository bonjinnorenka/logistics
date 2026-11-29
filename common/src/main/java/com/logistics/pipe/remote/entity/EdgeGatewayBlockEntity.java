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
            // The goods are here now, so they are local stock — the pending figure falls by the
            // same amount, which is what stops the shortfall being ordered a second time.
            restock.recordArrival(ItemStorageLookup.of(stack), accepted);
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
     * holds, and stops a large table from ordering everything at once.
     */
    private void tickRestock() {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (!restock.isEnabled() || restock.size() == 0) return;
        if (serverLevel.getGameTime() % com.logistics.pipe.remote.RemoteRestocker.INTERVAL != 0) return;

        var all = restock.settings();
        restockCursor = Math.floorMod(restockCursor, all.size());
        var setting = all.get(restockCursor);
        restockCursor = (restockCursor + 1) % all.size();

        // Countdown first: a setting waiting out a refusal is skipped this round.
        if (setting.isWaiting()) {
            restock.put(setting.tickCooldown());
            return;
        }

        ItemStack item = setting.item().toStack(1);
        long local = com.logistics.pipe.remote.RemoteRestocker.localStock(receivedInventory(), item);

        // A pending figure only falls when goods actually land here. If the branch stays full for
        // long enough that the order is cancelled, nothing is left to deliver and the figure would
        // never clear — the stock would never be requested again. Confirm the order is still live
        // before trusting it.
        if (setting.requestId() != null && !orderStillLive(setting.requestId())) {
            var itemKey = setting.item();
            restock.put(setting.withRequest(null));
            setting = restock.settings().stream()
                    .filter(s -> s.item().equals(itemKey)).findFirst().orElse(setting);
        }

        long needed = setting.stillNeeded(local);
        if (needed <= 0) return;

        // A batch larger than the shortfall would over-stock the branch.
        int amount = (int) Math.min(needed, Integer.MAX_VALUE);
        var order = request(com.logistics.pipe.remote.RemoteRestocker.newRequestId(), item, amount);

        if (order == null) {
            // No hub to ask, or the link is not safe. Nothing is ordered and nothing is scheduled:
            // the next interval simply tries again, so a restored connection resumes on its own.
            return;
        }
        if (order.state() == com.logistics.pipe.remote.RemoteOrder.State.REJECTED) {
            // The centre cannot supply it yet. Wait a while instead of asking every interval.
            restock.put(setting.withCooldown(com.logistics.pipe.remote.RemoteRestocker.RETRY));
            return;
        }

        // Record incrementally: goods can already have arrived by now, and assign-and-overwrite would
        // resurrect a pending figure that no later arrival is left to clear.
        restock.addPending(setting.item(), amount, order.requestId());
    }

    /** Whether the hub still considers this request open. */
    private boolean orderStillLive(UUID requestId) {
        if (!(level instanceof ServerLevel serverLevel)) return false;
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return false;
        HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
        if (hub == null) return false;
        var order = hub.orderBook().get(requestId);
        return order != null && order.isOpen();
    }

    /** Forget in-flight restock orders, e.g. after the link was interrupted. */
    public void forgetRestockOrders() {
        restock.forgetPendingOrders();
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

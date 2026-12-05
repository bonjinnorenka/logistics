package com.logistics.pipe.remote.entity;

import com.logistics.pipe.remote.EdgeSendQueue;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.RemoteLinkSafety;
import com.logistics.pipe.remote.NetworkInjection;
import com.logistics.pipe.remote.RemoteForwardQueue;
import com.logistics.core.lib.items.ItemInventoryComponent;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.network.NetworkDispatchHandler;
import com.logistics.core.lib.network.NetworkSinkHandler;
import com.logistics.core.lib.network.ProviderCanFulfill;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.core.lib.network.IngredientChecker;
import com.logistics.core.lib.storage.ContainerItemStorage;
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
import java.util.Map;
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
public class EdgeGatewayBlockEntity extends AbstractGatewayBlockEntity implements NetworkDispatchHandler, NetworkSinkHandler {

    private static final String TAG_SEND = "send";

    /** How many stacks may leave for the hub per tick. */
    private static final int SEND_PER_TICK = 4;

    private static final String TAG_RESTOCK = "restock";
    private static final String TAG_FORWARD = "forward";
    private static final String TAG_FORWARD_STOCK = "forwardStock";
    private static final String TAG_INFLIGHT = "inflightForward";

    /** Remote supply sorts after local real stock (1) and local crafters (5). */
    private static final int PROXY_PROVIDER_PRIORITY = 9;
    private static final int PROXY_PUBLISH_INTERVAL = 10;
    private static final int FORWARD_SLOTS = 9;

    private final EdgeSendQueue sendQueue = new EdgeSendQueue();
    private final RemoteForwardQueue forwardQueue = new RemoteForwardQueue();
    /** Goods currently trusted to the branch network, keyed by their original delivery id. */
    private record InflightForward(IItemKey item, long amount, BlockPos requester) {}

    private final Map<UUID, InflightForward> inflightForwardRequests = new java.util.LinkedHashMap<>();
    /** True after loading persisted forwarding state that the fresh network has not yet reclaimed. */
    private boolean forwardRestorePending;
    private final ItemInventoryComponent forwardSlots = new ItemInventoryComponent(FORWARD_SLOTS, this::setChanged);
    private final ContainerItemStorage forwardStorage = new ContainerItemStorage(forwardSlots);
    @Nullable
    private ILogisticsNetwork proxySupplyNetwork;
    @Nullable
    private ILogisticsNetwork fallbackSinkNetwork;
    @Nullable
    private BlockPos fallbackSinkPipePos;
    private final com.logistics.pipe.remote.RemoteRestockConfig restock =
            new com.logistics.pipe.remote.RemoteRestockConfig();

    /** Round-robin cursor so one setting is examined per interval, not all of them. */
    private int restockCursor;

    public EdgeGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
        sendQueue.onChange(this::setChanged);
        restock.onChange(this::setChanged);
        forwardQueue.onChange(this::setChanged);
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
        if (stack.isEmpty()) return 0;
        IItemKey key = ItemStorageLookup.of(stack);

        // Goods promised to the edge network bypass the public received inventory. They are held in
        // a non-extractable forwarding store until they can be injected with their original target.
        long owed = forwardQueue.outstandingFor(key);
        long alreadyHeld = forwardStockOf(key);
        long mayUseForPromise = Math.max(0L, owed - alreadyHeld);
        long accepted = 0;
        boolean remainderBelongsToPromise = false;
        if (mayUseForPromise > 0) {
            long wanted = Math.min(stack.getCount(), mayUseForPromise);
            long forwarded = forwardStorage.insert(key, wanted, false);
            if (forwarded > 0) forwardQueue.recordArrived(key, forwarded);
            accepted += forwarded;
            // If the forwarding store could not take everything currently owed, the remainder is
            // still promised cargo and must stay in the transport buffer. Putting it in the public
            // received slots would strand the network order it belongs to.
            remainderBelongsToPromise = accepted < wanted;
        }
        if (!remainderBelongsToPromise && accepted < stack.getCount()) {
            ItemStack remainder = stack.copyWithCount(stack.getCount() - (int) accepted);
            accepted += super.acceptInbound(remainder);
        }
        if (accepted > 0) {
            // The hub's cross-link order is complete when the edge physically accepts the goods.
            // The edge network's own order remains open until final delivery to its requester.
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
        tickFallbackSink(serverLevel);
        tickProxySupply(serverLevel);
        restoreForwardOrdersIfNeeded(serverLevel);
        var adjacentPipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        ILogisticsNetwork edgeNetwork = adjacentPipe == null ? null : adjacentPipe.getNetwork();
        if (edgeNetwork != null && !forwardRestorePending) {
            reconcileInflightForward(edgeNetwork);
        }
        if (serverLevel.getGameTime() % PROXY_PUBLISH_INTERVAL == 0) {
            pruneInactiveForwardPromises(serverLevel);
        }
        drainForwardSlots(serverLevel);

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
            case WAITING, UNRESOLVED, NEEDS_ATTENTION -> logRestock(serverLevel, setting, plan);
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
    /** The hub's order register, or {@code null} when it is not reachable. Display only. */
    @Nullable
    public com.logistics.pipe.remote.RemoteOrderBook partnerOrderBook() {
        if (!(level instanceof ServerLevel serverLevel)) return null;
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return null;
        HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
        return hub == null ? null : hub.orderBook();
    }

    public com.logistics.pipe.remote.RemoteRestocker.OrderStatus orderStatus(@Nullable UUID requestId) {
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
        CompoundTag forwardTag = new CompoundTag();
        forwardQueue.save(forwardTag, registries);
        tag.put(TAG_FORWARD, forwardTag);
        forwardSlots.writeNbt(tag, TAG_FORWARD_STOCK, registries);
        net.minecraft.nbt.ListTag inflight = new net.minecraft.nbt.ListTag();
        for (Map.Entry<UUID, InflightForward> entry : inflightForwardRequests.entrySet()) {
            CompoundTag row = new CompoundTag();
            row.putString("order", entry.getKey().toString());
            row.putLong("amount", entry.getValue().amount());
            row.putLong("requester", entry.getValue().requester().asLong());
            ItemStack.CODEC.encodeStart(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE),
                    entry.getValue().item().toStack(1)).result().ifPresent(encoded -> row.put("item", encoded));
            inflight.add(row);
        }
        tag.put(TAG_INFLIGHT, inflight);
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        restock.load(tag.getCompound(TAG_RESTOCK), registries);
        forwardSlots.readNbt(tag, TAG_FORWARD_STOCK, registries);
        inflightForwardRequests.clear();
        for (int i = 0; i < tag.getList(TAG_INFLIGHT, CompoundTag.TAG_COMPOUND).size(); i++) {
            CompoundTag row = tag.getList(TAG_INFLIGHT, CompoundTag.TAG_COMPOUND).getCompound(i);
            try {
                ItemStack item = ItemStack.CODEC.parse(
                        registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), row.get("item"))
                        .result().orElse(ItemStack.EMPTY);
                if (!item.isEmpty()) {
                    inflightForwardRequests.put(UUID.fromString(row.getString("order")),
                            new InflightForward(ItemStorageLookup.of(item), row.getLong("amount"),
                                    BlockPos.of(row.getLong("requester"))));
                }
            } catch (IllegalArgumentException ignored) {
                // A corrupt row must not discard the rest of the save; it only affects failure recovery.
            }
        }
        int forwardProblems = forwardQueue.load(tag.getCompound(TAG_FORWARD), registries);
        forwardRestorePending = !forwardQueue.isEmpty() || !inflightForwardRequests.isEmpty();
        int problems = sendQueue.load(tag.getCompound(TAG_SEND), registries) + forwardProblems;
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

    // ==================== Transparent fallback sink ====================

    /**
     * Whether locally produced cargo may use this edge as the sink of last resort.
     *
     * <p>The edge accepts every item type, but only while the paired hub is reachable and the link
     * is not a loop. Capacity is checked separately so a full send queue applies backpressure rather
     * than pretending to be a valid destination.
     */
    @Override
    public boolean acceptsNetworkSink(BlockPos pipePos, ItemStack stack) {
        if (stack.isEmpty() || !(level instanceof ServerLevel serverLevel)) return false;
        return linkedSafeHub(serverLevel) != null;
    }

    @Override
    public boolean hasRoomForNetworkSink(BlockPos pipePos, ItemStack stack) {
        if (!acceptsNetworkSink(pipePos, stack)) return false;
        return externalStorage.insert(ItemStorageLookup.of(stack), stack.getCount(), true) >= stack.getCount();
    }

    /**
     * Take refused remote-order cargo back into the forwarding store without completing or replacing
     * its branch-network delivery. The original delivery id remains the network's in-flight id; the
     * edge is merely holding the physical goods until they can be injected at the requester again.
     */
    @Override
    public long insertNetworkSinkTraveling(BlockPos pipePos, TravelingItem item) {
        if (!item.isRemoteOrderDelivery() || item.getDeliveryId() == null) return -1;
        InflightForward inflight = inflightForwardRequests.get(item.getDeliveryId());
        if (inflight == null) return 0;

        IItemKey key = ItemStorageLookup.of(item.getStack());
        long inserted = forwardStorage.insert(key, item.getStack().getCount(), false);
        if (inserted <= 0) return 0;
        forwardQueue.add(item.getDeliveryId(), key, inserted, inflight.requester());
        forwardQueue.recordArrived(key, inserted);
        decreaseInflightForward(item.getDeliveryId(), inserted);
        markDirtyAndSync();
        return inserted;
    }

    /** Keep the adjacent pipe registered as the network endpoint for this non-pipe fallback sink. */
    private void tickFallbackSink(ServerLevel serverLevel) {
        if (serverLevel.getGameTime() % PROXY_PUBLISH_INTERVAL != 0) return;
        var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        ILogisticsNetwork network = pipe == null ? null : pipe.getNetwork();
        boolean connected = network != null
                && com.logistics.pipe.remote.GatewayNetworkResolver.resolve(serverLevel, worldPosition).isConnected();
        if (!connected) {
            clearFallbackSink(serverLevel);
            return;
        }

        network.registerFallbackSink(pipe.getBlockPos());
        fallbackSinkNetwork = network;
        fallbackSinkPipePos = pipe.getBlockPos();
    }

    private void clearFallbackSink(ServerLevel serverLevel) {
        if (fallbackSinkNetwork != null && fallbackSinkPipePos != null) {
            fallbackSinkNetwork.unregisterFallbackSink(fallbackSinkPipePos);
        }
        fallbackSinkNetwork = null;
        fallbackSinkPipePos = null;
    }

    @Override
    public void setRemoved() {
        if (level instanceof ServerLevel serverLevel) {
            clearFallbackSink(serverLevel);
            clearProxySupply(serverLevel);
        }
        super.setRemoved();
    }

    // ==================== Transparent proxy provider ====================

    /**
     * Accept a dispatch that the edge network directed at this gateway's advertised remote supply.
     *
     * <p>The edge network treats the returned amount as an asynchronous provider promise. The goods
     * are therefore not complete when they reach this block: they are complete only when a targeted
     * {@code TravelingItem} carrying {@code deliveryId} physically reaches {@code requester}.
     */
    @Override
    public long onNetworkDispatch(BlockPos requester, IItemKey item, long amount, UUID deliveryId) {
        if (amount <= 0 || item == null || deliveryId == null) return 0;
        if (!(level instanceof ServerLevel serverLevel)) return 0;
        HubGatewayBlockEntity hub = linkedSafeHub(serverLevel);
        if (hub == null) return 0;

        pruneInactiveForwardPromises(serverLevel);

        // Physical goods left from a promise the local network forgot across a restart can satisfy
        // the replacement order instead of being duplicated by a fresh central order.
        long unassigned = Math.max(0L, forwardStockOf(item) - forwardQueue.arrivedFor(item));
        long reusable = Math.min(amount, unassigned);

        // Cargo whose original delivery was abandoned after it had already crossed the link ends up
        // in the public received slots. It is still central-supplied stock physically present at this
        // edge, so a replacement order for the same item must reuse it before asking the centre for
        // another copy. Move only what the forwarding store can hold; anything that does not fit goes
        // straight back to the received inventory.
        if (reusable < amount) {
            long wanted = amount - reusable;
            long extracted = receivedStorage().extract(item, wanted, false);
            if (extracted > 0) {
                long moved = forwardStorage.insert(item, extracted, false);
                long putBack = extracted - moved;
                if (putBack > 0) receivedStorage().insert(item, putBack, false);
                reusable += moved;
            }
        }

        long toOrder = amount - reusable;
        if (toOrder > 0) {
            UUID hubRequestId = UUID.randomUUID();
            var order = hub.requestFromEdge(hubRequestId, item.toStack(1), toOrder);
            if (order == null || order.state() == com.logistics.pipe.remote.RemoteOrder.State.REJECTED) {
                return 0;
            }
        }

        forwardQueue.add(deliveryId, item, amount, requester);
        if (reusable > 0) forwardQueue.recordArrived(item, reusable);
        markDirtyAndSync();
        return amount;
    }

    /** Publish the paired hub's live supply into the edge-side network, if exactly one is attached. */
    private void tickProxySupply(ServerLevel serverLevel) {
        if (serverLevel.getGameTime() % PROXY_PUBLISH_INTERVAL != 0) return;

        var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        ILogisticsNetwork network = pipe == null ? null : pipe.getNetwork();
        HubGatewayBlockEntity hub = linkedSafeHub(serverLevel);
        if (network == null || hub == null
                || com.logistics.pipe.remote.GatewayNetworkResolver.resolve(serverLevel, worldPosition).status()
                        != com.logistics.pipe.remote.GatewayNetworkResolver.Status.CONNECTED) {
            clearProxySupply(serverLevel);
            return;
        }

        var lookup = hub.stockLookup();
        if (!lookup.isAvailable()) {
            clearProxySupply(serverLevel);
            return;
        }

        Map<IItemKey, com.logistics.core.lib.network.SupplyCapability> supply = new java.util.HashMap<>();

        // Inbound goods already physically at the edge are real local supply. This includes cargo
        // whose original targeted delivery was abandoned after crossing the link; advertising it lets
        // the replacement order reuse the copy that exists instead of ordering a duplicate centre copy.
        Map<IItemKey, Long> localStock = new java.util.HashMap<>();
        var received = receivedInventory();
        for (int slot = 0; slot < received.getContainerSize(); slot++) {
            ItemStack stack = received.getItem(slot);
            if (!stack.isEmpty()) localStock.merge(ItemStorageLookup.of(stack), (long) stack.getCount(), Long::sum);
        }
        Map<IItemKey, Long> forwardHeld = new java.util.HashMap<>();
        for (int slot = 0; slot < forwardSlots.getContainerSize(); slot++) {
            ItemStack stack = forwardSlots.getItem(slot);
            if (!stack.isEmpty()) forwardHeld.merge(ItemStorageLookup.of(stack), (long) stack.getCount(), Long::sum);
        }
        forwardHeld.forEach((key, held) -> {
            long unassignedHeld = Math.max(0L, held - forwardQueue.arrivedFor(key));
            if (unassignedHeld > 0) localStock.merge(key, unassignedHeld, Long::sum);
        });
        localStock.forEach((key, count) -> supply.put(key,
                new com.logistics.core.lib.network.SupplyCapability(count, false)));

        lookup.capabilitySnapshot().forEach((key, capability) -> {
            // Goods already owed to this hub are not free central stock. Subtracting them is what
            // prevents two branch-side networks from interpreting the same central stack as unreserved.
            var centralPipe = NetworkInjection.adjacentPipe(serverLevel, hub.getBlockPos());
            ILogisticsNetwork centralNetwork = centralPipe == null ? null : centralPipe.getNetwork();
            long centralObligation = centralNetwork == null
                    ? 0 : centralNetwork.getUndispatchedOrderAmount(key.toStack(1));
            long free = Math.max(0L, capability.stock() - centralObligation);
            if (free > 0 || capability.craftable()) {
                supply.merge(key, new com.logistics.core.lib.network.SupplyCapability(
                        free, capability.craftable()),
                        (local, central) -> new com.logistics.core.lib.network.SupplyCapability(
                                local.stock() + central.stock(), local.craftable() || central.craftable()));
            }
        });

        network.registerSupplyCapabilities(worldPosition, supply, PROXY_PROVIDER_PRIORITY);
        network.registerProviderCheck(worldPosition, new ProviderCanFulfill() {
            @Override
            public List<IItemKey> getMissing(long amount, IngredientChecker checker) {
                // Multi-item providers need the item-aware overload below. This legacy overload has
                // no way to name the output, and the network always uses the item-aware path.
                return List.of();
            }

            @Override
            public List<IItemKey> getMissingFor(IItemKey item, long amount, IngredientChecker checker) {
                HubGatewayBlockEntity liveHub = linkedSafeHub(serverLevel);
                if (liveHub == null) return List.of(item);
                var stock = liveHub.stockLookup();
                return stock.isAvailable()
                        ? stock.missingIngredients(item.toStack(1), amount)
                        : List.of(item);
            }
        });
        proxySupplyNetwork = network;
    }

    private void clearProxySupply(ServerLevel serverLevel) {
        var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        ILogisticsNetwork current = pipe == null ? null : pipe.getNetwork();
        if (current != null) {
            current.registerSupply(worldPosition, Map.of(), PROXY_PROVIDER_PRIORITY);
            current.unregisterProviderCheck(worldPosition);
        }
        if (proxySupplyNetwork != null && proxySupplyNetwork != current) {
            proxySupplyNetwork.registerSupply(worldPosition, Map.of(), PROXY_PROVIDER_PRIORITY);
            proxySupplyNetwork.unregisterProviderCheck(worldPosition);
        }
        proxySupplyNetwork = null;
    }

    /** Goods from one branch order currently trusted to pipes by this edge, for diagnostics. */
    public long inflightForwardAmount(UUID orderId) {
        InflightForward inflight = inflightForwardRequests.get(orderId);
        return inflight == null ? 0L : inflight.amount();
    }

    /** Diagnostic view of one forwarding promise, keyed by the branch network's order id. */
    @Nullable
    public com.logistics.pipe.remote.RemoteForwardQueue.Entry forwardEntry(UUID orderId) {
        for (var entry : forwardQueue.entries()) {
            if (entry.orderId().equals(orderId)) return entry;
        }
        return null;
    }

    /** The paired hub, only while the live link is allowed to move goods. */
    @Nullable
    private HubGatewayBlockEntity linkedSafeHub(ServerLevel serverLevel) {
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return null;
        ServerLevel hubLevel = IItemStorageTarget.levelOn(serverLevel.getServer(), partner.where());
        if (hubLevel == null || !RemoteLinkSafety.isSafeToTransfer(
                serverLevel, worldPosition, hubLevel, partner.where().pos())) {
            return null;
        }
        return IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
    }

    /** Physical forwarding-store quantity of one item, exposed read-only for diagnostics. */
    public long forwardStock(ItemStack stack) {
        return forwardStockOf(ItemStorageLookup.of(stack));
    }

    /** How many of {@code key} are physically waiting at the edge for targeted injection. */
    private long forwardStockOf(IItemKey key) {
        long total = 0;
        for (int slot = 0; slot < forwardSlots.getContainerSize(); slot++) {
            ItemStack stack = forwardSlots.getItem(slot);
            if (!stack.isEmpty() && ItemStorageLookup.of(stack).equals(key)) total += stack.getCount();
        }
        return total;
    }

    /** Drop bookkeeping for promises the edge network no longer tracks; their goods become reusable. */
    private void pruneInactiveForwardPromises(ServerLevel serverLevel) {
        if (forwardRestorePending) return;
        var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        ILogisticsNetwork network = pipe == null ? null : pipe.getNetwork();
        if (network == null) return;
        for (RemoteForwardQueue.Entry entry : forwardQueue.entries()) {
            if (!network.isOrderActive(entry.orderId())) {
                forwardQueue.remove(entry.orderId());
            }
        }
        inflightForwardRequests.keySet().removeIf(id -> !network.isOrderActive(id));
    }

    private void addInflightForward(UUID orderId, IItemKey item, long amount, BlockPos requester) {
        if (amount <= 0) return;
        inflightForwardRequests.merge(orderId, new InflightForward(item, amount, requester),
                (existing, added) -> {
                    if (!existing.item().equals(item) || !existing.requester().equals(requester)) {
                        throw new IllegalStateException("edge delivery id reused for a different in-flight delivery");
                    }
                    return new InflightForward(item, existing.amount() + amount, requester);
                });
    }

    private void decreaseInflightForward(UUID orderId, long amount) {
        InflightForward old = inflightForwardRequests.get(orderId);
        if (old == null || amount <= 0) return;
        long left = old.amount() - amount;
        if (left <= 0) inflightForwardRequests.remove(orderId);
        else inflightForwardRequests.put(orderId, new InflightForward(old.item(), left, old.requester()));
    }

    /**
     * Keep the persisted shadow of goods inside the branch network aligned with the network's own
     * in-transit accounting. In particular a partial final delivery shrinks the network order without
     * notifying the gateway directly; the remainder is the total network debt minus the part still
     * held behind forwarding promises.
     */
    private void reconcileInflightForward(ILogisticsNetwork network) {
        for (UUID orderId : new ArrayList<>(inflightForwardRequests.keySet())) {
            InflightForward inflight = inflightForwardRequests.get(orderId);
            if (!network.isOrderActive(orderId)) {
                inflightForwardRequests.remove(orderId);
                continue;
            }
            long expected = Math.max(0L,
                    network.getInTransitAmount(orderId) - forwardQueue.remainingFor(orderId));
            if (expected <= 0) {
                inflightForwardRequests.remove(orderId);
            } else if (inflight.amount() != expected) {
                inflightForwardRequests.put(orderId,
                        new InflightForward(inflight.item(), expected, inflight.requester()));
            }
        }
    }

    /**
     * Reclaim persisted forwarding debt after a server restart recreated the branch network with an
     * empty order book. The amount is restored directly as in-flight under its original delivery id:
     * putting it back into the order queue would source a second copy of cargo that already exists.
     */
    private void restoreForwardOrdersIfNeeded(ServerLevel serverLevel) {
        if (!forwardRestorePending) return;
        var pipe = NetworkInjection.adjacentPipe(serverLevel, worldPosition);
        ILogisticsNetwork network = pipe == null ? null : pipe.getNetwork();
        if (network == null) return;

        Map<UUID, InflightForward> restore = new java.util.LinkedHashMap<>();
        for (RemoteForwardQueue.Entry entry : forwardQueue.entries()) {
            restore.put(entry.orderId(), new InflightForward(entry.item(), 0, entry.requester()));
        }
        for (Map.Entry<UUID, InflightForward> entry : inflightForwardRequests.entrySet()) {
            restore.merge(entry.getKey(), entry.getValue(), (fromQueue, inflight) ->
                    new InflightForward(inflight.item(), inflight.amount(), inflight.requester()));
        }

        for (Map.Entry<UUID, InflightForward> entry : restore.entrySet()) {
            UUID orderId = entry.getKey();
            InflightForward inflight = entry.getValue();
            long amount = forwardQueue.remainingFor(orderId) + inflight.amount();
            if (amount <= 0 || network.isOrderActive(orderId)) continue;
            network.restoreInTransitOrder(orderId, inflight.item(), amount, inflight.requester(),
                    worldPosition, com.logistics.core.lib.network.FulfillmentMode.PARTIAL);
        }
        forwardRestorePending = false;
        markDirtyAndSync();
    }

    /** Move goods held for network promises into the edge network as targeted deliveries. */
    private void drainForwardSlots(ServerLevel serverLevel) {
        for (int slot = 0; slot < forwardSlots.getContainerSize(); slot++) {
            ItemStack stack = forwardSlots.getItem(slot);
            if (stack.isEmpty()) continue;
            IItemKey key = ItemStorageLookup.of(stack);
            RemoteForwardQueue.Entry promise = forwardQueue.firstFor(key);
            if (promise == null) {
                // The edge order vanished while the goods were crossing. Keep them recoverable in the
                // ordinary received slots rather than exporting them back to the centre.
                long moved = receivedStorageForForward().insert(key, stack.getCount(), false);
                if (moved > 0) stack.shrink((int) moved);
                continue;
            }

            int amount = (int) Math.min(stack.getCount(), promise.remaining());
            ItemStack targeted = stack.copyWithCount(amount);
            NetworkInjection.Result result = NetworkInjection.injectTargeted(
                    serverLevel, worldPosition, targeted, promise.requester(), promise.orderId());
            if (!result.isSuccess()) continue;
            addInflightForward(promise.orderId(), key, result.injected(), promise.requester());
            forwardQueue.consume(promise.orderId(), result.injected());
            stack.shrink(result.injected());
            markDirtyAndSync();
        }
    }

    private IItemStorage receivedStorageForForward() {
        return super.itemStorage(null);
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

    // ==================== Screen actions ====================

    /** Minimum ticks between two manual orders, so a held button cannot flood the hub. */
    public static final int MANUAL_ORDER_COOLDOWN = 5;

    /** The largest amount a screen may ask for in one manual order. */
    public static final int MAX_MANUAL_ORDER = 4096;

    private long lastManualOrderTick = Long.MIN_VALUE / 2;

    /**
     * Place one order on a player's behalf.
     *
     * <p>Every check happens here rather than in the packet: the screen only says what was clicked.
     * The amount is clamped, an unlinked or unloaded hub refuses, and two orders within
     * {@link #MANUAL_ORDER_COOLDOWN} ticks are treated as one button being held down.
     */
    public ActionResult placeManualOrder(ItemStack item, long amount) {
        if (item.isEmpty()) return ActionResult.failure("gui.logistics.gateway.reason.empty_item");
        long clamped = Math.max(1, Math.min(MAX_MANUAL_ORDER, amount));

        long now = currentTick();
        if (now - lastManualOrderTick < MANUAL_ORDER_COOLDOWN) {
            return ActionResult.failure("gui.logistics.gateway.reason.too_soon");
        }

        var order = request(com.logistics.pipe.remote.RemoteRestocker.newRequestId(), item, clamped);
        if (order == null) {
            return ActionResult.failure(hasPartner() ? "gui.logistics.gateway.reason.hub_unreachable"
                    : "gui.logistics.gateway.reason.no_pair");
        }

        lastManualOrderTick = now;
        return switch (order.state()) {
            case REJECTED -> ActionResult.failure("gui.logistics.gateway.reason.rejected");
            default -> ActionResult.of("gui.logistics.gateway.result.order_placed", clamped);
        };
    }

    /** Whether a partner is registered, regardless of whether it can be reached right now. */
    private boolean hasPartner() {
        return counterpart() != null;
    }

    /** Set a restock target from the screen; the table decides what it will accept. */
    public ActionResult setRestockTarget(ItemStack item, long target) {
        if (item.isEmpty()) return ActionResult.failure("gui.logistics.gateway.reason.empty_item");
        if (target <= 0) return ActionResult.failure("gui.logistics.gateway.reason.invalid_amount");
        if (!restock.setTarget(item, target)) {
            return ActionResult.failure("gui.logistics.gateway.reason.restock_full");
        }
        var setting = restock.find(com.logistics.core.lib.storage.ItemStorageLookup.of(item));
        return ActionResult.of("gui.logistics.gateway.result.restock_set",
                setting == null ? target : setting.effectiveTarget());
    }

    /** Remove one restock rule, refusing while its order is still open. */
    public ActionResult removeRestockTarget(ItemStack item) {
        if (item.isEmpty()) return ActionResult.failure("gui.logistics.gateway.reason.empty_item");
        return switch (restock.remove(item)) {
            case REMOVED -> ActionResult.ok("gui.logistics.gateway.result.restock_removed");
            case ABSENT -> ActionResult.failure("gui.logistics.gateway.reason.restock_absent");
            case ORDER_IN_FLIGHT -> ActionResult.failure("gui.logistics.gateway.reason.order_in_flight");
        };
    }

    /** Turn automatic restocking on or off for the whole gateway. */
    public ActionResult toggleRestock() {
        restock.setEnabled(!restock.isEnabled());
        return ActionResult.ok(restock.isEnabled()
                ? "gui.logistics.gateway.result.restock_enabled"
                : "gui.logistics.gateway.result.restock_disabled");
    }

    /**
     * Clear the order a rule is stuck on, on a player's explicit instruction.
     *
     * <p>Only reached from the screen, and only for a state the edge cannot resolve alone: an
     * unknown or cancelled order may or may not have delivered, so the decision has to be a person's.
     * An order that is still open is refused — it is not stuck, it is working.
     */
    public ActionResult resolveRestockOrder(com.logistics.core.lib.storage.IItemKey key) {
        var setting = restock.find(key);
        if (setting == null) return ActionResult.failure("gui.logistics.gateway.reason.restock_absent");

        var status = orderStatus(setting.requestId());
        if (status == com.logistics.pipe.remote.RemoteRestocker.OrderStatus.ACTIVE) {
            return ActionResult.failure("gui.logistics.gateway.reason.order_still_active");
        }
        if (setting.requestId() == null) {
            restock.retryAt(key, 0);
            return ActionResult.ok("gui.logistics.gateway.result.order_cleared");
        }
        restock.clearOrder(key);
        restock.retryAt(key, 0);
        return ActionResult.ok("gui.logistics.gateway.result.order_cleared");
    }

    /**
     * Move as much of the received stock into {@code player}'s inventory as actually fits.
     *
     * <h2>Why the count is measured, not assumed</h2>
     * {@code Inventory.add} takes a stack, keeps what it could place and leaves the remainder in the
     * stack it was given; its boolean answer only says "everything fit". Trusting that boolean splits
     * the difference the wrong way: on a partial insert the goods left over were being dropped on the
     * ground <em>and</em> removed from the edge, so the same items existed twice, and on a full
     * inventory they were dropped and counted as collected. Measuring the stack before and after is
     * the only reading that keeps the total honest.
     *
     * <p>Nothing is dropped: whatever does not fit stays in the edge and can be collected later.
     */
    public ActionResult collectReceived(net.minecraft.world.entity.player.Player player) {
        long moved = 0;
        var store = receivedInventory();
        for (int slot = 0; slot < store.getContainerSize(); slot++) {
            ItemStack stack = store.getItem(slot);
            if (stack.isEmpty()) continue;

            int before = stack.getCount();
            // add() consumes the copy it was given: what it could not take is the leftover.
            ItemStack attempt = stack.copy();
            player.getInventory().add(attempt);
            int inserted = before - attempt.getCount();
            if (inserted <= 0) continue; // full inventory: the goods stay at the edge

            moved += inserted;
            if (inserted == before) {
                store.setItem(slot, ItemStack.EMPTY);
            } else {
                store.setItem(slot, stack.copyWithCount(before - inserted));
            }
        }
        if (moved > 0) {
            setChanged();
            markDirtyAndSync();
        }
        return moved == 0
                ? ActionResult.failure("gui.logistics.gateway.reason.nothing_to_collect")
                : ActionResult.of("gui.logistics.gateway.result.collected", moved);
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
        for (int slot = 0; slot < forwardSlots.getContainerSize(); slot++) {
            ItemStack stack = forwardSlots.getItem(slot);
            if (stack.isEmpty()) continue;
            out.add(stack.copy());
            forwardSlots.setItem(slot, ItemStack.EMPTY);
        }
        return out;
    }

    @Override
    protected long roleHeldTotal() {
        long total = sendQueue.totalItems();
        for (int slot = 0; slot < forwardSlots.getContainerSize(); slot++) {
            total += forwardSlots.getItem(slot).getCount();
        }
        return total;
    }

    /**
     * A pair change would leave queued produce with no destination, so it is refused while anything
     * is waiting — the same rule the transport buffer applies to its own cargo.
     */
    @Override
    protected @Nullable String pairChangeBlockerKey() {
        String buffered = super.pairChangeBlockerKey();
        if (buffered != null) return buffered;
        if (sendQueue.totalItems() > 0) return "gui.logistics.gateway.reason.queued_cargo";
        // The hub's book is the record of what is still owed here. Changing this end's id while an
        // order is open would leave those goods addressed to a branch that no longer claims them.
        if (partnerHubHasOrders()) return "gui.logistics.gateway.reason.orders_in_flight";
        return null;
    }

    @Override
    protected @Nullable String pairChangeBlocker() {
        String buffered = super.pairChangeBlocker();
        if (buffered != null) return buffered;
        long queued = sendQueue.totalItems();
        if (queued > 0) {
            return queued + " item(s) still queued to be sent to the hub";
        }
        if (partnerHubHasOrders()) {
            return "the hub still holds orders for this branch";
        }
        return null;
    }

    /** Whether the paired hub still has an order it has not finished delivering here. */
    private boolean partnerHubHasOrders() {
        var partner = counterpart();
        if (partner == null || partner.role() != GatewayRole.HUB) return false;
        var serverLevel = IItemStorageTarget.levelOn(level == null ? null : level.getServer(), partner.where());
        if (serverLevel == null) return false;
        return serverLevel.getBlockEntity(partner.where().pos())
                instanceof HubGatewayBlockEntity hub && hub.hasPendingOrders();
    }
}

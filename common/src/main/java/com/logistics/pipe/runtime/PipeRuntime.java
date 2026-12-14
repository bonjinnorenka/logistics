package com.logistics.pipe.runtime;

import com.logistics.LogisticsConfigHost;
import com.logistics.LogisticsPipe;

import com.logistics.core.lib.pipe.Deliveries;
import com.logistics.core.lib.pipe.RoutePlan;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.network.NetDbg;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.network.NetworkSinkHandler;
import com.logistics.pipe.ItemPipe;
import com.logistics.pipe.modules.NetworkRouterModule;
import com.logistics.pipe.modules.VoidModule;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.fluids.FluidStorageLookup;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.block.entity.PipeItemStorage;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public final class PipeRuntime {
    private static final Direction[] DIRECTIONS = Direction.values();
    private PipeRuntime() {}

    /**
     * Holds pipe configuration and context for the current tick.
     */
    private record TickContext(
            Level world,
            BlockPos pos,
            BlockState state,
            PipeBlockEntity blockEntity,
            @Nullable ItemPipe pipe,
            @Nullable PipeContext pipeContext,
            float fixedSpeed) {

        static TickContext create(Level world, BlockPos pos, BlockState state, PipeBlockEntity blockEntity) {
            float fixedSpeed = LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MAX_SPEED);
            ItemPipe pipe = null;
            PipeContext pipeContext = null;

            if (state.getBlock() instanceof PipeBlock pipeBlock && pipeBlock.getPipe() != null) {
                pipe = pipeBlock.getPipe();
                pipeContext = blockEntity.createContext();
                // Cargo speed is resolved lazily only when the pipe actually has work this tick.
                fixedSpeed = 0.0F;
            }

            return new TickContext(world, pos, state, blockEntity, pipe, pipeContext, fixedSpeed);
        }

        boolean hasPipe() {
            return pipe != null && pipeContext != null;
        }

        boolean isClient() {
            return world.isClientSide();
        }

        boolean isServer() {
            return !world.isClientSide();
        }

        TickContext withFixedSpeed(float speed) {
            return new TickContext(world, pos, state, blockEntity, pipe, pipeContext, speed);
        }
    }

    /**
     * Tracks items to add/remove during tick processing.
     */
    private static final class ItemTickState {
        final List<TravelingItem> toRoute = new ArrayList<>();
        final List<TravelingItem> toRemove = new ArrayList<>();
        final List<TravelingItem> toDiscard = new ArrayList<>();
        final List<TravelingItem> toReplace = new ArrayList<>();
        final List<TravelingItem> toAdd = new ArrayList<>();
        boolean needsSync = false;

        void markForRouting(TravelingItem item) {
            toRoute.add(item);
        }

        void markForRemoval(TravelingItem item) {
            toRemove.add(item);
        }

        void markForDiscard(TravelingItem item) {
            toDiscard.add(item);
            toRoute.remove(item);
            needsSync = true;
        }

        void markForReplacement(TravelingItem item, List<TravelingItem> replacements) {
            toReplace.add(item);
            toRoute.remove(item);
            toAdd.addAll(replacements);
            needsSync = true;
        }

        void markNeedsSync() {
            needsSync = true;
        }
    }

    /**
     * Main tick handler for pipe block entities. Processes item movement, routing decisions,
     * and synchronization between client and server.
     *
     * <p>Items make routing decisions when crossing the pipe center (ROUTE_POINT), allowing
     * modules to influence direction before the item commits to an exit. Final delivery to
     * adjacent inventories or pipes happens when items reach SERVER_EXIT_THRESHOLD.
     */
    public static void tick(Level world, BlockPos pos, BlockState state, PipeBlockEntity blockEntity) {
        TickContext ctx = TickContext.create(world, pos, state, blockEntity);
        ItemTickState itemState = new ItemTickState();

        boolean hasCargo = !blockEntity.getTravelingItems().isEmpty();
        boolean hasTickingModules = ctx.hasPipe() && ctx.pipe().hasTickingModules(blockEntity);

        // Topology and smart-pipe power indicators must stay live even when a pipe is empty.
        if (ctx.hasPipe()) {
            updateConnections(ctx, itemState);
            updatePoweredArmMask(ctx, itemState);
        }

        // Empty plain transport pipes have no per-tick cargo behavior. Keep them entity-ticking so
        // topology/visual invalidation remains immediate, but do not resolve config or scan empty cargo.
        boolean dormant = !hasCargo && !hasTickingModules;
        if (!dormant) {
            if (ctx.hasPipe()) {
                ctx = ctx.withFixedSpeed(ctx.pipe().getMaxSpeed(ctx.pipeContext()));
                ctx.pipe().onTick(ctx.pipeContext());
            } else {
                ctx = ctx.withFixedSpeed(LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MAX_SPEED));
            }

            // Process all traveling items
            processItems(ctx, itemState);

            // Apply item list changes
            applyItemChanges(ctx, itemState);
        }

        // Sync to clients if needed
        syncIfNeeded(ctx, itemState);

        // Route completed items (server only)
        if (!dormant) {
            transferCompletedItems(ctx, itemState);
        }
    }

    private static void updateConnections(TickContext ctx, ItemTickState itemState) {
        if (!ctx.blockEntity().isConnectionCacheDirty()) {
            return;
        }

        updateConnectionCache(ctx);
        if (handleConnectionChanges(ctx)) itemState.markNeedsSync();
    }

    private static void updateConnectionCache(TickContext ctx) {
        if (ctx.state().getBlock() instanceof PipeBlock pipeBlock) {
            for (Direction direction : DIRECTIONS) {
                PipeConnection.Type type = pipeBlock.getDynamicConnectionType(ctx.world(), ctx.pos(), direction);
                ctx.blockEntity().setConnectionType(direction, type);
                BlockPos neighborPos = ctx.blockEntity().getNeighborPos(direction);
                ctx.blockEntity().setCachedNeighborPipe(
                        direction,
                        ctx.world().getBlockEntity(neighborPos) instanceof PipeBlockEntity neighbor ? neighbor : null);
            }
            ctx.blockEntity().markConnectionCacheClean();
        }
    }

    /**
     * Recompute the per-arm power-status mask for smart (logistics) pipes and sync it to clients
     * when it changes. An arm is "powered" (green) when the pipe's network has stored energy AND the
     * arm links into that network — a battery ({@code POWER}) or another actual pipe block, since
     * power flows network-wide (including through transport pipes that bridge logistics pipes).
     * Blocks that merely speak the {@code PIPE} connection type for item I/O (e.g. the laser quarry)
     * are deliberately excluded — they are item endpoints, not power links. Computed every server
     * tick because power can change (battery draining) without any topology change.
     */
    private static void updatePoweredArmMask(TickContext ctx, ItemTickState itemState) {
        if (!ctx.isServer()) return;
        // Only logistics (smart) pipes carry a power indicator; others never tint their arms.
        if (ctx.pipe().getModule(NetworkRouterModule.class, ctx.blockEntity()) == null) return;

        int mask = computePoweredArmMask(ctx);
        if (mask != ctx.blockEntity().getPoweredArmMask()) {
            ctx.blockEntity().setPoweredArmMask(mask);
            itemState.markNeedsSync();
        }
    }

    /** Build the per-arm powered bitmask, or {@code 0} when the pipe's network has no stored power. */
    private static int computePoweredArmMask(TickContext ctx) {
        ILogisticsNetwork network = ctx.blockEntity().getNetwork();
        if (network == null || !network.isPowered()) return 0;

        int mask = 0;
        for (Direction dir : DIRECTIONS) {
            if (isArmPowered(ctx, dir)) {
                mask |= (1 << dir.get3DDataValue());
            }
        }
        return mask;
    }

    /**
     * True if the arm toward {@code dir} links into the (powered) network — a battery
     * ({@code POWER}) or another actual pipe block. Inventory/endpoint connections (e.g. the laser
     * quarry, which speaks {@code PIPE} only for item I/O) are not power links and stay unpowered.
     */
    private static boolean isArmPowered(TickContext ctx, Direction dir) {
        return switch (ctx.blockEntity().getCachedConnectionType(dir)) {
            case POWER -> true;
            case PIPE -> isPipeNeighbor(ctx.world(), ctx.pos().relative(dir));
            default -> false;
        };
    }

    /** True if the block at {@code pos} is an actual pipe (so power flows through it). */
    private static boolean isPipeNeighbor(Level world, BlockPos pos) {
        return world.getBlockState(pos).getBlock() instanceof PipeBlock;
    }

    private static boolean handleConnectionChanges(TickContext ctx) {
        List<Direction> connected = getAllConnectedDirections(ctx.world(), ctx.pos(), ctx.state());
        int mask = 0;
        for (Direction d : connected) {
            mask |= (1 << d.get3DDataValue());
        }

        boolean changed = false;
        if (mask != ctx.blockEntity().getLastConnectionsMask()) {
            ctx.blockEntity().setLastConnectionsMask(mask);
            ctx.pipe().onConnectionsChanged(ctx.pipeContext(), connected);
            changed = true;
        }

        // Connectedness alone misses a side that stays connected but changes what it connects to —
        // a POWER arm becoming an INVENTORY arm renders differently, so the client has to hear
        // about it. Topology callbacks stay on the mask above; only the sync gate widens.
        int signature = ctx.blockEntity().getConnectionSignature();
        if (signature != ctx.blockEntity().getLastConnectionSignature()) {
            ctx.blockEntity().setLastConnectionSignature(signature);
            changed = true;
        }

        return changed && ctx.isServer();
    }

    private static void processItems(TickContext ctx, ItemTickState itemState) {
        for (TravelingItem item : ctx.blockEntity().getTravelingItems()) {
            processItem(ctx, item, itemState);
        }
    }

    private static void processItem(TickContext ctx, TravelingItem item, ItemTickState itemState) {
        // A hand-off happens after the source pipe's item processing. The receiving pipe must not
        // advance that item again until the next game tick at any fixed speed: otherwise traversal
        // time depends on whether the receiver's block entity ticks before or after the sender.
        if (item.getInsertedAtGameTime() == ctx.world().getGameTime()) {
            return;
        }

        float progressBefore = item.getProgress();

        // Advance item progress at the fixed speed of the pipe currently carrying it.
        if (item.tick(ctx.fixedSpeed())) {
            itemState.markForRouting(item);
        }

        // Handle routing decision at pipe center
        if (progressBefore < TravelingItem.ROUTE_POINT
                && item.getProgress() >= TravelingItem.ROUTE_POINT
                && !item.isRouted()) {
            routeItem(ctx, item, itemState);
        }

        // Client-side removal buffer (prevents flicker during handoff)
        if (ctx.isClient() && item.getProgress() > TravelingItem.CLIENT_EXIT_THRESHOLD) {
            itemState.markForRemoval(item);
        }
    }

    /**
     * Determine and execute the routing decision for an item.
     *
     * <p>Called when an item crosses the pipe center (ROUTE_POINT). The item's exit direction
     * is determined and locked in, allowing rendering to show the item moving toward its
     * destination during the second half of travel, and ensuring client/server agreement
     * on routing using deterministic randomness.
     */
    private static void routeItem(TickContext ctx, TravelingItem item, ItemTickState itemState) {
        // TTL expiry: if the item has been traveling too long, release its destination so it
        // falls back to default routing rather than being stuck forever.
        if (ctx.isServer() && item.isExpired() && item.getDestination() != null) {
            expireDelivery(NetworkRegistry.getNetwork(ctx.world(), ctx.pos()), item);
        }
        RoutePlan plan = resolveRoutePlan(ctx, item);
        executeRoutePlan(ctx, item, plan, itemState);
    }

    /**
     * Abandon an expired item's delivery: hand its order back to the network, then clear the routing
     * fields so the item falls back to default routing. The item is re-resolved immediately after
     * this, by {@code NetworkRouterModule}, which can re-home it onto a live order.
     *
     * <p>Shared with that re-homing path — see {@link Deliveries#abandon} for why the order has to go
     * back before the fields are cleared.
     */
    static void expireDelivery(@Nullable ILogisticsNetwork network, TravelingItem item) {
        Deliveries.abandon(network, item);
    }

    /**
     * Consult modules for a routing plan, or fall back to default routing.
     *
     * <p>Always returns an executable plan. Normalizes edge cases:
     * empty REROUTE → DROP, empty SPLIT → DISCARD.
     */
    private static RoutePlan resolveRoutePlan(TickContext ctx, TravelingItem item) {
        List<Direction> validDirections = getValidDirections(ctx.world(), ctx.pos(), ctx.state(), item, ctx.blockEntity());
        RoutePlan defaultPlan = PipeRoutingPlanner.defaultPlan(validDirections);

        if (!ctx.hasPipe()) {
            return defaultPlan;
        }

        RoutePlan customPlan = ctx.pipe().route(ctx.pipeContext(), item, validDirections);
        return PipeRoutingPlanner.normalize(customPlan, defaultPlan);
    }

    private static void executeRoutePlan(TickContext ctx, TravelingItem item, RoutePlan plan, ItemTickState itemState) {
        switch (plan.getType()) {
            case DROP -> dropItem(ctx, item, itemState);
            case DISCARD -> discardItem(ctx, item, itemState);
            case REROUTE -> rerouteItem(ctx, item, plan, itemState);
            case SPLIT -> splitItem(ctx, item, plan, itemState);
            default -> {} // PASS should have been converted in resolveRoutePlan
        }
    }

    private static void dropItem(TickContext ctx, TravelingItem item, ItemTickState itemState) {
        if (ctx.isServer()) {
            if (hasArrived(item, ctx.pos())) {
                // Dropping at the recorded destination fulfills the delivery.
                notifyDelivered(ctx.world(), ctx.pos(), item, item.getStack().getCount());
            } else {
                notifyDeliveryFailed(ctx.world(), ctx.pos(), item, item.getStack().getCount());
            }
            PipeBlockEntity.dropItem(ctx.world(), ctx.pos(), item);
        }
        itemState.markForDiscard(item);
    }

    /** {@code true} once the item has reached the destination its order was placed for. */
    private static boolean hasArrived(TravelingItem item, BlockPos pos) {
        return item.getDestination() != null && item.getDestination().equals(pos);
    }

    private static void discardItem(TickContext ctx, TravelingItem item, ItemTickState itemState) {
        if (ctx.isServer()) {
            notifyDeliveryFailed(ctx.world(), ctx.pos(), item, item.getStack().getCount());
        }
        itemState.markForDiscard(item);
    }

    private static void rerouteItem(TickContext ctx, TravelingItem item, RoutePlan plan, ItemTickState itemState) {
        List<Direction> candidates = plan.getDirections();

        Direction chosen = candidates.size() == 1
                ? candidates.getFirst()
                : PipeRoutingPlanner.chooseDirection(
                        ctx.pos(), ctx.world().getGameTime(), item.getDirection(), candidates);

        item.setDirection(chosen);
        item.setRouted(true);

        if (ctx.isServer()) {
            itemState.markNeedsSync();
        }
    }

    private static void splitItem(TickContext ctx, TravelingItem item, RoutePlan plan, ItemTickState itemState) {
        List<TravelingItem> routed = plan.getItems();

        // Single item returned (no actual split)
        if (routed.size() == 1 && routed.getFirst() == item) {
            item.setRouted(true);
            if (ctx.isServer()) {
                itemState.markNeedsSync();
            }
            return;
        }

        // Actual split - replace original with new items
        List<TravelingItem> replacements = new ArrayList<>();
        for (TravelingItem routedItem : routed) {
            if (routedItem != item) {
                routedItem.setProgress(item.getProgress());
                routedItem.setSpeed(item.getSpeed());
                routedItem.setRouted(true);
            }
            replacements.add(routedItem);
        }
        itemState.markForReplacement(item, replacements);
    }

    /**
     * Apply pending item list modifications after processing.
     *
     * <p>Client and server handle removals differently: the server removes items at
     * SERVER_EXIT_THRESHOLD for routing, while the client keeps them slightly longer
     * (until CLIENT_EXIT_THRESHOLD) to prevent visual flicker during the handoff to the next pipe.
     */
    private static void applyItemChanges(TickContext ctx, ItemTickState itemState) {
        List<TravelingItem> items = ctx.blockEntity().getTravelingItems();

        if (ctx.isClient()) {
            ctx.blockEntity().noteTravelingItemsRemoved(itemState.toRemove);
            ctx.blockEntity().noteTravelingItemsRemoved(itemState.toDiscard);
            ctx.blockEntity().noteTravelingItemsRemoved(itemState.toReplace);
            removeTickedItems(items, itemState.toRemove, itemState.toDiscard, itemState.toReplace);
            items.addAll(itemState.toAdd);
        } else {
            ctx.blockEntity().noteTravelingItemsRemoved(itemState.toRoute);
            ctx.blockEntity().noteTravelingItemsRemoved(itemState.toDiscard);
            ctx.blockEntity().noteTravelingItemsRemoved(itemState.toReplace);
            removeTickedItems(items, itemState.toRoute, itemState.toDiscard, itemState.toReplace);
            items.addAll(itemState.toAdd);
        }
        ctx.blockEntity().noteTravelingItemsAdded(itemState.toAdd);
    }

    private static void syncIfNeeded(TickContext ctx, ItemTickState itemState) {
        if (ctx.isServer() && itemState.needsSync) {
            ctx.blockEntity().setChanged();
            ctx.world().sendBlockUpdated(ctx.pos(), ctx.state(), ctx.state(), 3);
        }
    }

    private static void transferCompletedItems(TickContext ctx, ItemTickState itemState) {
        if (ctx.isClient()) {
            return;
        }

        boolean hasChanges =
                !itemState.toRoute.isEmpty() || !itemState.toDiscard.isEmpty() || !itemState.toAdd.isEmpty();

        if (!hasChanges) {
            return;
        }

        for (TravelingItem item : itemState.toRoute) {
            transferItem(ctx, item);
        }

        ctx.blockEntity().setChanged();
        ctx.world().sendBlockUpdated(ctx.pos(), ctx.state(), ctx.state(), 3);
    }

    /**
     * Remove items marked during this tick in one pass. ItemTickState is private to this runtime and
     * appends structural marks in traveling-list order, so cursor matches are constant-time.
     */
    private static void removeTickedItems(
            List<TravelingItem> items,
            List<TravelingItem> first,
            List<TravelingItem> second,
            List<TravelingItem> third) {
        int firstIndex = 0;
        int secondIndex = 0;
        int thirdIndex = 0;
        int write = 0;
        for (int read = 0, size = items.size(); read < size; read++) {
            TravelingItem item = items.get(read);
            boolean remove = false;
            if (firstIndex < first.size() && first.get(firstIndex) == item) {
                firstIndex++;
                remove = true;
            } else if (secondIndex < second.size() && second.get(secondIndex) == item) {
                secondIndex++;
                remove = true;
            } else if (thirdIndex < third.size() && third.get(thirdIndex) == item) {
                thirdIndex++;
                remove = true;
            }
            if (!remove) {
                if (write != read) {
                    items.set(write, item);
                }
                write++;
            }
        }
        for (int i = items.size() - 1; i >= write; i--) {
            items.remove(i);
        }
    }

    /**
     * Transfer an item to the next pipe or inventory at the end of this segment.
     * Direction was already determined at the pipe center (ROUTE_POINT).
     *
     * <p>For non-pipe storages, modules are consulted first via
     * {@link com.logistics.pipe.Pipe#handleTransfer} before the default generic insertion.
     * This allows modules like {@link com.logistics.pipe.modules.CraftingModule} to perform
     * slot-specific insertion rather than relying on the storage's default ordering.
     */
    private static void transferItem(TickContext ctx, TravelingItem item) {
        Level world = ctx.world();
        BlockPos pos = ctx.pos();
        Direction direction = item.getDirection();
        BlockPos targetPos = ctx.blockEntity().getNeighborPos(direction);

        // Pipe-to-pipe: bypass the capability system entirely and hand off directly.
        // This preserves TravelingItem metadata (speed, delivery ID, destination).
        PipeBlockEntity cachedTargetPipe = ctx.blockEntity().getCachedNeighborPipe(direction);
        if (cachedTargetPipe == null
                && ctx.blockEntity().getCachedConnectionType(direction) == PipeConnection.Type.PIPE
                && world.getBlockEntity(targetPos) instanceof PipeBlockEntity reloadedPipe) {
            cachedTargetPipe = reloadedPipe;
        }
        if (cachedTargetPipe != null) {
            PipeBlockEntity targetPipe = cachedTargetPipe;
            boolean ingressAccepted = targetPipe.canAcceptFrom(direction.getOpposite(), item.getStack());
            PipeItemStorage pipeStorage = targetPipe.getItemStorage(direction.getOpposite());
            long inserted = pipeStorage == null ? 0 : pipeStorage.insertTravelingItem(item);
            if (unacceptedCount(item, inserted) > 0) {
                item.getStack().shrink((int) inserted);
                if (!ingressAccepted) {
                    // Directional pipes never accept cargo back through their output. Routing normally
                    // filters those arms beforehand; forced or stale in-flight cargo must not retry forever.
                    notifyDropAndDrop(world, pos, item);
                } else if (!returnRemainderToSourcePipe(ctx, item)) {
                    // Congestion backpressure can retry because the source pipe has just vacated capacity.
                    notifyDropAndDrop(world, pos, item);
                }
            }
            return;
        }

        // Non-pipe target: use the loader-agnostic storage lookup.
        IItemStorage storage = ItemStorageLookup.find(world, targetPos, direction.getOpposite());

        if (storage != null) {
            if (world.getBlockEntity(targetPos) instanceof NetworkSinkHandler networkSink) {
                long handled = networkSink.insertNetworkSinkTraveling(pos, item);
                if (handled >= 0) {
                    if (handled < item.getStack().getCount()) {
                        item.getStack().shrink((int) handled);
                        notifyDropAndDrop(world, pos, item);
                    }
                    return;
                }
            }
            // Give modules a chance to handle insertion (e.g., slot-specific insertion into an autocrafter).
            if (ctx.hasPipe()) {
                TravelingItem remaining = ctx.pipe().handleTransfer(ctx.pipeContext(), item, direction);
                if (remaining == null) return; // module fully handled it
                item = remaining;
            }

            long inserted = storage.insert(ItemStorageLookup.of(item.getStack()), item.getStack().getCount(), false);

            if (inserted > 0) {
                // Notify delivery when item fully enters a real inventory.
                // Skip on partial insertion — orderedForRequester accounting is best-effort.
                if (item.getDeliveryId() != null
                        && item.getDestination() != null
                        && inserted == item.getStack().getCount()) {
                    PipeNetwork network = NetworkRegistry.getNetwork(world, pos);
                    if (network != null) {
                        network.notifyDelivery(
                                item.getDeliveryId(),
                                item.getDestination(),
                                ItemStorageLookup.of(item.getStack()),
                                inserted);
                    } else {
                        NetDbg.out("[PipeRuntime] notifyDelivery skipped at {}: no network found for {} ({})",
                                pos, item.getStack().getItem(), item.getDeliveryId());
                    }
                }
                if (inserted < item.getStack().getCount()) {
                    long failed = item.getStack().getCount() - inserted;
                    PipeNetwork network = NetworkRegistry.getNetwork(world, pos);
                    if (item.getDeliveryId() != null && item.getDestination() != null && network != null) {
                        network.notifyDelivery(
                                item.getDeliveryId(),
                                item.getDestination(),
                                ItemStorageLookup.of(item.getStack()),
                                inserted);
                    }
                    // Shrink first: from here on the item *is* the remainder, so every count the
                    // re-home or the drop reports is the part the inventory refused.
                    item.getStack().shrink((int) inserted);
                    if (!rehomeRemainder(ctx, item, network)) {
                        notifyDeliveryFailed(world, pos, item, failed);
                        PipeBlockEntity.dropItem(world, pos, item);
                    }
                }
                return;
            }
        }

        // No item storage, but the target may expose FLUID storage (a tank or a fluid-only machine like
        // the magmatic engine). Give modules first refusal — the fluid supplier drains the packet into its
        // buffer here — before dropping. Return null = fully handled; the module calls notifyDelivery itself.
        if (ctx.hasPipe() && FluidStorageLookup.find(world, targetPos, direction.getOpposite()) != null) {
            TravelingItem remaining = ctx.pipe().handleTransfer(ctx.pipeContext(), item, direction);
            if (remaining == null) return;
            item = remaining;
        }

        // Nothing here would take it. Try somewhere else before giving up on it.
        if (rehomeRemainder(ctx, item, NetworkRegistry.getNetwork(world, pos))) {
            return;
        }

        // Item could not enter any storage — drop it.
        notifyDropAndDrop(world, pos, item);
    }

    /**
     * Send cargo its destination just refused to another sink that has room, instead of dropping it.
     *
     * <p>The refusing sink is this pipe, so it is excluded from the lookup: its inventory has
     * already said no, and routing back would only repeat the refusal. Only a sink that reports
     * room is accepted, which is what makes this terminate — an item cannot be shuttled between
     * full inventories, and the unreset TTL caps even the case where room disappears in transit.
     *
     * <p>The old delivery goes back to the network first, so the order it belonged to is re-placed
     * rather than silently lost; the item travels on as unrouted cargo with a fresh destination.
     *
     * @return true if the remainder is now travelling again, or was already empty; false if the
     *         caller still has to drop it
     */
    private static boolean rehomeRemainder(TickContext ctx, TravelingItem item, @Nullable PipeNetwork network) {
        if (item.getStack().isEmpty()) return true;
        if (network == null) return false;

        // This pipe is both where the item is travelling from and the sink to skip.
        BlockPos here = ctx.pos();

        // Remote-order cargo still belongs to its original delivery. Sending it to an ordinary sink
        // or abandoning it here would make the network order a replacement while the physical stack
        // survives, which is the duplication path. Route it back to the gateway fallback endpoint
        // instead; the edge recognises the metadata and holds it for another targeted attempt.
        if (item.isRemoteOrderDelivery()) {
            BlockPos fallback = network.findFallbackSinkFor(item.getStack(), here);
            if (fallback == null) return false;
            Direction refusedToward = item.getDirection();
            item.setDestination(fallback);
            item.markFallbackSinkDelivery();
            ctx.blockEntity().forceAddItem(item, refusedToward);
            return true;
        }

        BlockPos sink = network.findSinkWithRoomFor(item.getStack(), here, here);
        if (sink == null) {
            // Ordered cargo whose replacement cannot yet be claimed still belongs physically to the
            // provider that sold it. Return it there as an explicit delivery instead of dropping it
            // merely because the order book is applying destination-capacity backpressure.
            if (!item.isFallbackSinkDelivery() && item.getDeliveryId() != null) {
                BlockPos provider = network.getOrderProvider(item.getDeliveryId());
                if (provider != null && !provider.equals(here)) {
                    Direction refusedTowardProvider = item.getDirection();
                    Deliveries.abandon(network, item);
                    item.setDestination(provider);
                    item.markProviderReturnDelivery();
                    item.resetTtl();
                    ctx.blockEntity().forceAddItem(item, refusedTowardProvider);
                    return true;
                }
            }
            // Gateway fallback cargo has no ordinary destination on the edge network. When the
            // fallback gateway is temporarily full, keep the remainder inside the pipe graph so
            // backpressure does not become an unintended drop.
            if (!item.isFallbackSinkDelivery()) return false;
            Direction refusedTowardNoSink = item.getDirection();
            item.resetTtl();
            ctx.blockEntity().forceAddItem(item, refusedTowardNoSink);
            return true;
        }

        Direction refusedToward = item.getDirection();
        Deliveries.abandon(network, item);
        item.setDestination(sink);

        NetDbg.out("[PipeRuntime @ {}] {} refused at {}, re-homing {} to {}",
                ctx.pos(), item.getStack().getItem(), refusedToward, item.getStack().getCount(), sink);

        // Enters from the side that refused it, so the pipe routes it back out by another arm.
        ctx.blockEntity().forceAddItem(item, refusedToward);
        return true;
    }

    /**
     * Put the unaccepted remainder of a pipe-to-pipe hand-off back into the pipe it just left.
     * The item had already occupied capacity here, so this is the bounded backpressure path; the
     * reverse insertion also makes an upstream junction reconsider alternate routes.
     */
    private static boolean returnRemainderToSourcePipe(TickContext ctx, TravelingItem item) {
        if (item.getStack().isEmpty()) return true;
        Direction refusedToward = item.getDirection();
        return ctx.blockEntity().forceAddItem(item, refusedToward);
    }

    /**
     * How much of {@code item} a hand-off left behind, given the {@code inserted} count the target
     * reported. The source pipe discards the whole traveling item after a hand-off, so anything the
     * target did not take must be accounted for here or it is destroyed.
     */
    static long unacceptedCount(TravelingItem item, long inserted) {
        return Math.max(0, item.getStack().getCount() - Math.max(0, inserted));
    }

    private static void notifyDropAndDrop(Level world, BlockPos pos, TravelingItem item) {
        notifyDeliveryFailed(world, pos, item, item.getStack().getCount());
        PipeBlockEntity.dropItem(world, pos, item);
    }

    private static void notifyDeliveryFailed(Level world, BlockPos pos, TravelingItem item, long amount) {
        if (item.getDeliveryId() == null || item.getDestination() == null || amount <= 0) {
            return;
        }
        PipeNetwork network = NetworkRegistry.getNetwork(world, pos);
        if (network != null) {
            network.notifyDeliveryFailed(
                    item.getDeliveryId(),
                    item.getDestination(),
                    ItemStorageLookup.of(item.getStack()),
                    amount);
        }
    }

    /** Marks an order fulfilled without the item actually entering an inventory (dropped as loot at its destination). */
    private static void notifyDelivered(Level world, BlockPos pos, TravelingItem item, long amount) {
        if (item.getDeliveryId() == null || item.getDestination() == null || amount <= 0) {
            return;
        }
        PipeNetwork network = NetworkRegistry.getNetwork(world, pos);
        if (network != null) {
            network.notifyDelivery(
                    item.getDeliveryId(),
                    item.getDestination(),
                    ItemStorageLookup.of(item.getStack()),
                    amount);
        }
    }

    private static List<Direction> getValidDirections(
            Level world, BlockPos pos, BlockState state, TravelingItem item, PipeBlockEntity sourcePipe) {
        List<Direction> validDirections = new ArrayList<>();
        Direction currentDirection = item.getDirection();
        Direction oppositeDirection = currentDirection.getOpposite();
        BlockPos destination = item.getDestination();

        if (!(state.getBlock() instanceof PipeBlock)) {
            return validDirections;
        }

        boolean oppositeConnected = false;
        for (Direction direction : DIRECTIONS) {
            // The per-tick connection cache is refreshed before cargo routing, so each packet does
            // not need to rediscover the same six neighbor capabilities at every pipe center.
            PipeConnection.Type type = sourcePipe.getCachedConnectionType(direction);
            // POWER connections (batteries) are rendered as arms but never carry items.
            if (type == PipeConnection.Type.NONE || type == PipeConnection.Type.POWER) {
                continue;
            }
            if (direction == oppositeDirection) {
                oppositeConnected = true;
            } else if (neighborPipeAcceptsIngress(world, pos, direction, item, sourcePipe)) {
                validDirections.add(direction);
            }
        }

        // A dead end has nowhere forward to go. Use the entry arm as the only exit candidate so
        // misrouted cargo can return to the junction instead of being dropped at the pipe centre.
        // Cargo already routed to this pipe must still terminate here: it has no forward arm that
        // could deliver it to an inventory, and reversing it would strand committed orders forever.
        if (validDirections.isEmpty()
                && oppositeConnected
                && (destination == null || !destination.equals(pos))
                && neighborPipeAcceptsIngress(world, pos, oppositeDirection, item, sourcePipe)
                && canEscapeThroughNeighbor(world, pos, oppositeDirection, item)) {
            validDirections.add(oppositeDirection);
        }

        return validDirections;
    }

    /** Directional pipe modules can refuse one side even though the physical pipe connection exists. */
    private static boolean neighborPipeAcceptsIngress(
            Level world, BlockPos pos, Direction direction, TravelingItem item, PipeBlockEntity sourcePipe) {
        PipeBlockEntity targetPipe = sourcePipe.getCachedNeighborPipe(direction);
        if (targetPipe == null) {
            targetPipe = world.getBlockEntity(sourcePipe.getNeighborPos(direction)) instanceof PipeBlockEntity pipe
                    ? pipe
                    : null;
        }
        if (targetPipe == null) {
            return true;
        }
        if (targetPipe.getBlockState().getBlock() instanceof PipeBlock pipeBlock
                && pipeBlock.getPipe() instanceof ItemPipe itemPipe
                && !itemPipe.filtersPipeIngress(targetPipe)) {
            return true;
        }
        return targetPipe.canAcceptFrom(direction.getOpposite(), item.getStack());
    }

    /**
     * Whether reversing into {@code direction} can reach any endpoint other than the current pipe.
     * The scan only runs after normal routing has no candidate, where blindly reversing into a
     * dead branch would otherwise shuttle the packet back and forth forever.
     */
    private static boolean canEscapeThroughNeighbor(
            Level world, BlockPos pos, Direction direction, TravelingItem item) {
        Deque<EscapeState> pending = new ArrayDeque<>();
        Set<EscapeState> visited = new HashSet<>();
        pending.push(new EscapeState(pos.relative(direction), direction.getOpposite()));

        while (!pending.isEmpty()) {
            EscapeState state = pending.pop();
            if (!visited.add(state)) continue;
            BlockPos pipePos = state.pos();
            if (!(world.getBlockEntity(pipePos) instanceof PipeBlockEntity pipeEntity)) {
                // A connected non-pipe is an inventory-like endpoint; an unloaded pipe is not evidence
                // that the branch terminates anywhere useful.
                if (!(world.getBlockState(pipePos).getBlock() instanceof PipeBlock)) return true;
                continue;
            }
            if (isVoidPipe(pipeEntity)) return true;
            if (!(world.getBlockState(pipePos).getBlock() instanceof PipeBlock pipeBlock)) continue;

            for (Direction exit : DIRECTIONS) {
                if (exit == state.backDirection()) continue;
                PipeConnection.Type type = pipeBlock.getConnectionType(world, pipePos, exit);
                if (type == PipeConnection.Type.NONE || type == PipeConnection.Type.POWER) continue;

                BlockPos targetPos = pipePos.relative(exit);
                if (!(world.getBlockEntity(targetPos) instanceof PipeBlockEntity targetPipe)) {
                    if (!(world.getBlockState(targetPos).getBlock() instanceof PipeBlock)) return true;
                    continue;
                }
                if (!targetPipe.canAcceptFrom(exit.getOpposite(), item.getStack())) continue;
                if (isVoidPipe(targetPipe)) return true;
                pending.push(new EscapeState(targetPos, exit.getOpposite()));
            }
        }
        return false;
    }

    private static boolean isVoidPipe(PipeBlockEntity pipeEntity) {
        if (!(pipeEntity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)) return false;
        ItemPipe pipe = pipeBlock.getPipe();
        return pipe != null && pipe.getModule(VoidModule.class, pipeEntity) != null;
    }

    private record EscapeState(BlockPos pos, Direction backDirection) {}

    private static List<Direction> getAllConnectedDirections(Level world, BlockPos pos, BlockState state) {
        List<Direction> connected = new ArrayList<>();
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) {
            return connected;
        }

        for (Direction direction : DIRECTIONS) {
            PipeConnection.Type type = pipeBlock.getConnectionType(world, pos, direction);
            if (type != PipeConnection.Type.NONE) {
                connected.add(direction);
            }
        }
        return connected;
    }

}

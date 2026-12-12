package com.logistics.pipe.modules;

import com.logistics.LogisticsConfigHost;
import com.logistics.LogisticsPipe;

import com.logistics.core.lib.pipe.NetworkRoutingModule;

import com.logistics.pipe.network.NetDbg;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.core.lib.pipe.Module;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.network.NetworkSinkHandler;
import com.logistics.core.lib.network.StrayClaim;
import com.logistics.core.lib.pipe.Deliveries;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.RoutePlan;
import com.logistics.core.lib.pipe.TravelingItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Module that enables network-aware routing for pipes.
 * Routes items with explicit destinations using A* pathfinding through the pipe network.
 * For items without destinations, attempts to find a suitable sink in the network, and failing that
 * a live standing order ({@link ILogisticsNetwork#claimStrayDelivery}) — suppliers and requesters
 * order but never register as sinks, so the order book is the only place they can be found.
 * Drops items only when neither lookup produces a reachable destination.
 *
 * <p>Add this module to pipes that should participate in smart routing (Provider, Requester, Routing pipes).
 * Regular transport pipes (copper, iron, etc.) should NOT have this module.
 */
public class NetworkRouterModule implements Module, NetworkRoutingModule {
    // Energy cost to assign a destination for an unrouted item.
    private static final long RF_PER_ROUTE = 2;
    // Power-status tint: green = powered network link, red = anything else (unpowered, inventory, machine).
    // Package-private so the arm-tint test can assert against them without duplicating the literals.
    static final int ARM_TINT_POWERED = 0x00FF00;
    static final int ARM_TINT_UNPOWERED = 0xFF0000;

    /**
     * Tints this smart pipe's arms by status: green when the arm links into a powered network (a
     * battery or another pipe carrying power), red otherwise (unpowered, or a non-power endpoint such
     * as an inventory, chest, or machine like the laser quarry). Driven by the per-arm mask the server
     * computes and syncs ({@link com.logistics.core.lib.pipe.IPipeAccess#getPoweredArmMask}).
     */
    @Override
    public Integer getArmTint(PipeContext ctx, Direction direction) {
        boolean powered = (ctx.pipeAccess().getPoweredArmMask() & (1 << direction.get3DDataValue())) != 0;
        return powered ? ARM_TINT_POWERED : ARM_TINT_UNPOWERED;
    }

    /**
     * Tints this smart pipe's core by power status: green when the pipe is linked into a powered
     * network (it has at least one powered power-link arm), red otherwise. Reuses the per-arm mask
     * the server syncs — any set bit means this pipe reaches power through a battery or pipe link.
     */
    @Override
    public Integer getCoreTint(PipeContext ctx) {
        return ctx.pipeAccess().getPoweredArmMask() != 0 ? ARM_TINT_POWERED : ARM_TINT_UNPOWERED;
    }

    @Override
    public float getMaxSpeed(PipeContext ctx) {
        return LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_LOGISTICS_SPEED);
    }

    @Override
    public RoutePlan route(PipeContext ctx, TravelingItem item, List<Direction> options) {
        if (ctx.world().isClientSide()) return RoutePlan.pass();

        ILogisticsNetwork network = ctx.network();
        if (network == null) return RoutePlan.pass();

        if (item.getDestination() == null) {
            if (!network.consumeEnergy(RF_PER_ROUTE)) {
                // Power loss is backpressure, not a reason to destroy or spill cargo that was
                // already committed to the pipe network. Keep it inside the pipe graph and retry.
                return holdInNetwork(ctx, item, options);
            }
            if (!assignDestination(ctx, network, item, null)) {
                // A network with a gateway fallback sink can be temporarily full or disconnected.
                // Cargo already extracted into that network must wait for the fallback endpoint
                // instead of being dropped merely because no ordinary sink currently has room.
                if (network.hasFallbackSinks() || item.isFallbackSinkDelivery()) {
                    return holdInNetwork(ctx, item, options);
                }
                NetDbg.out("[NetworkRouter @ {}] No sink or order found for {}, dropping",
                        ctx.pos(), item.getStack().getItem());
                return RoutePlan.drop();
            }
        }

        if (item.getDestination().equals(ctx.pos())) {
            Direction terminalFace = orderedDeliveryTerminalFace(ctx, item, options);
            if (terminalFace != null) return RoutePlan.reroute(terminalFace);
            if (item.isFallbackSinkDelivery() && network.isFallbackSink(ctx.pos())) {
                Direction sinkFace = fallbackSinkFace(ctx, item, options);
                if (sinkFace != null) return RoutePlan.reroute(sinkFace);
            }
            return RoutePlan.pass();
        }

        Direction nextHop = network.getNextHop(ctx.pos(), item.getDestination());
        if (nextHop != null && options.contains(nextHop)) {
            NetDbg.out("[NetworkRouter @ {}] Routing {} → {} via {}", ctx.pos(), item.getStack().getItem(), item.getDestination(), nextHop);
            return RoutePlan.reroute(nextHop);
        }

        // The destination became unreachable from here (a split, or an arm that no longer leads
        // anywhere). Hand the delivery back and look for somewhere else that wants this stack before
        // giving up on it — dropping is the last resort, not the first answer.
        BlockPos unreachable = item.getDestination();
        NetDbg.out("[NetworkRouter @ {}] No valid hop for {} → {} (nextHop={}, options={}), re-homing",
                ctx.pos(), item.getStack().getItem(), unreachable, nextHop, options);

        // Remote-order cargo is already owed to a player-visible order. A transiently missing route
        // (for example while a newly placed requester pipe is still being added to the graph) must
        // not cancel that order and turn the cargo into ordinary stock. Send it back to the gateway
        // fallback sink with the same delivery id instead; the edge can reinject it when the route
        // appears. Ordinary cargo keeps the existing abandon-and-rehome behaviour below.
        if (item.isRemoteOrderDelivery()) {
            BlockPos fallback = network.findFallbackSinkFor(item.getStack(), ctx.pos());
            if (fallback != null && !fallback.equals(unreachable)) {
                item.setDestination(fallback);
                item.markFallbackSinkDelivery();
                item.resetTtl();
                Direction retry = network.getNextHop(ctx.pos(), fallback);
                if (retry != null && options.contains(retry)) return RoutePlan.reroute(retry);
            }
        }

        Deliveries.abandon(network, item, destination -> NetworkRegistry.getNetwork(ctx.world(), destination));
        if (assignDestination(ctx, network, item, unreachable)) {
            Direction retry = network.getNextHop(ctx.pos(), item.getDestination());
            if (retry != null && options.contains(retry)) return RoutePlan.reroute(retry);
            Deliveries.abandon(network, item, destination -> NetworkRegistry.getNetwork(ctx.world(), destination));
        }
        if (network.hasFallbackSinks() || item.isFallbackSinkDelivery()) {
            return holdInNetwork(ctx, item, options);
        }
        return RoutePlan.drop();
    }

    /**
     * Keep already injected cargo inside the pipe graph while routing is temporarily impossible.
     * Prefer another pipe over an inventory face; if the only way back is the source inventory,
     * using it is still safe backpressure because the item simply returns where it came from.
     */
    private static RoutePlan holdInNetwork(PipeContext ctx, TravelingItem item, List<Direction> options) {
        Direction reverse = item.getDirection().getOpposite();
        if (options.contains(reverse) && ctx.isNeighborPipe(reverse)) {
            return RoutePlan.reroute(reverse);
        }
        for (Direction direction : options) {
            if (ctx.isNeighborPipe(direction)) {
                return RoutePlan.reroute(direction);
            }
        }
        if (options.contains(reverse)) {
            return RoutePlan.reroute(reverse);
        }
        return RoutePlan.pass();
    }

    /**
     * Give an unrouted item a destination: a sink if one accepts it, otherwise a live standing order.
     *
     * <p>Sinks come first, so nothing about ordinary routing changes — the order book is consulted
     * only for a stack that would otherwise be dropped. That second lookup is what reaches suppliers
     * and requesters, which place orders but never register as sinks and so are invisible to
     * {@code findSinkFor}. A claimed order is already committed in the network's books by the time it
     * comes back, so the delivery id travels with the item and its TTL starts over.
     *
     * @param exclude a destination that just proved unreachable, or {@code null} for a fresh item
     * @return {@code true} if the item now carries a destination
     */
    private static boolean assignDestination(
            PipeContext ctx, ILogisticsNetwork network, TravelingItem item, @Nullable BlockPos exclude) {
        // Ordered cargo that lost its destination must first try to rejoin a live order. Sending it
        // to a sink before that check would leave the replacement order to source a second copy.
        if (exclude != null && claimOrder(ctx, network, item, exclude)) return true;

        BlockPos sink = network.findSinkFor(item.getStack(), ctx.pos());
        if (sink != null) {
            item.setDestination(sink);
            NetDbg.out("[NetworkRouter @ {}] Assigned destination {} for {}",
                    ctx.pos(), sink, item.getStack().getItem());
            return true;
        }

        // Remote-order cargo must never be attracted back into the gateway that supplied it.
        // Once it enters the requester inventory the TravelingItem metadata disappears, so the
        // same physical item can be exported later after genuine local use or processing.
        if (!item.isRemoteOrderDelivery()) {
            BlockPos fallback = network.findFallbackSinkFor(item.getStack(), ctx.pos());
            if (fallback != null) {
                item.setDestination(fallback);
                item.markFallbackSinkDelivery();
                NetDbg.out("[NetworkRouter @ {}] Assigned fallback destination {} for {}",
                        ctx.pos(), fallback, item.getStack().getItem());
                return true;
            }
        }

        return exclude == null && claimOrder(ctx, network, item, null);
    }

    private static boolean claimOrder(
            PipeContext ctx, ILogisticsNetwork network, TravelingItem item, @Nullable BlockPos exclude) {
        StrayClaim claim = network.claimStrayDelivery(item.getStack(), ctx.pos(), exclude);
        if (claim == null) return false;

        item.setDestination(claim.destination());
        item.setDeliveryId(claim.deliveryId());
        item.resetTtl();
        NetDbg.out("[NetworkRouter @ {}] Re-homed {} onto order {} → {}",
                ctx.pos(), item.getStack().getItem(),
                claim.deliveryId().toString().substring(0, 8), claim.destination());
        return true;
    }


    /** Direction toward an adjacent block explicitly waiting for this ordered delivery, if any. */
    @Nullable
    private static Direction orderedDeliveryTerminalFace(PipeContext ctx, TravelingItem item, List<Direction> options) {
        for (Direction direction : options) {
            if (ctx.world().getBlockEntity(ctx.pos().relative(direction))
                    instanceof com.logistics.core.lib.network.NetworkDeliveryTerminal terminal
                    && terminal.acceptsNetworkDelivery(ctx.pos(), item.getStack())
                    && terminal.hasRoomForNetworkDelivery(ctx.pos(), item.getStack())) {
                return direction;
            }
        }
        return null;
    }

    /** Direction toward an adjacent non-pipe fallback sink, when this pipe is only its graph endpoint. */
    @Nullable
    private static Direction fallbackSinkFace(PipeContext ctx, TravelingItem item, List<Direction> options) {
        for (Direction direction : options) {
            if (ctx.world().getBlockEntity(ctx.pos().relative(direction)) instanceof NetworkSinkHandler handler
                    && handler.acceptsNetworkSink(ctx.pos(), item.getStack())
                    && handler.hasRoomForNetworkSink(ctx.pos(), item.getStack())) {
                return direction;
            }
        }
        return null;
    }
}

package com.logistics.pipe.remote;

import com.logistics.LogisticsConfigHost;
import com.logistics.LogisticsPipe;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Injects a stack into the logistics network a gateway is attached to, as ordinary unrouted cargo.
 *
 * <h2>Why the network's own router decides where it goes</h2>
 * The hub must not choose a destination, because that would need knowledge of the far side's sinks —
 * the very integration this feature refuses. Instead the item enters an adjacent pipe with no
 * destination and no delivery id, and the existing {@code NetworkRouterModule} assigns it a sink or
 * default route. Storage therefore behaves exactly as if the item had arrived from a chest.
 *
 * <h2>Ambiguity</h2>
 * Only when the gateway resolves to exactly one network is anything injected. With two networks
 * attached there is no defensible answer about which should receive the item, so it stays held.
 */
public final class NetworkInjection {

    /**
     * Outcome of one injection attempt.
     *
     * @param injected how many items entered the network (0 when refused)
     * @param reason why nothing could be injected; {@code null} on success
     */
    public record Result(int injected, @Nullable String reason) {
        public boolean isSuccess() {
            return injected > 0;
        }

        static Result refused(String reason) {
            return new Result(0, reason);
        }

        static Result accepted(int amount) {
            return new Result(amount, null);
        }
    }

    private NetworkInjection() {}

    /**
     * Try to put {@code stack} into the logistics network at {@code gatewayPos}.
     *
     * <p>Never force-loads a chunk: only the gateway's own loaded neighbours are considered. A refusal
     * is not an error — the caller keeps the items and retries, which is how backpressure works.
     */
    public static Result inject(@Nullable ServerLevel level, BlockPos gatewayPos, ItemStack stack) {
        if (level == null || stack.isEmpty()) return Result.refused("no world");

        GatewayNetworkResolver.Resolution network = GatewayNetworkResolver.resolve(level, gatewayPos);
        if (network.status() == GatewayNetworkResolver.Status.AMBIGUOUS) {
            return Result.refused("gateway is adjacent to more than one logistics network");
        }
        if (!network.isConnected()) {
            return Result.refused("gateway is not attached to a logistics network");
        }

        PipeBlockEntity pipe = adjacentPipe(level, gatewayPos);
        if (pipe == null) return Result.refused("no adjacent pipe to accept the item");

        Direction pipeFace = faceToward(pipe.getBlockPos(), gatewayPos);
        // Bypass ingress so a filter on the pipe cannot silently swallow central storage; the item is
        // already ours and must reach a sink rather than be refused at the doorway.
        if (!pipe.canAcceptEntireStack(stack, pipeFace, true)) {
            return Result.refused("adjacent pipe cannot accept the whole stack right now");
        }

        ILogisticsNetwork pipeNetwork = pipe.getNetwork();
        if (pipeNetwork == null) return Result.refused("adjacent pipe has no network yet");

        // Routing an unrouted item costs RF, and the router DROPS the item outright when it cannot
        // pay. Checking here turns "silently destroyed in transit" into "kept and retried".
        if (!pipeNetwork.isPowered()) {
            return Result.refused("network has no stored power for routing");
        }

        // The router resolves the destination WITHOUT requiring room and the pipe discards what its
        // destination refuses. Ask the same question the router will — a sink that has room — so the
        // pre-check and the actual choice agree instead of it landing on a full sink.
        if (pipeNetwork.findSinkWithRoomFor(stack, pipe.getBlockPos(), null) == null) {
            return Result.refused("no sink with room for this stack");
        }

        // No destination, no delivery id: unrouted cargo the network's router will place.
        //
        // The pipe's own addItem drops any part it cannot take onto the floor and returns false for a
        // partial accept, so the whole stack is offered only after canAcceptEntireStack agreed. A
        // false here therefore means NOTHING entered the pipe, and the caller still owns every item.
        TravelingItem item = new TravelingItem(
                stack.copy(), pipeFace.getOpposite(),
                LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MIN_SPEED));
        if (!pipe.forceAddItem(item, pipeFace)) {
            return Result.refused("adjacent pipe refused the item");
        }
        return Result.accepted(stack.getCount());
    }


    /**
     * Inject cargo that already belongs to a specific network delivery.
     *
     * <p>Unlike {@link #inject}, this does not ask the router to choose a sink. The item enters the
     * adjacent pipe with the original requester as its destination and the original delivery id
     * attached, so the edge-side network's normal delivery accounting remains authoritative until
     * the stack physically reaches that requester.
     */
    public static Result injectTargeted(@Nullable ServerLevel level, BlockPos gatewayPos, ItemStack stack,
            BlockPos requester, java.util.UUID deliveryId) {
        if (level == null || stack.isEmpty()) return Result.refused("no world");

        GatewayNetworkResolver.Resolution network = GatewayNetworkResolver.resolve(level, gatewayPos);
        if (!network.isConnected()) {
            return Result.refused(network.status() == GatewayNetworkResolver.Status.AMBIGUOUS
                    ? "gateway is adjacent to more than one logistics network"
                    : "gateway is not attached to a logistics network");
        }

        PipeBlockEntity pipe = adjacentPipe(level, gatewayPos);
        if (pipe == null) return Result.refused("no adjacent pipe to accept the item");
        Direction pipeFace = faceToward(pipe.getBlockPos(), gatewayPos);
        if (!pipe.canAcceptEntireStack(stack, pipeFace, true)) {
            return Result.refused("adjacent pipe cannot accept the whole stack right now");
        }

        ILogisticsNetwork pipeNetwork = pipe.getNetwork();
        if (pipeNetwork == null) return Result.refused("adjacent pipe has no network yet");
        if (!pipeNetwork.isPowered()) return Result.refused("network has no stored power for routing");

        TravelingItem item = new TravelingItem(
                stack.copy(), pipeFace.getOpposite(),
                LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MIN_SPEED), requester);
        item.setDeliveryId(deliveryId);
        item.markRemoteOrderDelivery();
        if (!pipe.forceAddItem(item, pipeFace)) {
            return Result.refused("adjacent pipe refused the item");
        }
        return Result.accepted(stack.getCount());
    }

    /** Whether the gateway currently has somewhere to inject into. */
    public static boolean canInject(@Nullable ServerLevel level, BlockPos gatewayPos) {
        return level != null
                && adjacentPipe(level, gatewayPos) != null
                && GatewayNetworkResolver.resolve(level, gatewayPos).isConnected();
    }

    /**
     * The first adjacent pipe connected to this gateway.
     *
     * <p>Direction ordinals give a deterministic choice, so repeated ticks agree and a test can
     * predict which pipe is used when a gateway touches several.
     */
    @Nullable
    public static PipeBlockEntity adjacentPipe(ServerLevel level, BlockPos gatewayPos) {
        PipeBlockEntity withoutNetwork = null;
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = gatewayPos.relative(direction);
            if (!level.hasChunkAt(neighbor)) continue;
            if (!(level.getBlockEntity(neighbor) instanceof PipeBlockEntity pipe)) continue;
            if (pipe.getCachedConnectionType(direction.getOpposite()) == PipeConnection.Type.NONE) continue;
            if (pipe.getNetwork() != null) return pipe;
            // A pipe that has not formed its network yet is a poor choice when another is ready.
            if (withoutNetwork == null) withoutNetwork = pipe;
        }
        return withoutNetwork;
    }

    /** The direction from {@code fromPos} to an orthogonally adjacent {@code toPos}. */
    @Nullable
    public static Direction faceToward(BlockPos fromPos, BlockPos toPos) {
        for (Direction direction : Direction.values()) {
            if (fromPos.relative(direction).equals(toPos)) return direction;
        }
        return null;
    }
}

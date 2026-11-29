package com.logistics.pipe.remote;

import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Places a remote order with the central logistics network.
 *
 * <h2>Why the hub orders as "itself"</h2>
 * {@code placeOrder} delivers to the pipe position named as the requester. By naming the pipe
 * adjacent to the hub, the goods are routed here by the network's existing provider, sink and
 * crafting machinery — no parallel implementation of purchasing exists. When they arrive, the hub's
 * own network accounting marks the order delivered, which is a fact observed locally rather than
 * inferred from a quantity changing somewhere else.
 *
 * <p>Everything here is the hub's decision. The edge only asks.
 */
public final class RemoteOrderPlacement {

    /** Outcome of asking the central network to fill an order. */
    public enum Outcome {
        /** The network took the order; goods will arrive over the next ticks. */
        PLACED,
        /** Nothing in the network could ever satisfy this (no stock, no crafter, no ingredients). */
        UNSATISFIABLE,
        /** There is no hub-side network to order from right now. */
        NO_NETWORK
    }

    /**
     * Result of a placement attempt.
     *
     * @param outcome what happened
     * @param orderId the network's order id when {@link Outcome#PLACED}, else {@code null}
     * @param reason operator-facing detail, {@code null} on success
     */
    public record Result(Outcome outcome, @Nullable UUID orderId, @Nullable String reason) {
        public boolean placed() {
            return outcome == Outcome.PLACED;
        }
    }

    private RemoteOrderPlacement() {}

    /**
     * Ask the central network to source {@code amount} of {@code item} at {@code hubPos}.
     *
     * <p>Refusals are deliberate and conservative: the network is asked whether it can *ever* satisfy
     * the request ({@code getMissingIngredients} walks stock and crafting recursively), so a request
     * that would silently sit forever is rejected at submission instead.
     */
    public static Result place(ServerLevel level, BlockPos hubPos, ItemStack item, long amount) {
        if (amount <= 0) return new Result(Outcome.UNSATISFIABLE, null, "requested amount must be positive");

        PipeBlockEntity pipe = NetworkInjection.adjacentPipe(level, hubPos);
        if (pipe == null) return new Result(Outcome.NO_NETWORK, null, "hub is not attached to a pipe");

        ILogisticsNetwork network = pipe.getNetwork();
        if (network == null) return new Result(Outcome.NO_NETWORK, null, "adjacent pipe has no network yet");

        // Order as a pipe that is not itself a provider. Naming a provider pipe as the requester
        // makes the network try to deliver to the very pipe it is extracting from, and nothing moves.
        BlockPos requester = deliveryTarget(level, hubPos, pipe);
        if (requester == null) {
            return new Result(Outcome.NO_NETWORK, null, "no pipe can receive deliveries for this hub");
        }


        IItemKey key = ItemStorageLookup.of(item);
        // Ask before ordering: an empty missing-list means stock + crafting can eventually cover it.
        if (!network.getMissingIngredients(key, amount).isEmpty()) {
            return new Result(Outcome.UNSATISFIABLE, null, "central network cannot source that amount");
        }

        // FULL: the network delivers all of it or none, matching "an order is for a quantity".
        UUID orderId = network.placeOrder(key, amount, requester,
                com.logistics.core.lib.network.FulfillmentMode.FULL);
        return new Result(Outcome.PLACED, orderId, null);
    }

    /**
     * Whether the goods for an order look like they have arrived at the hub.
     *
     * <p>Judged by the network's own accounting for this hub's pipe: once nothing is owed for the
     * item, the delivery event has happened. This is a local fact about the hub's network, not an
     * inference from a remote quantity changing.
     */
    public static boolean hasArrived(ServerLevel level, BlockPos hubPos, ItemStack item, long amount) {
        PipeBlockEntity pipe = NetworkInjection.adjacentPipe(level, hubPos);
        if (pipe == null) return false;
        ILogisticsNetwork network = pipe.getNetwork();
        if (network == null) return false;
        long ordered = network.getOrderedAmountFor(pipe.getBlockPos(), item);
        return ordered < amount;
    }

    /**
     * The pipe that should receive ordered goods on the hub's behalf.
     *
     * <p>Always the hub's own adjacent pipe: the goods must arrive where the hub can collect them,
     * and that is the pipe it is attached to. Only a provider is unsuitable — it would be asked to
     * deliver to itself — so that case falls back to the nearest non-provider on the same network.
     */
    @Nullable
    private static BlockPos deliveryTarget(ServerLevel level, BlockPos hubPos, PipeBlockEntity attached) {
        if (!isProvider(attached)) return attached.getBlockPos();

        ILogisticsNetwork network = attached.getNetwork();
        if (network == null) return null;

        java.util.ArrayDeque<BlockPos> frontier = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        frontier.add(attached.getBlockPos());
        seen.add(attached.getBlockPos());

        while (!frontier.isEmpty() && seen.size() <= MAX_SEARCH) {
            BlockPos current = frontier.poll();
            for (Direction direction : Direction.values()) {
                BlockPos next = current.relative(direction);
                if (!seen.add(next) || !level.hasChunkAt(next)) continue;
                if (!(level.getBlockEntity(next) instanceof PipeBlockEntity candidate)) continue;
                if (candidate.getNetwork() != network) continue;
                if (!isProvider(candidate)) return next;
                frontier.add(next);
            }
        }
        return null;
    }

    /**
     * Whether a pipe extracts from an adjacent inventory to supply the network.
     *
     * <p>Recognised by the module that does the extracting: a delivery aimed at that pipe would ask
     * it to send goods to itself, which the dispatcher cannot fulfil.
     */
    private static boolean isProvider(PipeBlockEntity pipe) {
        if (!(pipe.getBlockState().getBlock() instanceof com.logistics.pipe.block.PipeBlock block)) return false;
        var itemPipe = block.getPipe();
        if (itemPipe == null) return false;
        return itemPipe.getModule(com.logistics.pipe.modules.ProviderModule.class, pipe, null) != null;
    }

    /** Swap this for a network-wide pipe scan; the hub's own neighbourhood is enough in practice. */
    private static final int MAX_SEARCH = 64;

    /** The hub-side pipe an order is delivered to, or {@code null} when there is none. */
    @Nullable
    public static PipeBlockEntity adjacentPipe(ServerLevel level, BlockPos hubPos) {
        return NetworkInjection.adjacentPipe(level, hubPos);
    }

    /** The direction from the hub to that pipe, for bookkeeping. */
    @Nullable
    public static Direction pipeDirection(ServerLevel level, BlockPos hubPos) {
        PipeBlockEntity pipe = adjacentPipe(level, hubPos);
        if (pipe == null) return null;
        return NetworkInjection.faceToward(hubPos, pipe.getBlockPos());
    }
}

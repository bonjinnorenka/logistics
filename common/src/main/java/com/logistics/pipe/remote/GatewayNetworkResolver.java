package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Which logistics network a gateway is attached to, and whether a pair would loop through one.
 *
 * <h2>Why this exists</h2>
 * Two gateways can sit in the same dimension and still be useful: a hub at one base and an edge at a
 * distant one, each on its own pipe network. What must never happen is both ends landing on the
 * <em>same</em> network — that closes a loop, and items would be shuttled back and forth forever.
 *
 * <p>Dimension alone cannot answer this. A player can lay a pipe run between two same-dimension
 * gateways at any time, or cut one, which merges or splits the networks underneath a working pair.
 * So the check is made per tick against the live graph rather than once at pairing time.
 *
 * <h2>Ambiguity</h2>
 * A gateway touching two different networks cannot say which one it serves, and guessing would send
 * items to the wrong side. Such a gateway reports {@link Resolution#AMBIGUOUS} and transfers nothing
 * until the player leaves it adjacent to exactly one network.
 *
 * <p>Networks are compared by {@link ILogisticsNetwork#getId()}; that id is regenerated whenever a
 * network is rebuilt, so an id equal on both sides in the same tick means the same live network.
 */
public final class GatewayNetworkResolver {

    /** What a gateway is currently attached to. */
    public enum Status {
        /** Adjacent to exactly one network; transfers may proceed. */
        CONNECTED,
        /** No adjacent pipe at all, or adjacent pipes that are not yet in a network. */
        DISCONNECTED,
        /** Adjacent to two or more distinct networks; cannot tell which one it serves. */
        AMBIGUOUS
    }

    /**
     * Result of resolving one gateway's network.
     *
     * @param status the connection state
     * @param networkId the network's id when {@link Status#CONNECTED}, otherwise {@code null}
     */
    public record Resolution(Status status, @Nullable UUID networkId, int distinctNetworks) {
        public boolean isConnected() {
            return status == Status.CONNECTED;
        }

        static Resolution disconnected() {
            return new Resolution(Status.DISCONNECTED, null, 0);
        }
    }

    private GatewayNetworkResolver() {}

    /**
     * Resolve the network this gateway is attached to.
     *
     * <p>Reads only loaded chunks: a neighbour whose chunk is not loaded is treated as absent, never
     * force-loaded. That means a gateway can read as disconnected while its neighbours are merely
     * unloaded, which is the safe answer — no transfers happen without a live network to check.
     */
    public static Resolution resolve(@Nullable Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel serverLevel)) return Resolution.disconnected();
        if (serverLevel.isClientSide()) return Resolution.disconnected();

        List<UUID> found = new ArrayList<>(2);
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = pos.relative(direction);
            if (!serverLevel.hasChunkAt(neighbor)) continue;

            BlockEntity be = serverLevel.getBlockEntity(neighbor);
            if (!(be instanceof PipeBlockEntity pipe)) continue;
            // A pipe that is not connected to us does not serve us, even if it touches us.
            if (!connectsToward(serverLevel, neighbor, direction.getOpposite())) continue;

            ILogisticsNetwork network = pipe.getNetwork();
            if (network == null) continue;

            UUID id = network.getId();
            if (id == null) continue;
            if (!found.contains(id)) found.add(id);
            if (found.size() > 1) break;
        }

        if (found.isEmpty()) return Resolution.disconnected();
        if (found.size() > 1) return new Resolution(Status.AMBIGUOUS, null, found.size());
        return new Resolution(Status.CONNECTED, found.get(0), 1);
    }

    /**
     * Whether the pipe at {@code pipePos} is connected on its {@code towardGateway} face.
     *
     * <p>Uses the pipe's cached connection type, which is what the renderer and the network walk use;
     * it is refreshed each pipe tick, so it is the same view the item routing takes.
     */
    private static boolean connectsToward(ServerLevel level, BlockPos pipePos, Direction towardGateway) {
        if (!(level.getBlockEntity(pipePos) instanceof PipeBlockEntity pipe)) return false;
        return pipe.getCachedConnectionType(towardGateway) != com.logistics.core.lib.block.capability.PipeConnection.Type.NONE;
    }

    /**
     * {@code true} when both ends of a pair resolve to the same live network, in which case moving
     * anything between them would circulate.
     *
     * <p>A pair in two dimensions cannot loop through one network — the graph is per level — so this
     * only has to say no when the ids match.
     */
    public static boolean wouldLoop(@Nullable Level hubLevel, BlockPos hubPos, @Nullable Level edgeLevel, BlockPos edgePos) {
        if (hubLevel == null || edgeLevel == null) return false;
        if (hubLevel != edgeLevel) return false;

        Resolution hub = resolve(hubLevel, hubPos);
        Resolution edge = resolve(edgeLevel, edgePos);
        if (!hub.isConnected() || !edge.isConnected()) return false;
        return hub.networkId().equals(edge.networkId());
    }
}

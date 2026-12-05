package com.logistics.pipe.remote;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

/**
 * The single answer to "may these two gateways move items right now?".
 *
 * <p>Callers used to ask {@link GatewayNetworkResolver#wouldLoop}, which only answers one of the two
 * questions. An <em>ambiguous</em> gateway — adjacent to two different networks — must also stop, and
 * so must an endpoint that has become detached, and only asking here keeps both directions of a pair
 * from disagreeing about whether the link is safe.
 */
public final class RemoteLinkSafety {

    private RemoteLinkSafety() {}

    /**
     * {@code true} when items may cross between {@code here} and the gateway at {@code partner}.
     *
     * <p>Stops for: a detached endpoint, an ambiguous endpoint, or both ends on one live network.
     */
    public static boolean isSafeToTransfer(ServerLevel hereLevel, BlockPos herePos,
            @Nullable ServerLevel partnerLevel, BlockPos partnerPos) {
        if (partnerLevel == null) return false;

        // Ambiguity is judged from the sending end, which is the one that has to pick a network.
        if (GatewayNetworkResolver.resolve(hereLevel, herePos).status()
                == GatewayNetworkResolver.Status.AMBIGUOUS) {
            return false;
        }
        if (GatewayNetworkResolver.resolve(partnerLevel, partnerPos).status()
                == GatewayNetworkResolver.Status.AMBIGUOUS) {
            return false;
        }

        return !GatewayNetworkResolver.wouldLoop(hereLevel, herePos, partnerLevel, partnerPos);
    }
}

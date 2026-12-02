package com.logistics.pipe.ui;

import com.logistics.pipe.remote.NetworkInjection;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

/**
 * How a gateway screen describes the network it is attached to.
 *
 * <p>Shared by both ends because the question is the same, and because a screen that says
 * "connected" while the other end says "no pipe" would send the player looking at the wrong block.
 */
final class GatewayMenuNetworks {

    private GatewayMenuNetworks() {}

    /** Translation key describing {@code gateway}'s neighbouring network. */
    static String describe(@Nullable AbstractGatewayBlockEntity gateway) {
        if (gateway == null || !(gateway.getLevel() instanceof ServerLevel level)) {
            return "gui.logistics.gateway.network.unknown";
        }
        var pipe = NetworkInjection.adjacentPipe(level, gateway.getBlockPos());
        if (pipe == null) return "gui.logistics.gateway.network.none";
        return pipe.getNetwork() == null
                ? "gui.logistics.gateway.network.pipe_no_network"
                : "gui.logistics.gateway.network.connected";
    }
}

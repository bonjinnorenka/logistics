package com.logistics.pipe.screen;

import com.logistics.core.lib.platform.ClientNetworking;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.ui.AbstractGatewayScreenHandler;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.core.BlockPos;

/**
 * Creates client action packets only after the menu has learned which gateway it represents.
 * Vanilla's open-screen packet does not carry that position; the first gateway snapshot does.
 */
final class GatewayActionSender {
    private GatewayActionSender() {}

    static Optional<GatewayActionPacket> create(
            AbstractGatewayScreenHandler menu, Function<BlockPos, GatewayActionPacket> action) {
        if (!menu.hasSyncedPosition()) return Optional.empty();
        return Optional.of(action.apply(menu.pos()));
    }

    static boolean send(AbstractGatewayScreenHandler menu, Function<BlockPos, GatewayActionPacket> action) {
        Optional<GatewayActionPacket> packet = create(menu, action);
        packet.ifPresent(ClientNetworking::send);
        return packet.isPresent();
    }
}

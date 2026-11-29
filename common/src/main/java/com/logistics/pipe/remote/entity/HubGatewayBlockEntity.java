package com.logistics.pipe.remote.entity;

import com.logistics.pipe.remote.GatewayRole;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Central end of a gateway pair.
 *
 * <p>Holds the items it has pulled from its network until the paired edge has room for them. It is
 * also the endpoint that will (from Phase 3 onward) expose the central network's stock to the edge —
 * this phase builds none of that, only the transport.
 */
public class HubGatewayBlockEntity extends AbstractGatewayBlockEntity {

    public HubGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
    }

    @Override
    public GatewayRole role() {
        return GatewayRole.HUB;
    }
}

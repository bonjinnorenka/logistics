package com.logistics.pipe.remote.entity;

import com.logistics.pipe.remote.GatewayRole;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Branch end of a gateway pair.
 *
 * <p>Receives items its paired hub sends, and will (from Phase 3 onward) be where the remote site
 * places orders. This phase builds only the transport end of it.
 */
public class EdgeGatewayBlockEntity extends AbstractGatewayBlockEntity {

    public EdgeGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
    }

    @Override
    public GatewayRole role() {
        return GatewayRole.EDGE;
    }
}

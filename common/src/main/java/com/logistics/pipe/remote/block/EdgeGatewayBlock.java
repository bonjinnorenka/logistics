package com.logistics.pipe.remote.block;

import com.logistics.pipe.remote.GatewayRole;
import com.mojang.serialization.MapCodec;

/** Branch end of a gateway pair. See {@link RemoteGatewayBlock} for the shared behaviour. */
public class EdgeGatewayBlock extends RemoteGatewayBlock {

    public static final MapCodec<EdgeGatewayBlock> CODEC = simpleCodec(EdgeGatewayBlock::new);

    public EdgeGatewayBlock(Properties properties) {
        super(properties, GatewayRole.EDGE);
    }

    @Override
    protected MapCodec<? extends RemoteGatewayBlock> codec() {
        return CODEC;
    }
}

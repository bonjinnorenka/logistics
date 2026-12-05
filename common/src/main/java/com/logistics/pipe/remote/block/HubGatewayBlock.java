package com.logistics.pipe.remote.block;

import com.logistics.pipe.remote.GatewayRole;
import com.mojang.serialization.MapCodec;

/** Central end of a gateway pair. See {@link RemoteGatewayBlock} for the shared behaviour. */
public class HubGatewayBlock extends RemoteGatewayBlock {

    public static final MapCodec<HubGatewayBlock> CODEC = simpleCodec(HubGatewayBlock::new);

    public HubGatewayBlock(Properties properties) {
        super(properties, GatewayRole.HUB);
    }

    @Override
    protected MapCodec<? extends RemoteGatewayBlock> codec() {
        return CODEC;
    }
}

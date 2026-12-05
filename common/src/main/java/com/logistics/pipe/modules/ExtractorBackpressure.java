package com.logistics.pipe.modules;

import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.world.item.ItemStack;

/**
 * Backpressure guard for extraction into networks that expose a gateway fallback sink.
 *
 * <p>Logistics networks historically extract first and let routing decide. That is acceptable only
 * while there is somewhere for the cargo to go: when the remote fallback is full or disconnected,
 * extracting anyway would make the router drop the item. This guard is deliberately scoped to
 * networks with fallback sinks so ordinary isolated extractor behaviour is unchanged.
 */
final class ExtractorBackpressure {
    private ExtractorBackpressure() {}

    static boolean mayExtract(PipeContext ctx, IItemKey key) {
        ILogisticsNetwork network = ctx.network();
        if (network == null || !network.hasFallbackSinks()) return true;

        ItemStack probe = key.toStack(1);
        if (network.findSinkWithRoomFor(probe, ctx.pos(), null) != null) return true;
        if (network.findFallbackSinkFor(probe, ctx.pos()) != null) return true;
        return network.hasActiveOrderFor(key);
    }
}

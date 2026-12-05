package com.logistics.core.lib.network;

import com.logistics.core.lib.storage.IItemKey;
import java.util.UUID;
import net.minecraft.core.BlockPos;

/**
 * A non-pipe block that can accept a network dispatch for supply it registered itself.
 *
 * <p>Supply entries normally name a pipe, whose modules receive {@code onDispatch}. Remote access
 * points are deliberately outside the pipe graph, but still need to participate in the same
 * promise-based asynchronous provider protocol. The world view checks for this interface before
 * treating the supply position as a pipe.
 */
public interface NetworkDispatchHandler {
    /**
     * Accept or refuse a dispatch generated from supply registered by this block.
     *
     * <p>Returning {@code amount} is a promise, exactly as it is for an asynchronous provider
     * module: the implementation remains responsible for eventually injecting the goods toward
     * {@code requester}, tagged with {@code deliveryId}. Returning {@code 0} means the dispatch
     * was not accepted at all.
     */
    long onNetworkDispatch(BlockPos requester, IItemKey item, long amount, UUID deliveryId);
}

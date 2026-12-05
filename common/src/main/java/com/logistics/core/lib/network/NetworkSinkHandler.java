package com.logistics.core.lib.network;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;

/**
 * A non-pipe block adjacent to a pipe that can act as a fallback network sink.
 *
 * <p>Fallback sinks are considered only after every ordinary sink in the network. The pipe position
 * remains the routing destination because the pipe graph cannot contain non-pipe blocks; when cargo
 * arrives there, the router hands it toward this adjacent handler.
 */
public interface NetworkSinkHandler {
    /** Whether this block accepts {@code stack} as network cargo at all. */
    boolean acceptsNetworkSink(BlockPos pipePos, ItemStack stack);

    /** Whether this block can take the whole stack right now. */
    boolean hasRoomForNetworkSink(BlockPos pipePos, ItemStack stack);
}

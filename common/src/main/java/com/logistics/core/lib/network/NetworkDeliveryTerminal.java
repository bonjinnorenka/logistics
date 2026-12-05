package com.logistics.core.lib.network;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;

/**
 * A non-pipe block adjacent to a pipe that is the intended terminal for ordered network cargo.
 *
 * <p>The pipe position remains the routing destination because the pipe graph cannot contain the
 * terminal block. Implementations let the router choose the correct face deterministically instead
 * of treating arrival at the pipe as an unrouted packet.
 */
public interface NetworkDeliveryTerminal {
    /** Whether this terminal is presently owed {@code stack} by an order routed to {@code pipePos}. */
    boolean acceptsNetworkDelivery(BlockPos pipePos, ItemStack stack);

    /** Whether this terminal can take the whole ordered stack right now. */
    boolean hasRoomForNetworkDelivery(BlockPos pipePos, ItemStack stack);
}

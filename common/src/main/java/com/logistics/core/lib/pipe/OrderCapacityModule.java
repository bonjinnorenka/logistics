package com.logistics.core.lib.pipe;

import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;

/**
 * Module hook for destinations whose real insertion capacity differs from generic storage
 * capability simulation (for example a crafter recipe distributes ingredients across slots).
 */
public interface OrderCapacityModule extends Module {
    /**
     * Exact insertable capacity for {@code stack} through {@code direction}, or a negative value
     * when this module has no opinion and generic storage simulation should be used.
     */
    long insertableForOrder(PipeContext ctx, ItemStack stack, Direction direction);
}

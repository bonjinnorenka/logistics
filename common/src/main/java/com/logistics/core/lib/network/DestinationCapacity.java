package com.logistics.core.lib.network;

import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

/**
 * A live snapshot of where an order routed to a pipe would physically be inserted and how much
 * of the ordered item that destination can accept right now.
 *
 * @param inventory physical inventory backing the destination, or {@code null} when unknown
 * @param insertableAmount currently insertable amount of the probed item
 * @param minimumSlotCapacity smallest positive exposed slot capacity, or {@code 0} when unknown
 */
public record DestinationCapacity(@Nullable BlockPos inventory, long insertableAmount, long minimumSlotCapacity) {
    public DestinationCapacity {
        if (insertableAmount < 0) {
            throw new IllegalArgumentException("insertable amount must be non-negative");
        }
        if (minimumSlotCapacity < 0) {
            throw new IllegalArgumentException("minimum slot capacity must be non-negative");
        }
    }

    public DestinationCapacity(@Nullable BlockPos inventory, long insertableAmount) {
        this(inventory, insertableAmount, 0);
    }

    /** Capacity is unknown; callers keep the historical permissive routing semantics. */
    public static DestinationCapacity unknown(@Nullable BlockPos inventory) {
        return new DestinationCapacity(inventory, Long.MAX_VALUE);
    }
}

package com.logistics.core.lib.network;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * A standing order for items. Placed by requesters (supplier/requester pipes or crafting modules).
 * Persists in the network until explicitly cancelled or fulfilled via notifyDelivery.
 * Replaces ItemRequest + LogisticsOrder.
 */
public record Order(
        UUID id,
        IItemKey item,
        long amount,
        BlockPos requester,
        FulfillmentMode fulfillmentMode,
        OrderPurpose purpose,
        @Nullable BlockPos destinationInventory) {

    public Order(UUID id, IItemKey item, long amount, BlockPos requester, FulfillmentMode fulfillmentMode) {
        this(id, item, amount, requester, fulfillmentMode, OrderPurpose.REQUEST, null);
    }

    public Order {
        if (id == null) throw new NullPointerException("id must not be null");
        if (item == null) throw new NullPointerException("item must not be null");
        if (requester == null) throw new NullPointerException("requester must not be null");
        if (fulfillmentMode == null) throw new NullPointerException("fulfillmentMode must not be null");
        if (purpose == null) throw new NullPointerException("purpose must not be null");
        if (amount <= 0) throw new IllegalArgumentException("amount must be positive, got: " + amount);
    }
}

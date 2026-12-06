package com.logistics.pipe.requester;

import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.UUID;

/** Server-authoritative result of one manual requester order. */
public record OrderRequestResult(Status status, UUID orderId, long available, List<MissingItem> missing) {
    public enum Status {
        ACCEPTED,
        INSUFFICIENT_STOCK,
        MISSING_INGREDIENTS,
        NO_SUPPLY,
        INSUFFICIENT_ENERGY,
        INVALID_AMOUNT,
        INVALID_REQUESTER,
        RATE_LIMITED,
        DUPLICATE_REQUEST,
        UNKNOWN_FAILURE
    }

    public record MissingItem(ItemStack item, long amount) {}

    public static OrderRequestResult accepted(UUID orderId) {
        return new OrderRequestResult(Status.ACCEPTED, orderId, 0, List.of());
    }

    public static OrderRequestResult simple(Status status) {
        return new OrderRequestResult(status, null, 0, List.of());
    }
}

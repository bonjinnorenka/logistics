package com.logistics.core.lib.network;

import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.BlockPos;

import java.util.List;
import java.util.UUID;

/**
 * Read-only diagnostic view of one network order.
 *
 * <p>Amounts are facts from the network controller, not inferred success or failure. An order may
 * have both queued and in-transit quantities when it is being filled in portions.
 */
public record OrderSnapshot(
        UUID orderId,
        IItemKey item,
        long queued,
        long inTransit,
        long delivered,
        long reserved,
        List<BlockPos> providers,
        BlockPos requester,
        List<IItemKey> missing,
        String state,
        long createdAt,
        long updatedAt) {

    public OrderSnapshot(
            UUID orderId,
            IItemKey item,
            long queued,
            long inTransit,
            long delivered,
            long reserved,
            List<BlockPos> providers,
            BlockPos requester,
            List<IItemKey> missing) {
        this(orderId, item, queued, inTransit, delivered, reserved, providers, requester, missing,
                "", 0L, 0L);
    }

    public OrderSnapshot {
        providers = List.copyOf(providers);
        missing = List.copyOf(missing);
    }

    /** Total originally owed, reconstructed from the live portions plus what already arrived. */
    public long ordered() {
        return queued + inTransit + delivered;
    }

    public long undelivered() {
        return queued + inTransit;
    }

    /** Translation-key suffix describing the live portions without guessing terminal success. */
    public String stateKey() {
        if (queued > 0 && inTransit > 0) return "processing";
        if (inTransit > 0) return "in_transit";
        if (queued > 0) return missing.isEmpty() ? "waiting" : "missing_ingredients";
        if (!state.isEmpty()) return state;
        return delivered > 0 ? "delivering" : "unknown";
    }
}

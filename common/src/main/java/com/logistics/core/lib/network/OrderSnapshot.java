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
        long updatedAt,
        long requested,
        long failed,
        long interrupted) {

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
                "", 0L, 0L, queued + inTransit + delivered, 0L, 0L);
    }

    /** Compatibility constructor for snapshots created before independent terminal accounting existed. */
    public OrderSnapshot(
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
        this(orderId, item, queued, inTransit, delivered, reserved, providers, requester, missing,
                state, createdAt, updatedAt, queued + inTransit + delivered, 0L, 0L);
    }

    public OrderSnapshot {
        providers = List.copyOf(providers);
        missing = List.copyOf(missing);
    }

    /** Total originally requested. Live snapshots also carry the controller's original amount. */
    public long ordered() {
        return requested > 0 ? requested : queued + inTransit + delivered;
    }

    /** Amount still owed to the requester, excluding portions known failed or interrupted. */
    public long undelivered() {
        return Math.max(0L, ordered() - delivered - failed - interrupted);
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

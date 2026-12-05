package com.logistics.core.lib.network;

import com.logistics.core.lib.storage.IItemKey;
import java.util.UUID;

/**
 * Receiver adjacent to a delivery pipe that wants to know when one of its network orders has been
 * committed to a provider dispatch queue or physical pipe cargo.
 */
public interface NetworkOrderDispatchObserver {
    void onNetworkOrderDispatched(UUID orderId, IItemKey item, long amount);
}

package com.logistics.pipe.remote;

import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * What the hub can currently offer an edge: stock on hand, and whether an item is craftable.
 *
 * <h2>Display only</h2>
 * Everything here is a snapshot for the edge to show and to pre-filter with. It is never the
 * authority on whether an order will be filled — only the hub's own placement, against the live
 * network, decides that. An edge acting on a stale "in stock" reading is rejected there.
 *
 * <p>A craftable item reports infinite availability (the network can produce as many as its
 * ingredients allow), which is why {@link ItemStock#craftable()} is a separate flag rather than
 * being encoded as a large number: a number that means "unbounded" eventually gets arithmetic.
 */
public final class RemoteStockLookup {

    /** What is known about one item. */
    public record ItemStock(@Nullable Long available, boolean craftable) {
        public static ItemStock of(long available, boolean craftable) {
            return new ItemStock(available, craftable);
        }

        /** How many the hub can hand over right now: stock plus anything craftable. */
        public boolean canSupply(long amount) {
            return craftable || (available != null && available >= amount);
        }
    }

    private final @Nullable ILogisticsNetwork network;
    private final @Nullable String unavailableReason;

    private RemoteStockLookup(@Nullable ILogisticsNetwork network, @Nullable String unavailableReason) {
        this.network = network;
        this.unavailableReason = unavailableReason;
    }

    public static RemoteStockLookup of(ILogisticsNetwork network) {
        return new RemoteStockLookup(network, null);
    }

    public static RemoteStockLookup unavailable(String reason) {
        return new RemoteStockLookup(null, reason);
    }

    public boolean isAvailable() {
        return network != null;
    }

    @Nullable
    public String unavailableReason() {
        return unavailableReason;
    }

    /**
     * Query one item.
     *
     * @return stock information, or {@code null} when the hub has no network to ask
     */
    @Nullable
    public ItemStock query(ItemStack item) {
        if (network == null || item.isEmpty()) return null;

        long amount = network.getAvailableAmount(item);
        // Long.MAX_VALUE is the network's "a crafter can make this" marker.
        if (amount == Long.MAX_VALUE) return ItemStock.of(0, true);
        return ItemStock.of(amount, false);
    }

    /**
     * Every item the hub can hand over right now, with its amount.
     *
     * <p>A missing network yields an empty map rather than an exception: "the hub has nothing to
     * show" is an everyday state of an unpaired or unloaded pair.
     */
    public java.util.Map<ItemStack, Long> snapshot() {
        if (network == null) return java.util.Map.of();
        return network.getAllAvailableItems();
    }

    /**
     * Supply facts with physical stock and crafting capability kept separate. This is the remote
     * proxy's input; {@link #snapshot()} remains the legacy stock-display aggregate.
     */
    public java.util.Map<com.logistics.core.lib.storage.IItemKey,
            com.logistics.core.lib.network.SupplyCapability> capabilitySnapshot() {
        if (network == null) return java.util.Map.of();
        return network.getSupplyCapabilities();
    }

    /**
     * Whether the network could ever satisfy the request, stock or crafting alike.
     *
     * <p>Uses the same check the placement uses, so a search result that says "yes" and a placement
     * that refuses cannot disagree for long-lived reasons.
     */
    public boolean canEverSupply(ItemStack item, long amount) {
        if (network == null || item.isEmpty()) return false;
        return network.getMissingIngredients(ItemStorageLookup.of(item), amount).isEmpty();
    }

    /** The central network's own missing-ingredient verdict, for proxy crafting checks. */
    public java.util.List<com.logistics.core.lib.storage.IItemKey> missingIngredients(ItemStack item, long amount) {
        if (network == null || item.isEmpty()) return java.util.List.of(ItemStorageLookup.of(item));
        return network.getMissingIngredients(ItemStorageLookup.of(item), amount);
    }
}

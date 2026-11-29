package com.logistics.pipe.remote.entity;

import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.NetworkInjection;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Central end of a gateway pair.
 *
 * <p>Two jobs, in opposite directions:
 * <ul>
 *   <li><b>Outbound</b> (inherited): carry orders from the edge across.</li>
 *   <li><b>Inbound</b> (Phase 3): take items the edge delivered and put them into the central
 *       logistics network, where the existing sinks and default route store them. The hub never
 *       picks a destination itself.</li>
 * </ul>
 *
 * <p>When the network has nowhere to put an item — no sink registered, or the sinks are full — the
 * item stays in the received slots and is retried next tick. Nothing is ever sent back to the edge
 * unasked.
 */
public class HubGatewayBlockEntity extends AbstractGatewayBlockEntity {

    /** How many received slots to try to drain per tick, so one busy slot cannot starve the rest. */
    private static final int DRAIN_PER_TICK = 9;

    public HubGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
    }

    @Override
    public GatewayRole role() {
        return GatewayRole.HUB;
    }

    /**
     * Push received items into the central network.
     *
     * <p>Each stack is only removed from its slot once the injection actually happened, so a full or
     * unconnected network simply leaves it there.
     */
    @Override
    protected void serverTickExtra() {
        if (!(level instanceof ServerLevel serverLevel)) return;

        var inventory = receivedInventory();
        int budget = DRAIN_PER_TICK;
        for (int slot = 0; slot < inventory.getContainerSize() && budget > 0; slot++) {
            var stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;

            NetworkInjection.Result result = NetworkInjection.inject(serverLevel, worldPosition, stack);
            if (!result.isSuccess()) {
                // No sink, no network, or the pipe is backed up. Hold and retry; do not drop.
                continue;
            }

            stack.shrink(result.injected());
            if (stack.isEmpty()) inventory.setItem(slot, net.minecraft.world.item.ItemStack.EMPTY);
            // setItem marks the component changed, but the shrink path above may not, so mark the
            // block entity itself to guarantee the new count reaches disk.
            setChanged();
            budget--;
        }
    }

    // ==================== Phase 3: edge-side intake reaches here ====================

    /**
     * Accept a stack the paired edge is sending for central storage.
     *
     * <p>Called by the edge on the same server thread. Return of {@code 0} means the hub could not
     * take it and the edge must keep it — the two ends therefore agree on where every item is.
     *
     * @return how many items were accepted into the received slots
     */
    public long acceptFromEdge(net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty()) return 0;
        if (!belongsToPartner()) return 0;

        var storage = itemStorage(null);
        if (storage == null) return 0;

        long inserted = storage.insert(
                com.logistics.core.lib.storage.ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted > 0) {
            // Received items are marked dirty here rather than waiting for the drain, so a crash
            // between arrival and injection still finds them on disk.
            setChanged();
            markDirtyAndSync();
        }
        return inserted;
    }

    /** {@code true} when the caller is this hub's paired edge. */
    private boolean belongsToPartner() {
        GatewayPairRegistry.Endpoint partner = counterpart();
        return partner != null && partner.role() == GatewayRole.EDGE;
    }
}

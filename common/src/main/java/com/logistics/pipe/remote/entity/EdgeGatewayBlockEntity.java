package com.logistics.pipe.remote.entity;

import com.logistics.pipe.remote.EdgeSendQueue;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.GatewayNetworkResolver;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Branch end of a gateway pair.
 *
 * <p>Phase 3 gives the edge a <b>send port</b>: an inventory adjacent pipes can push into. Whatever
 * arrives there is queued for the central network and handed to the hub on the next tick, where the
 * hub's sinks store it.
 *
 * <h2>Why a separate queue</h2>
 * Received slots (items the hub sent us) and the send queue (items we are sending) are kept apart so
 * "has my item reached the centre?" has one answer, and so an item arriving from the hub is never
 * mistaken for one waiting to go back to it. Except for the explicit send port, nothing is sent to
 * the hub unprompted — in particular the hub never pushes unordered items here, and this end never
 * echoes back what it received.
 */
public class EdgeGatewayBlockEntity extends AbstractGatewayBlockEntity {

    private static final String TAG_SEND = "send";

    /** How many stacks may leave for the hub per tick. */
    private static final int SEND_PER_TICK = 4;

    private final EdgeSendQueue sendQueue = new EdgeSendQueue();
    private final SendPortStorage sendPort = new SendPortStorage();

    public EdgeGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(pos, state);
        sendQueue.onChange(this::setChanged);
    }

    @Override
    public GatewayRole role() {
        return GatewayRole.EDGE;
    }

    // ==================== Send port ====================

    /**
     * The inventory pipes push produce into.
     *
     * <p>Exposed on every side (the gateway is not face-selective) because a player's machine can be
     * pointing at any of them. The base class's received slots are deliberately <em>not</em> part of
     * this port: they belong to inbound traffic.
     */
    public com.logistics.core.lib.storage.IItemStorage sendPort() {
        return sendPort;
    }

    public EdgeSendQueue getSendQueue() {
        return sendQueue;
    }

    /**
     * Accept a stack into the send queue.
     *
     * <p>Refuses when the queue is full rather than evicting, so backpressure reaches whatever is
     * feeding the port instead of items silently disappearing.
     *
     * @return how many items were queued (0 when full)
     */
    public long enqueueForHub(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        long accepted = sendQueue.offer(stack, stack.getCount());
        if (accepted > 0) markDirtyAndSync();
        return accepted;
    }

    private final class SendPortStorage implements com.logistics.core.lib.storage.IItemStorage {
        @Override
        public long insert(com.logistics.core.lib.storage.IItemKey item, long maxAmount, boolean simulate) {
            if (maxAmount <= 0) return 0;
            ItemStack stack = item.toStack((int) Math.min(maxAmount, Integer.MAX_VALUE));
            long room = Math.min(sendQueue.roomFor(stack), maxAmount);
            if (room <= 0) return 0;
            if (simulate) return room;
            return sendQueue.offer(stack, (int) room);
        }

        /** Extraction is not offered: the queue belongs to the hub, not to local pipes. */
        @Override
        public long extract(com.logistics.core.lib.storage.IItemKey item, long maxAmount, boolean simulate) {
            return 0;
        }

        @Override
        public Iterable<com.logistics.core.lib.storage.IItemView> contents() {
            java.util.List<com.logistics.core.lib.storage.IItemView> views = new java.util.ArrayList<>();
            for (EdgeSendQueue.Entry entry : sendQueue.entries()) {
                views.add(new com.logistics.core.lib.storage.IItemView() {
                    @Override
                    public com.logistics.core.lib.storage.IItemKey resource() {
                        return entry.key();
                    }

                    @Override
                    public long amount() {
                        return entry.stack().getCount();
                    }
                });
            }
            return views;
        }
    }

    // ==================== Tick ====================

    /**
     * Hand queued items to the hub.
     *
     * <p>Delivery is a direct same-thread call: no acknowledgement, no in-flight state. Only what the
     * hub actually accepted is removed from the queue, so the two ends always agree on the total.
     */
    @Override
    protected void serverTickExtra() {
        if (!(level instanceof ServerLevel serverLevel)) return;

        GatewayPairRegistry.Endpoint partner = counterpart();
        if (partner == null) return;

        // A looped pair would hand the same item back and forth; hold instead.
        ServerLevel partnerLevel = IItemStorageTarget.levelOn(serverLevel.getServer(), partner.where());
        if (partnerLevel != null && GatewayNetworkResolver.wouldLoop(
                serverLevel, worldPosition, partnerLevel, partner.where().pos())) {
            return;
        }

        int budget = SEND_PER_TICK;
        while (budget-- > 0) {
            EdgeSendQueue.Entry head = sendQueue.peek();
            if (head == null) break;

            HubGatewayBlockEntity hub = IItemStorageTarget.hubAt(serverLevel.getServer(), partner.where());
            if (hub == null) break;

            long accepted = hub.acceptFromEdge(head.stack());
            if (accepted <= 0) break; // hub full: hold the queue, retry next tick

            int moved = (int) Math.min(accepted, head.stack().getCount());
            sendQueue.consumeHead(moved);
        }
    }

    // ==================== Persistence ====================

    @Override
    protected void saveLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveLogisticsData(tag, registries);
        CompoundTag sendTag = new CompoundTag();
        sendQueue.save(sendTag, registries);
        tag.put(TAG_SEND, sendTag);
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        int problems = sendQueue.load(tag.getCompound(TAG_SEND), registries);
        if (problems > 0) {
            com.logistics.LogisticsMod.LOGGER.warn(
                    "[Edge gateway @ {}] {} outgoing stack(s) could not be restored; kept in the save",
                    worldPosition, problems);
            setChanged();
        }
    }

    /** Test and diagnostics hook: what is waiting to leave. */
    @Nullable
    public ItemStack peekOutgoing() {
        EdgeSendQueue.Entry head = sendQueue.peek();
        return head == null ? null : head.stack();
    }
}

package com.logistics.pipe.remote;

import java.util.Objects;
import java.util.UUID;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * One order a remote edge placed against the central network.
 *
 * <h2>Two ids, on purpose</h2>
 * <ul>
 *   <li>{@code requestId} — chosen by the edge. It identifies the player's request and survives
 *       re-sends, retries and upstream re-issues. This is what protects against double ordering.</li>
 *   <li>{@code networkOrderId} — chosen by {@code NetworkController.placeOrder}. It identifies one
 *       attempt to source the goods and is replaced when upstream re-issues an order after a failed
 *       delivery. It is deliberately not used as the request's identity.</li>
 * </ul>
 *
 * <p>Conflating the two is what makes remote ordering fragile: a re-issued network order looks like a
 * brand new order, and a re-sent request looks like a second one.
 *
 * <p>The hub is the authority for whether an order can be filled. The edge's stock cache is a view of
 * what was available when it was captured, never a promise.
 */
public final class RemoteOrder {

    /**
     * Lifecycle of a remote order.
     *
     * <p>{@link #ARRIVED_AT_HUB} and {@link #ARRIVED_AT_EDGE} are separate states because the two
     * are different facts: goods sitting at the hub are not goods delivered to the branch.
     */
    public enum State {
        /** Accepted by the hub and placed with the network. */
        PLACED,
        /** The network refused it outright (nothing could ever satisfy it). */
        REJECTED,
        /** Goods have physically reached the hub and are waiting to cross. */
        ARRIVED_AT_HUB,
        /** Goods have physically reached the edge. Terminal success. */
        ARRIVED_AT_EDGE,
        /** Abandoned; anything already delivered is still dropped rather than lost. */
        CANCELLED
    }

    private static final String TAG_REQUEST = "request";
    private static final String TAG_NETWORK_ORDER = "networkOrder";
    private static final String TAG_ITEM = "item";
    private static final String TAG_REQUESTED = "requested";
    private static final String TAG_DELIVERED = "delivered";
    private static final String TAG_STATE = "state";

    private final UUID requestId;
    private final IItemKey item;
    private final long requested;
    private final State state;
    private final long delivered;
    /** The live network order, or {@code null} before placement / after a cancel. */
    @Nullable
    private final UUID networkOrderId;

    public RemoteOrder(UUID requestId, IItemKey item, long requested, State state, long delivered,
            @Nullable UUID networkOrderId) {
        this.requestId = Objects.requireNonNull(requestId, "requestId");
        this.item = Objects.requireNonNull(item, "item");
        this.requested = requested;
        this.state = Objects.requireNonNull(state, "state");
        this.delivered = delivered;
        this.networkOrderId = networkOrderId;
    }

    public static RemoteOrder placed(UUID requestId, IItemKey item, long requested, UUID networkOrderId) {
        return new RemoteOrder(requestId, item, requested, State.PLACED, 0, networkOrderId);
    }

    public UUID requestId() {
        return requestId;
    }

    public IItemKey item() {
        return item;
    }

    public long requested() {
        return requested;
    }

    public long delivered() {
        return delivered;
    }

    public State state() {
        return state;
    }

    @Nullable
    public UUID networkOrderId() {
        return networkOrderId;
    }

    /** How much is still owed to the edge. */
    public long outstanding() {
        return Math.max(0, requested - delivered);
    }

    public boolean isOpen() {
        return state == State.PLACED || state == State.ARRIVED_AT_HUB;
    }

    public RemoteOrder withState(State next) {
        return new RemoteOrder(requestId, item, requested, next, delivered, networkOrderId);
    }

    /**
     * Replace the network order id after upstream re-issued it.
     *
     * <p>The request identity does not change: the same goods are being pursued by a new attempt.
     */
    public RemoteOrder withNetworkOrder(@Nullable UUID newOrderId) {
        return new RemoteOrder(requestId, item, requested, state, delivered, newOrderId);
    }

    /**
     * Record goods that actually reached the edge.
     *
     * <p>Never records more than was requested, so a duplicated delivery cannot inflate the count.
     */
    public RemoteOrder withDelivered(long more) {
        long total = Math.min(requested, delivered + Math.max(0, more));
        State next = total >= requested ? State.ARRIVED_AT_EDGE : state;
        return new RemoteOrder(requestId, item, requested, next, total, networkOrderId);
    }

    // ==================== NBT ====================

    public CompoundTag save(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        tag.putString(TAG_REQUEST, requestId.toString());
        ItemStack.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), item.toStack(1))
                .result()
                .ifPresent(encoded -> tag.put(TAG_ITEM, encoded));
        tag.putLong(TAG_REQUESTED, requested);
        tag.putLong(TAG_DELIVERED, delivered);
        tag.putString(TAG_STATE, state.name());
        if (networkOrderId != null) tag.putString(TAG_NETWORK_ORDER, networkOrderId.toString());
        return tag;
    }

    @Nullable
    public static RemoteOrder load(CompoundTag tag, HolderLookup.Provider registries) {
        UUID requestId;
        try {
            requestId = UUID.fromString(tag.getString(TAG_REQUEST));
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!tag.contains(TAG_ITEM)) return null;

        ItemStack stack = ItemStack.CODEC
                .parse(registries.createSerializationContext(NbtOps.INSTANCE), tag.get(TAG_ITEM))
                .result()
                .orElse(ItemStack.EMPTY);
        if (stack.isEmpty()) return null;

        State state;
        try {
            state = State.valueOf(tag.getString(TAG_STATE));
        } catch (IllegalArgumentException e) {
            state = State.PLACED;
        }

        UUID networkOrderId = null;
        if (tag.contains(TAG_NETWORK_ORDER)) {
            try {
                networkOrderId = UUID.fromString(tag.getString(TAG_NETWORK_ORDER));
            } catch (IllegalArgumentException ignored) {
                // A missing network order is recoverable: the hub treats it as "needs re-placement".
            }
        }

        return new RemoteOrder(requestId, ItemStorageLookup.of(stack), tag.getLong(TAG_REQUESTED),
                state, tag.getLong(TAG_DELIVERED), networkOrderId);
    }

    @Override
    public String toString() {
        return "RemoteOrder[" + requestId + " " + item + " " + delivered + "/" + requested + " " + state + "]";
    }
}

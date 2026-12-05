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
    private static final String TAG_RECEIVED_AT_HUB = "receivedAtHub";
    private static final String TAG_COMMITTED_AT_CENTRAL = "committedAtCentral";
    private static final String TAG_DELIVERED = "delivered";
    private static final String TAG_STATE = "state";

    private final UUID requestId;
    private final IItemKey item;
    private final long requested;
    private final State state;
    /** Goods that physically reached the hub — not yet, by itself, delivered to the branch. */
    private final long receivedAtHub;
    /** Goods committed to provider dispatch queues or pipe cargo by the central network. */
    private final long committedAtCentral;
    /** Goods the edge actually accepted. The only counter that means "the order is done". */
    private final long deliveredToEdge;
    /** The live network order, or {@code null} before placement / after a cancel. */
    @Nullable
    private final UUID networkOrderId;

    public RemoteOrder(UUID requestId, IItemKey item, long requested, State state, long receivedAtHub,
            long deliveredToEdge, @Nullable UUID networkOrderId) {
        this(requestId, item, requested, state, receivedAtHub, deliveredToEdge, networkOrderId, receivedAtHub);
    }

    public RemoteOrder(UUID requestId, IItemKey item, long requested, State state, long receivedAtHub,
            long deliveredToEdge, @Nullable UUID networkOrderId, long committedAtCentral) {
        this.requestId = Objects.requireNonNull(requestId, "requestId");
        this.item = Objects.requireNonNull(item, "item");
        this.requested = requested;
        this.state = Objects.requireNonNull(state, "state");
        this.receivedAtHub = Math.min(requested, receivedAtHub);
        this.deliveredToEdge = Math.min(this.receivedAtHub, deliveredToEdge);
        this.networkOrderId = networkOrderId;
        this.committedAtCentral = Math.max(this.receivedAtHub, Math.min(requested, committedAtCentral));
    }

    public static RemoteOrder placed(UUID requestId, IItemKey item, long requested, UUID networkOrderId) {
        return new RemoteOrder(requestId, item, requested, State.PLACED, 0, 0, networkOrderId);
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

    /** Goods that reached the hub. */
    public long receivedAtHub() {
        return receivedAtHub;
    }

    /** Goods the central network has committed to a persisted provider queue or physical cargo. */
    public long committedAtCentral() {
        return committedAtCentral;
    }

    /** Committed goods that have not physically reached the hub yet. */
    public long outstandingCommittedToHub() {
        return Math.max(0, committedAtCentral - receivedAtHub);
    }

    /** Requested goods the central network has not committed to any provider queue or cargo yet. */
    public long outstandingUncommittedToHub() {
        return Math.max(0, requested - committedAtCentral);
    }

    /** Goods the edge accepted — the only "the order arrived" number. */
    public long deliveredToEdge() {
        return deliveredToEdge;
    }

    /** Kept for callers that mean "arrived at the branch". */
    public long delivered() {
        return deliveredToEdge;
    }

    /** Goods still owed to the branch. */
    public long outstandingToEdge() {
        return Math.max(0, requested - deliveredToEdge);
    }

    /** Goods still owed by the central network to the hub. */
    public long outstandingAtHub() {
        return Math.max(0, requested - receivedAtHub);
    }

    public State state() {
        return state;
    }

    @Nullable
    public UUID networkOrderId() {
        return networkOrderId;
    }

    /** How much is still owed somewhere in the chain. */
    public long outstanding() {
        return outstandingToEdge();
    }

    public boolean isOpen() {
        return state == State.PLACED || state == State.ARRIVED_AT_HUB;
    }

    public RemoteOrder withState(State next) {
        return new RemoteOrder(requestId, item, requested, next, receivedAtHub, deliveredToEdge, networkOrderId, committedAtCentral);
    }

    /**
     * Replace the network order id after upstream re-issued it.
     *
     * <p>The request identity does not change: the same goods are being pursued by a new attempt.
     */
    public RemoteOrder withNetworkOrder(@Nullable UUID newOrderId) {
        return new RemoteOrder(requestId, item, requested, state, receivedAtHub, deliveredToEdge, newOrderId, committedAtCentral);
    }

    /**
     * Record goods that physically reached the hub.
     *
     * <p>This is NOT delivery. The goods still have to cross to the branch, and only then may the
     * order be called done — a hub holding the goods while the edge is full is a different fact.
     */
    public RemoteOrder withReceivedAtHub(long more) {
        long total = Math.min(requested, receivedAtHub + Math.max(0, more));
        RemoteOrder next = new RemoteOrder(requestId, item, requested, State.ARRIVED_AT_HUB, total,
                deliveredToEdge, networkOrderId, committedAtCentral);
        return next.completesIfDone();
    }

    /**
     * Record goods the edge accepted.
     *
     * <p>Only this counter can complete an order: {@code ARRIVED_AT_EDGE} means the branch has the
     * goods, which is the only claim the edge's player can check.
     */
    public RemoteOrder withDeliveredToEdge(long more) {
        long total = Math.min(receivedAtHub, deliveredToEdge + Math.max(0, more));
        RemoteOrder next = new RemoteOrder(requestId, item, requested, state, receivedAtHub, total,
                networkOrderId, committedAtCentral);
        return next.completesIfDone();
    }

    /** Mark complete only when the edge has everything; a full edge must never look finished. */
    private RemoteOrder completesIfDone() {
        if (deliveredToEdge < requested) return this;
        return new RemoteOrder(requestId, item, requested, State.ARRIVED_AT_EDGE, receivedAtHub,
                deliveredToEdge, networkOrderId, committedAtCentral);
    }

    /**
     * Record central-network dispatch commitment. Provider dispatch queues and travelling cargo are
     * both persisted, so this amount is the part of an interrupted order that must be restored as
     * in flight rather than ordered again.
     */
    public RemoteOrder withCommittedAtCentral(long total) {
        long bounded = Math.max(committedAtCentral, Math.min(requested, total));
        return new RemoteOrder(requestId, item, requested, state, receivedAtHub, deliveredToEdge,
                networkOrderId, bounded);
    }

    // ==================== NBT ====================

    public CompoundTag save(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        tag.putString(TAG_REQUEST, requestId.toString());
        ItemStack.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), item.toStack(1))
                .result()
                .ifPresent(encoded -> tag.put(TAG_ITEM, encoded));
        tag.putLong(TAG_REQUESTED, requested);
        tag.putLong(TAG_RECEIVED_AT_HUB, receivedAtHub);
        tag.putLong(TAG_COMMITTED_AT_CENTRAL, committedAtCentral);
        tag.putLong(TAG_DELIVERED, deliveredToEdge);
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
                state, tag.getLong(TAG_RECEIVED_AT_HUB), tag.getLong(TAG_DELIVERED), networkOrderId,
                tag.contains(TAG_COMMITTED_AT_CENTRAL)
                        ? tag.getLong(TAG_COMMITTED_AT_CENTRAL) : tag.getLong(TAG_RECEIVED_AT_HUB));
    }

    @Override
    public String toString() {
        return "RemoteOrder[" + requestId + " " + item + " hub=" + receivedAtHub + " edge=" + deliveredToEdge
                + "/" + requested + " " + state + "]";
    }
}

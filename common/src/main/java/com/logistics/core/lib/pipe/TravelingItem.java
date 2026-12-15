package com.logistics.core.lib.pipe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * Represents an item traveling through the pipe network.
 * Items move along pipe edges from one connection point to another.
 */
public class TravelingItem {
    /**
     * Default minimum speed for items in pipes.
     * Used as the CODEC default when no speed is stored (e.g. legacy saves).
     */
    public static final float DEFAULT_MIN_SPEED = 0.02f;


    /**
     * Default TTL for items with a destination (6000 ticks = 5 minutes at 20 TPS).
     * Decremented each tick; when it reaches 0 the destination is cleared so the item
     * falls back to default routing rather than being permanently stuck.
     */
    private static final int ITEM_TTL = 6000;
    /**
     * Progress threshold where routing decisions are made (item reaches pipe center).
     */
    public static final float ROUTE_POINT = 0.5f;

    /**
     * Progress threshold where server transfers item to next pipe/inventory.
     */
    public static final float SERVER_EXIT_THRESHOLD = 1.0f;

    /**
     * Progress threshold where client removes item from rendering (visual buffer to prevent flicker).
     */
    public static final float CLIENT_EXIT_THRESHOLD = 1.3f;
    /**
     * Codec used for saving/loading TravelingItem via ReadView/WriteView (1.21.8+).
     */
    public static final Codec<TravelingItem> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    ItemStack.CODEC.fieldOf("item").forGetter(t -> t.stack),
                    Codec.INT
                            .fieldOf("direction")
                            .xmap(Direction::from3DDataValue, Direction::get3DDataValue)
                            .forGetter(t -> t.direction),
                    Codec.FLOAT
                            .optionalFieldOf("speed", DEFAULT_MIN_SPEED)
                            .forGetter(t -> t.speed),
                    Codec.FLOAT.optionalFieldOf("progress", 0.0f).forGetter(t -> t.progress),
                    Codec.BOOL.optionalFieldOf("routed", false).forGetter(t -> t.routed),
                    BlockPos.CODEC.optionalFieldOf("destination").forGetter(t -> java.util.Optional.ofNullable(t.destination)),
                    Codec.INT.optionalFieldOf("ttl", ITEM_TTL).forGetter(t -> t.remainingTtl),
                    Codec.BOOL.optionalFieldOf("remoteOrderDelivery", false).forGetter(t -> t.remoteOrderDelivery),
                    Codec.BOOL.optionalFieldOf("fallbackSinkDelivery", false).forGetter(t -> t.fallbackSinkDelivery),
                    Codec.BOOL.optionalFieldOf("providerReturnDelivery", false).forGetter(t -> t.providerReturnDelivery),
                    Codec.STRING.xmap(java.util.UUID::fromString, java.util.UUID::toString)
                            .optionalFieldOf("deliveryId")
                            .forGetter(t -> java.util.Optional.ofNullable(t.deliveryId)),
                    Codec.LONG.optionalFieldOf("insertedAtGameTime", -1L).forGetter(t -> t.insertedAtGameTime))
            .apply(instance, TravelingItem::fromCodec));

    private static TravelingItem fromCodec(
            ItemStack stack, Direction direction, float speed, float progress, boolean routed,
            java.util.Optional<BlockPos> destination, int remainingTtl, boolean remoteOrderDelivery,
            boolean fallbackSinkDelivery, boolean providerReturnDelivery,
            java.util.Optional<java.util.UUID> deliveryId, long insertedAtGameTime) {
        TravelingItem item = new TravelingItem(stack, direction, speed);
        item.progress = progress;
        item.routed = routed;
        item.destination = destination.orElse(null);
        item.remainingTtl = remainingTtl;
        item.remoteOrderDelivery = remoteOrderDelivery;
        item.fallbackSinkDelivery = fallbackSinkDelivery;
        item.providerReturnDelivery = providerReturnDelivery;
        item.deliveryId = deliveryId.orElse(null);
        item.insertedAtGameTime = insertedAtGameTime;
        item.persistedCargo = true;
        return item;
    }

    private ItemStack stack;
    private float progress; // 0.0 = entering pipe, 1.0 = leaving pipe
    private Direction direction; // Direction of travel through current pipe
    private float speed; // Blocks per tick (varies by pipe material)
    private boolean routed; // True once the item has been routed at the center
    @Nullable private BlockPos destination; // Optional destination for network routing
    private int remainingTtl = ITEM_TTL; // Ticks remaining before destination is cleared (serialized)
    // Serialized so an unloaded chunk or server restart can reconcile this physical packet with
    // in-flight order accounting instead of treating it as anonymous cargo.
    @Nullable private UUID deliveryId;
    /**
     * Game time at which this item entered its current pipe. Server processing skips that same
     * tick so a 1.0 block/tick hand-off cannot cascade through several pipes according to block
     * entity tick order. Serialized so save/reload and client sync keep the same phase.
     */
    private long insertedAtGameTime = -1L;
    /**
     * Whether this packet is cargo already supplied through a remote gateway for a local order.
     * The flag lives only while the stack is a TravelingItem: once it enters the requester's
     * inventory it becomes ordinary stock again and may later be exported like any other item.
     */
    private boolean remoteOrderDelivery;
    /** Whether {@code destination} denotes a fallback sink endpoint rather than an order/requester. */
    private boolean fallbackSinkDelivery;
    /** Whether {@code destination} is the provider pipe chosen for rejected ordered cargo. */
    private boolean providerReturnDelivery;
    /** Transient evidence that this packet came out of storage during this boot and still needs reconciliation. */
    private transient boolean persistedCargo;
    /** Transient per-pipe id used only by compact client transit sync; never persisted. */
    private transient int syncId;
    /** Owning pipe aggregate observer; transient because cargo belongs to at most one pipe list. */
    @Nullable private transient IntConsumer countObserver;

    public TravelingItem(ItemStack stack, Direction direction, float speed) {
        this.stack = stack.copy();
        this.progress = 0.0f;
        this.direction = direction;
        this.speed = speed;
        this.routed = false;
        this.destination = null;
    }

    /**
     * Create a TravelingItem with an explicit destination for network routing.
     */
    public TravelingItem(ItemStack stack, Direction direction, float speed, @Nullable BlockPos destination) {
        this(stack, direction, speed, destination, true);
    }

    /**
     * Creates cargo taking ownership of {@code stack} without copying it. The caller must not mutate
     * or reuse the stack afterward; this is restricted to hand-off paths that already create or move
     * a dedicated stack instance.
     */
    public static TravelingItem withOwnedStack(
            ItemStack stack, Direction direction, float speed, @Nullable BlockPos destination) {
        return new TravelingItem(stack, direction, speed, destination, false);
    }

    private TravelingItem(
            ItemStack stack, Direction direction, float speed, @Nullable BlockPos destination, boolean copyStack) {
        this.stack = copyStack ? stack.copy() : stack;
        this.progress = 0.0f;
        this.direction = direction;
        this.speed = speed;
        this.routed = false;
        this.destination = destination;
    }

    /**
     * Update the item's position along the pipe at the fixed speed of the pipe currently carrying it.
     * Any speed carried over from another pipe or an old save is replaced immediately; there is no
     * inertia, acceleration, drag, or exit-profile deceleration.
     *
     * @param fixedSpeed pipe-determined speed in blocks per tick
     * @return true if item reached the end of this pipe segment
     */
    public boolean tick(float fixedSpeed) {
        speed = sanitizeFixedSpeed(fixedSpeed);
        progress += speed;
        if (destination != null && remainingTtl > 0) remainingTtl--;
        return progress >= SERVER_EXIT_THRESHOLD;
    }

    /** Defensive guard for bypassed or corrupt config values; normal validation rejects them earlier. */
    private static float sanitizeFixedSpeed(float fixedSpeed) {
        if (!Float.isFinite(fixedSpeed) || fixedSpeed <= 0.0f) {
            return DEFAULT_MIN_SPEED;
        }
        return Math.min(fixedSpeed, SERVER_EXIT_THRESHOLD);
    }

    /**
     * Get the current position along the pipe (0.0 to 1.0)
     */
    public float getProgress() {
        return progress;
    }

    /**
     * Get the direction this item is traveling
     */
    public Direction getDirection() {
        return direction;
    }

    /**
     * Update direction without resetting progress (used for mid-pipe direction changes).
     */
    public void setDirection(Direction direction) {
        this.direction = direction;
        this.routed = true;
    }

    /**
     * Get the ItemStack being transported
     */
    public ItemStack getStack() {
        return stack;
    }

    /** Shrink this cargo through the owning pipe's count-observing mutation path. */
    public void shrinkStack(int amount) {
        int before = stack.getCount();
        stack.shrink(amount);
        notifyStackCountChanged(stack.getCount() - before);
    }

    /** Replace this cargo count through the owning pipe's count-observing mutation path. */
    public void setStackCount(int count) {
        int before = stack.getCount();
        stack.setCount(count);
        notifyStackCountChanged(stack.getCount() - before);
    }

    private void notifyStackCountChanged(int delta) {
        if (delta != 0 && countObserver != null) {
            countObserver.accept(delta);
        }
    }

    /** Internal ownership hook used by pipe cargo lists to keep their cached aggregate exact. */
    public void setCountObserver(@Nullable IntConsumer countObserver) {
        this.countObserver = countObserver;
    }

    /**
     * Get the movement speed (blocks per tick)
     */
    public float getSpeed() {
        return speed;
    }

    /**
     * Set the movement speed (when entering different pipe types)
     */
    public void setSpeed(float speed) {
        this.speed = speed;
    }

    /**
     * Set the current progress along the pipe (0.0 to 1.0).
     */
    public void setProgress(float progress) {
        this.progress = progress;
    }

    public boolean isRouted() {
        return routed;
    }

    public void setRouted(boolean routed) {
        this.routed = routed;
    }

    /**
     * Get the destination position for network routing.
     * @return Destination BlockPos, or null if not set
     */
    @Nullable
    public BlockPos getDestination() {
        return destination;
    }

    /**
     * Set the destination position for network routing.
     */
    public void setDestination(@Nullable BlockPos destination) {
        this.destination = destination;
        providerReturnDelivery = false;
    }

    /**
     * Returns true when the TTL has reached zero and the destination should be cleared.
     */
    public boolean isExpired() {
        return remainingTtl <= 0;
    }

    public int getRemainingTtl() {
        return remainingTtl;
    }

    public void setRemainingTtl(int remainingTtl) {
        this.remainingTtl = remainingTtl;
    }

    /**
     * Restart the delivery window. Called when the item is given a genuinely new delivery to make
     * after the old one was handed back: the TTL only counts down while a destination is set and
     * stops at zero, so an item that expired once would otherwise expire again at the very next pipe
     * center and hand the fresh order straight back.
     */
    public void resetTtl() {
        this.remainingTtl = ITEM_TTL;
    }

    /**
     * Delivery tracking ID. When non-null, PipeRuntime calls network.notifyDelivery() when
     * this item is physically inserted into an inventory.
     * Serialized with the traveling item so same-session chunk reloads preserve accounting.
     */
    @Nullable
    public UUID getDeliveryId() {
        return deliveryId;
    }

    public void setDeliveryId(@Nullable UUID deliveryId) {
        this.deliveryId = deliveryId;
    }

    /** Mark this packet as remote-order cargo that must not be attracted back to a gateway sink. */
    public void markRemoteOrderDelivery() {
        this.remoteOrderDelivery = true;
    }

    public boolean isRemoteOrderDelivery() {
        return remoteOrderDelivery;
    }

    /** Mark that this packet's destination was chosen as a non-pipe fallback sink endpoint. */
    public void markFallbackSinkDelivery() {
        this.fallbackSinkDelivery = true;
    }

    public boolean isFallbackSinkDelivery() {
        return fallbackSinkDelivery;
    }

    public void clearFallbackSinkDelivery() {
        this.fallbackSinkDelivery = false;
    }

    /** Mark that this packet is being returned to the provider pipe that committed it. */
    public void markProviderReturnDelivery() {
        this.providerReturnDelivery = true;
    }

    public boolean isProviderReturnDelivery() {
        return providerReturnDelivery;
    }

    public boolean isPersistedCargo() {
        return persistedCargo;
    }

    public void clearPersistedCargo() {
        persistedCargo = false;
    }

    public void copyPersistedCargoFrom(TravelingItem source) {
        persistedCargo = source.persistedCargo;
    }

    public int getSyncId() {
        return syncId;
    }

    public void setSyncId(int syncId) {
        this.syncId = syncId;
    }

    public long getInsertedAtGameTime() {
        return insertedAtGameTime;
    }

    public void setInsertedAtGameTime(long insertedAtGameTime) {
        this.insertedAtGameTime = insertedAtGameTime;
    }
}

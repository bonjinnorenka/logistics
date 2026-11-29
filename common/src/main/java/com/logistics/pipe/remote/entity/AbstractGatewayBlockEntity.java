package com.logistics.pipe.remote.entity;

import java.util.List;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayPos;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.GatewayTransferBuffer;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.TransferEntry;
import com.logistics.core.lib.block.BaseBlockEntity;
import com.logistics.core.lib.block.capability.HasItemStorage;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.items.ItemInventoryComponent;
import com.logistics.core.lib.storage.ContainerItemStorage;
import com.logistics.core.lib.storage.IItemStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Shared behaviour of both gateway ends: the pair id it belongs to, its in-flight buffer, and the
 * register/unregister lifecycle against {@link GatewayPairRegistry}.
 *
 * <p>The two ends differ only in which direction they pull and where odds and ends go, so the
 * pairing, persistence and lifecycle live here once.
 *
 * <p><b>Why this is not a {@code PipeBlockEntity}.</b> A gateway must not become a node of the
 * logistics graph: the whole design keeps each side's {@code NetworkGraph} separate, and a pipe would
 * merge the two networks the moment a player connected them. It presents itself to adjacent pipes as
 * an inventory instead, exactly as a battery presents itself as a power link.
 */
public abstract class AbstractGatewayBlockEntity extends BaseBlockEntity
        implements HasItemStorage, PipeConnection {

    private static final String TAG_PAIR = "pair";
    private static final String TAG_BUFFER = "buffer";
    private static final String TAG_RECEIVED = "received";

    /** Slots for items that arrived from the partner. Small on purpose: a gateway is a doorway. */
    public static final int RECEIVED_SLOTS = 9;

    private String pairId = "";
    private final GatewayTransferBuffer buffer = new GatewayTransferBuffer();
    private final ItemInventoryComponent received = new ItemInventoryComponent(RECEIVED_SLOTS, this::setChanged);
    private final ContainerItemStorage receivedStorage = new ContainerItemStorage(received);

    protected AbstractGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(LogisticsPipe.ENTITY.REMOTE_GATEWAY_BLOCK_ENTITY, pos, state);
    }

    // ==================== Item storage ====================

    /**
     * The slots items from the partner land in.
     *
     * <p>These are real, present items — never stock that does not exist yet. A remote inventory
     * would have to be extractable on demand, which would let a pipe pull items that the central
     * network has not actually committed, so that is deliberately not what this exposes.
     */
    @Override
    @Nullable
    public IItemStorage itemStorage(@Nullable Direction side) {
        return receivedStorage;
    }

    public ItemInventoryComponent receivedInventory() {
        return received;
    }

    // ==================== Pipe connectivity ====================

    /** Adjacent pipes see an inventory, so a gateway sits at the edge of a network, not inside it. */
    @Override
    public PipeConnection.Type getConnectionType(Direction direction) {
        return PipeConnection.Type.INVENTORY;
    }

    /**
     * Items pushed in from a neighbouring pipe go to the received slots.
     *
     * <p>This is one of the two ways stock enters a gateway; the other is a gateway pulling from the
     * network. Both end up in the same slots, so there is a single answer to where an item is.
     */
    @Override
    public boolean addItem(Direction from, ItemStack stack) {
        long inserted = receivedStorage.insert(
                com.logistics.core.lib.storage.ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted <= 0) return false;
        stack.shrink((int) inserted);
        markDirtyAndSync();
        return true;
    }

    public abstract GatewayRole role();

    public String getPairId() {
        return pairId;
    }

    /**
     * Set the pair id. An empty id unlinks. The block re-registers under the new id and syncs, because
     * the pair id is the setting a player inspects.
     */
    public void setPairId(String pairId) {
        String next = pairId == null ? "" : pairId.trim();
        if (next.equals(this.pairId)) {
            // Registering anyway keeps this idempotent: a freshly placed gateway may already carry
            // the id it was about to be given, and must still appear in the directory.
            reRegister();
            return;
        }
        this.pairId = next;
        if (level != null && !level.isClientSide()) {
            reRegister();
            markDirtyAndSync();
        }
    }

    public GatewayTransferBuffer getBuffer() {
        return buffer;
    }

    /** Where this gateway is, in a form that names its dimension. */
    public GatewayPos where() {
        return GatewayPos.of(level.dimension(), worldPosition);
    }

    /** The gateway on the other end of this one's pair, or {@code null} when the pair is incomplete. */
    @Nullable
    public GatewayPairRegistry.Endpoint counterpart() {
        if (level == null || level.isClientSide() || pairId.isEmpty()) return null;
        return GatewayPairRegistry.get().counterpartOf(where(), role());
    }

    public boolean isLinked() {
        return counterpart() != null;
    }

    // ==================== Lifecycle ====================

    /** Register with the pair directory. Called when the block entity loads or is placed. */
    public void reRegister() {
        if (level == null || level.isClientSide()) return;
        GatewayPairRegistry.get().register(
                new GatewayPairRegistry.Endpoint(role(), where(), pairId));
    }

    /** Drop out of the pair directory. Called on removal and on chunk unload. */
    public void unregister() {
        if (level == null || level.isClientSide()) return;
        GatewayPairRegistry.get().remove(where());
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        // A chunk unload keeps the items: they are persisted, and the block is still in the world.
        // Only the directory entry goes away, because the block can no longer be reached.
        unregister();
    }

    /**
     * Register with the directory as soon as the block entity exists, so a gateway is visible to its
     * partner on the first tick rather than only after a pair id is assigned.
     *
     * <p>Vanilla calls this when the block entity is attached to a level, including on chunk load,
     * which is also what restores a gateway after it was unloaded.
     */
    @Override
    public void setLevel(net.minecraft.world.level.Level level) {
        super.setLevel(level);
        reRegister();
    }

    /**
     * Everything this gateway was holding, for the break path to drop into the world.
     *
     * <p>Deliberately returns the entries and clears them: the caller drops exactly what it receives,
     * so a drop that fails halfway cannot leave the same item both in the world and in the buffer.
     */
    public List<TransferEntry> drainForDrop() {
        markDirtyAndSync();
        return buffer.drainAll();
    }

    // ==================== Tick ====================

    public static void tick(Level level, BlockPos pos, BlockState state, AbstractGatewayBlockEntity entity) {
        if (level.isClientSide()) return;
        entity.serverTick();
    }

    protected void serverTick() {
        moveOutboundItems();
    }

    /**
     * Hand items this end still owns to the partner, one entry at a time.
     *
     * <p>Delivery is synchronous in the same tick: the partner's storage is on the same server, so
     * there is no acknowledgement to wait for. An entry only leaves the buffer once the insert has
     * actually moved items, which is what keeps both ends from believing they own the same item.
     *
     * <p>Nothing here expires. An item that cannot cross yet waits, and is only ever recovered at the
     * owner or dropped when the owner is broken.
     */
    private void moveOutboundItems() {
        GatewayPairRegistry.Endpoint partner = counterpart();
        if (partner == null) return;

        IItemStorageTarget target = IItemStorageTarget.resolve(level.getServer(), partner.where());
        if (target == null) return;

        for (TransferEntry entry : buffer.outboundFrom(where())) {
            if (entry.isEmpty()) continue;

            ItemStack toSend = entry.stack();
            long inserted = target.insert(level.getServer(), toSend);
            if (inserted <= 0) continue; // partner is full or gone: hold it, try again next tick

            TransferEntry taken = buffer.takeOwnedBy(entry.localId(), where()).orElse(null);
            if (taken == null) continue;

            int moved = (int) Math.min(inserted, taken.count());
            int remainder = taken.count() - moved;
            if (remainder > 0) {
                // Part of the entry found room. The rest goes back under this end, never lost.
                buffer.handOver(new TransferEntry(
                        taken.localId(), taken.stack().copyWithCount(remainder), where(), taken.destination()), where());
            }
        }
    }

    // ==================== Persistence ====================

    @Override
    protected void saveLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveLogisticsData(tag, registries);
        tag.putString(TAG_PAIR, pairId);
        CompoundTag bufferTag = new CompoundTag();
        buffer.save(bufferTag, registries);
        tag.put(TAG_BUFFER, bufferTag);
        received.writeNbt(tag, TAG_RECEIVED, registries);
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        pairId = tag.getString(TAG_PAIR);
        received.readNbt(tag, TAG_RECEIVED, registries);
        int skipped = buffer.load(tag.getCompound(TAG_BUFFER), registries);
        if (skipped > 0) {
            com.logistics.LogisticsMod.LOGGER.warn(
                    "[Gateway @ {}] {} in-flight stack(s) could not be restored; they are still in the world save",
                    worldPosition, skipped);
            markDirtyAndSync();
        }
    }

    // ==================== Test hooks ====================

    /** Directly add an item toward the partner. Used by tests and by the temporary transfer command. */
    public long offerForTesting(ItemStack stack, int amount) {
        GatewayPairRegistry.Endpoint partner = counterpart();
        if (partner == null) return 0;
        return buffer.offer(stack, amount, where(), partner.where());
    }
}

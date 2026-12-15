package com.logistics.pipe.block.entity;

import com.logistics.LogisticsConfigHost;
import com.logistics.LogisticsPipe;

import com.logistics.LogisticsMod;
import com.logistics.core.lib.block.BaseBlockEntity;
import com.logistics.core.lib.energy.EnergyComponent;
import com.logistics.core.lib.block.capability.HasEnergyStorage;
import com.logistics.core.lib.block.capability.HasItemStorage;
import com.logistics.core.lib.compat.NbtCompat;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.pipe.IPipeAccess;
import com.logistics.core.lib.pipe.Deliveries;
import com.logistics.core.lib.power.AcceptsLowTierEnergy;
import com.logistics.core.lib.power.DirectEnergyReceiver;
import com.logistics.pipe.ChassisPipe;
import com.logistics.pipe.ItemPipe;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.data.PipeDataComponents.WeatheringState;
import com.logistics.pipe.modules.ProviderModule;
import com.logistics.pipe.modules.WeatheringModule;
import com.logistics.pipe.item.ModuleItem;
import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeTransitSyncDispatcher;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import com.logistics.pipe.runtime.PipeRuntime;
import com.logistics.pipe.render.PipeStaticVisualState;
import com.logistics.core.lib.pipe.TravelingItem;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Objects;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public class PipeBlockEntity extends BaseBlockEntity
        implements PipeConnection, AcceptsLowTierEnergy, DirectEnergyReceiver, HasItemStorage, HasEnergyStorage, IPipeAccess {
    public static final int VIRTUAL_CAPACITY = 5 * 64;
    private static final String COMPACT_STATIC_SYNC = "CompactStaticSync";
    private final TravelAccountingList travelingItems = new TravelAccountingList();
    /** Sum of in-transit stack sizes, maintained by every structural mutation of {@link #travelingItems}. */
    private int totalTravelingItemCount;
    private final CompoundTag moduleState = new CompoundTag();

    // Compact client transit sync. Ids are transient per pipe and never persisted; the authoritative
    // simulation remains the server-side TravelingItem list above.
    private int nextTransitSyncId = 1;
    private final List<PipeTransitSyncPacket.Entry> pendingTransitUpserts = new ArrayList<>();
    private final List<Integer> pendingTransitRemovals = new ArrayList<>();
    private boolean pendingTransitFullSync;

    // Tracks changes in connected sides so modules can react deterministically.
    private int lastConnectionsMask = -1;
    private int lastConnectionSignature = -1;

    // Per-arm power-status bitmask (one bit per direction; set = that arm is "powered"/green).
    // Computed on the server tick and synced to the client for arm tinting.
    private int poweredArmMask = 0;

    private long inTransitRestoreEpoch;
    private long nextInTransitOrderRestoreAttempt;

    // Connection type cache for rendering (updated when connections change)
    private final PipeConnection.Type[] connectionTypes = new PipeConnection.Type[6];
    /** Immutable neighbor positions and pipe entities refreshed with the infrequent connection cache. */
    private final BlockPos[] neighborPositions = new BlockPos[6];
    private final PipeBlockEntity[] neighborPipes = new PipeBlockEntity[6];
    private boolean connectionCacheDirty = true;
    private PipeContext cachedContext;
    private BlockState cachedContextState;

    // Immutable client-render snapshot. Written on the client thread after sync; read by chunk mesh workers.
    private volatile PipeStaticVisualState staticVisualState;
    private ItemStaticVisualInputs staticVisualInputs;

    // Energy storage (only created for pipes with energy capability)
    @Nullable
    private final EnergyComponent energy;

    public PipeBlockEntity(BlockPos pos, BlockState state) {
        super(LogisticsPipe.ENTITY.PIPE_BLOCK_ENTITY, pos, state);

        // Initialize connection types to NONE
        for (int i = 0; i < 6; i++) {
            connectionTypes[i] = PipeConnection.Type.NONE;
            neighborPositions[i] = pos.relative(Direction.from3DDataValue(i));
        }

        // Create energy storage only if pipe has energy capability
        ItemPipe pipe = state.getBlock() instanceof PipeBlock pipeBlock ? pipeBlock.getPipe() : null;
        if (pipe != null && pipe.hasEnergy()) {
            // TODO: Configure capacity/maxInsert/maxExtract based on pipe type
            this.energy = new EnergyComponent(1000, 100, 0, this::setChanged);
        } else {
            this.energy = null;
        }
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        refreshStaticVisualState();
    }

    /** Current immutable static-geometry snapshot, or null before the first client sync is applied. */
    @Nullable
    public PipeStaticVisualState getStaticVisualState() {
        return staticVisualState;
    }

    /** Recomputes the client visual snapshot when blockstate-driven inputs may have changed. */
    public void refreshStaticVisualStateIfStale() {
        if (level != null
                && level.isClientSide()
                && (staticVisualState == null || staticVisualState.sourceState() != getBlockState())) {
            refreshStaticVisualState();
        }
    }

    private void refreshStaticVisualStateAfterSync() {
        if (level != null
                && level.isClientSide()
                && (staticVisualState == null
                        || staticVisualInputs == null
                        || !staticVisualInputs.matches(connectionTypes, poweredArmMask, moduleState)
                        || staticVisualState.sourceState() != getBlockState())) {
            refreshStaticVisualState();
        }
    }

    private static final class ItemStaticVisualInputs {
        private final PipeConnection.Type[] connectionTypes;
        private final int poweredArmMask;
        private final net.minecraft.nbt.CompoundTag moduleState;

        private ItemStaticVisualInputs(
                PipeConnection.Type[] connectionTypes, int poweredArmMask, net.minecraft.nbt.CompoundTag moduleState) {
            this.connectionTypes = Arrays.copyOf(connectionTypes, connectionTypes.length);
            this.poweredArmMask = poweredArmMask;
            this.moduleState = moduleState.copy();
        }

        private boolean matches(
                PipeConnection.Type[] currentConnections, int currentPoweredArmMask, net.minecraft.nbt.CompoundTag currentModuleState) {
            return poweredArmMask == currentPoweredArmMask
                    && Arrays.equals(connectionTypes, currentConnections)
                    && moduleState.equals(currentModuleState);
        }
    }

    private void refreshStaticVisualState() {
        if (level == null || !level.isClientSide()) {
            return;
        }
        PipeStaticVisualState previous = staticVisualState;
        PipeStaticVisualState next = PipeStaticVisualState.forItemPipe(this);
        staticVisualState = next;
        staticVisualInputs = new ItemStaticVisualInputs(connectionTypes, poweredArmMask, moduleState);
        if (!next.equals(previous)) {
            BlockState state = getBlockState();
            level.sendBlockUpdated(worldPosition, state, state, net.minecraft.world.level.block.Block.UPDATE_ALL);
        }
    }

    /**
     * Gets the energy storage for this pipe, or null if the pipe doesn't support energy.
     */
    @Nullable
    public EnergyComponent getEnergy() {
        return energy;
    }

    // ==================== HasItemStorage & HasEnergyStorage ====================

    @Override
    @Nullable
    public IItemStorage itemStorage(@Nullable Direction side) {
        return getItemStorage(side);
    }

    @Override
    @Nullable
    public com.logistics.core.lib.energy.IEnergyStorage energyStorage(@Nullable Direction side) {
        // Pipes accept energy from all sides (if they support energy at all)
        return getEnergy();
    }

    // ==================== PipeConnection ====================

    /**
     * PipeConnection interface: Pipes always accept connections from all sides.
     * This is used by other blocks to query if they can connect to this pipe.
     */
    @Override
    public PipeConnection.Type getConnectionType(Direction direction) {
        return PipeConnection.Type.PIPE;
    }

    /**
     * Get the cached connection type for rendering.
     * This is updated by PipeRuntime and reflects what this pipe has connected to.
     */
    public PipeConnection.Type getCachedConnectionType(Direction direction) {
        return connectionTypes[direction.ordinal()];
    }

    public void setConnectionType(Direction direction, PipeConnection.Type type) {
        connectionTypes[direction.ordinal()] = type;
    }

    public void setCachedNeighborPipe(Direction direction, @Nullable PipeBlockEntity neighbor) {
        neighborPipes[direction.ordinal()] = neighbor;
    }

    /** Neighbor pipe resolved during connection-cache refresh, or null when the neighbor is not a pipe. */
    @Nullable
    public PipeBlockEntity getCachedNeighborPipe(Direction direction) {
        PipeBlockEntity neighbor = neighborPipes[direction.ordinal()];
        return neighbor != null && !neighbor.isRemoved() ? neighbor : null;
    }

    public BlockPos getNeighborPos(Direction direction) {
        return neighborPositions[direction.ordinal()];
    }

    /** Packed form of all six cached connection types — see {@link PipeConnection.Type#signature}. */
    public int getConnectionSignature() {
        return PipeConnection.Type.signature(connectionTypes);
    }

    public int getLastConnectionSignature() {
        return lastConnectionSignature;
    }

    public void setLastConnectionSignature(int signature) {
        this.lastConnectionSignature = signature;
    }

    /**
     * Mark the connection cache as dirty, forcing recalculation on next tick.
     * Called when a neighbor block changes.
     */
    public void invalidateConnectionCache() {
        connectionCacheDirty = true;
    }

    /**
     * Check if the connection cache needs recalculation.
     */
    public boolean isConnectionCacheDirty() {
        return connectionCacheDirty;
    }

    /**
     * Mark the connection cache as clean after recalculation.
     */
    public void markConnectionCacheClean() {
        connectionCacheDirty = false;
    }

    /**
     * Add an item to this pipe
     * @param item The item to add
     * @param fromDirection The direction the item is coming from
     * @param bypassIngress Bypass any ingress checks
     * @return true if accepted, false if rejected
     */
    public boolean addItem(TravelingItem item, Direction fromDirection, boolean bypassIngress) {
        long accepted = getInsertableAmount(item.getStack().getCount(), fromDirection, item.getStack(), bypassIngress);
        if (accepted <= 0) {
            dropItemInWorld(item);
            return false;
        }

        TravelingItem remainder = null;
        if (accepted < item.getStack().getCount()) {
            ItemStack remainderStack = item.getStack().copy();
            remainderStack.setCount(item.getStack().getCount() - (int) accepted);
            remainder = new TravelingItem(remainderStack, fromDirection.getOpposite(), item.getSpeed());
        }

        ItemStack acceptedStack = item.getStack().copy();
        acceptedStack.setCount((int) accepted);
        acceptInsertedStack(acceptedStack, fromDirection, item);

        if (remainder != null) {
            dropItemInWorld(remainder);
            return false;
        }

        return true;
    }

    /**
     * Add an item from the PipeConnection interface.
     * Creates a TravelingItem with default speed and delegates to the existing addItem logic.
     */
    @Override
    public boolean addItem(Direction from, ItemStack stack) {
        TravelingItem item = new TravelingItem(stack, from.getOpposite(), LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MIN_SPEED));
        return addItem(item, from, false);
    }

    @Override
    public boolean forceAddItem(TravelingItem item, Direction fromDirection) {
        return addItem(item, fromDirection, true);
    }

    /**
     * Get all traveling items (for rendering)
     */
    @Override
    public List<TravelingItem> getTravelingItems() {
        return travelingItems;
    }

    private int ensureTransitSyncId(TravelingItem item) {
        if (item.getSyncId() == 0) {
            item.setSyncId(nextTransitSyncId++);
            if (nextTransitSyncId == 0) {
                nextTransitSyncId = 1;
            }
        }
        return item.getSyncId();
    }

    /** Queue an insertion for the compact per-tick delta packet. */
    public void queueTransitUpsert(TravelingItem item) {
        queueTransitUpsert(item, true);
    }

    /** Queue a direction/progress change without reserializing the unchanged item stack. */
    public void queueTransitStateUpdate(TravelingItem item) {
        queueTransitUpsert(item, false);
    }

    private void queueTransitUpsert(TravelingItem item, boolean includeStack) {
        if (level == null || level.isClientSide()) return;
        ensureTransitSyncId(item);
        pendingTransitUpserts.add(PipeTransitSyncPacket.Entry.from(item, includeStack));
        pendingTransitRemovals.remove(Integer.valueOf(item.getSyncId()));
    }

    /** Queue removal of cargo that will not naturally age out on the client during a pipe hand-off. */
    public void queueTransitRemoval(TravelingItem item) {
        if (level == null || level.isClientSide() || item.getSyncId() == 0) return;
        pendingTransitUpserts.removeIf(entry -> entry.id() == item.getSyncId());
        if (!pendingTransitRemovals.contains(item.getSyncId())) {
            pendingTransitRemovals.add(item.getSyncId());
        }
    }

    /** Replace the client's list wholesale after structural changes such as item splitting. */
    public void queueTransitFullSync() {
        if (level == null || level.isClientSide()) return;
        pendingTransitFullSync = true;
        markPersistentStateDirty();
    }

    /** Mark traveling-cargo NBT dirty without treating visual motion as a comparator-output change. */
    public void markPersistentStateDirty() {
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.getChunkAt(getBlockPos()).setUnsaved(true);
        }
    }

    /** Build a full visual snapshot for a player that has just received this chunk. */
    public PipeTransitSyncPacket createFullTransitSyncPacket() {
        List<PipeTransitSyncPacket.Entry> entries = new ArrayList<>(travelingItems.size());
        for (TravelingItem item : travelingItems) {
            ensureTransitSyncId(item);
            entries.add(PipeTransitSyncPacket.Entry.from(item));
        }
        return new PipeTransitSyncPacket(List.of(new PipeTransitSyncPacket.PipeBatch(getBlockPos(), true, entries, List.of())));
    }

    /** Send queued transit changes once per block-entity tick instead of serializing persistent NBT. */
    public void flushTransitSync() {
        if (level == null || level.isClientSide()) return;
        if (!pendingTransitFullSync && pendingTransitUpserts.isEmpty() && pendingTransitRemovals.isEmpty()) return;

        PipeTransitSyncPacket packet;
        if (pendingTransitFullSync) {
            packet = createFullTransitSyncPacket();
        } else {
            packet = new PipeTransitSyncPacket(List.of(new PipeTransitSyncPacket.PipeBatch(
                    getBlockPos(), false, List.copyOf(pendingTransitUpserts), List.copyOf(pendingTransitRemovals))));
        }
        pendingTransitFullSync = false;
        pendingTransitUpserts.clear();
        pendingTransitRemovals.clear();
        if (level instanceof ServerLevel serverLevel) {
            // Moving cargo changes persistent block-entity data, but it is not a comparator-output
            // change. Mark the chunk dirty directly instead of BlockEntity.setChanged(), whose neighbor
            // update scan dominates large pipe networks when invoked for every hand-off.
            serverLevel.getChunkAt(getBlockPos()).setUnsaved(true);
            PipeTransitSyncDispatcher.queue(serverLevel, packet.pipes().getFirst());
        }
    }

    /**
     * Client sync view of this block entity. Provider dispatch queues are server runtime state and
     * can be orders of magnitude larger than render state, so they are persisted to disk but never
     * sent in either initial chunk tags or live block-entity update packets.
     */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return filterServerOnlyTransitStateForSync(
                filterProviderDispatchQueuesForSync(super.getUpdateTag(registries)));
    }

    /**
     * Persistent cargo is server-authoritative save data, not client render state. Compact transit
     * snapshots carry the visual form after the vanilla chunk packet arrives.
     */
    static CompoundTag filterServerOnlyTransitStateForSync(CompoundTag tag) {
        CompoundTag filteredTag = shallowCopy(tag);
        Tag logisticsTag = tag.get(DATA_KEY);
        CompoundTag filteredLogisticsData = logisticsTag instanceof CompoundTag logisticsData
                ? shallowCopy(logisticsData)
                : new CompoundTag();
        filteredLogisticsData.remove("ItemsInTransit");
        filteredLogisticsData.remove("InTransitRestoreEpoch");
        filteredLogisticsData.putBoolean(COMPACT_STATIC_SYNC, true);
        filteredTag.put(DATA_KEY, filteredLogisticsData);
        return filteredTag;
    }


    /** Returns {@code tag}, or a copy with provider dispatch queues removed when they are present. */
    static CompoundTag filterProviderDispatchQueuesForSync(CompoundTag tag) {
        Tag logisticsTag = tag.get(DATA_KEY);
        if (!(logisticsTag instanceof CompoundTag logisticsData)) return tag;
        Tag moduleStatesTag = logisticsData.get("ModuleState");
        if (!(moduleStatesTag instanceof CompoundTag moduleStates)) return tag;
        if (!hasProviderDispatchQueue(moduleStates)) return tag;

        CompoundTag filteredTag = shallowCopy(tag);
        CompoundTag filteredLogisticsData = shallowCopy(logisticsData);
        CompoundTag filteredModuleStates = new CompoundTag();
        for (String key : moduleStates.getAllKeys()) {
            Tag value = moduleStates.get(key);
            if (isProviderModuleStateKey(key) && value instanceof CompoundTag providerState
                    && providerState.contains(ProviderModule.DISPATCH_QUEUE)) {
                CompoundTag filteredProviderState = new CompoundTag();
                for (String providerKey : providerState.getAllKeys()) {
                    if (ProviderModule.DISPATCH_QUEUE.equals(providerKey)) continue;
                    Tag providerValue = providerState.get(providerKey);
                    if (providerValue != null) filteredProviderState.put(providerKey, providerValue);
                }
                filteredModuleStates.put(key, filteredProviderState);
            } else if (value != null) {
                filteredModuleStates.put(key, value);
            }
        }
        filteredLogisticsData.put("ModuleState", filteredModuleStates);
        filteredTag.put(DATA_KEY, filteredLogisticsData);
        return filteredTag;
    }

    private static boolean hasProviderDispatchQueue(CompoundTag moduleStates) {
        for (String key : moduleStates.getAllKeys()) {
            Tag value = moduleStates.get(key);
            if (isProviderModuleStateKey(key) && value instanceof CompoundTag providerState
                    && providerState.contains(ProviderModule.DISPATCH_QUEUE)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isProviderModuleStateKey(String key) {
        return "providermodule".equals(key) || key.endsWith(".providermodule");
    }

    private static CompoundTag shallowCopy(CompoundTag source) {
        CompoundTag copy = new CompoundTag();
        for (String key : source.getAllKeys()) {
            Tag value = source.get(key);
            if (value != null) copy.put(key, value);
        }
        return copy;
    }

    @Override
    protected void saveLogisticsData(CompoundTag pipeData, HolderLookup.Provider registries) {
        super.saveLogisticsData(pipeData, registries);

        // Save traveling items
        if (!travelingItems.isEmpty()) {
            RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
            ListTag itemsList = new ListTag();
            for (TravelingItem item : travelingItems) {
                CompoundTag itemTag = (CompoundTag) TravelingItem.CODEC
                        .encodeStart(ops, item)
                        .getOrThrow();
                itemsList.add(itemTag);
            }
            pipeData.put("ItemsInTransit", itemsList);
        }

        if (inTransitRestoreEpoch != 0) {
            pipeData.putLong("InTransitRestoreEpoch", inTransitRestoreEpoch);
        }

        // Save module state
        if (!moduleState.isEmpty()) {
            pipeData.put("ModuleState", moduleState.copy());
        }

        // Save connection types (for client rendering)
        CompoundTag connectionsNbt = new CompoundTag();
        for (Direction direction : Direction.values()) {
            PipeConnection.Type type = connectionTypes[direction.ordinal()];
            if (type != PipeConnection.Type.NONE) {
                connectionsNbt.putString(direction.name().toLowerCase(), type.getSerializedName());
            }
        }
        if (!connectionsNbt.isEmpty()) {
            pipeData.put("ConnectionTypes", connectionsNbt);
        }

        // Save power-status mask (for client arm tinting)
        if (poweredArmMask != 0) {
            pipeData.putInt("PoweredArmMask", poweredArmMask);
        }

        // Save energy (if this pipe has energy capability)
        if (energy != null) {
            energy.writeNbt(pipeData, "Energy");
        }
    }

    @Override
    protected void loadLogisticsData(CompoundTag pipeData, HolderLookup.Provider registries) {
        super.loadLogisticsData(pipeData, registries);

        long readStart = System.nanoTime();

        // Compact static sync deliberately omits ItemsInTransit and is explicitly marked as such.
        // Unmarked authoritative persistence data keeps the legacy semantics: an absent key means
        // empty cargo, so loading old empty-save data into an existing block entity must clear it.
        boolean compactStaticSync = NbtCompat.getBoolean(pipeData, COMPACT_STATIC_SYNC, false);
        if (!compactStaticSync || pipeData.contains("ItemsInTransit")) {
            travelingItems.clear();
            NbtCompat.ifHasList(pipeData, "ItemsInTransit", itemsList -> {
                RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
                for (int i = 0; i < itemsList.size(); i++) {
                    NbtCompat.ifHasCompoundAt(itemsList, i, itemTag ->
                        TravelingItem.CODEC.parse(ops, itemTag).result().ifPresentOrElse(
                            travelingItems::add,
                            () -> LogisticsMod.LOGGER.warn(
                                    "[Logistics] Skipping unreadable TravelingItem at {}", getBlockPos())));
                }
            });

            recalculateTravelingItemCount();
            inTransitRestoreEpoch = NbtCompat.getLong(pipeData, "InTransitRestoreEpoch", 0);
            nextInTransitOrderRestoreAttempt = 0;
        }

        // Load module state
        // CompoundTag lacks clear() method, so copy keys then remove each
        new ArrayList<>(moduleState.getAllKeys()).forEach(moduleState::remove);
        NbtCompat.ifHasCompound(pipeData, "ModuleState", stored -> {
            for (String key : stored.getAllKeys()) {
                moduleState.put(key, Objects.requireNonNull(stored.get(key)).copy());
            }
        });

        // Load connection types
        // Reset all to NONE first
        for (int i = 0; i < 6; i++) {
            connectionTypes[i] = PipeConnection.Type.NONE;
            neighborPipes[i] = null;
        }
        NbtCompat.ifHasCompound(pipeData, "ConnectionTypes", connectionsNbt -> {
            // Load saved connections
            for (Direction direction : Direction.values()) {
                String typeName = NbtCompat.getString(connectionsNbt, direction.name().toLowerCase(), "none");
                connectionTypes[direction.ordinal()] = PipeConnection.Type.fromSerializedName(typeName);
            }
        });

        // Load power-status mask (client arm tinting)
        poweredArmMask = NbtCompat.getInt(pipeData, "PoweredArmMask", 0);

        // Load energy (if this pipe has energy capability)
        if (energy != null) {
            energy.readNbt(pipeData, "Energy");
        }

        refreshStaticVisualStateAfterSync();

        long durationMs = (System.nanoTime() - readStart) / 1_000_000L;
        if (durationMs >= 2L && Boolean.getBoolean("logistics.timing")) {
            com.logistics.LogisticsMod.LOGGER.debug(
                    "[timing] PipeBlockEntity loadLogisticsData at {} took {} ms (items={})",
                    getBlockPos(),
                    durationMs,
                    travelingItems.size());
        }
    }

    public static void tick(
            Level world, BlockPos pos, BlockState state, PipeBlockEntity blockEntity) {
        blockEntity.refreshStaticVisualStateIfStale();
        if (!world.isClientSide()) {
            blockEntity.restorePersistedDeliveries(world, pos);
        }
        PipeRuntime.tick(world, pos, state, blockEntity);
    }

    private record PersistedDelivery(IItemKey item, BlockPos requester, long amount) {}

    /**
     * Reconstruct order accounting for ordered cargo that was physically inside this pipe across a
     * server restart. The item itself is the conserved physical evidence; restoring only its remaining
     * count prevents the requester from ordering a duplicate while the original packet is still moving.
     */
    private void restorePersistedDeliveries(Level world, BlockPos pos) {
        long bootEpoch = LogisticsWorldData.currentBootEpoch(world);
        if (inTransitRestoreEpoch == bootEpoch) return;
        if (travelingItems.isEmpty()) {
            // No need to dirty an empty pipe: the first cargo insertion already marks it dirty and
            // will persist this in-memory epoch together with the TravelingItem.
            inTransitRestoreEpoch = bootEpoch;
            return;
        }
        if (world.getGameTime() < nextInTransitOrderRestoreAttempt) return;
        nextInTransitOrderRestoreAttempt = world.getGameTime() + 20;

        if (!(NetworkRegistry.getOrCreateNetwork(world, pos) instanceof PipeNetwork network)) return;

        Map<UUID, PersistedDelivery> deliveries = new HashMap<>();
        for (TravelingItem traveling : travelingItems) {
            if (!traveling.isPersistedCargo()) continue;
            UUID deliveryId = traveling.getDeliveryId();
            BlockPos requester = traveling.getDestination();
            if (deliveryId == null || requester == null) continue;
            if (!network.contains(requester)) {
                // Do not apply a partial subset now. If the destination pipe is merely late to join,
                // retrying must not double-count entries that were already restored from this pipe.
                return;
            }
            IItemKey key = ItemStorageLookup.of(traveling.getStack());
            deliveries.merge(
                    deliveryId,
                    new PersistedDelivery(key, requester, traveling.getStack().getCount()),
                    (existing, added) -> new PersistedDelivery(
                            existing.item(), existing.requester(), existing.amount() + added.amount()));
        }

        for (Map.Entry<UUID, PersistedDelivery> entry : deliveries.entrySet()) {
            PersistedDelivery delivery = entry.getValue();
            network.addRestoredInTransit(entry.getKey(), delivery.item(), delivery.amount(),
                    delivery.requester(), FulfillmentMode.PARTIAL);
        }
        travelingItems.forEach(TravelingItem::clearPersistedCargo);

        inTransitRestoreEpoch = bootEpoch;
        setChanged();
    }

    /**
     * Drop an item into the world at this pipe's position.
     * Convenience method for internal use within PipeBlockEntity.
     */
    private void dropItemInWorld(TravelingItem item) {
        dropItem(level, getBlockPos(), item);
    }

    /**
     * Drop an item entity at the specified pipe position.
     * Static method for external callers (PipeBlock, PipeRuntime).
     *
     * <p>Undeliverable fluid packets are voided instead of spawning a ground-item entity.
     */
    public static void dropItem(Level level, BlockPos pos, TravelingItem item) {
        if (item.getStack().getItem() == LogisticsPipe.ITEM.FLUID_PACKET) {
            return;
        }

        // Create item entity at center of pipe
        Vec3 spawnPos = Vec3.atCenterOf(pos);

        ItemEntity itemEntity = new ItemEntity(
                level, spawnPos.x, spawnPos.y, spawnPos.z, item.getStack().copy());

        // Prevent immediate pickup
        itemEntity.setDefaultPickUpDelay();

        level.addFreshEntity(itemEntity);
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        // Dropping is handled in PipeBlock.onRemove(); setRemoved() also fires on chunk unload.
    }

    /**
     * Drop in-transit items and installed chassis modules, then detach from the network, when the
     * pipe is removed by any means (player break, explosion, /setblock). Runs while the block entity
     * is still present -- unlike affectNeighborsAfterRemoval -- and is not called on chunk unload.
     */
    // Called from PipeBlock.onRemove while the block entity is still present, for any removal
    // (player break, explosion, /setblock).
    public void onPipeRemoved(BlockPos pos) {
        if (level == null || level.isClientSide()) {
            return;
        }
        if (level instanceof ServerLevel serverLevel) {
            PipeTransitSyncDispatcher.queuePipeRemoved(serverLevel, pos);
        }
        if (getBlockState().getBlock() instanceof PipeBlock pipeBlock) {
            pipeBlock.getPipe().detachModules(this);
        }
        ILogisticsNetwork carryingNetwork = NetworkRegistry.getNetwork(level, pos);
        for (TravelingItem item : travelingItems) {
            Deliveries.abandon(carryingNetwork, item,
                    destination -> NetworkRegistry.getNetwork(level, destination));
            dropItem(level, pos, item);
        }
        travelingItems.clear();
        pendingTransitFullSync = false;
        pendingTransitUpserts.clear();
        pendingTransitRemovals.clear();
        dropChassisModules(pos);
        NetworkRegistry.removePipe(level, pos);
    }

    /** Drop installed chassis module items, each carrying its saved configuration. */
    private void dropChassisModules(BlockPos pos) {
        CompoundTag chassisState = getOrCreateModuleState(ChassisPipe.STATE_KEY);
        if (chassisState.isEmpty()) {
            return;
        }

        // ItemStack.CODEC needs registry-aware ops for registry-backed components such as enchantments.
        RegistryOps<Tag> ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        PipeContext ctx = createContext();

        for (int slot = 0; slot < ChassisPipe.MAX_SLOTS; slot++) {
            Tag tag = chassisState.get(String.valueOf(slot));
            if (tag == null) {
                continue;
            }

            ItemStack.CODEC.parse(ops, tag).result().ifPresent(stack -> {
                applyModuleStateToStack(ctx, stack);
                ItemEntity entity = new ItemEntity(
                        level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, stack);
                entity.setDefaultPickUpDelay();
                level.addFreshEntity(entity);
            });
        }
    }

    private void applyModuleStateToStack(PipeContext ctx, ItemStack stack) {
        if (!(stack.getItem() instanceof ModuleItem moduleItem)) {
            return;
        }
        String stateKey = ChassisPipe.moduleStateKey(stack, moduleItem.createModule());
        CompoundTag moduleData = ctx.moduleState(stateKey);
        stack.set(DataComponents.CUSTOM_DATA, ModuleItem.customDataWithModuleState(stack, moduleData));
    }

    public CompoundTag getOrCreateModuleState(String key) {
        if (!moduleState.contains(key)) {
            moduleState.put(key, new CompoundTag());
        }
        return NbtCompat.getCompoundOrEmpty(moduleState, key);
    }

    public void clearModuleState(String key) {
        moduleState.remove(key);
    }

    // ==================== IPipeAccess ====================

    @Override
    public void markDirty() {
        setChanged();
    }

    @Override
    public CompoundTag moduleState(String key) {
        return getOrCreateModuleState(key);
    }

    @Override
    public @Nullable CompoundTag existingModuleState(String key) {
        if (!moduleState.contains(key)) {
            return null;
        }
        return NbtCompat.getCompoundOrEmpty(moduleState, key);
    }

    @Override
    public PipeConnection.Type getConnectionType(Level world, BlockPos pos, Direction direction) {
        BlockState blockState = getBlockState();
        if (blockState.getBlock() instanceof PipeBlock pipeBlock) {
            return pipeBlock.getConnectionType(world, pos, direction);
        }
        return PipeConnection.Type.NONE;
    }

    @Override
    public boolean isNeighborPipe(Level world, BlockPos pos, Direction direction) {
        return world.getBlockState(pos.relative(direction)).getBlock() instanceof PipeBlock;
    }

    @Override
    public boolean isPowered() {
        BlockState blockState = getBlockState();
        return blockState.hasProperty(PipeBlock.POWERED) && blockState.getValue(PipeBlock.POWERED);
    }

    @Override
    public @Nullable ILogisticsNetwork getNetwork() {
        // Use getOrCreateNetwork so that pipes loaded from disk (world load) self-register
        // on their first tick rather than requiring a neighborChanged event.
        // getOrCreateNetwork returns immediately if the pipe is already mapped (O(1) fast path).
        return NetworkRegistry.getOrCreateNetwork(getLevel(), getBlockPos());
    }

    public PipeContext createContext() {
        BlockState state = getBlockState();
        if (cachedContext == null || cachedContext.world() != level || cachedContextState != state) {
            cachedContext = new PipeContext(level, worldPosition, state, this);
            cachedContextState = state;
        }
        return cachedContext;
    }

    // --- Component handling for item drops ---

    @Override
    protected void collectImplicitComponents(DataComponentMap.Builder builder) {
        super.collectImplicitComponents(builder);

        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) return;

        ItemPipe pipe = pipeBlock.getPipe();
        if (pipe == null) return;

        pipe.addItemComponents(builder, createContext());
    }

    @Override
    protected void applyImplicitComponents(BlockEntity.DataComponentInput components) {
        super.applyImplicitComponents(components);

        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) return;

        ItemPipe pipe = pipeBlock.getPipe();
        if (pipe == null) return;

        // Apply weathering state directly - DataComponentInput has protected access
        // so we handle it here in the BlockEntity subclass rather than in module code.
        WeatheringState ws = components.get(LogisticsPipe.DATA.WEATHERING_STATE);
        if (ws != null && !ws.isDefault()) {
            WeatheringModule wm = pipe.getModule(WeatheringModule.class, this);
            if (wm != null) {
                wm.applyWeatheringState(ws, createContext());
            }
        }
    }

    public int getLastConnectionsMask() {
        return lastConnectionsMask;
    }

    public void setLastConnectionsMask(int lastConnectionsMask) {
        this.lastConnectionsMask = lastConnectionsMask;
    }

    public int getPoweredArmMask() {
        return poweredArmMask;
    }

    public void setPoweredArmMask(int poweredArmMask) {
        this.poweredArmMask = poweredArmMask;
    }

    @Nullable public PipeItemStorage getItemStorage(@Nullable Direction side) {
        if (side == null || level == null) {
            return null;
        }

        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) {
            return null;
        }

        if (pipeBlock.getPipe() != null) {
            PipeContext context = new PipeContext(level, worldPosition, state, this);
            ItemPipe modulePipe = pipeBlock.getPipe();
            if (modulePipe.canAcceptFrom(context, side, ItemStack.EMPTY)) {
                return new PipeItemStorage(this, side);
            }
            return null;
        }
        return null;
    }

    long getInsertableAmount(long maxAmount, Direction fromDirection, ItemStack stack) {
        return getInsertableAmount(maxAmount, fromDirection, stack, false);
    }

    long getInsertableAmount(long maxAmount, Direction fromDirection, ItemStack stack, boolean bypassIngress) {
        if (maxAmount <= 0) {
            return 0;
        }

        if (!bypassIngress) {
            boolean fromPipe = isNeighborPipe(fromDirection);
            if (!canAcceptFrom(fromDirection, fromPipe, stack)) {
                return 0;
            }
        }

        int remaining = getRemainingCapacity();
        if (remaining <= 0) {
            return 0;
        }

        return Math.min(maxAmount, remaining);
    }

    public boolean canAcceptEntireStack(ItemStack stack, Direction fromDirection, boolean bypassIngress) {
        if (stack.isEmpty()) {
            return true;
        }

        return getInsertableAmount(stack.getCount(), fromDirection, stack, bypassIngress) >= stack.getCount();
    }

    void acceptInsertedStack(ItemStack stack, Direction fromDirection, @Nullable Float speedOverride) {
        acceptInsertedStack(stack, fromDirection, speedOverride, null);
    }

    void acceptInsertedStack(ItemStack stack, Direction fromDirection, @Nullable Float speedOverride, @Nullable BlockPos destination) {
        if (stack.isEmpty()) {
            return;
        }

        // Give modules the first chance to handle external insertions (e.g., split a craft result).
        BlockState insertState = getBlockState();
        if (insertState.getBlock() instanceof PipeBlock insertPipeBlock
                && insertPipeBlock.getPipe() != null
                && level != null
                && !level.isClientSide()) {
            PipeContext ctx = createContext();
            if (insertPipeBlock.getPipe().onExternalInsert(ctx, stack, fromDirection)) {
                return;
            }
        }

        float speed = speedOverride != null ? speedOverride : getInitialSpeed();
        TravelingItem newItem = new TravelingItem(stack, fromDirection.getOpposite(), speed, destination);
        if (level != null) {
            newItem.setInsertedAtGameTime(level.getGameTime());
        }
        travelingItems.add(newItem);
        markPersistentStateDirty();
        queueTransitUpsert(newItem);
    }

    /**
     * Accept an item from a pipe-to-pipe transfer, preserving transient state (deliveryId, remainingTtl).
     * Used when routing items between pipes so that in-transit accounting and TTL are not lost.
     */
    void acceptInsertedStack(ItemStack stack, Direction fromDirection, TravelingItem source) {
        if (stack.isEmpty()) {
            return;
        }

        float speed = source.getSpeed();
        TravelingItem newItem = TravelingItem.withOwnedStack(stack, fromDirection.getOpposite(), speed, source.getDestination());
        if (level != null) {
            newItem.setInsertedAtGameTime(level.getGameTime());
        }
        newItem.setDeliveryId(source.getDeliveryId());
        newItem.setRemainingTtl(source.getRemainingTtl());
        if (source.isRemoteOrderDelivery()) newItem.markRemoteOrderDelivery();
        if (source.isFallbackSinkDelivery()) newItem.markFallbackSinkDelivery();
        if (source.isProviderReturnDelivery()) newItem.markProviderReturnDelivery();
        newItem.copyPersistedCargoFrom(source);
        travelingItems.add(newItem);
        markPersistentStateDirty();
        queueTransitUpsert(newItem);
    }

    private float getInitialSpeed() {
        return LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MIN_SPEED);
    }

    private boolean isNeighborPipe(Direction fromDirection) {
        if (level == null) {
            return false;
        }

        PipeBlockEntity cached = getCachedNeighborPipe(fromDirection);
        if (cached != null) {
            return true;
        }
        BlockState sourceState = level.getBlockState(getNeighborPos(fromDirection));
        return sourceState.getBlock() instanceof PipeBlock;
    }

    private boolean canAcceptFrom(Direction fromDirection, boolean fromPipe, ItemStack stack) {
        if (level == null) {
            return false;
        }

        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) {
            return false;
        }

        if (pipeBlock.getPipe() != null) {
            PipeContext context = createContext();
            return pipeBlock.getPipe().canAcceptFrom(context, fromDirection, stack);
        }

        return false;
    }

    /**
     * Check if this pipe can accept an item from the given direction (PipeConnection interface).
     * Delegates to the pipe's module logic.
     */
    @Override
    public boolean canAcceptFrom(Direction from, ItemStack stack) {
        if (!(getBlockState().getBlock() instanceof PipeBlock pipeBlock)) {
            return false;
        }
        ItemPipe pipe = pipeBlock.getPipe();
        if (pipe == null) {
            return false;
        }
        PipeContext ctx = createContext();
        return pipe.canAcceptFrom(ctx, from, stack);
    }

    private int getRemainingCapacity() {
        return VIRTUAL_CAPACITY - totalTravelingItemCount;
    }

    /** Current cached aggregate count of all cargo stacks in this pipe. */
    public int totalTravelingItemCount() {
        return totalTravelingItemCount;
    }

    /**
     * Compaction used by the tick runtime. Moving surviving cargo inside the backing array must not
     * transfer or reset its ownership observer; only cargo actually removed this tick is unobserved.
     */
    public void removeTickedTravelingItems(
            List<TravelingItem> first,
            List<TravelingItem> second,
            List<TravelingItem> third) {
        travelingItems.removeTicked(first, second, third);
    }

    /**
     * Routes every structural list mutation through the aggregate counter and observes supported
     * count mutations on owned cargo. The runtime batches movement decisions and the compact client
     * sync applies replacements directly, so counting only at pipe insertion call sites is insufficient.
     */
    private final class TravelAccountingList extends AbstractList<TravelingItem> {
        private final ArrayList<TravelingItem> backing = new ArrayList<>();

        private void observe(TravelingItem item) {
            item.setCountObserver(delta -> totalTravelingItemCount += delta);
        }

        private void unobserve(TravelingItem item) {
            item.setCountObserver(null);
        }

        @Override
        public TravelingItem get(int index) {
            return backing.get(index);
        }

        @Override
        public int size() {
            return backing.size();
        }

        @Override
        public TravelingItem set(int index, TravelingItem element) {
            TravelingItem previous = backing.set(index, element);
            if (previous == element) {
                return previous;
            }
            unobserve(previous);
            observe(element);
            totalTravelingItemCount += element.getStack().getCount() - previous.getStack().getCount();
            return previous;
        }

        @Override
        public void add(int index, TravelingItem element) {
            backing.add(index, element);
            observe(element);
            totalTravelingItemCount += element.getStack().getCount();
        }

        @Override
        public TravelingItem remove(int index) {
            TravelingItem removed = backing.remove(index);
            unobserve(removed);
            totalTravelingItemCount -= removed.getStack().getCount();
            return removed;
        }

        @Override
        public void clear() {
            for (TravelingItem item : backing) {
                unobserve(item);
            }
            backing.clear();
            totalTravelingItemCount = 0;
        }

        private void removeTicked(
                List<TravelingItem> first,
                List<TravelingItem> second,
                List<TravelingItem> third) {
            int firstIndex = 0;
            int secondIndex = 0;
            int thirdIndex = 0;
            int write = 0;
            for (int read = 0, size = backing.size(); read < size; read++) {
                TravelingItem item = backing.get(read);
                boolean remove = false;
                if (firstIndex < first.size() && first.get(firstIndex) == item) {
                    firstIndex++;
                    remove = true;
                } else if (secondIndex < second.size() && second.get(secondIndex) == item) {
                    secondIndex++;
                    remove = true;
                } else if (thirdIndex < third.size() && third.get(thirdIndex) == item) {
                    thirdIndex++;
                    remove = true;
                }
                if (remove) {
                    unobserve(item);
                    totalTravelingItemCount -= item.getStack().getCount();
                } else {
                    if (write != read) {
                        backing.set(write, item);
                    }
                    write++;
                }
            }
            for (int i = backing.size() - 1; i >= write; i--) {
                backing.remove(i);
            }
        }
    }

    private void recalculateTravelingItemCount() {
        int total = 0;
        for (TravelingItem item : travelingItems) {
            total += item.getStack().getCount();
        }
        totalTravelingItemCount = total;
    }

    // --- Energy Storage Access ---

    @Override
    public boolean acceptsLowTierEnergyFrom(Direction from) {
        BlockState state = getBlockState();
        if (state.getBlock() instanceof PipeBlock pipeBlock && pipeBlock.getPipe() != null) {
            PipeContext ctx = createContext();
            return pipeBlock.getPipe().acceptsLowTierEnergyFrom(ctx, from);
        }
        return false;
    }

    // --- Component handling for item drops ---

    // MC 1.21.1: Component system methods don't exist in this version.
    // Copper pipes lose oxidation state when picked up.
    // These methods are present in MC 1.21.11+ only.
}

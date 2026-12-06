package com.logistics.pipe.ui;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.network.SupplyCapability;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.pipe.requester.RequesterInventorySyncState;
import com.logistics.pipe.requester.RequesterItemEntry;
import com.logistics.pipe.requester.RequesterItemIdentity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/** Server-validated, revision-synchronized menu behind the modern requester screen. */
public class RequesterScreenHandler extends AbstractContainerMenu {
    private static final int SYNC_INTERVAL_TICKS = 30;
    private static final int MAX_ORDER_RATE_PER_SECOND = 8;

    private final PipeBlockEntity pipeEntity;
    @Nullable private final ServerPlayer viewer;
    @Nullable private final String targetModuleStateKey;
    private BlockPos pipePos;

    private final RequesterInventorySyncState syncState = new RequesterInventorySyncState();
    private final LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> lastServerSnapshot = new LinkedHashMap<>();
    private long serverRevision;
    private int ticksSinceSync = SYNC_INTERVAL_TICKS;
    private boolean forceFullSync = true;
    private boolean initialSyncSent;
    private int ticksSinceOrderSync;
    private int orderSyncGeneration;
    // Provider inventories are rescanned periodically rather than every tick; reusing the
    // expensive sorted/component-aware snapshot for that scan window avoids duplicating the
    // same work for every viewer of a large network.
    private record CachedSupplySnapshot(long gameTime, LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> snapshot) {}
    private static final Map<java.util.UUID, CachedSupplySnapshot> SUPPLY_SNAPSHOT_CACHE = new java.util.HashMap<>();

    private final Deque<Long> orderRequestTimes = new ArrayDeque<>();
    private final Deque<Long> recentNonces = new ArrayDeque<>();
    private long lastPreviewRequest;
    private long lastRefreshRequest;

    public RequesterScreenHandler(int syncId, Container playerInventory) {
        super(LogisticsPipe.SCREEN.REQUESTER, syncId);
        this.pipeEntity = null;
        this.viewer = null;
        this.targetModuleStateKey = null;
        this.pipePos = BlockPos.ZERO;
    }

    public RequesterScreenHandler(int syncId, Container playerInventory, PipeBlockEntity pipeEntity) {
        this(syncId, playerInventory, pipeEntity, null);
    }

    public RequesterScreenHandler(
            int syncId, Container playerInventory, PipeBlockEntity pipeEntity, @Nullable String targetModuleStateKey) {
        super(LogisticsPipe.SCREEN.REQUESTER, syncId);
        this.pipeEntity = pipeEntity;
        this.viewer = viewerOf(playerInventory);
        this.targetModuleStateKey = targetModuleStateKey;
        this.pipePos = pipeEntity == null ? BlockPos.ZERO : pipeEntity.getBlockPos();
    }

    @Nullable
    public static ServerPlayer viewerOf(Container playerInventory) {
        return playerInventory instanceof Inventory inventory && inventory.player instanceof ServerPlayer serverPlayer
                ? serverPlayer : null;
    }

    public BlockPos getPipePos() { return pipePos; }
    public void setPipePos(BlockPos pos) { this.pipePos = pos; }
    @Nullable public PipeBlockEntity pipeEntity() { return pipeEntity; }
    @Nullable public String targetModuleStateKey() { return targetModuleStateKey; }
    public RequesterInventorySyncState syncState() { return syncState; }

    /** Apply one inventory sync payload on the client. */
    public RequesterInventorySyncState.Result applySync(SyncRequesterInventoryPacket packet) {
        if (packet.containerId() != containerId) return RequesterInventorySyncState.Result.STALE;
        if (!pipePos.equals(BlockPos.ZERO) && !pipePos.equals(packet.pipePos())) {
            return RequesterInventorySyncState.Result.STALE;
        }
        setPipePos(packet.pipePos());
        return syncState.apply(packet);
    }

    public void forceFullSync() {
        forceFullSync = true;
        ticksSinceSync = SYNC_INTERVAL_TICKS;
    }

    public boolean allowRefreshRequest() {
        long now = System.nanoTime();
        if (now - lastRefreshRequest < 1_000_000_000L) return false;
        lastRefreshRequest = now;
        return true;
    }

    public void requestSyncSoon() {
        ticksSinceSync = Math.max(ticksSinceSync, SYNC_INTERVAL_TICKS - 3);
    }

    /** Per-menu sliding-window rate limit plus nonce replay protection for manual orders. */
    public boolean hasSeenOrderNonce(long nonce) {
        return recentNonces.contains(nonce);
    }

    public boolean allowOrderRequest(long nonce) {
        if (recentNonces.contains(nonce)) return false;
        long now = System.nanoTime();
        while (!orderRequestTimes.isEmpty() && now - orderRequestTimes.peekFirst() > 1_000_000_000L) {
            orderRequestTimes.removeFirst();
        }
        if (orderRequestTimes.size() >= MAX_ORDER_RATE_PER_SECOND) return false;
        orderRequestTimes.addLast(now);
        recentNonces.addLast(nonce);
        while (recentNonces.size() > 64) recentNonces.removeFirst();
        return true;
    }

    public boolean allowPreviewRequest() {
        long now = System.nanoTime();
        if (now - lastPreviewRequest < 250_000_000L) return false;
        lastPreviewRequest = now;
        return true;
    }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (pipeEntity == null || viewer == null || pipeEntity.getLevel() == null || pipeEntity.getLevel().isClientSide()) return;
        if (++ticksSinceSync >= SYNC_INTERVAL_TICKS) {
            ticksSinceSync = 0;
            sendInventorySync();
        }
        if (!initialSyncSent || ++ticksSinceOrderSync >= SYNC_INTERVAL_TICKS) {
            ticksSinceOrderSync = 0;
            initialSyncSent = true;
            if (ServerNetworking.canSend(viewer, SyncOrderMonitorPacket.TYPE)) {
                boolean includeMissing = orderSyncGeneration++ % 5 == 0;
                ServerNetworking.send(viewer, OrderMonitorScreenHandler.snapshot(containerId, pipePos, pipeEntity, includeMissing));
            }
        }
    }

    private void sendInventorySync() {
        if (!ServerNetworking.canSend(viewer, SyncRequesterInventoryPacket.TYPE)) return;
        LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> current = serverSnapshot();
        if (!forceFullSync && sameSnapshot(lastServerSnapshot, current)) return;
        serverRevision++;
        boolean full = forceFullSync;
        ArrayList<SyncRequesterInventoryPacket.Entry> updates = new ArrayList<>();
        ArrayList<ItemStack> removed = new ArrayList<>();
        if (!full) {
            for (RequesterItemEntry entry : current.values()) {
                RequesterItemEntry old = lastServerSnapshot.get(entry.identity());
                if (old == null || old.stock() != entry.stock() || old.craftable() != entry.craftable()) {
                    updates.add(new SyncRequesterInventoryPacket.Entry(entry.item(), entry.stock(), entry.craftable()));
                }
            }
            for (RequesterItemEntry old : lastServerSnapshot.values()) {
                if (!current.containsKey(old.identity())) removed.add(old.item());
            }
            if (updates.size() + removed.size() > SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES) full = true;
        }
        if (full) {
            ArrayList<SyncRequesterInventoryPacket.Entry> all = new ArrayList<>();
            for (RequesterItemEntry entry : current.values()) {
                all.add(new SyncRequesterInventoryPacket.Entry(entry.item(), entry.stock(), entry.craftable()));
            }
            int chunks = Math.max(1, (all.size() + SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES - 1)
                    / SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES);
            for (int chunk = 0; chunk < chunks; chunk++) {
                int from = chunk * SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES;
                int to = Math.min(all.size(), from + SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES);
                ServerNetworking.send(viewer, new SyncRequesterInventoryPacket(
                        containerId, pipePos, serverRevision, chunk, chunks, true,
                        all.isEmpty() ? java.util.List.of() : all.subList(from, to), java.util.List.of()));
            }
        } else {
            ServerNetworking.send(viewer, new SyncRequesterInventoryPacket(
                    containerId, pipePos, serverRevision, 0, 1, false, updates, removed));
        }
        lastServerSnapshot.clear();
        lastServerSnapshot.putAll(current);
        forceFullSync = false;
    }

    private LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> serverSnapshot() {
        LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> result = new LinkedHashMap<>();
        var network = NetworkRegistry.getOrCreateNetwork(pipeEntity.getLevel(), pipePos);
        if (network == null) return result;
        if (network instanceof com.logistics.pipe.network.PipeNetwork pipeNetwork) {
            long gameTime = pipeEntity.getLevel().getGameTime();
            CachedSupplySnapshot cached = SUPPLY_SNAPSHOT_CACHE.get(pipeNetwork.getId());
            if (cached != null && gameTime - cached.gameTime() < 6) {
                return new LinkedHashMap<>(cached.snapshot());
            }
            result = buildServerSnapshot(network);
            SUPPLY_SNAPSHOT_CACHE.put(pipeNetwork.getId(), new CachedSupplySnapshot(gameTime, new LinkedHashMap<>(result)));
            return result;
        }
        return buildServerSnapshot(network);
    }

    private LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> buildServerSnapshot(
            com.logistics.core.lib.network.ILogisticsNetwork network) {
        LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> result = new LinkedHashMap<>();
        ArrayList<Map.Entry<IItemKey, SupplyCapability>> sorted = new ArrayList<>(network.getSupplyCapabilities().entrySet());
        sorted.sort((a, b) -> {
            var as = a.getKey().toStack(1);
            var bs = b.getKey().toStack(1);
            int byItem = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(as.getItem())
                    .compareTo(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(bs.getItem()));
            if (byItem != 0) return byItem;
            return Integer.compare(as.getComponentsPatch().hashCode(), bs.getComponentsPatch().hashCode());
        });
        for (var entry : sorted) {
            ItemStack stack = entry.getKey().toStack(1);
            result.put(RequesterItemIdentity.of(stack), new RequesterItemEntry(
                    stack, entry.getValue().stock(), entry.getValue().craftable()));
        }
        return result;
    }

    private boolean sameSnapshot(
            LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> a,
            LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> b) {
        if (a.size() != b.size()) return false;
        for (var entry : a.entrySet()) {
            RequesterItemEntry other = b.get(entry.getKey());
            if (other == null || other.stock() != entry.getValue().stock()
                    || other.craftable() != entry.getValue().craftable()) return false;
        }
        return true;
    }

    @Override
    public boolean stillValid(Player player) {
        return PipeMenuValidity.stillValid(pipeEntity, player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }
}

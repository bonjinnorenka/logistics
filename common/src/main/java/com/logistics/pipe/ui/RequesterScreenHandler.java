package com.logistics.pipe.ui;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.pipe.requester.RequesterInventorySyncState;
import com.logistics.pipe.requester.RequesterItemEntry;
import com.logistics.pipe.requester.RequesterItemIdentity;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Server-validated, revision-synchronized menu behind the modern requester screen. */
public class RequesterScreenHandler extends AbstractContainerMenu {
    private static final int SYNC_INTERVAL_TICKS = 30;
    private static final int MAX_ORDER_RATE_PER_SECOND = 8;
    private static final long ORDER_COOLDOWN_NANOS = 500_000_000L;
    private static final int MAX_TRACKED_ORDER_KEYS = 1024;
    private static final int MAX_CACHED_RESULTS_PER_KEY = 64;
    private static final UUID UNKNOWN_PLAYER = new UUID(0L, 0L);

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

    private long lastPreviewRequest;
    private long lastRefreshRequest;

    private record OrderAdmissionKey(BlockPos pipePos, ResourceKey<Level> dimension, UUID playerId) {}

    private static final class OrderAdmissionState {
        private final Deque<Long> orderRequestTimes = new ArrayDeque<>();
        private final LinkedHashMap<Long, List<com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult>> results =
                new LinkedHashMap<>();
        private final LinkedHashMap<Long, List<LogisticsWorldData.OrderLine>> intents = new LinkedHashMap<>();
        private long lastOrderAt;
        private long lastMaxAt;
    }

    private static final LinkedHashMap<OrderAdmissionKey, OrderAdmissionState> ORDER_ADMISSION =
            new LinkedHashMap<>();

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
    public UUID viewerId() { return viewer == null ? UNKNOWN_PLAYER : viewer.getUUID(); }
    @Nullable public String targetModuleStateKey() { return targetModuleStateKey; }
    public RequesterInventorySyncState syncState() { return syncState; }

    /** Latest server-side inventory revision; order/MAX requests echoing an older one are stale. */
    public long serverRevision() { return serverRevision; }

    /** Whether this exact item identity is present in the requester's current server-side capability view. */
    public boolean isKnownRequesterItem(ItemStack stack) {
        return !stack.isEmpty() && serverSnapshot().containsKey(RequesterItemIdentity.of(stack));
    }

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

    /** Pipe/player-scoped replay protection that survives closing and reopening the menu. */
    public boolean hasSeenOrderNonce(long nonce) {
        OrderAdmissionState state;
        synchronized (ORDER_ADMISSION) {
            state = ORDER_ADMISSION.get(orderAdmissionKey());
        }
        return state != null && state.results.containsKey(nonce);
    }

    /**
     * Shared manual-order admission for single and batch requests. A nonce is reserved before the
     * order is evaluated; the completed result is then cached by {@link #recordOrderResult}.
     */
    public boolean allowOrderRequest(long nonce) {
        return allowOrderRequest(nonce, null);
    }

    /** Intent-aware variant; packets must use it so a reused nonce cannot borrow another order's result. */
    public boolean allowOrderRequest(long nonce, @Nullable List<LogisticsWorldData.OrderLine> intent) {
        long now = System.nanoTime();
        OrderAdmissionState state = admissionState();
        synchronized (state) {
            if (state.results.containsKey(nonce)) return false;
            while (!state.orderRequestTimes.isEmpty()
                    && now - state.orderRequestTimes.peekFirst() > 1_000_000_000L) {
                state.orderRequestTimes.removeFirst();
            }
            if (now - state.lastOrderAt < ORDER_COOLDOWN_NANOS) return false;
            if (state.orderRequestTimes.size() >= MAX_ORDER_RATE_PER_SECOND) return false;
            state.orderRequestTimes.addLast(now);
            state.lastOrderAt = now;
            state.results.put(nonce, null);
            state.intents.put(nonce, intent == null ? null : copyIntent(intent));
            while (state.results.size() > MAX_CACHED_RESULTS_PER_KEY) {
                var eldest = state.results.entrySet().iterator();
                Long eldestNonce = eldest.next().getKey();
                eldest.remove();
                state.intents.remove(eldestNonce);
            }
            return true;
        }
    }

    /** Cache the authoritative outcome so a retransmitted nonce is idempotent instead of reordered. */
    public void recordOrderResult(
            long nonce, List<com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult> results) {
        OrderAdmissionState state;
        synchronized (ORDER_ADMISSION) {
            state = ORDER_ADMISSION.get(orderAdmissionKey());
        }
        if (state == null) return;
        synchronized (state) {
            // The first completed outcome is authoritative. A later nonce collision with a
            // different intent must not overwrite an accepted order's replay result.
            if (state.results.containsKey(nonce) && state.results.get(nonce) == null) {
                state.results.put(nonce, List.copyOf(results));
            }
        }
    }

    /** Cached outcome for a replayed nonce, or null when the nonce is unknown or still unresolved. */
    public List<com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult> cachedOrderResult(long nonce) {
        return cachedOrderResult(nonce, null);
    }

    /** Intent-aware cached outcome. A nonce reused for different items/amounts is never answered with stale success. */
    public List<com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult> cachedOrderResult(
            long nonce, @Nullable List<LogisticsWorldData.OrderLine> intent) {
        OrderAdmissionState state;
        synchronized (ORDER_ADMISSION) {
            state = ORDER_ADMISSION.get(orderAdmissionKey());
        }
        if (state == null) return null;
        synchronized (state) {
            List<com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult> result = state.results.get(nonce);
            if (result == null || !intentsMatch(state.intents.get(nonce), intent)) return null;
            return result;
        }
    }

    private static List<LogisticsWorldData.OrderLine> copyIntent(List<LogisticsWorldData.OrderLine> intent) {
        List<LogisticsWorldData.OrderLine> copy = new ArrayList<>(intent.size());
        for (LogisticsWorldData.OrderLine line : intent) {
            copy.add(new LogisticsWorldData.OrderLine(line.item().copyWithCount(1), line.amount()));
        }
        return List.copyOf(copy);
    }

    private static boolean intentsMatch(
            @Nullable List<LogisticsWorldData.OrderLine> left, @Nullable List<LogisticsWorldData.OrderLine> right) {
        if (left == null || right == null) return true; // legacy unit-test path only; packets always pass both
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (a.amount() != b.amount() || !ItemStack.isSameItemSameComponents(a.item(), b.item())) return false;
        }
        return true;
    }

    private OrderAdmissionKey orderAdmissionKey() {
        ResourceKey<Level> dimension = pipeEntity != null && pipeEntity.getLevel() != null
                ? pipeEntity.getLevel().dimension() : Level.OVERWORLD;
        return new OrderAdmissionKey(pipePos, dimension, viewer == null ? UNKNOWN_PLAYER : viewer.getUUID());
    }

    public boolean allowPreviewRequest() {
        long now = System.nanoTime();
        if (now - lastPreviewRequest < 250_000_000L) return false;
        lastPreviewRequest = now;
        return true;
    }

    public boolean allowMaxRequest() {
        long now = System.nanoTime();
        OrderAdmissionState state = admissionState();
        synchronized (state) {
            if (now - state.lastMaxAt < 500_000_000L) return false;
            state.lastMaxAt = now;
            return true;
        }
    }

    private OrderAdmissionState admissionState() {
        synchronized (ORDER_ADMISSION) {
            OrderAdmissionState state = ORDER_ADMISSION.computeIfAbsent(orderAdmissionKey(), key -> new OrderAdmissionState());
            while (ORDER_ADMISSION.size() > MAX_TRACKED_ORDER_KEYS) {
                var eldest = ORDER_ADMISSION.entrySet().iterator();
                if (!eldest.hasNext()) break;
                eldest.next();
                eldest.remove();
            }
            return state;
        }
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


    public void invalidateSupplySnapshotCache() {
        var network = NetworkRegistry.getOrCreateNetwork(pipeEntity.getLevel(), pipePos);
        if (network instanceof com.logistics.pipe.network.PipeNetwork pipeNetwork) {
            SUPPLY_SNAPSHOT_CACHE.remove(pipeNetwork.getId());
        }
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
            if (SUPPLY_SNAPSHOT_CACHE.size() >= 64) SUPPLY_SNAPSHOT_CACHE.clear();
            SUPPLY_SNAPSHOT_CACHE.put(pipeNetwork.getId(), new CachedSupplySnapshot(gameTime, new LinkedHashMap<>(result)));
            return result;
        }
        return buildServerSnapshot(network);
    }

    private LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> buildServerSnapshot(
            com.logistics.core.lib.network.ILogisticsNetwork network) {
        LinkedHashMap<RequesterItemIdentity, RequesterItemEntry> result = new LinkedHashMap<>();
        // The client owns user-selected sorting; server-side ordering only duplicated an
        // expensive O(n log n) scan for every large network snapshot.
        for (var entry : network.getSupplyCapabilities().entrySet()) {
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

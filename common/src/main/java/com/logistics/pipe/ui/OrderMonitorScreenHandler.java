package com.logistics.pipe.ui;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.network.OrderSnapshot;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity;
import com.logistics.pipe.remote.entity.HubGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Read-only order monitor menu. The server re-reads the real network controller for every sync;
 * opening or viewing this menu never places, changes or completes an order.
 */
public class OrderMonitorScreenHandler extends AbstractContainerMenu {
    public static final int SYNC_INTERVAL = 15;
    public static final int MAX_ROWS = 64;

    @Nullable
    private final PipeBlockEntity pipe;
    @Nullable
    protected final ServerPlayer viewer;
    private BlockPos pos;
    private boolean positionSynced;
    private int sinceSync;
    private boolean syncSent;
    private SyncOrderMonitorPacket view = new SyncOrderMonitorPacket(0, BlockPos.ZERO, false, List.of());

    /** Client-side constructor used by the registered menu type. */
    public OrderMonitorScreenHandler(int syncId, Container playerInventory) {
        this(syncId, playerInventory, null, BlockPos.ZERO, false);
    }

    private OrderMonitorScreenHandler(int syncId, Container playerInventory, @Nullable PipeBlockEntity pipe,
            BlockPos pos, boolean positionSynced) {
        super(LogisticsPipe.SCREEN.ORDER_MONITOR, syncId);
        this.pipe = pipe;
        this.pos = pos;
        this.positionSynced = positionSynced;
        this.viewer = RequesterScreenHandler.viewerOf(playerInventory);
    }

    /** Server-side factory used when the monitor is used on a pipe. */
    public static OrderMonitorScreenHandler create(int syncId, Inventory inventory, PipeBlockEntity pipe) {
        return new OrderMonitorScreenHandler(syncId, inventory, pipe, pipe.getBlockPos(), true);
    }

    public BlockPos pos() {
        return pos;
    }

    public boolean hasSyncedPosition() {
        return positionSynced;
    }

    public SyncOrderMonitorPacket view() {
        return view;
    }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (viewer == null) return;
        boolean due = !syncSent || ++sinceSync >= SYNC_INTERVAL;
        if (!due || !ServerNetworking.canSend(viewer, SyncOrderMonitorPacket.TYPE)) return;
        sinceSync = 0;
        syncSent = true;
        ServerNetworking.send(viewer, snapshot(containerId, pos, pipe));
    }

    public static SyncOrderMonitorPacket snapshot(int containerId, BlockPos pos, @Nullable PipeBlockEntity pipe) {
        return snapshot(containerId, pos, pipe, true);
    }

    public static SyncOrderMonitorPacket snapshot(int containerId, BlockPos pos, @Nullable PipeBlockEntity pipe, boolean includeMissing) {
        if (pipe == null || pipe.getLevel() == null) {
            return new SyncOrderMonitorPacket(containerId, pos, false, List.of());
        }
        ILogisticsNetwork network = NetworkRegistry.getNetwork(pipe.getLevel(), pipe.getBlockPos());
        if (network == null) return new SyncOrderMonitorPacket(containerId, pos, false, List.of());

        List<SyncOrderMonitorPacket.Row> rows = new ArrayList<>();
        for (OrderSnapshot order : (network instanceof com.logistics.pipe.network.PipeNetwork pipeNetwork
                ? pipeNetwork.snapshotOrders(MAX_ROWS, includeMissing)
                : network.snapshotOrders(MAX_ROWS))) {
            boolean remote = isRemote(order, pipe);
            long remoteArrived = 0;
            long remoteOutstanding = 0;
            long pipeTransit = order.inTransit();
            boolean edgeSourced = false;
            long edgePipeTransit = 0;
            for (BlockPos provider : order.providers()) {
                if (pipe.getLevel().getBlockEntity(provider) instanceof EdgeGatewayBlockEntity edge) {
                    edgeSourced = true;
                    edgePipeTransit += edge.inflightForwardAmount(order.orderId());
                    var entry = edge.forwardEntry(order.orderId());
                    if (entry != null) {
                        remoteArrived += entry.arrived();
                        remoteOutstanding += Math.max(0L, entry.remaining() - entry.arrived());
                    }
                }
            }
            if (edgeSourced) {
                // For remote supply the network's in-transit book starts as a promise before any
                // cargo exists. The edge's inflight shadow is the truthful physical pipe quantity.
                pipeTransit = edgePipeTransit;
            }
            for (Direction direction : Direction.values()) {
                if (pipe.getLevel().getBlockEntity(order.requester().relative(direction))
                        instanceof HubGatewayBlockEntity hub) {
                    for (var remoteOrder : hub.orderBook().all()) {
                        if (order.orderId().equals(remoteOrder.networkOrderId())) {
                            remoteArrived += remoteOrder.receivedAtHub();
                            remoteOutstanding += remoteOrder.outstandingAtHub();
                        }
                    }
                }
            }
            List<ItemStack> missing = new ArrayList<>();
            for (var key : order.missing()) {
                if (missing.size() >= 4) break;
                missing.add(key.toStack(1));
            }
            rows.add(new SyncOrderMonitorPacket.Row(
                    order.orderId().toString(),
                    order.item().toStack(1),
                    order.ordered(),
                    order.delivered(),
                    order.queued(),
                    pipeTransit,
                    order.reserved(),
                    order.providers().isEmpty() ? BlockPos.ZERO : order.providers().get(0),
                    order.requester(),
                    remote,
                    remoteArrived,
                    remoteOutstanding,
                    missing,
                    order.stateKey(),
                    order.createdAt(),
                    order.updatedAt(),
                    order.failed(),
                    order.interrupted()));
        }
        return new SyncOrderMonitorPacket(containerId, pos, network.isPowered(), List.copyOf(rows));
    }

    private static boolean isRemote(OrderSnapshot order, @Nullable PipeBlockEntity pipe) {
        if (pipe == null || pipe.getLevel() == null) return false;
        for (BlockPos provider : order.providers()) {
            if (pipe.getLevel().getBlockEntity(provider) instanceof EdgeGatewayBlockEntity) return true;
        }
        for (Direction direction : Direction.values()) {
            if (pipe.getLevel().getBlockEntity(order.requester().relative(direction))
                    instanceof HubGatewayBlockEntity) return true;
        }
        return false;
    }

    /** Apply a server snapshot on the client menu. */
    public boolean applySync(SyncOrderMonitorPacket packet) {
        if (packet.containerId() != containerId) return false;
        if (positionSynced && !pos.equals(packet.pos())) return false;
        if (!positionSynced) {
            pos = packet.pos();
            positionSynced = true;
        }
        view = packet;
        return true;
    }

    @Override
    public boolean stillValid(Player player) {
        return pipe != null && !pipe.isRemoved() && PipeMenuValidity.isWithinReach(player, pipe.getBlockPos());
    }

    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }
}

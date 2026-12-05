package com.logistics.pipe.ui;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.remote.RemoteOrder;
import com.logistics.pipe.remote.RemoteRestocker;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The branch's screen: order from the central network, keep the shelves topped up, and see what
 * arrived.
 *
 * <h2>Server-side authority</h2>
 * Every button here calls a block-entity method and displays whatever key it returns. The screen
 * never decides that an order may be placed, that a rule may be removed or that a stuck order may
 * be cleared; it only shows the answer. That is what keeps a stale screen or a crafted packet from
 * becoming a second, weaker set of rules.
 */
public class EdgeGatewayScreenHandler extends AbstractGatewayScreenHandler {

    /**
     * Upper bound on stock lines in one sync.
     *
     * <p>This is a packet-size guard, not a page size: the whole central stock is sent, because a
     * search that can only see the first N items cannot find the item the player actually wants. The
     * requester screen syncs its network the same way. 8192 distinct item types is far beyond any
     * realistic pack, and keeping the cap means a pathological network cannot build a payload the
     * client has to refuse.
     */
    public static final int MAX_STOCK_ROWS = 8192;

    @Nullable
    private final EdgeGatewayBlockEntity edge;

    private String messageKey = "";
    private long messageValue = -1;

    private SyncGatewayScreenPacket view = emptyView();

    public EdgeGatewayScreenHandler(int syncId, Container playerInventory) {
        this(syncId, playerInventory, null, BlockPos.ZERO, false);
    }

    public EdgeGatewayScreenHandler(int syncId, Container playerInventory, EdgeGatewayBlockEntity edge) {
        this(syncId, playerInventory, edge, edge.getBlockPos(), true);
    }

    private EdgeGatewayScreenHandler(int syncId, Container playerInventory,
            @Nullable EdgeGatewayBlockEntity edge, BlockPos pos, boolean positionSynced) {
        super(LogisticsPipe.SCREEN.EDGE_GATEWAY, syncId, pos, playerInventory, positionSynced);
        this.edge = edge;
    }

    /** Server-side factory used by the block when it opens the menu. */
    public static EdgeGatewayScreenHandler create(int syncId, Inventory inventory, EdgeGatewayBlockEntity edge) {
        return new EdgeGatewayScreenHandler(syncId, inventory, edge);
    }

    @Nullable
    @Override
    public AbstractGatewayBlockEntity gateway() {
        return edge;
    }

    public SyncGatewayScreenPacket view() {
        return view;
    }

    private static SyncGatewayScreenPacket emptyView() {
        return new SyncGatewayScreenPacket(
                0, BlockPos.ZERO, SyncGatewayScreenPacket.Header.EMPTY,
                SyncGatewayScreenPacket.Status.NONE, SyncGatewayScreenPacket.Sections.EMPTY);
    }

    @Override
    protected SyncGatewayScreenPacket snapshot() {
        if (edge == null) return emptyView();

        return new SyncGatewayScreenPacket(
                containerId,
                pos(),
                header(),
                new SyncGatewayScreenPacket.Status(edge.restock().isEnabled(), messageKey, messageValue),
                new SyncGatewayScreenPacket.Sections(
                        orderRows(), stockRows(), restockRows(), receivedRows()));
    }

    /** Orders the hub holds. With one edge per hub these are all this branch's. */
    private List<SyncGatewayScreenPacket.Row> orderRows() {
        var book = edge == null ? null : edge.partnerOrderBook();
        if (book == null) return List.of();

        List<SyncGatewayScreenPacket.Row> rows = new ArrayList<>();
        for (RemoteOrder order : book.all()) {
            rows.add(new SyncGatewayScreenPacket.Row(
                    order.item().toStack(1),
                    order.requested(),
                    order.deliveredToEdge(),
                    order.receivedAtHub(),
                    HubGatewayScreenHandler.orderLabel(order.state()),
                    false));
        }
        return List.copyOf(rows);
    }

    /** What the central network offers right now, craftable items included. */
    private List<SyncGatewayScreenPacket.Row> stockRows() {
        var lookup = edge == null ? null : edge.stockLookup();
        if (lookup == null || !lookup.isAvailable()) return List.of();

        return toStockRows(lookup.snapshot(), MAX_STOCK_ROWS);
    }

    /**
     * Turn a network snapshot into display rows: everything, sorted, then capped.
     *
     * <p>Package-private and static so the ordering rule can be tested without a block entity: the
     * bug it fixes was that the list was cut <em>before</em> sorting, which kept an arbitrary slice of
     * the map's iteration order and made different items disappear from the search each sync.
     */
    static List<SyncGatewayScreenPacket.Row> toStockRows(Map<ItemStack, Long> snapshot, int limit) {
        List<SyncGatewayScreenPacket.Row> rows = new ArrayList<>();
        for (var entry : snapshot.entrySet()) {
            ItemStack stack = entry.getKey();
            if (stack.isEmpty()) continue;
            long amount = entry.getValue();
            boolean craftable = amount == Long.MAX_VALUE;
            if (craftable) amount = 0;
            rows.add(new SyncGatewayScreenPacket.Row(stack.copyWithCount(1), amount, 0, 0, "", craftable));
        }
        rows.sort(Comparator.comparing(row -> row.item().getHoverName().getString().toLowerCase(Locale.ROOT)));
        if (rows.size() > limit) rows = rows.subList(0, limit);
        return List.copyOf(rows);
    }

    /** One line per restock rule, with the three numbers a player needs to understand it. */
    private List<SyncGatewayScreenPacket.Row> restockRows() {
        if (edge == null) return List.of();

        List<SyncGatewayScreenPacket.Row> rows = new ArrayList<>();
        for (var setting : edge.restock().settings()) {
            ItemStack icon = setting.item().toStack(1);
            long local = RemoteRestocker.localStock(edge.receivedInventory(), icon);
            var status = edge.orderStatus(setting.requestId());
            long inFlight = inFlight(setting.requestId());
            rows.add(new SyncGatewayScreenPacket.Row(
                    icon,
                    setting.effectiveTarget(),
                    local,
                    inFlight,
                    "gui.logistics.gateway.restock." + status.name().toLowerCase(Locale.ROOT),
                    false));
        }
        return List.copyOf(rows);
    }

    /** How much of a live order the branch is still owed. */
    private long inFlight(@Nullable java.util.UUID requestId) {
        if (requestId == null || edge == null) return 0;
        var book = edge.partnerOrderBook();
        RemoteOrder order = book == null ? null : book.get(requestId);
        return order == null ? 0 : order.outstandingToEdge();
    }

    private List<SyncGatewayScreenPacket.Row> receivedRows() {
        if (edge == null) return List.of();

        List<SyncGatewayScreenPacket.Row> rows = new ArrayList<>();
        var received = edge.receivedInventory();
        for (int slot = 0; slot < received.getContainerSize(); slot++) {
            ItemStack stack = received.getItem(slot);
            if (stack.isEmpty()) continue;
            rows.add(new SyncGatewayScreenPacket.Row(
                    stack.copyWithCount(1), stack.getCount(), 0, 0, "", false));
        }
        return List.copyOf(rows);
    }

    @Override
    public boolean applySync(SyncGatewayScreenPacket packet) {
        if (!super.applySync(packet)) return false;
        this.view = packet;
        return true;
    }

    private void record(AbstractGatewayBlockEntity.ActionResult result) {
        messageKey = result.messageKey();
        messageValue = result.value();
        requestSync();
    }

    // ==================== Actions ====================

    public void setPairId(@Nullable String pairId) {
        if (edge == null) return;
        record(edge.trySetPairId(pairId));
    }

    public void placeOrder(ItemStack item, long amount) {
        if (edge == null) return;
        record(edge.placeManualOrder(item, amount));
    }

    public void setRestockTarget(ItemStack item, long target) {
        if (edge == null) return;
        record(edge.setRestockTarget(item, target));
    }

    public void removeRestockTarget(ItemStack item) {
        if (edge == null) return;
        record(edge.removeRestockTarget(item));
    }

    public void toggleRestock() {
        if (edge == null) return;
        record(edge.toggleRestock());
    }

    public void resolveOrder(ItemStack item) {
        if (edge == null || item.isEmpty()) return;
        IItemKey key = com.logistics.core.lib.storage.ItemStorageLookup.of(item);
        record(edge.resolveRestockOrder(key));
    }

    public void collectReceived(net.minecraft.world.entity.player.Player player) {
        if (edge == null) return;
        record(edge.collectReceived(player));
    }

    @Override
    protected String networkKey() {
        return GatewayMenuNetworks.describe(edge);
    }
}

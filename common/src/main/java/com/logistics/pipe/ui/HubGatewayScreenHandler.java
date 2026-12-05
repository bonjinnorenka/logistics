package com.logistics.pipe.ui;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import com.logistics.pipe.remote.entity.HubGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The hub's screen: what the pair is, whether it is connected, and what the branches asked for.
 *
 * <p>Nothing here can create work. The hub is the authority for orders, so letting a screen place
 * one would mean a second path to the same decision; the player orders from the branch that wants
 * the goods instead.
 */
public class HubGatewayScreenHandler extends AbstractGatewayScreenHandler {

    @Nullable
    private final HubGatewayBlockEntity hub;

    /** Translation key of the last action's outcome, shown until the next one. */
    private String messageKey = "";
    private long messageValue = -1;

    /** Last snapshot applied from the server; the screen renders from this. */
    private SyncGatewayScreenPacket view = emptyView();

    public HubGatewayScreenHandler(int syncId, Container playerInventory) {
        this(syncId, playerInventory, null, BlockPos.ZERO, false);
    }

    public HubGatewayScreenHandler(int syncId, Container playerInventory, HubGatewayBlockEntity hub) {
        this(syncId, playerInventory, hub, hub.getBlockPos(), true);
    }

    private HubGatewayScreenHandler(int syncId, Container playerInventory, @Nullable HubGatewayBlockEntity hub,
            BlockPos pos, boolean positionSynced) {
        super(LogisticsPipe.SCREEN.HUB_GATEWAY, syncId, pos, playerInventory, positionSynced);
        this.hub = hub;
    }

    /** Server-side factory used by the block when it opens the menu. */
    public static HubGatewayScreenHandler create(int syncId, Inventory inventory, HubGatewayBlockEntity hub) {
        return new HubGatewayScreenHandler(syncId, inventory, hub);
    }

    @Nullable
    @Override
    public AbstractGatewayBlockEntity gateway() {
        return hub;
    }

    /** The snapshot the screen should draw. */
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
        if (hub == null) return emptyView();

        List<SyncGatewayScreenPacket.Row> orders = new ArrayList<>();
        for (var order : hub.orderBook().all()) {
            orders.add(new SyncGatewayScreenPacket.Row(
                    order.item().toStack(1),
                    order.requested(),
                    order.deliveredToEdge(),
                    order.receivedAtHub(),
                    orderLabel(order.state()),
                    false));
        }

        return new SyncGatewayScreenPacket(
                containerId,
                pos(),
                header(),
                new SyncGatewayScreenPacket.Status(false, messageKey, messageValue),
                new SyncGatewayScreenPacket.Sections(
                        List.copyOf(orders), List.of(), List.of(), List.of()));
    }

    /** Translation key for an order's state, so the client can resolve it. */
    public static String orderLabel(com.logistics.pipe.remote.RemoteOrder.State state) {
        return "gui.logistics.gateway.order."
                + state.name().toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public boolean applySync(SyncGatewayScreenPacket packet) {
        if (!super.applySync(packet)) return false;
        this.view = packet;
        return true;
    }

    /**
     * Change the pair id from the screen.
     *
     * <p>The block entity decides: a gateway still carrying cargo is refused, and the refusal comes
     * back as a message rather than an exception.
     */
    public void setPairId(@Nullable String pairId) {
        if (hub == null) return;
        AbstractGatewayBlockEntity.ActionResult result = hub.trySetPairId(pairId);
        messageKey = result.messageKey();
        messageValue = result.value();
        requestSync();
    }

    @Override
    protected String networkKey() {
        return GatewayMenuNetworks.describe(hub);
    }
}

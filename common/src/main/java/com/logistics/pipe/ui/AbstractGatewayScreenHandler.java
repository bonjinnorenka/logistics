package com.logistics.pipe.ui;

import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Shared behaviour of the two gateway screens.
 *
 * <h2>Why the server owns every field</h2>
 * The screen only ever displays what this menu computed on the server, and every button sends a
 * request that the server re-checks. A gateway can be broken, unpaired or unloaded between two
 * frames, so a client-side copy of "is this pair linked" would be wrong within a tick of being
 * right. The one thing the client keeps is which tab it is showing, because that changes nothing
 * outside the client.
 *
 * <h2>Refresh rate</h2>
 * A snapshot is pushed once on open and then once a second. Stock and buffer figures change
 * continuously, but a GUI cannot show more than that meaningfully, and the payload is large enough
 * that per-tick syncing would be wasteful.
 */
public abstract class AbstractGatewayScreenHandler extends AbstractContainerMenu {

    /** Ticks between snapshots; one second at twenty ticks. */
    public static final int SYNC_INTERVAL = 20;

    private BlockPos pos;
    private boolean positionSynced;
    @Nullable
    protected final ServerPlayer viewer;

    private int sinceSync;
    private boolean syncSent;

    protected AbstractGatewayScreenHandler(
            MenuType<?> type, int syncId, BlockPos pos, Container playerInventory, boolean positionSynced) {
        super(type, syncId);
        this.pos = pos;
        this.positionSynced = positionSynced;
        this.viewer = RequesterScreenHandler.viewerOf(playerInventory);
    }

    /** The block entity this menu edits, or {@code null} on the client and once it is gone. */
    @Nullable
    public abstract AbstractGatewayBlockEntity gateway();

    public BlockPos pos() {
        return pos;
    }

    /**
     * Whether this menu knows which gateway it represents. Server-side menus are constructed with
     * that position; client-side menus learn it from the first snapshot because vanilla's open-screen
     * packet carries no block position.
     */
    public boolean hasSyncedPosition() {
        return positionSynced;
    }

    public GatewayRole role() {
        return gateway() == null ? GatewayRole.HUB : gateway().role();
    }

    /** Build the snapshot to send. Implemented per end because the sections differ. */
    protected abstract SyncGatewayScreenPacket snapshot();

    /**
     * Marks the next {@link #broadcastChanges()} as needing a snapshot.
     *
     * <p>Called after an action so the screen shows its result immediately instead of up to a second
     * later.
     */
    public void requestSync() {
        sinceSync = SYNC_INTERVAL;
    }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (viewer == null) return;

        boolean due = !syncSent || ++sinceSync >= SYNC_INTERVAL;
        if (!due) return;

        if (!ServerNetworking.canSend(viewer, SyncGatewayScreenPacket.TYPE)) return;

        sinceSync = 0;
        syncSent = true;
        ServerNetworking.send(viewer, snapshot());
    }

    /**
     * Apply a snapshot to this menu.
     *
     * @return {@code true} when the payload was addressed to this menu
     */
    public boolean applySync(SyncGatewayScreenPacket packet) {
        if (packet.containerId() != containerId) return false;
        if (positionSynced && !pos.equals(packet.pos())) return false;
        if (!positionSynced) {
            pos = packet.pos();
            positionSynced = true;
        }
        return true;
    }

    @Override
    public boolean stillValid(Player player) {
        AbstractGatewayBlockEntity gateway = gateway();
        return gateway != null
                && !gateway.isRemoved()
                && PipeMenuValidity.isWithinReach(player, gateway.getBlockPos());
    }

    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }

    /** The shared header, filled from the live block entity. */
    protected SyncGatewayScreenPacket.Header header() {
        AbstractGatewayBlockEntity gateway = gateway();
        return gateway == null
                ? SyncGatewayScreenPacket.Header.EMPTY
                : new SyncGatewayScreenPacket.Header(
                        gateway.getPairId(), partnerText(), gateway.isLinked(), bufferText(), networkKey());
    }

    /** The partner's dimension and coordinates, or an empty string when there is no pair. */
    protected String partnerText() {
        AbstractGatewayBlockEntity gateway = gateway();
        if (gateway == null) return "";
        var partner = gateway.counterpart();
        return partner == null ? "" : partner.where().serialize();
    }

    /** Buffer usage, formatted here because it is only ever shown as one line of numbers. */
    protected String bufferText() {
        AbstractGatewayBlockEntity gateway = gateway();
        if (gateway == null) return "";
        return gateway.getBuffer().entryCount() + "/" + gateway.getBuffer().outboundCount()
                + " (" + gateway.getBuffer().totalItems() + ")";
    }

    /**
     * A one-line description of the network this end sits next to.
     *
     * @return a translation key, or an empty string when the gateway is not bound
     */
    protected String networkKey() {
        return gateway() == null ? "" : "gui.logistics.gateway.network.unknown";
    }
}

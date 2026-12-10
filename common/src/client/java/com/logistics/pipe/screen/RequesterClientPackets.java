package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.CraftPreviewResultPacket;
import com.logistics.pipe.network.packet.MaxAmountResultPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import net.minecraft.client.Minecraft;

/** Shared client packet routing for the modern requester screen. */
public final class RequesterClientPackets {
    private RequesterClientPackets() {}

    public static void handleInventory(SyncRequesterInventoryPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handleInventorySync(packet);
    }

    public static void handleOrders(SyncOrderMonitorPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handleOrders(packet);
    }

    public static void handleOrderResult(RequesterOrderResultPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) {
            screen.handleOrderResult(packet);
            return;
        }
        // A server nonce is shared across single and batch admission. If the result arrives while
        // no screen exists, the outcome is no longer unknown and must not keep blocking an
        // intentional repeat after the GUI is reopened.
        RequesterPendingOrders.forget(packet.pipePos(), false, packet.nonce());
        RequesterPendingOrders.forget(packet.pipePos(), true, packet.nonce());
    }

    public static void handlePreviewResult(CraftPreviewResultPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handlePreview(packet);
    }

    public static void handleMaxAmountResult(MaxAmountResultPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handleMaxAmount(packet);
    }
}

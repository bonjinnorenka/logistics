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
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handleOrderResult(packet);
    }

    public static void handlePreviewResult(CraftPreviewResultPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handlePreview(packet);
    }

    public static void handleMaxAmountResult(MaxAmountResultPacket packet) {
        if (Minecraft.getInstance().screen instanceof RequesterScreen screen) screen.handleMaxAmount(packet);
    }
}

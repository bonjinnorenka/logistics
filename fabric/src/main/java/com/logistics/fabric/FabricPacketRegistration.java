package com.logistics.fabric;

import com.logistics.automation.fabricator.SyncFabricatorOutputsPacket;
import com.logistics.automation.fabricator.ToggleFabricatorSelectionPacket;
import com.logistics.core.config.ConfigSyncPacket;
import com.logistics.core.lib.jei.SyncMachineRecipesPacket;
import com.logistics.power.engine.reaction.ReactionRecipeSyncPacket;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.network.packet.ClickFluidSupplierGaugePacket;
import com.logistics.pipe.network.packet.OpenChassisSlotPacket;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RefreshRequesterInventoryPacket;
import com.logistics.pipe.network.packet.RequestBatchOrderPacket;
import com.logistics.pipe.network.packet.RequestCraftPreviewPacket;
import com.logistics.pipe.network.packet.CraftPreviewResultPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.network.packet.SetFluidSupplierPacket;
import com.logistics.pipe.network.packet.SetSatelliteIdPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

public final class FabricPacketRegistration {
    private FabricPacketRegistration() {}

    public static void register() {
        // Wire common ServerNetworking SPI to Fabric's server-play networking
        ServerNetworking.register(ServerPlayNetworking::send, ServerPlayNetworking::canSend);

        // Serverbound packets
        PayloadTypeRegistry.playC2S().register(RequestItemPacket.TYPE, RequestItemPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(RequestItemPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(RefreshRequesterInventoryPacket.TYPE, RefreshRequesterInventoryPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(RefreshRequesterInventoryPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));
        PayloadTypeRegistry.playC2S().register(RequestBatchOrderPacket.TYPE, RequestBatchOrderPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(RequestBatchOrderPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));
        PayloadTypeRegistry.playC2S().register(RequestCraftPreviewPacket.TYPE, RequestCraftPreviewPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(RequestCraftPreviewPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(SetSatelliteIdPacket.TYPE, SetSatelliteIdPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(SetSatelliteIdPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(SetFluidSupplierPacket.TYPE, SetFluidSupplierPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(SetFluidSupplierPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(
                ClickFluidSupplierGaugePacket.TYPE, ClickFluidSupplierGaugePacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ClickFluidSupplierGaugePacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(GatewayActionPacket.TYPE, GatewayActionPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(GatewayActionPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(OpenChassisSlotPacket.TYPE, OpenChassisSlotPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(OpenChassisSlotPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        PayloadTypeRegistry.playC2S().register(
                ToggleFabricatorSelectionPacket.TYPE, ToggleFabricatorSelectionPacket.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ToggleFabricatorSelectionPacket.TYPE,
                (packet, context) -> context.server().execute(() -> packet.handle(context.player())));

        // Clientbound packets (type registration only; receiver registered in LogisticsPipeClient)
        PayloadTypeRegistry.playS2C().register(SyncRequesterInventoryPacket.TYPE, SyncRequesterInventoryPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncGatewayScreenPacket.TYPE, SyncGatewayScreenPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncOrderMonitorPacket.TYPE, SyncOrderMonitorPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(RequesterOrderResultPacket.TYPE, RequesterOrderResultPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(CraftPreviewResultPacket.TYPE, CraftPreviewResultPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(
                SyncFabricatorOutputsPacket.TYPE, SyncFabricatorOutputsPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(
                SyncMachineRecipesPacket.TYPE, SyncMachineRecipesPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(
                ReactionRecipeSyncPacket.TYPE, ReactionRecipeSyncPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(ConfigSyncPacket.TYPE, ConfigSyncPacket.CODEC);
    }
}

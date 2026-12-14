package com.logistics.neoforge;

import com.logistics.automation.fabricator.SyncFabricatorOutputsPacket;
import com.logistics.automation.fabricator.ToggleFabricatorSelectionPacket;
import com.logistics.core.config.ConfigSyncPacket;
import com.logistics.core.lib.jei.SyncMachineRecipesPacket;
import com.logistics.power.engine.reaction.ReactionRecipeSyncPacket;
import com.logistics.power.engine.reaction.jei.ReactionJeiSyncAdapter;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.network.packet.ClickFluidSupplierGaugePacket;
import com.logistics.pipe.network.packet.OpenChassisSlotPacket;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import com.logistics.pipe.network.packet.PipeTransitSyncRequestPacket;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RefreshRequesterInventoryPacket;
import com.logistics.pipe.network.packet.RequestBatchOrderPacket;
import com.logistics.pipe.network.packet.RequestCraftPreviewPacket;
import com.logistics.pipe.network.packet.RequestMaxAmountPacket;
import com.logistics.pipe.network.packet.MaxAmountResultPacket;
import com.logistics.pipe.network.packet.CraftPreviewResultPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.network.packet.SetFluidSupplierPacket;
import com.logistics.pipe.network.packet.SetSatelliteIdPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.function.Consumer;

public final class NeoForgePacketRegistration {
    private static volatile Consumer<SyncRequesterInventoryPacket> syncRequesterInventoryHandler = packet -> {};
    private static volatile Consumer<SyncGatewayScreenPacket> syncGatewayScreenHandler = packet -> {};
    private static volatile Consumer<SyncOrderMonitorPacket> syncOrderMonitorHandler = packet -> {};
    private static volatile Consumer<SyncFabricatorOutputsPacket> syncFabricatorOutputsHandler = packet -> {};
    private static volatile Consumer<SyncMachineRecipesPacket> syncMachineRecipesHandler = packet -> {};
    private static volatile Consumer<ConfigSyncPacket> configSyncHandler = packet -> {};
    private static volatile Consumer<RequesterOrderResultPacket> requesterOrderResultHandler = packet -> {};
    private static volatile Consumer<CraftPreviewResultPacket> craftPreviewResultHandler = packet -> {};
    private static volatile Consumer<MaxAmountResultPacket> maxAmountResultHandler = packet -> {};
    private static volatile Consumer<PipeTransitSyncPacket> pipeTransitSyncHandler = packet -> {};

    private NeoForgePacketRegistration() {}

    public static void register(IEventBus modBus) {
        ServerNetworking.register(
                PacketDistributor::sendToPlayer,
                (level, chunkPos, packet) -> {
                    for (ServerPlayer player : level.getChunkSource().chunkMap.getPlayers(chunkPos, false)) {
                        if (player.connection.hasChannel(packet.type())) {
                            PacketDistributor.sendToPlayer(player, packet);
                        }
                    }
                },
                (player, type) -> player.connection.hasChannel(type),
                (level, pos, type) -> {
                    if (!(level.getBlockEntity(pos)
                            instanceof com.logistics.pipe.block.entity.PipeBlockEntity pipe)) {
                        return;
                    }
                    boolean hasLegacyPlayer = false;
                    for (ServerPlayer player : level.getChunkSource().chunkMap.getPlayers(new net.minecraft.world.level.ChunkPos(pos), false)) {
                        if (!player.connection.hasChannel(type)) {
                            hasLegacyPlayer = true;
                            break;
                        }
                    }
                    if (!hasLegacyPlayer) {
                        return;
                    }
                    net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket legacyPacket =
                            net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(
                                    pipe,
                                    (blockEntity, registries) -> pipe.createLegacyTransitUpdateTag(
                                            level.registryAccess()));
                    for (ServerPlayer player : level.getChunkSource().chunkMap.getPlayers(new net.minecraft.world.level.ChunkPos(pos), false)) {
                        if (!player.connection.hasChannel(type)) {
                            player.connection.send(legacyPacket);
                        }
                    }
                });
        modBus.addListener(NeoForgePacketRegistration::registerPayloads);
    }

    public static void registerSyncRequesterInventoryHandler(Consumer<SyncRequesterInventoryPacket> handler) {
        syncRequesterInventoryHandler = handler;
    }

    public static void registerSyncGatewayScreenHandler(Consumer<SyncGatewayScreenPacket> handler) {
        syncGatewayScreenHandler = handler;
    }

    public static void registerRequesterOrderResultHandler(Consumer<RequesterOrderResultPacket> handler) {
        requesterOrderResultHandler = handler;
    }

    public static void registerCraftPreviewResultHandler(Consumer<CraftPreviewResultPacket> handler) {
        craftPreviewResultHandler = handler;
    }

    public static void registerMaxAmountResultHandler(Consumer<MaxAmountResultPacket> handler) {
        maxAmountResultHandler = handler;
    }

    public static void registerSyncOrderMonitorHandler(Consumer<SyncOrderMonitorPacket> handler) {
        syncOrderMonitorHandler = handler;
    }

    public static void registerSyncFabricatorOutputsHandler(Consumer<SyncFabricatorOutputsPacket> handler) {
        syncFabricatorOutputsHandler = handler;
    }

    public static void registerConfigSyncHandler(Consumer<ConfigSyncPacket> handler) {
        configSyncHandler = handler;
    }

    public static void registerSyncMachineRecipesHandler(Consumer<SyncMachineRecipesPacket> handler) {
        syncMachineRecipesHandler = handler;
    }

    public static void registerPipeTransitSyncHandler(Consumer<PipeTransitSyncPacket> handler) {
        pipeTransitSyncHandler = handler;
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("2");

        registrar.playToServer(RequestItemPacket.TYPE, RequestItemPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(RefreshRequesterInventoryPacket.TYPE, RefreshRequesterInventoryPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(RequestBatchOrderPacket.TYPE, RequestBatchOrderPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(RequestCraftPreviewPacket.TYPE, RequestCraftPreviewPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(RequestMaxAmountPacket.TYPE, RequestMaxAmountPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(SetSatelliteIdPacket.TYPE, SetSatelliteIdPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(SetFluidSupplierPacket.TYPE, SetFluidSupplierPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(ClickFluidSupplierGaugePacket.TYPE, ClickFluidSupplierGaugePacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(GatewayActionPacket.TYPE, GatewayActionPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(OpenChassisSlotPacket.TYPE, OpenChassisSlotPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.optional().playToServer(PipeTransitSyncRequestPacket.TYPE, PipeTransitSyncRequestPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));
        registrar.playToServer(ToggleFabricatorSelectionPacket.TYPE, ToggleFabricatorSelectionPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> packet.handle((ServerPlayer) context.player())));

        registrar.playToClient(SyncRequesterInventoryPacket.TYPE, SyncRequesterInventoryPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> syncRequesterInventoryHandler.accept(packet)));
        registrar.playToClient(SyncGatewayScreenPacket.TYPE, SyncGatewayScreenPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> syncGatewayScreenHandler.accept(packet)));
        registrar.playToClient(SyncOrderMonitorPacket.TYPE, SyncOrderMonitorPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> syncOrderMonitorHandler.accept(packet)));
        registrar.playToClient(RequesterOrderResultPacket.TYPE, RequesterOrderResultPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> requesterOrderResultHandler.accept(packet)));
        registrar.playToClient(CraftPreviewResultPacket.TYPE, CraftPreviewResultPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> craftPreviewResultHandler.accept(packet)));
        registrar.playToClient(MaxAmountResultPacket.TYPE, MaxAmountResultPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> maxAmountResultHandler.accept(packet)));
        registrar.playToClient(SyncFabricatorOutputsPacket.TYPE, SyncFabricatorOutputsPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> syncFabricatorOutputsHandler.accept(packet)));
        registrar.playToClient(SyncMachineRecipesPacket.TYPE, SyncMachineRecipesPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> syncMachineRecipesHandler.accept(packet)));
        registrar.playToClient(ReactionRecipeSyncPacket.TYPE, ReactionRecipeSyncPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> ReactionJeiSyncAdapter.INSTANCE.set(packet)));
        registrar.playToClient(ConfigSyncPacket.TYPE, ConfigSyncPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> configSyncHandler.accept(packet)));
        // This channel is optional so mixed-version clients and servers remain connectable. Servers
        // fall back to legacy block-entity sync for clients that do not negotiate it.
        registrar.optional().playToClient(PipeTransitSyncPacket.TYPE, PipeTransitSyncPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> pipeTransitSyncHandler.accept(packet)));
    }
}

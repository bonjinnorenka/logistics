package com.logistics.neoforge;

import com.logistics.core.fluid.CrudeOilEffects;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeTransitSyncDispatcher;
import com.logistics.power.cable.CableNetworkManager;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class NeoForgeNetworkTickHandler {
    private NeoForgeNetworkTickHandler() {}

    public static void register(IEventBus gameBus) {
        gameBus.addListener(NeoForgeNetworkTickHandler::onServerTick);
        gameBus.addListener(NeoForgeNetworkTickHandler::onLevelUnload);
        gameBus.addListener(NeoForgeNetworkTickHandler::onServerStopping);
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        PipeTransitSyncDispatcher.flushAll(event.getServer());
        NetworkRegistry.tickNetworks(event.getServer());
        CableNetworkManager.tickAll(event.getServer());
        CrudeOilEffects.tickAll(event.getServer());
    }

    /**
     * Forget the gateway directory when the server stops.
     *
     * <p>Block entities are removed as their levels unload, but an unloaded chunk keeps its
     * {@code setRemoved} silent in some paths, so a stale entry could survive into the next world
     * loaded in this JVM and appear to be a live gateway from the previous one.
     */
    private static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        PipeTransitSyncDispatcher.clear();
        com.logistics.pipe.remote.GatewayPairRegistry.get().clear();
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            PipeTransitSyncDispatcher.clearLevel(level);
            NetworkRegistry.clearLevel(level);
            CableNetworkManager.clearLevel(level);
        }
    }
}

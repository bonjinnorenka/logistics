package com.logistics.neoforge;

import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;

/** Sends compact transit snapshots after the vanilla chunk stream reaches a player. */
public final class NeoForgePipeTransitSync {
    private NeoForgePipeTransitSync() {}

    public static void register(IEventBus eventBus) {
        eventBus.addListener((ChunkWatchEvent.Sent event) -> {
            boolean compact = ServerNetworking.canSend(event.getPlayer(), PipeTransitSyncPacket.TYPE);
            for (BlockEntity blockEntity : event.getChunk().getBlockEntities().values()) {
                if (!(blockEntity instanceof PipeBlockEntity pipe) || pipe.getTravelingItems().isEmpty()) {
                    continue;
                }
                if (compact) {
                    ServerNetworking.send(event.getPlayer(), pipe.createFullTransitSyncPacket());
                } else {
                    event.getPlayer()
                            .connection
                            .send(net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(
                                    pipe,
                                    (entity, registries) -> pipe.createLegacyTransitUpdateTag(
                                            event.getPlayer().serverLevel().registryAccess())));
                }
            }
        });
    }
}

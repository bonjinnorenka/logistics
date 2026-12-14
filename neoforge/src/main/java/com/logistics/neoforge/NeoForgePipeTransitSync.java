package com.logistics.neoforge;

import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.PipeTransitSyncDispatcher;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;

/** Sends compact transit snapshots after the vanilla chunk stream reaches a player. */
public final class NeoForgePipeTransitSync {
    private NeoForgePipeTransitSync() {}

    public static void register(IEventBus eventBus) {
        eventBus.addListener((ChunkWatchEvent.Sent event) -> {
            boolean compact = ServerNetworking.canSend(event.getPlayer(), PipeTransitSyncPacket.TYPE);
            List<PipeTransitSyncPacket.PipeBatch> compactBatches = new ArrayList<>();
            for (BlockEntity blockEntity : event.getChunk().getBlockEntities().values()) {
                if (!(blockEntity instanceof PipeBlockEntity pipe)) {
                    continue;
                }
                if (compact) {
                    // Empty pipes need an explicit full snapshot too: a client that tracked this chunk
                    // while cargo was present must not keep stale visual entries after retracking it.
                    compactBatches.add(pipe.createFullTransitSyncPacket().pipes().getFirst());
                } else {
                    event.getPlayer()
                            .connection
                            .send(net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(
                                    pipe,
                                    (entity, registries) -> pipe.createLegacyTransitUpdateTag(
                                            event.getPlayer().serverLevel().registryAccess())));
                }
            }
            if (!compactBatches.isEmpty()) {
                PipeTransitSyncDispatcher.sendBatchesToPlayer(
                        event.getPlayer(), event.getChunk().getPos(), compactBatches);
            }
        });
    }
}

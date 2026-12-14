package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.compat.NbtCompat;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.PipeTransitSyncDispatcher;
import com.logistics.pipe.network.packet.PipeTransitSyncPacket;
import com.logistics.core.lib.pipe.TravelingItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ChunkPos;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * Shared pipe-infrastructure GameTest bodies, compiled directly into both loaders' {@code gametest}
 * source sets (see {@code common/build.gradle}). Loader-specific glue wires these into each loader's
 * own registration mechanism: Fabric's {@code @GameTest}-annotated {@code PipeInfrastructureGameTest}
 * delegates to these methods, and NeoForge's {@code PipeInfrastructureGameTestRegistration} references
 * them directly as {@code Consumer<GameTestHelper>} method references.
 */
public class PipeInfrastructureGameTestBody {

    /**
     * Simple test to verify game test infrastructure works.
     */
    public static void verifyGameTestWorks(GameTestHelper context) {
        // Just verify we can access blocks
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, Blocks.STONE);

        context.assertTrue(
                context.getBlockState(pos).is(Blocks.STONE),
                "Stone block should be placed"
        );

        context.succeed();
    }

    /**
     * Test that a pipe block can be placed and creates a block entity.
     */
    public static void testPipePlacement(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);

        // Place a copper transport pipe
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        // Verify block entity exists
        PipeBlockEntity blockEntity = (PipeBlockEntity) context.getBlockEntity(pos);
        if (blockEntity == null) {
            context.fail("Pipe block entity should exist at " + pos);
        }

        context.succeed();
    }

    /**
     * Test that different pipe types can be placed.
     */
    public static void testMultiplePipeTypes(GameTestHelper context) {
        // Place various pipe types
        context.setBlock(new BlockPos(0, 1, 0), LogisticsPipe.BLOCK.STONE_TRANSPORT_PIPE);
        context.setBlock(new BlockPos(1, 1, 0), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(new BlockPos(2, 1, 0), LogisticsPipe.BLOCK.ITEM_FILTER_PIPE);
        context.setBlock(new BlockPos(3, 1, 0), LogisticsPipe.BLOCK.ITEM_EXTRACTOR_PIPE);

        // Verify all have block entities
        if ((PipeBlockEntity) context.getBlockEntity(new BlockPos(0, 1, 0)) == null) {
            context.fail("Stone pipe should have block entity");
            return;
        }
        if ((PipeBlockEntity) context.getBlockEntity(new BlockPos(1, 1, 0)) == null) {
            context.fail("Copper pipe should have block entity");
            return;
        }
        if ((PipeBlockEntity) context.getBlockEntity(new BlockPos(2, 1, 0)) == null) {
            context.fail("Filter pipe should have block entity");
            return;
        }
        if ((PipeBlockEntity) context.getBlockEntity(new BlockPos(3, 1, 0)) == null) {
            context.fail("Extractor pipe should have block entity");
            return;
        }

        context.succeed();
    }

    /**
     * A pipe surrounded by four pipes must record those four as PIPE connections, and record
     * nothing above or below it.
     *
     * <p>Reads the cached connection types the renderer and the router both consume, after letting
     * the server tick the pipe — placing the neighbours is not enough on its own, the recalculation
     * has to run. Asserting only that the centre has a block entity would pass even with connection
     * tracking completely broken.
     */
    public static void testPipeConnections(GameTestHelper context) {
        BlockPos center = new BlockPos(1, 1, 1);

        // Place a central pipe with pipes on all four horizontal sides
        context.setBlock(center, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(center.north(), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(center.south(), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(center.east(), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(center.west(), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        // The connection cache is recalculated on tick, so give the server a few before reading it.
        context.runAfterDelay(3, () -> {
            PipeBlockEntity centerEntity = (PipeBlockEntity) context.getBlockEntity(center);
            if (centerEntity == null) {
                context.fail("Center pipe should have block entity");
                return;
            }

            for (Direction direction : Direction.Plane.HORIZONTAL) {
                PipeConnection.Type type = centerEntity.getCachedConnectionType(direction);
                if (type != PipeConnection.Type.PIPE) {
                    context.fail("Center pipe should report a PIPE connection to its " + direction
                            + " neighbour, got: " + type);
                    return;
                }
            }

            for (Direction direction : Direction.Plane.VERTICAL) {
                PipeConnection.Type type = centerEntity.getCachedConnectionType(direction);
                if (type != PipeConnection.Type.NONE) {
                    context.fail("Center pipe should report no connection " + direction
                            + " (nothing is there), got: " + type);
                    return;
                }
            }

            context.succeed();
        });
    }

    /**
     * The connection cache is recalculated once after a topology change and then left alone.
     *
     * <p>Driven by the server's own tick loop rather than by calling {@code PipeBlockEntity.tick}
     * directly: the flag going clean is then evidence that the pipe is actually registered as a
     * ticking block entity in the world, which a direct static call cannot show.
     */
    public static void testConnectionCacheOptimization(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(1, 1, 1);

        // Place a pipe
        context.setBlock(pipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipeEntity = (PipeBlockEntity) context.getBlockEntity(pipePos);
        if (pipeEntity == null) {
            context.fail("Pipe block entity should exist");
            return;
        }

        // Cache is dirty the moment the pipe is placed, before the world has ticked it.
        context.assertTrue(
                pipeEntity.isConnectionCacheDirty(),
                "Connection cache should be dirty on first tick"
        );

        // Let the world tick the pipe — that, not a direct tick() call, is what must clean it.
        context.runAfterDelay(2, () -> {
            context.assertFalse(
                    pipeEntity.isConnectionCacheDirty(),
                    "Connection cache should be clean once the server has ticked the pipe"
            );

            // More ticks with no topology change must not dirty it again.
            context.runAfterDelay(3, () -> {
                context.assertFalse(
                        pipeEntity.isConnectionCacheDirty(),
                        "Connection cache should remain clean when no neighbors change"
                );

                // A neighbor change invalidates it through neighborChanged.
                context.setBlock(pipePos.north(), Blocks.CHEST);
                context.assertTrue(
                        pipeEntity.isConnectionCacheDirty(),
                        "Connection cache should be dirty after neighbor change"
                );

                context.runAfterDelay(2, () -> {
                    context.assertFalse(
                            pipeEntity.isConnectionCacheDirty(),
                            "Connection cache should be clean after the server recalculates it"
                    );
                    context.succeed();
                });
            });
        });
    }
    /** Static block-entity metadata sync must not erase cargo maintained by compact transit sync. */
    public static void staticSyncWithoutCargoSnapshotPreservesCargo(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.16F), Direction.WEST);

        CompoundTag root = pipe.getUpdateTag(context.getLevel().registryAccess());
        CompoundTag logisticsData = NbtCompat.getCompoundOrEmpty(root, "LogisticsData");
        logisticsData.putInt("PoweredArmMask", 3);
        CompoundTag connections = new CompoundTag();
        connections.putString("east", "pipe");
        logisticsData.put("ConnectionTypes", connections);
        CompoundTag moduleStates = new CompoundTag();
        CompoundTag markerState = new CompoundTag();
        markerState.putString("marker", "updated");
        moduleStates.put("test-module", markerState);
        logisticsData.put("ModuleState", moduleStates);
        root.put("LogisticsData", logisticsData);
        pipe.loadCustomOnly(root, context.getLevel().registryAccess());

        context.assertTrue(
                pipe.getTravelingItems().size() == 1
                        && pipe.getTravelingItems().getFirst().getStack().is(Items.DIAMOND),
                "static sync without ItemsInTransit must preserve compact-synced cargo");
        context.assertTrue(pipe.getPoweredArmMask() == 3, "power metadata should still apply");
        context.assertTrue(pipe.getConnectionType(Direction.EAST) == PipeConnection.Type.PIPE,
                "connection metadata should still apply");
        context.assertTrue("updated".equals(pipe.moduleState("test-module").getString("marker")),
                "module metadata should still apply");
        context.succeed();
    }

    /** Unmarked legacy persistent data with empty cargo must clear cargo already held by an existing BE. */
    public static void legacyEmptyPersistentCargoLoadClearsCargo(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.16F), Direction.WEST);

        CompoundTag root = new CompoundTag();
        root.put("LogisticsData", new CompoundTag());
        pipe.loadCustomOnly(root, context.getLevel().registryAccess());

        context.assertTrue(pipe.getTravelingItems().isEmpty(),
                "unmarked persistent data without ItemsInTransit must clear existing cargo");
        context.succeed();
    }

    /** An explicit authoritative empty cargo snapshot must still clear cargo. */
    public static void explicitEmptyCargoSnapshotClearsCargo(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.16F), Direction.WEST);

        CompoundTag root = new CompoundTag();
        CompoundTag logisticsData = new CompoundTag();
        logisticsData.put("ItemsInTransit", new ListTag());
        root.put("LogisticsData", logisticsData);
        pipe.loadCustomOnly(root, context.getLevel().registryAccess());

        context.assertTrue(pipe.getTravelingItems().isEmpty(),
                "explicit empty ItemsInTransit snapshot must clear client cargo");
        context.succeed();
    }

    /** Cargo acceptance is persistent state even before the end-of-tick compact network flush. */
    public static void cargoAcceptanceMarksChunkDirtyBeforeNetworkFlush(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        var chunk = context.getLevel().getChunkAt(pipe.getBlockPos());
        chunk.setUnsaved(false);

        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.16F), Direction.WEST);

        context.assertTrue(chunk.isUnsaved(), "cargo acceptance must mark persistent state dirty immediately");
        context.succeed();
    }



    /** Sync snapshots must detach live module NBT before asynchronous network encoding. */
    public static void syncSnapshotCopiesMutableModuleState(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        CompoundTag liveState = pipe.moduleState("test-module");
        ListTag liveQueue = new ListTag();
        CompoundTag entry = new CompoundTag();
        entry.putString("id", "before");
        liveQueue.add(entry);
        liveState.put("queue", liveQueue);

        CompoundTag snapshot = pipe.getUpdateTag(context.getLevel().registryAccess());
        liveQueue.add(new CompoundTag());
        liveState.putString("marker", "after");

        CompoundTag logisticsData = NbtCompat.getCompoundOrEmpty(snapshot, "LogisticsData");
        CompoundTag copiedState = NbtCompat.getCompoundOrEmpty(logisticsData, "ModuleState");
        CompoundTag copiedModule = NbtCompat.getCompoundOrEmpty(copiedState, "test-module");
        context.assertTrue(NbtCompat.getListOrEmpty(copiedModule, "queue").size() == 1,
                "legacy snapshot must not observe later module queue mutations");
        context.assertTrue(!copiedModule.contains("marker"),
                "legacy snapshot must not observe later module state mutations");
        context.succeed();
    }

    /** Persistent cargo serialization does not depend on the end-of-tick compact network flush. */
    public static void cargoSavedBeforeNetworkFlushSurvivesReload(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND, 7), Direction.EAST, 0.16F), Direction.WEST);

        CompoundTag saved = pipe.saveWithFullMetadata(context.getLevel().registryAccess());
        pipe.loadCustomOnly(saved, context.getLevel().registryAccess());

        context.assertTrue(pipe.getTravelingItems().size() == 1
                        && pipe.getTravelingItems().getFirst().getStack().is(Items.DIAMOND)
                        && pipe.getTravelingItems().getFirst().getStack().getCount() == 7,
                "cargo saved before network flush should reload exactly once");
        context.succeed();
    }

    /** A broken pipe must clear client cargo even if it queued movement deltas earlier in that tick. */
    public static void pipeRemovalAndReplacementQueueAuthoritativeSync(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.16F), Direction.WEST);
        pipe.flushTransitSync();

        context.setBlock(pos, Blocks.AIR);
        List<PipeTransitSyncPacket.PipeBatch> removalBatches = pendingTransitBatches(context, pos);
        context.assertTrue(removalBatches.size() == 1,
                "removal should replace earlier cargo deltas with one authoritative batch");
        PipeTransitSyncPacket.PipeBatch removal = removalBatches.getFirst();
        context.assertTrue(removal.full() && removal.upserted().isEmpty() && removal.removed().isEmpty(),
                "removal batch should be an empty full snapshot");

        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity replacement = (PipeBlockEntity) context.getBlockEntity(pos);
        replacement.forceAddItem(new TravelingItem(new ItemStack(Items.EMERALD), Direction.EAST, 0.16F), Direction.WEST);
        replacement.flushTransitSync();
        List<PipeTransitSyncPacket.PipeBatch> replacementBatches = pendingTransitBatches(context, pos);
        context.assertTrue(replacementBatches.size() == 2,
                "replacement cargo delta should be ordered after the removal snapshot");
        context.assertTrue(replacementBatches.getFirst().full()
                        && replacementBatches.getFirst().upserted().isEmpty(),
                "first replacement batch should still be the empty removal snapshot");
        context.assertTrue(!replacementBatches.get(1).full()
                        && replacementBatches.get(1).upserted().size() == 1
                        && replacementBatches.get(1).upserted().getFirst().stack().is(Items.EMERALD),
                "second replacement batch should carry the new pipe cargo");
        PipeTransitSyncDispatcher.clear();
        context.succeed();
    }

    @SuppressWarnings("unchecked")
    private static List<PipeTransitSyncPacket.PipeBatch> pendingTransitBatches(GameTestHelper context, BlockPos pos) {
        try {
            Field field = PipeTransitSyncDispatcher.class.getDeclaredField("PENDING");
            field.setAccessible(true);
            Map<?, ?> byLevel = (Map<?, ?>) field.get(null);
            Map<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>> byChunk =
                    (Map<ChunkPos, List<PipeTransitSyncPacket.PipeBatch>>) byLevel.get(context.getLevel());
            if (byChunk == null) return List.of();
            return byChunk.getOrDefault(new ChunkPos(context.absolutePos(pos)), List.of());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot inspect transit sync test queue", e);
        }
    }

}

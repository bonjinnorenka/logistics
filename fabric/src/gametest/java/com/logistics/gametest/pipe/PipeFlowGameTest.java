package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.modules.SinkModule;
import net.fabricmc.fabric.api.transfer.v1.item.ItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * Tick-based game tests verifying that items physically move through pipe networks.
 *
 * <p>Test logic lives in {@link PipeFlowGameTestBody} (shared with NeoForge — see
 * {@code common/src/gametest}), except {@link #testChestItemStorageReachable}, which stays here:
 * it specifically verifies Fabric API's own vanilla-chest-to-ItemStorage adapter, which has no
 * NeoForge equivalent.
 *
 * <p>Default tick limit (Fabric @GameTest maxTicks) is 20. Tests that need more time set
 * {@code maxTicks} explicitly.
 *
 * <p>Run all in-game: /test runall
 * Run one test:       /test run logistics-gametest.pipeflowgametest.&lt;methodname&gt;
 */
public class PipeFlowGameTest {

    /**
    * Verifies that an item injected into a pipe travels to an adjacent chest.
    *
    * <p>Layout (y=1): [copper_transport_pipe] → [chest]
    * Item is injected at speed 0.05f (~20 ticks/segment).
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemsflowintoadjacentchest
    */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 40)
    public void testItemsFlowIntoAdjacentChest(GameTestHelper context) {
        PipeFlowGameTestBody.testItemsFlowIntoAdjacentChest(context);
    }

    /**
    * Verifies that an item traverses three connected pipe segments and arrives at a chest.
    *
    * <p>Layout (y=1): [pipe1] → [pipe2] → [pipe3] → [chest]
    * Item is injected at speed 0.5f (~2 ticks/segment × 3 segments ≈ 6 ticks total),
    * well within the default 20-tick limit.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemtraversesmultiplesegments
    */
    @GameTest(template = "fabric-gametest-api-v1:empty")
    public void testItemTraversesMultipleSegments(GameTestHelper context) {
        PipeFlowGameTestBody.testItemTraversesMultipleSegments(context);
    }

    /**
    * Verifies that a void pipe destroys items instead of letting them reach a downstream chest.
    *
    * <p>Layout (y=1): [copper_transport_pipe] → [void_pipe] → [chest]
    * An item injected at speed 0.5f should reach (and be voided by) the void pipe within a few
    * ticks. After 15 ticks the chest should still be empty and no items should remain in transit.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testvoidpipedeletesincomingitems
    */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 30)
    public void testVoidPipeDeletesIncomingItems(GameTestHelper context) {
        PipeFlowGameTestBody.testVoidPipeDeletesIncomingItems(context);
    }

    /**
    * Verifies that an extractor pipe autonomously pulls items from an adjacent chest
    * and routes them to a destination chest.
    *
    * <p>Layout (y=1): [source_chest] ← [item_extractor_pipe] → [dest_chest]
    * The extractor auto-selects WEST (toward source_chest) on placement; energy is injected
    * directly so no engine is required. The item travels at ITEM_MIN_SPEED through the pipe
    * and is deposited in the destination chest via BlockConnectionModule.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testextractorpullsitemfromchest
    */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 100)
    public void testExtractorPullsItemFromChest(GameTestHelper context) {
        PipeFlowGameTestBody.testExtractorPullsItemFromChest(context);
    }

    /**
     * A vanilla hopper aimed at a transport pipe must neither get its item in nor lose it —
     * the pipe's real doorway, driven by a real block instead of {@code forceAddItem}.
     *
     * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testhoppercannotinsertintotransportpipe
     */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testHopperCannotInsertIntoTransportPipe(GameTestHelper context) {
        PipeFlowGameTestBody.testHopperCannotInsertIntoTransportPipe(context);
    }

    /**
     * Verifies that {@link com.logistics.core.lib.pipe.TravelingItem#CODEC} can serialize and
     * deserialize an enchanted item stack without throwing
     * {@code IllegalStateException: Can't access registry}.
     *
     * <p>Regression test for: the crash described above, caused by using {@code NbtOps.INSTANCE}
     * instead of {@code RegistryOps} when encoding registry-backed components (e.g. enchantments).
     * The fix ensures every {@code ItemStack.CODEC} call site in the pipe layer uses a
     * registry-aware {@code RegistryOps} context.
     *
     * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testenchantedtravelingitemserialization
     */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 1)
    public void testEnchantedTravelingItemSerialization(GameTestHelper context) {
        PipeFlowGameTestBody.testEnchantedTravelingItemSerialization(context);
    }

    /**
     * Verifies that the Fabric ItemStorage API is accessible on a chest adjacent to a pipe.
     * This is a prerequisite sanity check — other tests rely on this working correctly.
     *
     * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testchestitemstoragereachable
     */
    // loader-only: tests Fabric API's own vanilla-chest ItemStorage adapter, not this mod's code
    @GameTest(template = "fabric-gametest-api-v1:empty")
    public void testChestItemStorageReachable(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos chestPos = new BlockPos(1, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        Storage<ItemVariant> chestStorage = ItemStorage.SIDED.find(
                context.getLevel(),
                context.absolutePos(chestPos),
                Direction.WEST);

        if (chestStorage == null) {
            context.fail("Chest should expose ItemStorage on its west face (toward the pipe)");
            return;
        }

        // Insert a diamond into the chest through the ItemStorage API
        try (Transaction transaction = Transaction.openOuter()) {
            long inserted = chestStorage.insert(ItemVariant.of(Items.DIAMOND), 1, transaction);
            if (inserted != 1) {
                context.fail("Expected to insert 1 diamond into chest via ItemStorage, got: " + inserted);
            }
            transaction.commit();
        }

        context.assertContainerContains(chestPos, Items.DIAMOND);
        context.succeed();
    }
    /**
     * An item in transit survives its pipe being rebuilt from saved NBT and still reaches the chest.
     * Slow item (~20 ticks/segment) across three segments plus the rebuild, so allow ample ticks.
     */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 200)
    public void testTravelingItemSurvivesPipeReconstruction(GameTestHelper context) {
        PipeFlowGameTestBody.testTravelingItemSurvivesPipeReconstruction(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 180)
    public void testExternalStorageRoutesThroughBasicPipeWithoutPower(GameTestHelper context) {
        PipeFlowGameTestBody.testExternalStorageRoutesThroughBasicPipeWithoutPower(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testBasicPipeExternalInsertPartialAndCapacity(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalInsertPartialAndCapacity(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 40)
    public void testBasicPipeExternalStorageTracksConnectionChanges(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalStorageTracksConnectionChanges(context);
    }



    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 100)
    public void testBasicPipeExternalDirectInsertWithoutSimulation(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalDirectInsertWithoutSimulation(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 40)
    public void testBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testBasicPipeExternalInsertPartialDestinationRoom(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalInsertPartialDestinationRoom(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testBasicPipeExternalMultipleInputsConserveItems(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalMultipleInputsConserveItems(context);
    }

    private static PipeBlockEntity prepareTransactionalBasicPipe(GameTestHelper context, BlockPos pipePos, BlockPos destPos) {
        context.setBlock(destPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pipePos.above(), Blocks.CHEST);
        context.setBlock(pipePos.north(), Blocks.CHEST);
        context.setBlock(pipePos.south(), Blocks.CHEST);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        PipeBlock pipeBlock = (PipeBlock) pipe.getBlockState().getBlock();
        SinkModule sink = pipeBlock.getPipe().getModule(SinkModule.class, pipe);
        sink.setDefaultRoute(pipe.createContext(), true);
        PipeFlowTestSupport.forceSinkDirection(pipe, Direction.EAST);
        return pipe;
    }

    private static int transitCount(PipeBlockEntity pipe) {
        return pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
    }

    // loader-only: exercises Fabric Transaction reservations across distinct directional capabilities.
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testFabricCapabilitiesAcrossDirectionsSharePipeCapacity(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        PipeBlockEntity pipe = prepareTransactionalBasicPipe(context, pipePos, new BlockPos(1, 1, 0));

        context.runAfterDelay(2, () -> {
            Storage<ItemVariant> up = ItemStorage.SIDED.find(context.getLevel(), context.absolutePos(pipePos), Direction.UP);
            Storage<ItemVariant> north = ItemStorage.SIDED.find(context.getLevel(), context.absolutePos(pipePos), Direction.NORTH);
            Storage<ItemVariant> south = ItemStorage.SIDED.find(context.getLevel(), context.absolutePos(pipePos), Direction.SOUTH);
            if (up == null || north == null || south == null) {
                context.fail("Every connected direction should expose a Fabric capability");
                return;
            }
            try (Transaction tx = Transaction.openOuter()) {
                long accepted = up.insert(ItemVariant.of(Items.DIAMOND), 128, tx)
                        + north.insert(ItemVariant.of(Items.DIAMOND), 128, tx)
                        + south.insert(ItemVariant.of(Items.DIAMOND), 128, tx);
                if (accepted != 320) {
                    context.fail("Directional capabilities should share one 320-item capacity pool, got " + accepted);
                    return;
                }
                tx.commit();
            }
            if (transitCount(pipe) != 320) {
                context.fail("Committed directional inserts should create exactly 320 transiting items");
                return;
            }
            context.succeed();
        });
    }

    // loader-only: exercises two separately looked-up Fabric capabilities for the same pipe face.
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testFabricRepeatedCapabilityLookupSharesPipeCapacity(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        PipeBlockEntity pipe = prepareTransactionalBasicPipe(context, pipePos, new BlockPos(1, 1, 0));

        context.runAfterDelay(2, () -> {
            Storage<ItemVariant> first = ItemStorage.SIDED.find(context.getLevel(), context.absolutePos(pipePos), Direction.UP);
            Storage<ItemVariant> second = ItemStorage.SIDED.find(context.getLevel(), context.absolutePos(pipePos), Direction.UP);
            if (first == null || second == null) {
                context.fail("Connected top face should expose a Fabric capability");
                return;
            }
            try (Transaction tx = Transaction.openOuter()) {
                long firstAccepted = first.insert(ItemVariant.of(Items.DIAMOND), 200, tx);
                long secondAccepted = second.insert(ItemVariant.of(Items.DIAMOND), 200, tx);
                if (firstAccepted != 200 || secondAccepted != 120) {
                    context.fail("Repeated capabilities should split 320 capacity as 200+120, got "
                            + firstAccepted + "+" + secondAccepted);
                    return;
                }
                tx.commit();
            }
            if (transitCount(pipe) != 320) {
                context.fail("Repeated capability commits should create exactly 320 transiting items");
                return;
            }
            context.succeed();
        });
    }

    // loader-only: verifies Fabric outer and nested transaction commit/abort semantics for pipe reservations.
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testFabricNestedPipeTransactionsCommitAndAbort(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        PipeBlockEntity pipe = prepareTransactionalBasicPipe(context, pipePos, new BlockPos(1, 1, 0));

        context.runAfterDelay(2, () -> {
            Storage<ItemVariant> storage = ItemStorage.SIDED.find(context.getLevel(), context.absolutePos(pipePos), Direction.UP);
            if (storage == null) {
                context.fail("Connected top face should expose a Fabric capability");
                return;
            }
            try (Transaction aborted = Transaction.openOuter()) {
                if (storage.insert(ItemVariant.of(Items.DIAMOND), 64, aborted) != 64) {
                    context.fail("Outer transaction should stage 64 diamonds before abort");
                    return;
                }
            }
            if (transitCount(pipe) != 0) {
                context.fail("Aborted outer transaction mutated the pipe");
                return;
            }

            try (Transaction outer = Transaction.openOuter()) {
                if (storage.insert(ItemVariant.of(Items.DIAMOND), 128, outer) != 128) {
                    context.fail("Outer transaction should stage 128 diamonds");
                    return;
                }
                try (Transaction nested = Transaction.openNested(outer)) {
                    if (storage.insert(ItemVariant.of(Items.DIAMOND), 128, nested) != 128) {
                        context.fail("Nested transaction should stage 128 diamonds");
                        return;
                    }
                    nested.commit();
                }
                try (Transaction nestedAbort = Transaction.openNested(outer)) {
                    if (storage.insert(ItemVariant.of(Items.DIAMOND), 64, nestedAbort) != 64) {
                        context.fail("Nested abort transaction should initially stage 64 diamonds");
                        return;
                    }
                }
                outer.commit();
            }
            if (transitCount(pipe) != 256) {
                context.fail("Committed outer+nested work should create 256 items, got " + transitCount(pipe));
                return;
            }

            try (Transaction probe = Transaction.openOuter()) {
                if (storage.insert(ItemVariant.of(Items.DIAMOND), 1, probe) != 1) {
                    context.fail("Aborted reservations should have been released back to the pipe");
                    return;
                }
                probe.commit();
            }
            if (transitCount(pipe) != 257) {
                context.fail("Final probe should add one transiting item");
                return;
            }
            context.succeed();
        });
    }

}

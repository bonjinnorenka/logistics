package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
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
    * Items now move at the pipe type's fixed speed; the constructor value is only initial serialized compatibility state.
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
    * Items move through ordinary pipes at the configured fixed speed (default 0.16 b/t),
    * so three segments need more than the default 20-tick limit.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemtraversesmultiplesegments
    */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testItemTraversesMultipleSegments(GameTestHelper context) {
        PipeFlowGameTestBody.testItemTraversesMultipleSegments(context);
    }

    /**
    * Verifies that a void pipe destroys items instead of letting them reach a downstream chest.
    *
    * <p>Layout (y=1): [copper_transport_pipe] → [void_pipe] → [chest]
    * An item should reach (and be voided by) the void pipe at the ordinary fixed pipe speed.
    * After 15 ticks the chest should still be empty and no items should remain in transit.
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
     * Copper fixed-speed item across three segments plus the rebuild, so allow ample ticks.
     */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 200)
    public void testTravelingItemSurvivesPipeReconstruction(GameTestHelper context) {
        PipeFlowGameTestBody.testTravelingItemSurvivesPipeReconstruction(context);
    }
    /** Powered gold crosses exactly one pipe per tick at 1.0 b/t; no same-tick cascade. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 20)
    public void testPoweredGoldPipeDoesNotCascadeInOneTick(GameTestHelper context) {
        PipeFlowGameTestBody.testPoweredGoldPipeDoesNotCascadeInOneTick(context);
    }

    /** Mixed stacks and component-distinct swords arrive exactly once at 1.0 b/t. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 30)
    public void testHighSpeedMixedCargoConservation(GameTestHelper context) {
        PipeFlowGameTestBody.testHighSpeedMixedCargoConservation(context);
    }

    /** Powered gold -> copper -> powered gold changes speed immediately without losing cargo. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 30)
    public void testFastSlowFastPipeTransition(GameTestHelper context) {
        PipeFlowGameTestBody.testFastSlowFastPipeTransition(context);
    }

    /** Sixteen consecutive full stacks arrive exactly once at sustained 1.0 b/t throughput. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testHighSpeedSustainedThroughputConservation(GameTestHelper context) {
        PipeFlowGameTestBody.testHighSpeedSustainedThroughputConservation(context);
    }


    /** Strict one-pipe-per-tick ownership eastward with reverse placement order. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 20)
    public void testStrictGoldLaneEastReversePlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneEastReversePlacement(context);
    }

    /** Strict one-pipe-per-tick ownership westward with forward placement order. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 20)
    public void testStrictGoldLaneWestForwardPlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneWestForwardPlacement(context);
    }

    /** Strict one-pipe-per-tick ownership northward with reverse placement order. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 20)
    public void testStrictGoldLaneNorthReversePlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneNorthReversePlacement(context);
    }

    /** Strict one-pipe-per-tick ownership southward with forward placement order. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 20)
    public void testStrictGoldLaneSouthForwardPlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneSouthForwardPlacement(context);
    }

    /** Million-item, multi-lane stack throughput conservation stress. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 1300)
    public void testMillionItemHighThroughputConservation(GameTestHelper context) {
        PipeFlowGameTestBody.testMillionItemHighThroughputConservation(context);
    }

    /** Removing redstone power mid-transit slows but conserves the item. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testRedstonePowerRemovedMidTransit(GameTestHelper context) {
        PipeFlowGameTestBody.testRedstonePowerRemovedMidTransit(context);
    }

    /** Full destination chest must not delete blocked cargo. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testFullDestinationConservesBlockedCargo(GameTestHelper context) {
        PipeFlowGameTestBody.testFullDestinationConservesBlockedCargo(context);
    }


    /** Breaking a pipe mid-transit intentionally drops and conserves its cargo. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testBrokenPipeDropsAndConservesInTransitCargo(GameTestHelper context) {
        PipeFlowGameTestBody.testBrokenPipeDropsAndConservesInTransitCargo(context);
    }

    /** Partial destination insertion accounts for every blocked remainder item. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testPartialDestinationInsertionConservesRemainder(GameTestHelper context) {
        PipeFlowGameTestBody.testPartialDestinationInsertionConservesRemainder(context);
    }


    /** Real chunk unload/reload freezes then resumes in-transit cargo without loss. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 260)
    public void testInTransitCargoSurvivesRealChunkUnloadReload(GameTestHelper context) {
        PipeFlowGameTestBody.testInTransitCargoSurvivesRealChunkUnloadReload(context);
    }

}

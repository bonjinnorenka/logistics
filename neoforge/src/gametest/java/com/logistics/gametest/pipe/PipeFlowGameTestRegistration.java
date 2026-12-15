package com.logistics.gametest.pipe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Wires {@link PipeFlowGameTestBody}'s methods into NeoForge's GameTest discovery.
 *
 * <p>MC 1.21.1 predates the data-driven {@code TEST_FUNCTION} registry, so registration
 * here is the legacy reflection model: {@link GameTestHolder} makes NeoForge scan this
 * type, and {@link PrefixGameTestTemplate}(false) keeps the class name out of the
 * template id so every test can share {@code logistics_gametest:empty}.
 */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class PipeFlowGameTestRegistration {

    private PipeFlowGameTestRegistration() {}

    /**
    * Verifies that an item injected into a pipe travels to an adjacent chest.
    *
    * <p>Layout (y=1): [copper_transport_pipe] → [chest]
    * Items now move at the pipe type's fixed speed; the constructor value is only initial serialized compatibility state.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemsflowintoadjacentchest
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 40)
    public static void testItemsFlowIntoAdjacentChest(GameTestHelper context) {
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
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testItemTraversesMultipleSegments(GameTestHelper context) {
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
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 30)
    public static void testVoidPipeDeletesIncomingItems(GameTestHelper context) {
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
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 100)
    public static void testExtractorPullsItemFromChest(GameTestHelper context) {
        PipeFlowGameTestBody.testExtractorPullsItemFromChest(context);
    }

    /**
    * Verifies that {@link TravelingItem#CODEC} can serialize and deserialize an enchanted
    * {@link ItemStack} without throwing {@code IllegalStateException: Can't access registry}.
    *
    * <p>Regression test for: the crash described above, caused by using {@code NbtOps.INSTANCE}
    * instead of {@code RegistryOps} when encoding registry-backed components (e.g. enchantments).
    * The fix ensures every {@code ItemStack.CODEC} call site in the pipe layer uses a
    * registry-aware {@code RegistryOps} context.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testenchantedtravelingitemserialization
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 1)
    public static void testEnchantedTravelingItemSerialization(GameTestHelper context) {
        PipeFlowGameTestBody.testEnchantedTravelingItemSerialization(context);
    }

    /**
    * Verifies an item in transit survives its pipe being torn down and rebuilt from saved NBT.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testtravelingitemsurvivespipereconstruction
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testTravelingItemSurvivesPipeReconstruction(GameTestHelper context) {
        PipeFlowGameTestBody.testTravelingItemSurvivesPipeReconstruction(context);
    }

    /**
     * A vanilla hopper aimed at a transport pipe must neither get its item in nor lose it — the
     * pipe's real doorway, driven by a real block rather than {@code forceAddItem}.
     */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 80)
    public static void testHopperCannotInsertIntoTransportPipe(GameTestHelper context) {
        PipeFlowGameTestBody.testHopperCannotInsertIntoTransportPipe(context);
    }
    /** Powered gold crosses exactly one pipe per tick at 1.0 b/t; no same-tick cascade. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void testPoweredGoldPipeDoesNotCascadeInOneTick(GameTestHelper context) {
        PipeFlowGameTestBody.testPoweredGoldPipeDoesNotCascadeInOneTick(context);
    }

    /** Mixed stacks and component-distinct swords arrive exactly once at 1.0 b/t. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 30)
    public static void testHighSpeedMixedCargoConservation(GameTestHelper context) {
        PipeFlowGameTestBody.testHighSpeedMixedCargoConservation(context);
    }

    /** Powered gold -> copper -> powered gold changes speed immediately without losing cargo. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 30)
    public static void testFastSlowFastPipeTransition(GameTestHelper context) {
        PipeFlowGameTestBody.testFastSlowFastPipeTransition(context);
    }

    /** Sixteen consecutive full stacks arrive exactly once at sustained 1.0 b/t throughput. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testHighSpeedSustainedThroughputConservation(GameTestHelper context) {
        PipeFlowGameTestBody.testHighSpeedSustainedThroughputConservation(context);
    }


    /** Strict one-pipe-per-tick ownership eastward with reverse placement order. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void testStrictGoldLaneEastReversePlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneEastReversePlacement(context);
    }

    /** Strict one-pipe-per-tick ownership westward with forward placement order. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void testStrictGoldLaneWestForwardPlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneWestForwardPlacement(context);
    }

    /** Strict one-pipe-per-tick ownership northward with reverse placement order. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void testStrictGoldLaneNorthReversePlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneNorthReversePlacement(context);
    }

    /** Strict one-pipe-per-tick ownership southward with forward placement order. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void testStrictGoldLaneSouthForwardPlacement(GameTestHelper context) {
        PipeFlowGameTestBody.testStrictGoldLaneSouthForwardPlacement(context);
    }


    /** Million-item, multi-lane stack throughput conservation stress. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 1300)
    public static void testMillionItemHighThroughputConservation(GameTestHelper context) {
        PipeFlowGameTestBody.testMillionItemHighThroughputConservation(context);
    }

    /** Removing redstone power mid-transit slows but conserves the item. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 80)
    public static void testRedstonePowerRemovedMidTransit(GameTestHelper context) {
        PipeFlowGameTestBody.testRedstonePowerRemovedMidTransit(context);
    }

    /** Full destination chest must not delete blocked cargo. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testFullDestinationConservesBlockedCargo(GameTestHelper context) {
        PipeFlowGameTestBody.testFullDestinationConservesBlockedCargo(context);
    }


    /** Breaking a pipe mid-transit intentionally drops and conserves its cargo. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testBrokenPipeDropsAndConservesInTransitCargo(GameTestHelper context) {
        PipeFlowGameTestBody.testBrokenPipeDropsAndConservesInTransitCargo(context);
    }

    /** Partial destination insertion accounts for every blocked remainder item. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testPartialDestinationInsertionConservesRemainder(GameTestHelper context) {
        PipeFlowGameTestBody.testPartialDestinationInsertionConservesRemainder(context);
    }


    /** Real chunk unload/reload freezes then resumes in-transit cargo without loss. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 260)
    public static void testInTransitCargoSurvivesRealChunkUnloadReload(GameTestHelper context) {
        PipeFlowGameTestBody.testInTransitCargoSurvivesRealChunkUnloadReload(context);
    }

    /** Cargo ordered to a dead-end pipe terminates there instead of reversing away. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testDeadEndDestinationDropsOrderedCargo(GameTestHelper context) {
        PipeFlowGameTestBody.testDeadEndDestinationDropsOrderedCargo(context);
    }

    /** Rejected dead-end U-turn cargo drops once instead of cycling forever. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testMergerOutputDeadEndDropsRejectedUTurn(GameTestHelper context) {
        PipeFlowGameTestBody.testMergerOutputDeadEndDropsRejectedUTurn(context);
    }

    /** Cargo rejected at a merger output returns through a junction's alternate route. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testMergerOutputRejectionReroutesAtJunction(GameTestHelper context) {
        PipeFlowGameTestBody.testMergerOutputRejectionReroutesAtJunction(context);
    }

    /** Rejected cargo in a two-pipe dead-end branch drops instead of shuttling. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testMergerOutputDeadEndBranchDoesNotShuttle(GameTestHelper context) {
        PipeFlowGameTestBody.testMergerOutputDeadEndBranchDoesNotShuttle(context);
    }

    /** A void pipe is a valid terminal for cargo reversing out of a dead end. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testDeadEndReverseCanTerminateInVoidPipe(GameTestHelper context) {
        PipeFlowGameTestBody.testDeadEndReverseCanTerminateInVoidPipe(context);
    }

    /** Misrouted cargo in a dead-end pipe reverses out instead of being dropped. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 60)
    public static void testDeadEndPipeCargoReversesOut(GameTestHelper context) {
        PipeFlowGameTestBody.testDeadEndPipeCargoReversesOut(context);
    }

    /** Direct list mutations keep the cached aggregate exact. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void travelingItemCountTracksDirectListMutations(GameTestHelper context) {
        PipeFlowGameTestBody.travelingItemCountTracksDirectListMutations(context);
    }

    /** NBT loading recalculates the cached aggregate. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void travelingItemCountRecalculatesAfterNbtLoad(GameTestHelper context) {
        PipeFlowGameTestBody.travelingItemCountRecalculatesAfterNbtLoad(context);
    }

    /** Partial handoff backpressure keeps source and target aggregates exact. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 30)
    public static void travelingItemCountSurvivesPartialHandoffBackpressure(GameTestHelper context) {
        PipeFlowGameTestBody.travelingItemCountSurvivesPartialHandoffBackpressure(context);
    }

    /** Tick compaction must preserve the surviving cargo observer. */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 20)
    public static void travelingItemCountSurvivesTickCompaction(GameTestHelper context) {
        PipeFlowGameTestBody.travelingItemCountSurvivesTickCompaction(context);
    }

}

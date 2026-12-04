package com.logistics.gametest.remote;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Wires {@link RemoteGatewayGameTestBody}'s methods into NeoForge's GameTest discovery.
 *
 * <p>MC 1.21.1 predates the data-driven test registry, so this is the legacy reflection model:
 * {@link GameTestHolder} makes NeoForge scan this type, and {@code @PrefixGameTestTemplate(false)}
 * keeps the class name out of the template id so every test can share {@code empty}.
 */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class RemoteGatewayGameTestRegistration {

    private RemoteGatewayGameTestRegistration() {}

    private static final String BATCH = "remotegateway";

    /**
     * Restocking and ordering take hundreds of ticks. A separate batch keeps them from competing
     * with the quick gateway tests for the same tick budget, which made both flaky.
     */
    private static final String SLOW_BATCH = "remotegateway_slow";

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 60)
    public static void testGatewaysRegisterAndReportRole(GameTestHelper context) {
        RemoteGatewayGameTestBody.testGatewaysRegisterAndReportRole(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 80)
    public static void testEmptyHandInteractionOpensGatewayMenusAndPairs(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEmptyHandInteractionOpensGatewayMenusAndPairs(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 80)
    public static void testHeldBlockInteractionStillPlacesAgainstGateway(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHeldBlockInteractionStillPlacesAgainstGateway(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 80)
    public static void testHubToEdgeTransferMovesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHubToEdgeTransferMovesItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 80)
    public static void testEdgeToHubTransferMovesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeToHubTransferMovesItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 120)
    public static void testFullDestinationHoldsItemsThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullDestinationHoldsItemsThenResumes(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 100)
    public static void testBrokenGatewayDropsHeldItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenGatewayDropsHeldItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 80)
    public static void testTwoPairsDoNotCrossDeliver(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoPairsDoNotCrossDeliver(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 140)
    public static void testSharedNetworkPairDoesNotTransfer(GameTestHelper context) {
        RemoteGatewayGameTestBody.testSharedNetworkPairDoesNotTransfer(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 100)
    public static void testPairChangeIsRefusedWithUndeliveredCargo(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeIsRefusedWithUndeliveredCargo(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 80)
    public static void testUnpairRemovesRegistration(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnpairRemovesRegistration(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 160)
    public static void testEdgeSendReachesCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeSendReachesCentralChest(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 160)
    public static void testCentralStorageFullHoldsItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testCentralStorageFullHoldsItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 180)
    public static void testMultipleStacksReachCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testMultipleStacksReachCentralChest(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 100)
    public static void testEdgeStorageContractIsUnified(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeStorageContractIsUnified(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 160)
    public static void testLoopedPairDoesNotSendOutward(GameTestHelper context) {
        RemoteGatewayGameTestBody.testLoopedPairDoesNotSendOutward(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 320)
    public static void testChestThroughPipeReachesCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testChestThroughPipeReachesCentralChest(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 120)
    public static void testBrokenEdgeDropsAllThreeStores(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenEdgeDropsAllThreeStores(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 140)
    public static void testAmbiguousEdgeStopsTransfer(GameTestHelper context) {
        RemoteGatewayGameTestBody.testAmbiguousEdgeStopsTransfer(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 220)
    public static void testMergingNetworksStopsAndSplittingResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testMergingNetworksStopsAndSplittingResumes(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 90)
    public static void testPairChangeRefusedWithQueuedItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeRefusedWithQueuedItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 220)
    public static void testUnpoweredNetworkHoldsThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnpoweredNetworkHoldsThenResumes(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 260)
    public static void testConsecutiveStacksAllArrive(GameTestHelper context) {
        RemoteGatewayGameTestBody.testConsecutiveStacksAllArrive(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 260)
    public static void testFullCentralChestRecoversWhenEmptied(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullCentralChestRecoversWhenEmptied(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 200)
    public static void testStepAProviderToRequesterToChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testStepAProviderToRequesterToChest(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 200)
    public static void testStepBProviderToRequesterToHub(GameTestHelper context) {
        RemoteGatewayGameTestBody.testStepBProviderToRequesterToHub(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 320)
    public static void testRemoteOrderFromProviderReachesEdge(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderFromProviderReachesEdge(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 360)
    public static void testRemoteOrderWaitsForFullEdgeThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderWaitsForFullEdgeThenResumes(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 360)
    public static void testTwoIndependentRemoteOrdersBothFill(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoIndependentRemoteOrdersBothFill(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 320)
    public static void testRepeatedRequestIdDoesNotDuplicate(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRepeatedRequestIdDoesNotDuplicate(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 260)
    public static void testUnsatisfiableRemoteOrderIsRefused(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnsatisfiableRemoteOrderIsRefused(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 360)
    public static void testDepositAndOrderOfSameItemDoNotMix(GameTestHelper context) {
        RemoteGatewayGameTestBody.testDepositAndOrderOfSameItemDoNotMix(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 420)
    public static void testRemoteOrderIsCraftedByExistingCrafter(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderIsCraftedByExistingCrafter(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 520)
    public static void testRemoteOrderForMultiStepCraft(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderForMultiStepCraft(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 520)
    public static void testControlTwoStepCraftWithoutGateway(GameTestHelper context) {
        RemoteGatewayGameTestBody.testControlTwoStepCraftWithoutGateway(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 320)
    public static void testRemoteOrderConservesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderConservesItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 600)
    public static void testRemoteOrderDoesNotDuplicateOverTime(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderDoesNotDuplicateOverTime(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 600)
    public static void testFullEdgeDoesNotDuplicateWhileWaiting(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullEdgeDoesNotDuplicateWhileWaiting(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 160)
    public static void testBrokenHubDropsBothStores(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenHubDropsBothStores(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 180)
    public static void testOrderedGoodsAreNotExternallyExtractable(GameTestHelper context) {
        RemoteGatewayGameTestBody.testOrderedGoodsAreNotExternallyExtractable(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 160)
    public static void testHubSimulateMatchesRealInsert(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHubSimulateMatchesRealInsert(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 900)
    public static void testRestockFillsToTargetAndStops(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockFillsToTargetAndStops(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 900)
    public static void testRestockTopsUpAfterConsumption(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockTopsUpAfterConsumption(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 900)
    public static void testRestockDoesNotDuplicateWhilePending(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockDoesNotDuplicateWhilePending(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 600)
    public static void testRestockWaitsWhenCentreCannotSupply(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockWaitsWhenCentreCannotSupply(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 900)
    public static void testRestockStopsWhenFullThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockStopsWhenFullThenResumes(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 900)
    public static void testRestockMultipleItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockMultipleItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 600)
    public static void testTwoEdgesRestockIndependently(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoEdgesRestockIndependently(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 600)
    public static void testRestockCanBeDisabled(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockCanBeDisabled(context);
    }

    @GameTest(template = "empty", batch = "remotegateway_restock", timeoutTicks = 900)
    public static void testRestockRecoversAfterInitialRefusal(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockRecoversAfterInitialRefusal(context);
    }

    @GameTest(template = "empty", batch = "remotegateway_restock", timeoutTicks = 700)
    public static void testRestockCraftsFromIngredients(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockCraftsFromIngredients(context);
    }

    @GameTest(template = "empty", batch = "remotegateway_restock", timeoutTicks = 900)
    public static void testRestockDoesNotOverOrderWhileConsuming(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockDoesNotOverOrderWhileConsuming(context);
    }

    @GameTest(template = "empty", batch = "remotegateway_restock", timeoutTicks = 1100)
    public static void testManualOrderAndRestockDoNotConfuse(GameTestHelper context) {
        RemoteGatewayGameTestBody.testManualOrderAndRestockDoNotConfuse(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 400)
    public static void testScreenOrderIsClampedAndRateLimited(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenOrderIsClampedAndRateLimited(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 60)
    public static void testScreenRestockTargetRejectsInvalidInput(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenRestockTargetRejectsInvalidInput(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 60)
    public static void testScreenRestockRemovalWaitsButStuckOrderCanBeCleared(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenRestockRemovalWaitsButStuckOrderCanBeCleared(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 60)
    public static void testScreenCollectMovesReceivedItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenCollectMovesReceivedItems(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 120)
    public static void testScreenCollectKeepsWhatDoesNotFit(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenCollectKeepsWhatDoesNotFit(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 400)
    public static void testUnlinkRefusedWhileHubHasOrders(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnlinkRefusedWhileHubHasOrders(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 120)
    public static void testDuplicatePairIdIsRefused(GameTestHelper context) {
        RemoteGatewayGameTestBody.testDuplicatePairIdIsRefused(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 120)
    public static void testPairChangeRefusedWhenPartnerIsUnloaded(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeRefusedWhenPartnerIsUnloaded(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 400)
    public static void testCrossDimensionOrderArrives(GameTestHelper context) {
        RemoteGatewayGameTestBody.testCrossDimensionOrderArrives(context);
    }

    @GameTest(template = "empty", batch = "remotegateway", timeoutTicks = 900)
    public static void testTwoPairsOrderIndependently(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoPairsOrderIndependently(context);
    }
}

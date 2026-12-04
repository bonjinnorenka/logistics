package com.logistics.gametest.remote;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * Fabric wiring for {@link RemoteGatewayGameTestBody}. Thin delegation only; the body is shared.
 */
public class RemoteGatewayGameTest {

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testGatewaysRegisterAndReportRole(GameTestHelper context) {
        RemoteGatewayGameTestBody.testGatewaysRegisterAndReportRole(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testEmptyHandInteractionOpensGatewayMenusAndPairs(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEmptyHandInteractionOpensGatewayMenusAndPairs(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testHeldBlockInteractionStillPlacesAgainstGateway(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHeldBlockInteractionStillPlacesAgainstGateway(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testHubToEdgeTransferMovesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHubToEdgeTransferMovesItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testEdgeToHubTransferMovesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeToHubTransferMovesItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testFullDestinationHoldsItemsThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullDestinationHoldsItemsThenResumes(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 100)
    public void testBrokenGatewayDropsHeldItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenGatewayDropsHeldItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testTwoPairsDoNotCrossDeliver(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoPairsDoNotCrossDeliver(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 140)
    public void testSharedNetworkPairDoesNotTransfer(GameTestHelper context) {
        RemoteGatewayGameTestBody.testSharedNetworkPairDoesNotTransfer(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 100)
    public void testPairChangeIsRefusedWithUndeliveredCargo(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeIsRefusedWithUndeliveredCargo(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 80)
    public void testUnpairRemovesRegistration(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnpairRemovesRegistration(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 160)
    public void testEdgeSendReachesCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeSendReachesCentralChest(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 160)
    public void testCentralStorageFullHoldsItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testCentralStorageFullHoldsItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 180)
    public void testMultipleStacksReachCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testMultipleStacksReachCentralChest(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 100)
    public void testEdgeStorageContractIsUnified(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeStorageContractIsUnified(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 160)
    public void testLoopedPairDoesNotSendOutward(GameTestHelper context) {
        RemoteGatewayGameTestBody.testLoopedPairDoesNotSendOutward(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testChestThroughPipeReachesCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testChestThroughPipeReachesCentralChest(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testBrokenEdgeDropsAllThreeStores(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenEdgeDropsAllThreeStores(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 140)
    public void testAmbiguousEdgeStopsTransfer(GameTestHelper context) {
        RemoteGatewayGameTestBody.testAmbiguousEdgeStopsTransfer(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 220)
    public void testMergingNetworksStopsAndSplittingResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testMergingNetworksStopsAndSplittingResumes(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 90)
    public void testPairChangeRefusedWithQueuedItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeRefusedWithQueuedItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 220)
    public void testUnpoweredNetworkHoldsThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnpoweredNetworkHoldsThenResumes(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 260)
    public void testConsecutiveStacksAllArrive(GameTestHelper context) {
        RemoteGatewayGameTestBody.testConsecutiveStacksAllArrive(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 260)
    public void testFullCentralChestRecoversWhenEmptied(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullCentralChestRecoversWhenEmptied(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 200)
    public void testStepAProviderToRequesterToChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testStepAProviderToRequesterToChest(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 200)
    public void testStepBProviderToRequesterToHub(GameTestHelper context) {
        RemoteGatewayGameTestBody.testStepBProviderToRequesterToHub(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testRemoteOrderFromProviderReachesEdge(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderFromProviderReachesEdge(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 360)
    public void testRemoteOrderWaitsForFullEdgeThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderWaitsForFullEdgeThenResumes(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 360)
    public void testTwoIndependentRemoteOrdersBothFill(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoIndependentRemoteOrdersBothFill(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testRepeatedRequestIdDoesNotDuplicate(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRepeatedRequestIdDoesNotDuplicate(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 260)
    public void testUnsatisfiableRemoteOrderIsRefused(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnsatisfiableRemoteOrderIsRefused(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 360)
    public void testDepositAndOrderOfSameItemDoNotMix(GameTestHelper context) {
        RemoteGatewayGameTestBody.testDepositAndOrderOfSameItemDoNotMix(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 420)
    public void testRemoteOrderIsCraftedByExistingCrafter(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderIsCraftedByExistingCrafter(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 520)
    public void testRemoteOrderForMultiStepCraft(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderForMultiStepCraft(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 520)
    public void testControlTwoStepCraftWithoutGateway(GameTestHelper context) {
        RemoteGatewayGameTestBody.testControlTwoStepCraftWithoutGateway(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testRemoteOrderConservesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderConservesItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 420)
    public void testRemoteOrderDoesNotDuplicateOverTime(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderDoesNotDuplicateOverTime(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testFullEdgeDoesNotDuplicateWhileWaiting(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullEdgeDoesNotDuplicateWhileWaiting(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 160)
    public void testBrokenHubDropsBothStores(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenHubDropsBothStores(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 180)
    public void testOrderedGoodsAreNotExternallyExtractable(GameTestHelper context) {
        RemoteGatewayGameTestBody.testOrderedGoodsAreNotExternallyExtractable(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 160)
    public void testHubSimulateMatchesRealInsert(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHubSimulateMatchesRealInsert(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 520)
    public void testRestockFillsToTargetAndStops(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockFillsToTargetAndStops(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 560)
    public void testRestockTopsUpAfterConsumption(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockTopsUpAfterConsumption(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 420)
    public void testRestockDoesNotDuplicateWhilePending(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockDoesNotDuplicateWhilePending(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testRestockWaitsWhenCentreCannotSupply(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockWaitsWhenCentreCannotSupply(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 420)
    public void testRestockStopsWhenFullThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockStopsWhenFullThenResumes(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 480)
    public void testRestockMultipleItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockMultipleItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 300)
    public void testTwoEdgesRestockIndependently(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoEdgesRestockIndependently(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 320)
    public void testRestockCanBeDisabled(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockCanBeDisabled(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testRestockRecoversAfterInitialRefusal(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockRecoversAfterInitialRefusal(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 700)
    public void testRestockCraftsFromIngredients(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockCraftsFromIngredients(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testRestockDoesNotOverOrderWhileConsuming(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRestockDoesNotOverOrderWhileConsuming(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 1100)
    public void testManualOrderAndRestockDoNotConfuse(GameTestHelper context) {
        RemoteGatewayGameTestBody.testManualOrderAndRestockDoNotConfuse(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 400)
    public void testScreenOrderIsClampedAndRateLimited(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenOrderIsClampedAndRateLimited(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testScreenRestockTargetRejectsInvalidInput(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenRestockTargetRejectsInvalidInput(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testScreenRestockRemovalWaitsButStuckOrderCanBeCleared(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenRestockRemovalWaitsButStuckOrderCanBeCleared(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 60)
    public void testScreenCollectMovesReceivedItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenCollectMovesReceivedItems(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testScreenCollectKeepsWhatDoesNotFit(GameTestHelper context) {
        RemoteGatewayGameTestBody.testScreenCollectKeepsWhatDoesNotFit(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 400)
    public void testUnlinkRefusedWhileHubHasOrders(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnlinkRefusedWhileHubHasOrders(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testDuplicatePairIdIsRefused(GameTestHelper context) {
        RemoteGatewayGameTestBody.testDuplicatePairIdIsRefused(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 120)
    public void testPairChangeRefusedWhenPartnerIsUnloaded(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeRefusedWhenPartnerIsUnloaded(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 400)
    public void testCrossDimensionOrderArrives(GameTestHelper context) {
        RemoteGatewayGameTestBody.testCrossDimensionOrderArrives(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testTwoPairsOrderIndependently(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoPairsOrderIndependently(context);
    }
}

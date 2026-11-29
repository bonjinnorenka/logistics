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

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 60)
    public static void testGatewaysRegisterAndReportRole(GameTestHelper context) {
        RemoteGatewayGameTestBody.testGatewaysRegisterAndReportRole(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 80)
    public static void testHubToEdgeTransferMovesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHubToEdgeTransferMovesItems(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 80)
    public static void testEdgeToHubTransferMovesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeToHubTransferMovesItems(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 120)
    public static void testFullDestinationHoldsItemsThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullDestinationHoldsItemsThenResumes(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 100)
    public static void testBrokenGatewayDropsHeldItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenGatewayDropsHeldItems(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 80)
    public static void testTwoPairsDoNotCrossDeliver(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoPairsDoNotCrossDeliver(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 140)
    public static void testSharedNetworkPairDoesNotTransfer(GameTestHelper context) {
        RemoteGatewayGameTestBody.testSharedNetworkPairDoesNotTransfer(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 100)
    public static void testPairChangeIsRefusedWithUndeliveredCargo(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeIsRefusedWithUndeliveredCargo(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 80)
    public static void testUnpairRemovesRegistration(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnpairRemovesRegistration(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 160)
    public static void testEdgeSendReachesCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeSendReachesCentralChest(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 160)
    public static void testCentralStorageFullHoldsItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testCentralStorageFullHoldsItems(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 180)
    public static void testMultipleStacksReachCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testMultipleStacksReachCentralChest(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 100)
    public static void testEdgeStorageContractIsUnified(GameTestHelper context) {
        RemoteGatewayGameTestBody.testEdgeStorageContractIsUnified(context);
    }

    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 160)
    public static void testLoopedPairDoesNotSendOutward(GameTestHelper context) {
        RemoteGatewayGameTestBody.testLoopedPairDoesNotSendOutward(context);
    }

    @GameTest(template = "empty", timeoutTicks = 320)
    public static void testChestThroughPipeReachesCentralChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testChestThroughPipeReachesCentralChest(context);
    }

    @GameTest(template = "empty", timeoutTicks = 120)
    public static void testBrokenEdgeDropsAllThreeStores(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenEdgeDropsAllThreeStores(context);
    }

    @GameTest(template = "empty", timeoutTicks = 140)
    public static void testAmbiguousEdgeStopsTransfer(GameTestHelper context) {
        RemoteGatewayGameTestBody.testAmbiguousEdgeStopsTransfer(context);
    }

    @GameTest(template = "empty", timeoutTicks = 220)
    public static void testMergingNetworksStopsAndSplittingResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testMergingNetworksStopsAndSplittingResumes(context);
    }

    @GameTest(template = "empty", timeoutTicks = 90)
    public static void testPairChangeRefusedWithQueuedItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testPairChangeRefusedWithQueuedItems(context);
    }

    @GameTest(template = "empty", timeoutTicks = 220)
    public static void testUnpoweredNetworkHoldsThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnpoweredNetworkHoldsThenResumes(context);
    }

    @GameTest(template = "empty", timeoutTicks = 260)
    public static void testConsecutiveStacksAllArrive(GameTestHelper context) {
        RemoteGatewayGameTestBody.testConsecutiveStacksAllArrive(context);
    }

    @GameTest(template = "empty", timeoutTicks = 260)
    public static void testFullCentralChestRecoversWhenEmptied(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullCentralChestRecoversWhenEmptied(context);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void testStepAProviderToRequesterToChest(GameTestHelper context) {
        RemoteGatewayGameTestBody.testStepAProviderToRequesterToChest(context);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void testStepBProviderToRequesterToHub(GameTestHelper context) {
        RemoteGatewayGameTestBody.testStepBProviderToRequesterToHub(context);
    }

    @GameTest(template = "empty", timeoutTicks = 320)
    public static void testRemoteOrderFromProviderReachesEdge(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderFromProviderReachesEdge(context);
    }

    @GameTest(template = "empty", timeoutTicks = 360)
    public static void testRemoteOrderWaitsForFullEdgeThenResumes(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderWaitsForFullEdgeThenResumes(context);
    }

    @GameTest(template = "empty", timeoutTicks = 360)
    public static void testTwoIndependentRemoteOrdersBothFill(GameTestHelper context) {
        RemoteGatewayGameTestBody.testTwoIndependentRemoteOrdersBothFill(context);
    }

    @GameTest(template = "empty", timeoutTicks = 320)
    public static void testRepeatedRequestIdDoesNotDuplicate(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRepeatedRequestIdDoesNotDuplicate(context);
    }

    @GameTest(template = "empty", timeoutTicks = 260)
    public static void testUnsatisfiableRemoteOrderIsRefused(GameTestHelper context) {
        RemoteGatewayGameTestBody.testUnsatisfiableRemoteOrderIsRefused(context);
    }

    @GameTest(template = "empty", timeoutTicks = 360)
    public static void testDepositAndOrderOfSameItemDoNotMix(GameTestHelper context) {
        RemoteGatewayGameTestBody.testDepositAndOrderOfSameItemDoNotMix(context);
    }

    @GameTest(template = "empty", timeoutTicks = 420)
    public static void testRemoteOrderIsCraftedByExistingCrafter(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderIsCraftedByExistingCrafter(context);
    }

    @GameTest(template = "empty", timeoutTicks = 520)
    public static void testRemoteOrderForMultiStepCraft(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderForMultiStepCraft(context);
    }

    @GameTest(template = "empty", timeoutTicks = 520)
    public static void testControlTwoStepCraftWithoutGateway(GameTestHelper context) {
        RemoteGatewayGameTestBody.testControlTwoStepCraftWithoutGateway(context);
    }

    @GameTest(template = "empty", timeoutTicks = 320)
    public static void testRemoteOrderConservesItems(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderConservesItems(context);
    }

    @GameTest(template = "empty", timeoutTicks = 420)
    public static void testRemoteOrderDoesNotDuplicateOverTime(GameTestHelper context) {
        RemoteGatewayGameTestBody.testRemoteOrderDoesNotDuplicateOverTime(context);
    }

    @GameTest(template = "empty", timeoutTicks = 320)
    public static void testFullEdgeDoesNotDuplicateWhileWaiting(GameTestHelper context) {
        RemoteGatewayGameTestBody.testFullEdgeDoesNotDuplicateWhileWaiting(context);
    }

    @GameTest(template = "empty", timeoutTicks = 160)
    public static void testBrokenHubDropsBothStores(GameTestHelper context) {
        RemoteGatewayGameTestBody.testBrokenHubDropsBothStores(context);
    }

    @GameTest(template = "empty", timeoutTicks = 180)
    public static void testOrderedGoodsAreNotExternallyExtractable(GameTestHelper context) {
        RemoteGatewayGameTestBody.testOrderedGoodsAreNotExternallyExtractable(context);
    }

    @GameTest(template = "empty", timeoutTicks = 160)
    public static void testHubSimulateMatchesRealInsert(GameTestHelper context) {
        RemoteGatewayGameTestBody.testHubSimulateMatchesRealInsert(context);
    }
}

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
    public void testSendPortAcceptsAndRefusesCorrectly(GameTestHelper context) {
        RemoteGatewayGameTestBody.testSendPortAcceptsAndRefusesCorrectly(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 160)
    public void testLoopedPairDoesNotSendOutward(GameTestHelper context) {
        RemoteGatewayGameTestBody.testLoopedPairDoesNotSendOutward(context);
    }
}

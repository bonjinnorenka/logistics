package com.logistics.gametest.remote;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Fabric wiring for the transparent Remote Gateway v2 end-to-end tests. */
public class RemoteGatewayV2GameTest {
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testRequesterSeesCentralStockAndReceives64(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRequesterSeesCentralStockAndReceives64(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 700)
    public void testSupplierMaintains64AndTopsUpConsumption(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testSupplierMaintains64AndTopsUpConsumption(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 500)
    public void testRequesterReceivesCentrallyCraftedItem(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRequesterReceivesCentrallyCraftedItem(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 500)
    public void testExactCentralStockOfTwoChestsCompletesWithoutRestocking(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactCentralStockOfTwoChestsCompletesWithoutRestocking(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 500)
    public void testExactCentralStockOfTwoUnstackablesCompletesWithoutRestocking(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactCentralStockOfTwoUnstackablesCompletesWithoutRestocking(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 500)
    public void testExactCentralStockSplitAcrossProvidersCompletesWithoutRestocking(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactCentralStockSplitAcrossProvidersCompletesWithoutRestocking(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 500)
    public void testExactStockCompletesWhenHubOrdersThroughProviderPipe(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactStockCompletesWhenHubOrdersThroughProviderPipe(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 600)
    public void testMixedCentralStockAndCraftingCompletesOrderForTwo(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testMixedCentralStockAndCraftingCompletesOrderForTwo(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 400)
    public void testOrderMonitorOpensAndSnapshotsRemoteOrder(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testOrderMonitorOpensAndSnapshotsRemoteOrder(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 300)
    public void testLocalProviderIsPreferredOverCentralStock(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testLocalProviderIsPreferredOverCentralStock(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 300)
    public void testExtractorOverflowReachesCentralSink(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExtractorOverflowReachesCentralSink(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 300)
    public void testLocalSinkIsPreferredOverCentralExport(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testLocalSinkIsPreferredOverCentralExport(context);
    }
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testConcurrentEdgesDoNotDuplicateCentralStock(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testConcurrentEdgesDoNotDuplicateCentralStock(context);
    }
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testRemoteCargoRefusedByFullDestinationIsRetriedWithoutLoss(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRemoteCargoRefusedByFullDestinationIsRetriedWithoutLoss(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 500)
    public void testExtractorOverflowWaitsForCentralRoomAndPower(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExtractorOverflowWaitsForCentralRoomAndPower(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 900)
    public void testCrossDimensionRequesterReceivesCentralStock(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testCrossDimensionRequesterReceivesCentralStock(context);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 1000)
    public void testRemoteOrderSurvivesSimulatedServerRestart(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRemoteOrderSurvivesSimulatedServerRestart(context);
    }


}

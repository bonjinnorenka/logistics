package com.logistics.gametest.remote;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** NeoForge wiring for the transparent Remote Gateway v2 end-to-end tests. */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class RemoteGatewayV2GameTestRegistration {
    private RemoteGatewayV2GameTestRegistration() {}

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 900)
    public static void testRequesterSeesCentralStockAndReceives64(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRequesterSeesCentralStockAndReceives64(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 700)
    public static void testSupplierMaintains64AndTopsUpConsumption(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testSupplierMaintains64AndTopsUpConsumption(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 500)
    public static void testRequesterReceivesCentrallyCraftedItem(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRequesterReceivesCentrallyCraftedItem(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 500)
    public static void testExactCentralStockOfTwoChestsCompletesWithoutRestocking(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactCentralStockOfTwoChestsCompletesWithoutRestocking(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 500)
    public static void testExactCentralStockOfTwoUnstackablesCompletesWithoutRestocking(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactCentralStockOfTwoUnstackablesCompletesWithoutRestocking(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 500)
    public static void testExactCentralStockSplitAcrossProvidersCompletesWithoutRestocking(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactCentralStockSplitAcrossProvidersCompletesWithoutRestocking(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 500)
    public static void testExactStockCompletesWhenHubOrdersThroughProviderPipe(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExactStockCompletesWhenHubOrdersThroughProviderPipe(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 600)
    public static void testMixedCentralStockAndCraftingCompletesOrderForTwo(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testMixedCentralStockAndCraftingCompletesOrderForTwo(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 400)
    public static void testOrderMonitorOpensAndSnapshotsRemoteOrder(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testOrderMonitorOpensAndSnapshotsRemoteOrder(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 300)
    public static void testLocalProviderIsPreferredOverCentralStock(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testLocalProviderIsPreferredOverCentralStock(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 300)
    public static void testExtractorOverflowReachesCentralSink(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExtractorOverflowReachesCentralSink(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 300)
    public static void testLocalSinkIsPreferredOverCentralExport(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testLocalSinkIsPreferredOverCentralExport(context);
    }
    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 900)
    public static void testConcurrentEdgesDoNotDuplicateCentralStock(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testConcurrentEdgesDoNotDuplicateCentralStock(context);
    }
    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 900)
    public static void testRemoteCargoRefusedByFullDestinationIsRetriedWithoutLoss(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRemoteCargoRefusedByFullDestinationIsRetriedWithoutLoss(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 700)
    public static void testUnroutedCargoSurvivesPowerLossInTransit(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testUnroutedCargoSurvivesPowerLossInTransit(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 500)
    public static void testExtractorOverflowWaitsForCentralRoomAndPower(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testExtractorOverflowWaitsForCentralRoomAndPower(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2", timeoutTicks = 900)
    public static void testCrossDimensionRequesterReceivesCentralStock(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testCrossDimensionRequesterReceivesCentralStock(context);
    }

    @GameTest(template = "empty", batch = "remotegatewayv2restart", timeoutTicks = 1000)
    public static void testRemoteOrderSurvivesSimulatedServerRestart(GameTestHelper context) {
        RemoteGatewayV2GameTestBody.testRemoteOrderSurvivesSimulatedServerRestart(context);
    }


}

package com.logistics.gametest.network;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Wires {@link RequesterBulkOrderGameTestBody}'s methods into NeoForge's GameTest discovery. */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class RequesterBulkOrderGameTestRegistration {

    private RequesterBulkOrderGameTestRegistration() {}

    @GameTest(template = "empty", batch = "requesterbulkorder", timeoutTicks = 120)
    public static void testSameTickManualOrdersCannotOversellStock(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testSameTickManualOrdersCannotOversellStock(context);
    }

    @GameTest(template = "empty", batch = "requesterbulkorder", timeoutTicks = 420)
    public static void testManualBulkOrder1728DeliveredAndConserved(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrder1728DeliveredAndConserved(context);
    }

    @GameTest(template = "empty", batch = "requesterbulkorder", timeoutTicks = 620)
    public static void testManualBulkOrder3456DeliveredAndConserved(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrder3456DeliveredAndConserved(context);
    }

    @GameTest(template = "bulk_empty", batch = "requesterbulkorder", timeoutTicks = 420)
    public static void testManualBulkOrder6400AcrossProvidersDeliveredAndConserved(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrder6400AcrossProvidersDeliveredAndConserved(context);
    }

    @GameTest(template = "bulk_empty", batch = "requesterbulkorder", timeoutTicks = 520)
    public static void testManualBulkOrder10000AcrossProvidersDeliveredAndConserved(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrder10000AcrossProvidersDeliveredAndConserved(context);
    }

    @GameTest(template = "bulk_empty", batch = "requesterbulkorder", timeoutTicks = 950)
    public static void testManualBulkOrder65536AcrossProvidersDeliveredAndConserved(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrder65536AcrossProvidersDeliveredAndConserved(context);
    }

    @GameTest(template = "bulk_empty", batch = "requesterbulkorder", timeoutTicks = 20_000)
    public static void testManualBulkOrderMillionDeliveredPersistedAndMeasured(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrderMillionDeliveredPersistedAndMeasured(context);
    }

    @GameTest(template = "empty", batch = "requesterbulkorder", timeoutTicks = 520)
    public static void testManualBulkOrderCancellationConservesCommittedCargo(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrderCancellationConservesCommittedCargo(context);
    }

    @GameTest(template = "bulk_empty", batch = "requesterbulkorder", timeoutTicks = 3000)
    public static void testManualBulkOrder65536CancellationCyclesAreBounded(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualBulkOrder65536CancellationCyclesAreBounded(context);
    }

    @GameTest(template = "empty", batch = "requesterbulkorder", timeoutTicks = 1800)
    public static void testManualCraftedBulkOrder1024DeliveredAndConserved(GameTestHelper context) {
        RequesterBulkOrderGameTestBody.testManualCraftedBulkOrder1024DeliveredAndConserved(context);
    }
}

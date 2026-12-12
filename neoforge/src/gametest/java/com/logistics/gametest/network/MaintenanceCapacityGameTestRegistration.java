package com.logistics.gametest.network;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** NeoForge registrations for maintenance destination-capacity regression tests. */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class MaintenanceCapacityGameTestRegistration {
    private MaintenanceCapacityGameTestRegistration() {}

    /** A full maintenance destination must defer replenishment and automatically resume when room returns. */
    @GameTest(template = "empty", batch = "networkintegration", timeoutTicks = 440)
    public static void testMaintenanceReplenishmentStopsWhileFullAndResumesWhenCapacityReturns(GameTestHelper context) {
        MaintenanceCapacityGameTestBody.testMaintenanceReplenishmentStopsWhileFullAndResumesWhenCapacityReturns(context);
    }
    /** A partially accepting maintenance destination must not shuttle the refused remainder indefinitely. */
    @GameTest(template = "empty", batch = "networkintegration", timeoutTicks = 440)
    public static void testMaintenanceReplenishmentPartialAcceptanceDoesNotLivelock(GameTestHelper context) {
        MaintenanceCapacityGameTestBody.testMaintenanceReplenishmentPartialAcceptanceDoesNotLivelock(context);
    }

}

package com.logistics.gametest.network;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** NeoForge registrations for ordinary-order destination-capacity regression tests. */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class OrdinaryOrderCapacityGameTestRegistration {
    private OrdinaryOrderCapacityGameTestRegistration() {}

    /** A full ordinary destination must defer replacement dispatch and automatically resume when room returns. */
    @GameTest(template = "empty", batch = "ordinarycapacity", timeoutTicks = 500)
    public static void testOrdinaryOrderStopsWhileFullAndResumesWhenCapacityReturns(GameTestHelper context) {
        OrdinaryOrderCapacityGameTestBody.testOrdinaryOrderStopsWhileFullAndResumesWhenCapacityReturns(context);
    }

    /** Provider-return cargo misrouted into a dead end must reverse out and return without reshipping. */
    @GameTest(template = "empty", batch = "ordinarycapacity", timeoutTicks = 500)
    public static void testProviderReturnReversesOutOfDeadEndWithoutReshipping(GameTestHelper context) {
        OrdinaryOrderCapacityGameTestBody.testProviderReturnReversesOutOfDeadEndWithoutReshipping(context);
    }
}

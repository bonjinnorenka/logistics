package com.logistics.gametest.pipe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Dedicated benchmark entry point; inert unless LOGISTICS_BENCHMARK=1 is set. */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class TransportBenchmarkGameTestRegistration {
    private TransportBenchmarkGameTestRegistration() {}

    @GameTest(template = "empty", batch = "transportbenchmark", timeoutTicks = 100000)
    public static void testTransportBenchmarkHarness(GameTestHelper context) {
        TransportBenchmarkGameTestBody.testTransportBenchmarkHarness(context);
    }
}

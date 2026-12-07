package com.logistics.gametest.pipe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Dedicated benchmark entry point; inert unless LOGISTICS_BENCHMARK=1 is set. */
public class TransportBenchmarkGameTest {
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 100000)
    public void testTransportBenchmarkHarness(GameTestHelper context) {
        TransportBenchmarkGameTestBody.testTransportBenchmarkHarness(context);
    }
}

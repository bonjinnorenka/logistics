package com.logistics.gametest.pipe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

public final class PipeRestartPersistenceGameTest {
    /** Opt-in two-process normal-stop/restart persistence harness. */
    @GameTest(template = "fabric-gametest-api-v1:empty", timeoutTicks = 130)
    public void testCargoSurvivesActualServerRestart(GameTestHelper context) {
        PipeRestartPersistenceGameTestBody.testCargoSurvivesActualServerRestart(context);
    }
}

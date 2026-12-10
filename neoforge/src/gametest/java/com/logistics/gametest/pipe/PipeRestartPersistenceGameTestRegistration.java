package com.logistics.gametest.pipe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class PipeRestartPersistenceGameTestRegistration {
    private PipeRestartPersistenceGameTestRegistration() {}

    /** Opt-in two-process normal-stop/restart persistence harness. */
    @GameTest(template = "empty", batch = "piperestart", timeoutTicks = 500)
    public static void testCargoSurvivesActualServerRestart(GameTestHelper context) {
        PipeRestartPersistenceGameTestBody.testCargoSurvivesActualServerRestart(context);
    }

    /** Opt-in two-process pipe-removal order persistence harness. */
    @GameTest(template = "empty", batch = "piperestart", timeoutTicks = 500)
    public static void testPipeRemovalOrderStateSurvivesActualServerRestart(GameTestHelper context) {
        PipeRestartPersistenceGameTestBody.testPipeRemovalOrderStateSurvivesActualServerRestart(context);
    }

    /** Opt-in two-process manual-order receipt persistence harness. */
    @GameTest(template = "empty", batch = "piperestart", timeoutTicks = 500)
    public static void testOrderReceiptSurvivesActualServerRestart(GameTestHelper context) {
        PipeRestartPersistenceGameTestBody.testOrderReceiptSurvivesActualServerRestart(context);
    }

    /** Opt-in two-process real-packet receipt conflict harness. */
    @GameTest(template = "empty", batch = "piperestart", timeoutTicks = 500)
    public static void testRestartedReceiptConflictRejectsRealPackets(GameTestHelper context) {
        PipeRestartPersistenceGameTestBody.testRestartedReceiptConflictRejectsRealPackets(context);
    }
}

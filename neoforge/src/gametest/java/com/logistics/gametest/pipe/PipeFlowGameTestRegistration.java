package com.logistics.gametest.pipe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Wires {@link PipeFlowGameTestBody}'s methods into NeoForge's GameTest discovery.
 *
 * <p>MC 1.21.1 predates the data-driven {@code TEST_FUNCTION} registry, so registration
 * here is the legacy reflection model: {@link GameTestHolder} makes NeoForge scan this
 * type, and {@link PrefixGameTestTemplate}(false) keeps the class name out of the
 * template id so every test can share {@code logistics_gametest:empty}.
 */
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
public final class PipeFlowGameTestRegistration {

    private PipeFlowGameTestRegistration() {}

    /**
    * Verifies that an item injected into a pipe travels to an adjacent chest.
    *
    * <p>Layout (y=1): [copper_transport_pipe] → [chest]
    * Item is injected at speed 0.05f (~20 ticks/segment).
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemsflowintoadjacentchest
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 40)
    public static void testItemsFlowIntoAdjacentChest(GameTestHelper context) {
        PipeFlowGameTestBody.testItemsFlowIntoAdjacentChest(context);
    }

    /**
    * Verifies that an item traverses three connected pipe segments and arrives at a chest.
    *
    * <p>Layout (y=1): [pipe1] → [pipe2] → [pipe3] → [chest]
    * Item is injected at speed 0.5f (~2 ticks/segment × 3 segments ≈ 6 ticks total),
    * well within the default 20-tick limit.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemtraversesmultiplesegments
    */
    @GameTest(template = "empty", batch = "pipeflow")
    public static void testItemTraversesMultipleSegments(GameTestHelper context) {
        PipeFlowGameTestBody.testItemTraversesMultipleSegments(context);
    }

    /**
    * Verifies that a void pipe destroys items instead of letting them reach a downstream chest.
    *
    * <p>Layout (y=1): [copper_transport_pipe] → [void_pipe] → [chest]
    * An item injected at speed 0.5f should reach (and be voided by) the void pipe within a few
    * ticks. After 15 ticks the chest should still be empty and no items should remain in transit.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testvoidpipedeletesincomingitems
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 30)
    public static void testVoidPipeDeletesIncomingItems(GameTestHelper context) {
        PipeFlowGameTestBody.testVoidPipeDeletesIncomingItems(context);
    }

    /**
    * Verifies that an extractor pipe autonomously pulls items from an adjacent chest
    * and routes them to a destination chest.
    *
    * <p>Layout (y=1): [source_chest] ← [item_extractor_pipe] → [dest_chest]
    * The extractor auto-selects WEST (toward source_chest) on placement; energy is injected
    * directly so no engine is required. The item travels at ITEM_MIN_SPEED through the pipe
    * and is deposited in the destination chest via BlockConnectionModule.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testextractorpullsitemfromchest
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 100)
    public static void testExtractorPullsItemFromChest(GameTestHelper context) {
        PipeFlowGameTestBody.testExtractorPullsItemFromChest(context);
    }

    /**
    * Verifies that {@link TravelingItem#CODEC} can serialize and deserialize an enchanted
    * {@link ItemStack} without throwing {@code IllegalStateException: Can't access registry}.
    *
    * <p>Regression test for: the crash described above, caused by using {@code NbtOps.INSTANCE}
    * instead of {@code RegistryOps} when encoding registry-backed components (e.g. enchantments).
    * The fix ensures every {@code ItemStack.CODEC} call site in the pipe layer uses a
    * registry-aware {@code RegistryOps} context.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testenchantedtravelingitemserialization
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 1)
    public static void testEnchantedTravelingItemSerialization(GameTestHelper context) {
        PipeFlowGameTestBody.testEnchantedTravelingItemSerialization(context);
    }

    /**
    * Verifies an item in transit survives its pipe being torn down and rebuilt from saved NBT.
    *
    * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testtravelingitemsurvivespipereconstruction
    */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testTravelingItemSurvivesPipeReconstruction(GameTestHelper context) {
        PipeFlowGameTestBody.testTravelingItemSurvivesPipeReconstruction(context);
    }

    /**
     * A vanilla hopper aimed at a transport pipe must neither get its item in nor lose it — the
     * pipe's real doorway, driven by a real block rather than {@code forceAddItem}.
     */
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 80)
    public static void testHopperCannotInsertIntoTransportPipe(GameTestHelper context) {
        PipeFlowGameTestBody.testHopperCannotInsertIntoTransportPipe(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 180)
    public static void testExternalStorageRoutesThroughBasicPipeWithoutPower(GameTestHelper context) {
        PipeFlowGameTestBody.testExternalStorageRoutesThroughBasicPipeWithoutPower(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 80)
    public static void testBasicPipeExternalInsertPartialAndCapacity(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalInsertPartialAndCapacity(context);
    }

    // loader-only: NeoForge hopper automation uses IItemHandler directly; Fabric transfer-api hopper
    // insertion is tracked separately because its transaction close callbacks cannot probe destinations.
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testHopperInsertsIntoBasicPipe(GameTestHelper context) {
        net.minecraft.core.BlockPos pipePos = new net.minecraft.core.BlockPos(0, 1, 0);
        net.minecraft.core.BlockPos hopperPos = pipePos.above();
        net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(1, 1, 0);
        context.setBlock(chestPos, net.minecraft.world.level.block.Blocks.CHEST);
        context.setBlock(pipePos, com.logistics.LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(hopperPos, net.minecraft.world.level.block.Blocks.HOPPER);
        com.logistics.pipe.block.entity.PipeBlockEntity pipe = (com.logistics.pipe.block.entity.PipeBlockEntity) context.getBlockEntity(pipePos);
        net.minecraft.world.level.block.entity.HopperBlockEntity hopper = (net.minecraft.world.level.block.entity.HopperBlockEntity) context.getBlockEntity(hopperPos);
        com.logistics.pipe.block.PipeBlock pipeBlock = (com.logistics.pipe.block.PipeBlock) pipe.getBlockState().getBlock();
        com.logistics.pipe.modules.SinkModule sink = pipeBlock.getPipe().getModule(com.logistics.pipe.modules.SinkModule.class, pipe);
        sink.setDefaultRoute(pipe.createContext(), true);
        hopper.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
        context.succeedWhen(() -> context.assertContainerContains(chestPos, net.minecraft.world.item.Items.DIAMOND));
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 40)
    public static void testBasicPipeExternalStorageTracksConnectionChanges(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalStorageTracksConnectionChanges(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 100)
    public static void testBasicPipeExternalDirectInsertWithoutSimulation(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalDirectInsertWithoutSimulation(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 40)
    public static void testBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testBasicPipeExternalInsertPartialDestinationRoom(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalInsertPartialDestinationRoom(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testBasicPipeExternalMultipleInputsConserveItems(GameTestHelper context) {
        PipeFlowGameTestBody.testBasicPipeExternalMultipleInputsConserveItems(context);
    }

    // loader-only: verifies NeoForge's IItemHandler path when a caller performs a real insert directly,
    // without the simulate-first sequence used by some transfer implementations.
    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 100)
    public static void testNeoForgeDirectInsertWithoutSimulation(GameTestHelper context) {
        net.minecraft.core.BlockPos pipePos = new net.minecraft.core.BlockPos(0, 1, 0);
        net.minecraft.core.BlockPos destPos = new net.minecraft.core.BlockPos(1, 1, 0);
        context.setBlock(destPos, net.minecraft.world.level.block.Blocks.CHEST);
        context.setBlock(pipePos, com.logistics.LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pipePos.above(), net.minecraft.world.level.block.Blocks.CHEST);
        com.logistics.pipe.block.entity.PipeBlockEntity pipe = (com.logistics.pipe.block.entity.PipeBlockEntity) context.getBlockEntity(pipePos);
        com.logistics.pipe.block.PipeBlock pipeBlock = (com.logistics.pipe.block.PipeBlock) pipe.getBlockState().getBlock();
        com.logistics.pipe.modules.SinkModule sink = pipeBlock.getPipe().getModule(com.logistics.pipe.modules.SinkModule.class, pipe);
        sink.setDefaultRoute(pipe.createContext(), true);
        PipeFlowTestSupport.forceSinkDirection(pipe, net.minecraft.core.Direction.EAST);

        context.runAfterDelay(2, () -> {
            net.neoforged.neoforge.items.IItemHandler handler = context.getLevel().getCapability(
                    net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK,
                    context.absolutePos(pipePos),
                    net.minecraft.core.Direction.UP);
            if (handler == null) {
                context.fail("NeoForge item handler should be exposed on the connected top face");
                return;
            }
            net.minecraft.world.item.ItemStack remainder = handler.insertItem(
                    0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 8), false);
            if (!remainder.isEmpty()) {
                context.fail("Direct NeoForge insertion should accept all 8 diamonds");
                return;
            }
            int transit = pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
            if (transit != 8) {
                context.fail("Direct NeoForge insertion should place exactly 8 diamonds in transit");
            }
        });

        context.succeedWhen(() -> {
            net.minecraft.world.level.block.entity.ChestBlockEntity chest = (net.minecraft.world.level.block.entity.ChestBlockEntity) context.getBlockEntity(destPos);
            int count = 0;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                net.minecraft.world.item.ItemStack stack = chest.getItem(slot);
                if (stack.is(net.minecraft.world.item.Items.DIAMOND)) count += stack.getCount();
            }
            context.assertTrue(count == 8, "Expected 8 routed diamonds in destination chest");
        });
    }

}

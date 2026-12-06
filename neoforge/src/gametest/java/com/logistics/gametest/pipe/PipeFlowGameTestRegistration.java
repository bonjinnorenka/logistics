package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.modules.SinkModule;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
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
        runExternalStorageRoutesThroughBasicPipeWithoutPower(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 80)
    public static void testBasicPipeExternalInsertPartialAndCapacity(GameTestHelper context) {
        runBasicPipeExternalInsertPartialAndCapacity(context);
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
        runBasicPipeExternalStorageTracksConnectionChanges(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 100)
    public static void testBasicPipeExternalDirectInsertWithoutSimulation(GameTestHelper context) {
        runBasicPipeExternalDirectInsertWithoutSimulation(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 40)
    public static void testBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(GameTestHelper context) {
        runBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testBasicPipeExternalInsertPartialDestinationRoom(GameTestHelper context) {
        runBasicPipeExternalInsertPartialDestinationRoom(context);
    }

    @GameTest(template = "empty", batch = "pipeflow", timeoutTicks = 120)
    public static void testBasicPipeExternalMultipleInputsConserveItems(GameTestHelper context) {
        runBasicPipeExternalMultipleInputsConserveItems(context);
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
        forceSinkDirection(pipe, net.minecraft.core.Direction.EAST);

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


    /**
     * A Basic Logistics Pipe exposes insertion storage to an external item handler and routes the
     * cargo across the network without a powered junction. The source chest above the input pipe is
     * only there to make that face a connected inventory face; insertion is performed through the
     * pipe's own {@link IItemStorage}, the same abstraction the loader capability adapters expose.
     */
    private static void runExternalStorageRoutesThroughBasicPipeWithoutPower(GameTestHelper context) {
        BlockPos inputPos = new BlockPos(0, 1, 0);
        BlockPos sourcePos = inputPos.above();
        BlockPos transportPos = new BlockPos(1, 1, 0);
        BlockPos outputPos = new BlockPos(2, 1, 0);
        BlockPos chestPos = new BlockPos(3, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(outputPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(inputPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(sourcePos, Blocks.CHEST);

        PipeBlockEntity outputPipe = (PipeBlockEntity) context.getBlockEntity(outputPos);
        if (outputPipe == null) {
            context.fail("Output basic pipe should have a block entity");
            return;
        }
        SinkModule sink = sinkModule(outputPipe);
        if (sink == null) {
            context.fail("Output basic pipe should have a sink module");
            return;
        }
        sink.setDefaultRoute(outputPipe.createContext(), true);

        context.runAfterDelay(25, () -> {
            PipeBlockEntity inputPipe = (PipeBlockEntity) context.getBlockEntity(inputPos);
            if (inputPipe == null) {
                context.fail("Input basic pipe should have a block entity");
                return;
            }
            IItemStorage storage = inputPipe.getItemStorage(Direction.UP);
            if (storage == null) {
                context.fail("Basic pipe should expose insertion storage on its connected top face");
                return;
            }
            IItemKey key = ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
            if (storage.insert(key, 8, true) != 8 || !inputPipe.getTravelingItems().isEmpty()) {
                context.fail("Simulated insertion should report full acceptance without mutating the pipe");
                return;
            }
            if (storage.insert(key, 8, false) != 8) {
                context.fail("Basic pipe should accept 8 externally inserted diamonds");
                return;
            }
            if (inputPipe.getTravelingItems().isEmpty()
                    || !inputPipe.getTravelingItems().getFirst().isRoutingCostExempt()) {
                context.fail("Externally inserted cargo should be marked exempt from routing energy cost");
                return;
            }
        });

        context.succeedWhen(() -> context.assertTrue(
                countItems(context, chestPos, Items.DIAMOND) == 8,
                "Expected 8 routed diamonds in destination chest"));
    }


    /** A direct real insertion without a preceding simulation still applies destination backpressure. */
    private static void runBasicPipeExternalDirectInsertWithoutSimulation(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos sourcePos = pipePos.above();
        BlockPos destPos = new BlockPos(1, 1, 0);

        context.setBlock(destPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(sourcePos, Blocks.CHEST);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        sinkModule(pipe).setDefaultRoute(pipe.createContext(), true);
        forceSinkDirection(pipe, Direction.EAST);

        context.runAfterDelay(2, () -> {
            IItemStorage storage = pipe.getItemStorage(Direction.UP);
            IItemKey key = ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
            if (storage == null || storage.insert(key, 8, false) != 8) {
                context.fail("Direct real insertion should accept 8 diamonds without a prior simulation");
                return;
            }
            if (totalTransit(pipe) != 8) {
                context.fail("Direct insertion should place exactly 8 diamonds in transit");
            }
        });

        context.succeedWhen(() -> context.assertTrue(
                countItems(context, destPos, Items.DIAMOND) == 8,
                "Directly inserted diamonds should route to the destination chest"));
    }

    /** Missing and full destinations reject real insertion even when no simulation ran first. */
    private static void runBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(GameTestHelper context) {
        BlockPos missingPipePos = new BlockPos(0, 1, 0);
        BlockPos missingSourcePos = missingPipePos.above();
        context.setBlock(missingPipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(missingSourcePos, Blocks.CHEST);

        BlockPos fullPipePos = new BlockPos(0, 1, 2);
        BlockPos fullSourcePos = fullPipePos.above();
        BlockPos fullDestPos = new BlockPos(1, 1, 2);
        context.setBlock(fullDestPos, Blocks.CHEST);
        context.setBlock(fullPipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(fullSourcePos, Blocks.CHEST);
        ChestBlockEntity fullChest = (ChestBlockEntity) context.getBlockEntity(fullDestPos);
        for (int slot = 0; slot < fullChest.getContainerSize(); slot++) {
            fullChest.setItem(slot, new ItemStack(Items.STONE, 64));
        }
        PipeBlockEntity fullPipe = (PipeBlockEntity) context.getBlockEntity(fullPipePos);
        sinkModule(fullPipe).setDefaultRoute(fullPipe.createContext(), true);
        forceSinkDirection(fullPipe, Direction.EAST);

        context.runAfterDelay(2, () -> {
            PipeBlockEntity missingPipe = (PipeBlockEntity) context.getBlockEntity(missingPipePos);
            IItemKey key = ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
            IItemStorage missingStorage = missingPipe.getItemStorage(Direction.UP);
            if (missingStorage == null || missingStorage.insert(key, 16, false) != 0 || totalTransit(missingPipe) != 0) {
                context.fail("A network without a destination must reject direct real insertion");
                return;
            }

            IItemStorage fullStorage = fullPipe.getItemStorage(Direction.UP);
            if (fullStorage == null || fullStorage.insert(key, 16, false) != 0 || totalTransit(fullPipe) != 0) {
                context.fail("A full destination must reject direct real insertion");
                return;
            }
            context.succeed();
        });
    }

    /** Destination room smaller than pipe capacity produces a corresponding partial insertion. */
    private static void runBasicPipeExternalInsertPartialDestinationRoom(GameTestHelper context) {
        int[] rooms = {1, 32, 64};
        BlockPos[] pipes = new BlockPos[rooms.length];
        BlockPos[] chests = new BlockPos[rooms.length];

        for (int i = 0; i < rooms.length; i++) {
            int z = i * 2;
            pipes[i] = new BlockPos(0, 1, z);
            chests[i] = new BlockPos(1, 1, z);
            BlockPos sourcePos = pipes[i].above();
            context.setBlock(chests[i], Blocks.CHEST);
            context.setBlock(pipes[i], LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
            context.setBlock(sourcePos, Blocks.CHEST);

            ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chests[i]);
            for (int slot = 1; slot < chest.getContainerSize(); slot++) {
                chest.setItem(slot, new ItemStack(Items.STONE, 64));
            }
            int initialDiamonds = 64 - rooms[i];
            if (initialDiamonds > 0) chest.setItem(0, new ItemStack(Items.DIAMOND, initialDiamonds));

            PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipes[i]);
            sinkModule(pipe).setDefaultRoute(pipe.createContext(), true);
        forceSinkDirection(pipe, Direction.EAST);
        }

        context.runAfterDelay(2, () -> {
            IItemKey key = ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
            for (int i = 0; i < rooms.length; i++) {
                PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipes[i]);
                IItemStorage storage = pipe.getItemStorage(Direction.UP);
                long inserted = storage == null ? -1 : storage.insert(key, 64, false);
                if (inserted != rooms[i]) {
                    context.fail("Destination room " + rooms[i] + " should partially accept exactly that many, got " + inserted);
                    return;
                }
                if (totalTransit(pipe) != rooms[i]) {
                    context.fail("Partial insertion should put exactly " + rooms[i] + " items in transit");
                    return;
                }
            }
        });

        context.succeedWhen(() -> {
            for (BlockPos chestPos : chests) {
                if (countItems(context, chestPos, Items.DIAMOND) != 64) {
                    context.fail("Every partially filled destination should reach exactly one stack");
                }
            }
        });
    }

    /** Several input faces share one capacity pool and routed output equals the accepted total. */
    private static void runBasicPipeExternalMultipleInputsConserveItems(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos destPos = new BlockPos(1, 1, 0);
        context.setBlock(destPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pipePos.above(), Blocks.CHEST);
        context.setBlock(pipePos.north(), Blocks.CHEST);
        context.setBlock(pipePos.south(), Blocks.CHEST);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        sinkModule(pipe).setDefaultRoute(pipe.createContext(), true);
        forceSinkDirection(pipe, Direction.EAST);

        context.runAfterDelay(2, () -> {
            IItemKey key = ItemStorageLookup.of(new ItemStack(Items.COPPER_INGOT));
            long accepted = 0;
            for (Direction direction : new Direction[] {Direction.UP, Direction.NORTH, Direction.SOUTH}) {
                IItemStorage storage = pipe.getItemStorage(direction);
                if (storage == null) {
                    context.fail("Connected input face should expose storage: " + direction);
                    return;
                }
                accepted += storage.insert(key, 128, false);
            }
            if (accepted != PipeBlockEntity.VIRTUAL_CAPACITY) {
                context.fail("Three input faces should share pipe capacity; accepted " + accepted);
                return;
            }
            if (totalTransit(pipe) != PipeBlockEntity.VIRTUAL_CAPACITY) {
                context.fail("Accepted items and transiting items diverged");
            }
        });

        context.succeedWhen(() -> context.assertTrue(
                countItems(context, destPos, Items.COPPER_INGOT) == PipeBlockEntity.VIRTUAL_CAPACITY,
                "Every item accepted from multiple inputs should reach the destination exactly once"));
    }

    private static int totalTransit(PipeBlockEntity pipe) {
        return pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
    }

    private static int countItems(GameTestHelper context, BlockPos pos, net.minecraft.world.item.Item item) {
        if (!(context.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return 0;
        int count = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    /** Basic pipe insertion respects the shared virtual capacity and reports a partial insert. */
    private static void runBasicPipeExternalInsertPartialAndCapacity(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos sourcePos = pipePos.above();
        BlockPos destPos = new BlockPos(1, 1, 0);

        context.setBlock(destPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(sourcePos, Blocks.CHEST);

        context.runAfterDelay(2, () -> {
            PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
            if (pipe == null) {
                context.fail("Basic pipe should have a block entity");
                return;
            }
            SinkModule sink = sinkModule(pipe);
            if (sink == null) {
                context.fail("Basic pipe should have a sink module");
                return;
            }
            sink.setDefaultRoute(pipe.createContext(), true);
        forceSinkDirection(pipe, Direction.EAST);
            IItemStorage storage = pipe.getItemStorage(Direction.UP);
            if (storage == null) {
                context.fail("Basic pipe should expose insertion storage on its connected top face");
                return;
            }

            IItemKey key = ItemStorageLookup.of(new ItemStack(Items.IRON_INGOT));
            int capacity = PipeBlockEntity.VIRTUAL_CAPACITY;
            long simulated = storage.insert(key, capacity + 64, true);
            if (simulated != capacity) {
                context.fail("Simulation should cap insertion at pipe capacity, got " + simulated);
                return;
            }
            if (!pipe.getTravelingItems().isEmpty()) {
                context.fail("Simulation mutated the pipe's traveling items");
                return;
            }

            long inserted = storage.insert(key, capacity + 64, false);
            if (inserted != capacity) {
                context.fail("Real insertion should partially accept exactly pipe capacity, got " + inserted);
                return;
            }
            int inTransit = pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
            if (inTransit != capacity) {
                context.fail("Pipe should hold exactly its virtual capacity after insertion, got " + inTransit);
                return;
            }
            if (storage.insert(key, 1, false) != 0) {
                context.fail("A full pipe must reject additional external insertion");
                return;
            }
        });

        context.succeedWhen(() -> context.assertTrue(
                countItems(context, destPos, Items.IRON_INGOT) == PipeBlockEntity.VIRTUAL_CAPACITY,
                "Inserted items should all route into the connected chest"));
    }


    /** External insertion storage appears only while the queried face has an inventory connection. */
    private static void runBasicPipeExternalStorageTracksConnectionChanges(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos sourcePos = pipePos.above();

        context.setBlock(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        context.runAfterDelay(2, () -> {
            PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
            if (pipe == null) {
                context.fail("Basic pipe should have a block entity");
                return;
            }
            if (pipe.getItemStorage(Direction.UP) != null) {
                context.fail("Disconnected face must not expose external insertion storage");
                return;
            }

            context.setBlock(sourcePos, Blocks.CHEST);
            if (pipe.getItemStorage(Direction.UP) == null) {
                context.fail("Connecting an inventory should expose external insertion storage");
                return;
            }

            context.setBlock(sourcePos, Blocks.AIR);
            if (pipe.getItemStorage(Direction.UP) != null) {
                context.fail("Disconnecting the inventory should hide external insertion storage");
                return;
            }
            context.succeed();
        });
    }


    private static void forceSinkDirection(PipeBlockEntity pipe, Direction direction) {
        try {
            PipeBlock pipeBlock = (PipeBlock) pipe.getBlockState().getBlock();
            SinkModule sink = pipeBlock.getPipe().getModule(SinkModule.class, pipe);
            java.lang.reflect.Method method = SinkModule.class.getDeclaredMethod(
                    "setSinkDirection", com.logistics.core.lib.pipe.PipeContext.class, Direction.class);
            method.setAccessible(true);
            method.invoke(sink, pipe.createContext(), direction);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not force test sink direction", e);
        }
    }

    private static SinkModule sinkModule(PipeBlockEntity pipeEntity) {
        if (!(pipeEntity.getBlockState().getBlock() instanceof PipeBlock pipeBlock) || pipeBlock.getPipe() == null) {
            return null;
        }
        return pipeBlock.getPipe().getModule(SinkModule.class, pipeEntity);
    }
}

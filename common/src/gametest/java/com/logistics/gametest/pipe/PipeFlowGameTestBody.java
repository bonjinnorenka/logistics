package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.energy.EnergyComponent;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.modules.SinkModule;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;
import java.util.List;

/**
 * Shared pipe-flow GameTest bodies (see {@code common/build.gradle}). One Fabric test in the
 * sibling {@code PipeFlowGameTest} — {@code testChestItemStorageReachable} — stays Fabric-only: it
 * specifically verifies Fabric API's own vanilla-chest-to-ItemStorage adapter, which has no NeoForge
 * equivalent to test here. Every other test originally used that same Fabric API purely as
 * test-setup plumbing (filling/reading a chest) and has been rewritten below to use vanilla
 * {@link ChestBlockEntity} access instead, which behaves identically on both loaders.
 */
public class PipeFlowGameTestBody {

    /**
     * Verifies that an item injected into a pipe travels to an adjacent chest.
     *
     * <p>Layout (y=1): [copper_transport_pipe] → [chest]
     * Item is injected at speed 0.05f (~20 ticks/segment).
     *
     * <p>Run in-game: /test run logistics-gametest.pipeflowgametest.testitemsflowintoadjacentchest
     */
    public static void testItemsFlowIntoAdjacentChest(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos chestPos = new BlockPos(1, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        if (pipe == null) {
            context.fail("Copper transport pipe should have a block entity");
            return;
        }

        // Use forceAddItem to bypass the ingress check (pipes only accept from other pipes by default).
        // Speed 0.05f = ~20 ticks per segment; the item should arrive well within 40 ticks.
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.WEST, 0.05f);
        boolean accepted = pipe.forceAddItem(diamond, Direction.WEST);
        if (!accepted) {
            context.fail("Pipe should accept the force-injected diamond");
            return;
        }

        // Succeed as soon as the diamond appears in the chest (polls each tick).
        context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.DIAMOND));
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
    public static void testItemTraversesMultipleSegments(GameTestHelper context) {
        BlockPos pipe1 = new BlockPos(0, 1, 0);
        BlockPos pipe2 = new BlockPos(1, 1, 0);
        BlockPos pipe3 = new BlockPos(2, 1, 0);
        BlockPos chestPos = new BlockPos(3, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipe3, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(pipe1, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        if (entry == null) {
            context.fail("Entry pipe should have a block entity");
            return;
        }

        // Speed 0.5f: ~2 ticks per segment × 3 segments ≈ 6 ticks — fits the 20-tick default.
        TravelingItem fastEmerald = new TravelingItem(new ItemStack(Items.EMERALD), Direction.WEST, 0.5f);
        boolean accepted = entry.forceAddItem(fastEmerald, Direction.WEST);
        if (!accepted) {
            context.fail("Entry pipe should accept the force-injected emerald");
            return;
        }

        context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.EMERALD));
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
    public static void testVoidPipeDeletesIncomingItems(GameTestHelper context) {
        BlockPos transportPos = new BlockPos(0, 1, 0);
        BlockPos voidPos = new BlockPos(1, 1, 0);
        BlockPos chestPos = new BlockPos(2, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(voidPos, LogisticsPipe.BLOCK.ITEM_VOID_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(transportPos);
        if (pipe == null) {
            context.fail("Transport pipe should have a block entity");
            return;
        }

        // Inject a diamond at speed 0.5f; it should reach the void pipe in ~2 ticks and be deleted.
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.WEST, 0.5f);
        boolean accepted = pipe.forceAddItem(diamond, Direction.WEST);
        if (!accepted) {
            context.fail("Transport pipe should accept the force-injected diamond");
            return;
        }

        // After 15 ticks the void pipe should have consumed the item; the chest must be empty
        // and no items should remain in transit in either the transport or void pipe.
        context.runAfterDelay(15, () -> {
            // Chest must remain empty
            context.assertContainerEmpty(chestPos);

            PipeBlockEntity transportPipe = (PipeBlockEntity) context.getBlockEntity(transportPos);
            if (transportPipe != null && !transportPipe.getTravelingItems().isEmpty()) {
                context.fail("Transport pipe should have no items in transit after void consumed them, found: "
                        + transportPipe.getTravelingItems().size());
                return;
            }

            PipeBlockEntity voidPipe = (PipeBlockEntity) context.getBlockEntity(voidPos);
            if (voidPipe != null && !voidPipe.getTravelingItems().isEmpty()) {
                context.fail("Void pipe should have no items in transit after voiding, found: "
                        + voidPipe.getTravelingItems().size());
                return;
            }

            context.succeed();
        });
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
    public static void testExtractorPullsItemFromChest(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos extractorPos = new BlockPos(1, 1, 0);
        BlockPos destChestPos = new BlockPos(2, 1, 0);

        // Place source chest first so the extractor can detect it on placement
        context.setBlock(sourceChestPos, Blocks.CHEST);
        context.setBlock(extractorPos, LogisticsPipe.BLOCK.ITEM_EXTRACTOR_PIPE);
        context.setBlock(destChestPos, Blocks.CHEST);

        // Pre-fill source chest with a diamond
        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        if (sourceChest == null) {
            context.fail("Expected source chest block entity");
            return;
        }
        sourceChest.setItem(0, new ItemStack(Items.DIAMOND));

        // Inject energy directly so extraction fires at tick 8 (640 RF >= 1 × 10 RF cost)
        PipeBlockEntity extractor = (PipeBlockEntity) context.getBlockEntity(extractorPos);
        if (extractor == null) {
            context.fail("Extractor pipe should have a block entity");
            return;
        }
        EnergyComponent energy = extractor.getEnergy();
        energy.setAmount(640L);

        context.succeedWhen(() -> context.assertContainerContains(destChestPos, Items.DIAMOND));
    }

    /**
     * A vanilla hopper aimed at a transport pipe must neither get its item in nor lose it.
     *
     * <p>This is the pipe's real doorway, driven by a real block rather than by
     * {@code forceAddItem}. Refusing non-pipe insertion is deliberate — {@code ItemPipe.canAcceptFrom}
     * turns it away to preserve the extraction energy cost, and the Extractor Module is the intended
     * way in (see {@link #testExtractorPullsItemFromChest}) — but the item must stay in the hopper
     * rather than vanish. {@code PipeBlockEntity.addItem} drops a refused stack into the world, so a
     * loader adapter that hands the hopper a storage and then refuses the stack would delete it; the
     * item-entity assertion is what catches that.
     *
     * <p>Layout: [hopper at (0,2,0), facing down] → [copper_transport_pipe at (0,1,0)] → [chest at (1,1,0)]
     */
    public static void testHopperCannotInsertIntoTransportPipe(GameTestHelper context) {
        BlockPos hopperPos = new BlockPos(0, 2, 0);
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos chestPos = new BlockPos(1, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(hopperPos, Blocks.HOPPER); // default facing is DOWN, into the pipe

        HopperBlockEntity hopper = (HopperBlockEntity) context.getBlockEntity(hopperPos);
        if (hopper == null) {
            context.fail("Hopper should have a block entity");
            return;
        }
        hopper.setItem(0, new ItemStack(Items.DIAMOND));

        // A hopper retries every 8 ticks; 40 gives it several attempts.
        context.runAfterDelay(40, () -> {
            context.assertContainerContains(hopperPos, Items.DIAMOND);
            context.assertContainerEmpty(chestPos);

            PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
            if (pipe != null && !pipe.getTravelingItems().isEmpty()) {
                context.fail("Pipe accepted a hopper insertion it should have refused, found "
                        + pipe.getTravelingItems().size() + " item(s) in transit");
                return;
            }

            List<ItemEntity> dropped = context.getLevel().getEntitiesOfClass(
                    ItemEntity.class,
                    new AABB(context.absolutePos(pipePos)).inflate(3.0),
                    entity -> entity.getItem().is(Items.DIAMOND));
            if (!dropped.isEmpty()) {
                context.fail("Refused hopper insertion dropped the diamond into the world instead of "
                        + "leaving it in the hopper, found " + dropped.size() + " item entit(ies)");
                return;
            }

            context.succeed();
        });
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
    public static void testEnchantedTravelingItemSerialization(GameTestHelper context) {
        ServerLevel level = context.getLevel();

        // Enchantments are data-driven and require a live registry — not available in unit tests.
        HolderLookup.RegistryLookup<Enchantment> enchLookup =
                level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        Holder<Enchantment> sharpness = enchLookup.getOrThrow(Enchantments.SHARPNESS);
        ItemStack enchantedSword = new ItemStack(Items.DIAMOND_SWORD);
        enchantedSword.enchant(sharpness, 5);

        TravelingItem original = new TravelingItem(enchantedSword, Direction.EAST, 0.05f);

        // Regression test: before the RegistryOps fix, this threw
        // IllegalStateException: Can't access registry (enchantments require registry-aware ops).
        RegistryOps<Tag> ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        Tag encoded;
        try {
            encoded = TravelingItem.CODEC.encodeStart(ops, original).getOrThrow();
        } catch (Exception e) {
            context.fail("TravelingItem serialization threw with registry-backed enchantment: " + e.getMessage());
            return;
        }

        TravelingItem decoded;
        try {
            decoded = TravelingItem.CODEC.parse(ops, encoded).getOrThrow();
        } catch (Exception e) {
            context.fail("TravelingItem deserialization threw: " + e.getMessage());
            return;
        }

        ItemEnchantments enchants = decoded.getStack().get(DataComponents.ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) {
            context.fail("Enchantments lost after TravelingItem serialize+deserialize");
            return;
        }
        for (Holder<Enchantment> h : enchants.keySet()) {
            if (h.is(Enchantments.SHARPNESS) && enchants.getLevel(h) == 5) {
                context.succeed();
                return;
            }
        }
        context.fail("Sharpness V not intact after TravelingItem serialize+deserialize");
    }

    /**
     * Verifies an item in transit survives its pipe being torn down and rebuilt from saved NBT,
     * and still reaches the chest afterwards.
     *
     * <p>Layout (y=1): [pipe1] → [pipe2] → [pipe3] → [chest]. A slow item is injected into pipe1,
     * then pipe2 — carrying it mid-flight — is saved, replaced with a fresh block entity, and
     * reloaded from that NBT.
     *
     * <p>Reconstruction, not a chunk unload: {@code setBlock(AIR)} fires
     * {@code PipeBlockEntity#preRemoveSideEffects}, which drops the in-transit items as entities and
     * is never called on a real unload. A stray diamond is therefore left on the floor — assert on
     * the chest, never on a world-wide item count. See TESTING.md.
     */
    public static void testTravelingItemSurvivesPipeReconstruction(GameTestHelper context) {
        BlockPos pipe1 = new BlockPos(0, 1, 0);
        BlockPos pipe2 = new BlockPos(1, 1, 0);
        BlockPos pipe3 = new BlockPos(2, 1, 0);
        BlockPos chestPos = new BlockPos(3, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipe3, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(pipe1, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        if (entry == null) {
            context.fail("Entry pipe should have a block entity");
            return;
        }

        // Slow enough (~20 ticks per segment) that the item is still inside pipe2 when it is rebuilt.
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.WEST, 0.05f);
        if (!entry.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Pipe should accept the force-injected diamond");
            return;
        }

        HolderLookup.Provider registries = context.getLevel().registryAccess();
        boolean[] rebuilt = {false};

        context.succeedWhen(() -> {
            if (!rebuilt[0]) {
                PipeBlockEntity middle = (PipeBlockEntity) context.getBlockEntity(pipe2);
                if (middle == null) {
                    throw new GameTestAssertException("Middle pipe should have a block entity");
                }
                if (middle.getTravelingItems().isEmpty()) {
                    throw new GameTestAssertException("Waiting for the diamond to enter the middle pipe");
                }

                CompoundTag saved = middle.saveCustomOnly(registries);
                context.setBlock(pipe2, Blocks.AIR);
                context.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
                // Set before the assertions below: they run inside succeedWhen's retry loop, which
                // swallows the exception and re-runs each tick. Rebuilding again would re-drop items
                // every tick and bury the real failure behind a misleading "waiting" message.
                rebuilt[0] = true;

                PipeBlockEntity rebuiltPipe = (PipeBlockEntity) context.getBlockEntity(pipe2);
                if (rebuiltPipe == null) {
                    throw new GameTestAssertException("Expected a fresh PipeBlockEntity at " + pipe2);
                }
                // A fresh pipe starts empty, so a restored item can only have come from the NBT.
                if (!rebuiltPipe.getTravelingItems().isEmpty()) {
                    throw new GameTestAssertException(
                            "Replaced pipe should start empty before its saved data is loaded");
                }
                rebuiltPipe.loadCustomOnly(saved, registries);
                // If this ever trips, succeedWhen swallows it and the run reports the chest
                // assertion timing out instead; check this message in the log for the real cause.
                if (rebuiltPipe.getTravelingItems().isEmpty()) {
                    throw new GameTestAssertException(
                            "Reconstructed pipe lost the in-transit diamond when loading its saved data");
                }
            }

            context.assertContainerContains(chestPos, Items.DIAMOND);
        });
    }

    /**
     * A Basic Logistics Pipe exposes insertion storage to an external item handler and routes the
     * cargo across the network without a powered junction. The source chest above the input pipe is
     * only there to make that face a connected inventory face; insertion is performed through the
     * pipe's own {@link IItemStorage}, the same abstraction the loader capability adapters expose.
     */
    public static void testExternalStorageRoutesThroughBasicPipeWithoutPower(GameTestHelper context) {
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
    public static void testBasicPipeExternalDirectInsertWithoutSimulation(GameTestHelper context) {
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
    public static void testBasicPipeExternalDirectInsertRejectsMissingOrFullDestination(GameTestHelper context) {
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
    public static void testBasicPipeExternalInsertPartialDestinationRoom(GameTestHelper context) {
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
    public static void testBasicPipeExternalMultipleInputsConserveItems(GameTestHelper context) {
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
    public static void testBasicPipeExternalInsertPartialAndCapacity(GameTestHelper context) {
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
    public static void testBasicPipeExternalStorageTracksConnectionChanges(GameTestHelper context) {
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


    static void forceSinkDirection(PipeBlockEntity pipe, Direction direction) {
        PipeFlowTestSupport.forceSinkDirection(pipe, direction);
    }

    private static SinkModule sinkModule(PipeBlockEntity pipeEntity) {
        if (!(pipeEntity.getBlockState().getBlock() instanceof PipeBlock pipeBlock) || pipeBlock.getPipe() == null) {
            return null;
        }
        return pipeBlock.getPipe().getModule(SinkModule.class, pipeEntity);
    }
}

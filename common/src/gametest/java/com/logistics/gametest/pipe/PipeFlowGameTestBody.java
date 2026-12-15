package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.energy.EnergyComponent;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.modules.MergerModule;
import com.logistics.pipe.runtime.PipeRuntime;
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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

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
     * Items now move at the pipe type's fixed speed; the constructor value is only initial serialized compatibility state.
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
        // Constructor speed is compatibility state only; copper pipes impose their fixed speed on the first tick.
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

        // Fixed-speed copper pipes impose their configured speed regardless of this initial compatibility value.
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

        // Inject a diamond; it should reach the void pipe at copper's fixed speed and be deleted.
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

        // Slow enough at copper's fixed speed that the item is still inside pipe2 when it is rebuilt.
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
     * Verifies powered gold pipes cross one segment per tick without cascading through several
     * pipes in a single block-entity tick. Without the same-tick handoff guard, a chain whose
     * block entities tick west-to-east can deliver this in one tick.
     *
     * <p>Layout (y=1): [powered gold] → [powered gold] → [powered gold] → [chest]
     */
    public static void testPoweredGoldPipeDoesNotCascadeInOneTick(GameTestHelper context) {
        BlockPos pipe1 = new BlockPos(0, 1, 0);
        BlockPos pipe2 = new BlockPos(1, 1, 0);
        BlockPos pipe3 = new BlockPos(2, 1, 0);
        BlockPos chestPos = new BlockPos(3, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipe3, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe2, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe1, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe1.south(), Blocks.REDSTONE_BLOCK);
        context.setBlock(pipe2.south(), Blocks.REDSTONE_BLOCK);
        context.setBlock(pipe3.south(), Blocks.REDSTONE_BLOCK);

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        if (entry == null) {
            context.fail("Gold pipe should have a block entity");
            return;
        }
        if (!entry.isPowered()) {
            context.fail("Gold pipe test setup should be redstone-powered");
            return;
        }
        if (!entry.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND), Direction.WEST, 1.0f), Direction.WEST)) {
            context.fail("Gold pipe should accept the force-injected diamond");
            return;
        }

        context.runAfterDelay(2, () -> context.assertContainerEmpty(chestPos));
        context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.DIAMOND));
    }

    /**
     * Conservation check for heterogeneous cargo at 1.0 block/tick: four parallel full stacks,
     * a partial stack, and two otherwise-identical swords distinguished only by enchantment components.
     * Every input item must arrive exactly once in the destination chest.
     */
    public static void testHighSpeedMixedCargoConservation(GameTestHelper context) {
        BlockPos pipe1 = new BlockPos(0, 1, 0);
        BlockPos pipe2 = new BlockPos(1, 1, 0);
        BlockPos chestPos = new BlockPos(2, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipe2, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe1, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe1.south(), Blocks.REDSTONE_BLOCK);
        context.setBlock(pipe2.south(), Blocks.REDSTONE_BLOCK);

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        if (entry == null) {
            context.fail("Gold pipe should have a block entity");
            return;
        }
        if (!entry.isPowered()) {
            context.fail("Gold pipe test setup should be redstone-powered");
            return;
        }

        HolderLookup.RegistryLookup<Enchantment> enchLookup =
                context.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        ItemStack enchantedSword = new ItemStack(Items.DIAMOND_SWORD);
        enchantedSword.enchant(enchLookup.getOrThrow(Enchantments.SHARPNESS), 5);

        List<TravelingItem> cargo = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            cargo.add(new TravelingItem(new ItemStack(Items.DIAMOND, 64), Direction.WEST, 1.0f));
        }
        cargo.add(new TravelingItem(new ItemStack(Items.EMERALD, 32), Direction.WEST, 1.0f));
        cargo.add(new TravelingItem(enchantedSword, Direction.WEST, 1.0f));
        cargo.add(new TravelingItem(new ItemStack(Items.DIAMOND_SWORD), Direction.WEST, 1.0f));
        for (TravelingItem item : cargo) {
            if (!entry.forceAddItem(item, Direction.WEST)) {
                context.fail("Gold pipe should accept test cargo");
                return;
            }
        }

        context.succeedWhen(() -> {
            assertChestCount(context, chestPos, Items.DIAMOND, 256);
            assertChestCount(context, chestPos, Items.EMERALD, 32);
            assertSwordVariantCount(context, chestPos, true, 1);
            assertSwordVariantCount(context, chestPos, false, 1);
        });
    }

    /**
     * Verifies fixed-speed transitions across pipe types: a powered gold pipe hands into an
     * ordinary copper pipe, which must still be holding the item after four ticks, and the item
     * later re-accelerates in the downstream powered gold pipe and reaches the chest.
     */
    public static void testFastSlowFastPipeTransition(GameTestHelper context) {
        BlockPos gold1 = new BlockPos(0, 1, 0);
        BlockPos copper = new BlockPos(1, 1, 0);
        BlockPos gold2 = new BlockPos(2, 1, 0);
        BlockPos chestPos = new BlockPos(3, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(gold2, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(copper, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(gold1, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(gold1.south(), Blocks.REDSTONE_BLOCK);
        context.setBlock(gold2.south(), Blocks.REDSTONE_BLOCK);

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(gold1);
        PipeBlockEntity slowPipe = (PipeBlockEntity) context.getBlockEntity(copper);
        PipeBlockEntity exitPipe = (PipeBlockEntity) context.getBlockEntity(gold2);
        if (entry == null || slowPipe == null || exitPipe == null) {
            context.fail("Transport pipes should have block entities");
            return;
        }
        if (!entry.isPowered() || !exitPipe.isPowered()) {
            context.fail("Gold pipe test setup should be redstone-powered");
            return;
        }
        if (!entry.forceAddItem(new TravelingItem(new ItemStack(Items.EMERALD), Direction.WEST, 1.0f), Direction.WEST)) {
            context.fail("Gold pipe should accept the force-injected emerald");
            return;
        }

        context.runAfterDelay(4, () -> {
            if (slowPipe.getTravelingItems().isEmpty()) {
                context.fail("Item should have slowed down inside the copper pipe instead of crossing it at gold speed; gold1="
                        + describeItems(entry) + ", copper=" + describeItems(slowPipe) + ", gold2=" + describeItems(exitPipe)
                        + ", copperWest=" + slowPipe.getCachedConnectionType(Direction.WEST)
                        + ", copperEast=" + slowPipe.getCachedConnectionType(Direction.EAST));
            }
        });
        context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.EMERALD));
    }

    /**
     * Conservation under sustained 1.0 b/t throughput: sixteen full stacks are injected on
     * consecutive ticks (1,024 individual items), and exactly 1,024 must arrive in the chest.
     */
    public static void testHighSpeedSustainedThroughputConservation(GameTestHelper context) {
        BlockPos pipe1 = new BlockPos(0, 1, 0);
        BlockPos pipe2 = new BlockPos(1, 1, 0);
        BlockPos chestPos = new BlockPos(2, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipe2, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe1, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(pipe1.south(), Blocks.REDSTONE_BLOCK);
        context.setBlock(pipe2.south(), Blocks.REDSTONE_BLOCK);

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        if (entry == null) {
            context.fail("Gold pipe should have a block entity");
            return;
        }
        if (!entry.isPowered()) {
            context.fail("Gold pipe test setup should be redstone-powered");
            return;
        }

        AtomicInteger injectedStacks = new AtomicInteger();
        context.onEachTick(() -> {
            if (injectedStacks.get() >= 16) {
                return;
            }
            TravelingItem stack = new TravelingItem(new ItemStack(Items.DIAMOND, 64), Direction.WEST, 1.0f);
            if (!entry.forceAddItem(stack, Direction.WEST)) {
                context.fail("Powered gold pipe should accept sustained-throughput cargo");
                return;
            }
            injectedStacks.incrementAndGet();
        });

        context.succeedWhen(() -> assertChestCount(context, chestPos, Items.DIAMOND, 1024));
    }


    /**
     * Strict one-pipe-per-tick check for a straight powered-gold lane. The first observed
     * handoff defines tick zero; pipe2 must own the item that tick, pipe3 exactly the next
     * tick, and the chest exactly one tick later, with no overlap or cascade.
     */
    public static void testStrictGoldLaneEastReversePlacement(GameTestHelper context) {
        runStrictGoldLane(context, Direction.EAST, false);
    }

    /** Same strict timing in the opposite horizontal direction, with forward placement order. */
    public static void testStrictGoldLaneWestForwardPlacement(GameTestHelper context) {
        runStrictGoldLane(context, Direction.WEST, true);
    }

    /** Same strict timing northward; guards against axis-specific tick-order assumptions. */
    public static void testStrictGoldLaneNorthReversePlacement(GameTestHelper context) {
        runStrictGoldLane(context, Direction.NORTH, false);
    }

    /** Same strict timing southward, with forward placement order. */
    public static void testStrictGoldLaneSouthForwardPlacement(GameTestHelper context) {
        runStrictGoldLane(context, Direction.SOUTH, true);
    }

    private static void runStrictGoldLane(GameTestHelper context, Direction travel, boolean placeForward) {
        boolean positive = travel.getAxisDirection() == Direction.AxisDirection.POSITIVE;
        int start = positive ? 1 : 4;
        int step = positive ? 1 : -1;
        BlockPos pipe1 = lanePos(travel, start);
        BlockPos pipe2 = lanePos(travel, start + step);
        BlockPos pipe3 = lanePos(travel, start + 2 * step);
        BlockPos chestPos = lanePos(travel, start + 3 * step);

        context.setBlock(chestPos, Blocks.CHEST);
        BlockPos[] placementOrder = placeForward
                ? new BlockPos[] {pipe1, pipe2, pipe3}
                : new BlockPos[] {pipe3, pipe2, pipe1};
        for (BlockPos pos : placementOrder) {
            context.setBlock(pos, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        }
        for (BlockPos pos : new BlockPos[] {pipe1, pipe2, pipe3}) {
            context.setBlock(pos.below(), Blocks.REDSTONE_BLOCK);
        }

        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        PipeBlockEntity middle = (PipeBlockEntity) context.getBlockEntity(pipe2);
        PipeBlockEntity exit = (PipeBlockEntity) context.getBlockEntity(pipe3);
        if (entry == null || middle == null || exit == null) {
            context.fail("Strict gold lane pipes should have block entities");
            return;
        }
        if (!entry.isPowered() || !middle.isPowered() || !exit.isPowered()) {
            context.fail("Strict gold lane setup should power every pipe");
            return;
        }
        if (!entry.forceAddItem(
                new TravelingItem(new ItemStack(Items.DIAMOND), travel.getOpposite(), 1.0f), travel.getOpposite())) {
            context.fail("Strict gold lane should accept the diamond");
            return;
        }

        long[] handoffTick = {-1L};
        boolean[] complete = {false};
        String[] failure = {null};
        context.onEachTick(() -> {
            if (complete[0] || failure[0] != null) {
                return;
            }
            long now = context.getLevel().getGameTime();
            if (handoffTick[0] < 0) {
                if (entry.getTravelingItems().isEmpty() && !middle.getTravelingItems().isEmpty()) {
                    handoffTick[0] = now;
                } else {
                    return;
                }
            }
            long phase = now - handoffTick[0];
            if (phase == 0) {
                failure[0] = assertOnlyOwner(context, chestPos, entry, middle, exit, 1, "handoff tick");
            } else if (phase == 1) {
                failure[0] = assertOnlyOwner(context, chestPos, entry, middle, exit, 2, "next tick");
            } else if (phase == 2) {
                failure[0] = assertOnlyOwner(context, chestPos, entry, middle, exit, 3, "arrival tick");
                complete[0] = failure[0] == null;
            } else if (phase > 2) {
                failure[0] = "Diamond did not reach the chest exactly one tick after pipe3 ownership";
            }
        });

        context.runAfterDelay(10, () -> {
            if (failure[0] != null) {
                context.fail(failure[0]);
                return;
            }
            if (!complete[0]) {
                context.fail("Strict gold lane never completed the expected handoff sequence");
                return;
            }
            context.succeed();
        });
    }

    private static BlockPos lanePos(Direction travel, int coordinate) {
        return travel.getAxis() == Direction.Axis.X
                ? new BlockPos(coordinate, 2, 1)
                : new BlockPos(1, 2, coordinate);
    }

    /**
     * owner 1/2 = pipe2/pipe3, owner 3 = destination chest. Returns null on exact ownership.
     */
    private static String assertOnlyOwner(
            GameTestHelper context,
            BlockPos chestPos,
            PipeBlockEntity pipe1,
            PipeBlockEntity pipe2,
            PipeBlockEntity pipe3,
            int owner,
            String label) {
        boolean p1 = !pipe1.getTravelingItems().isEmpty();
        boolean p2 = !pipe2.getTravelingItems().isEmpty();
        boolean p3 = !pipe3.getTravelingItems().isEmpty();
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        boolean inChest = chest != null && chest.hasAnyMatching(stack -> stack.is(Items.DIAMOND));
        boolean correct = switch (owner) {
            case 1 -> !p1 && p2 && !p3 && !inChest;
            case 2 -> !p1 && !p2 && p3 && !inChest;
            default -> !p1 && !p2 && !p3 && inChest;
        };
        if (!correct) {
            return "Wrong owner at " + label + ": pipe1=" + p1 + ", pipe2=" + p2 + ", pipe3=" + p3
                    + ", chest=" + inChest;
        }
        return null;
    }


    /**
     * Million-item conservation stress: sixteen independent powered-gold lanes each receive one
     * full stack per tick until 15,632 TravelingItem objects / 1,000,448 individual diamonds have
     * been accepted. Delivered items are counted every tick and then removed by the test harness so
     * the small structure does not fill; those harness removals are part of the delivered total.
     */
    public static void testMillionItemHighThroughputConservation(GameTestHelper context) {
        final int lanes = 16;
        final int targetStacks = 15_632; // 15,632 * 64 = 1,000,448 individual items
        PipeBlockEntity[] entries = new PipeBlockEntity[lanes];
        PipeBlockEntity[] exits = new PipeBlockEntity[lanes];
        BlockPos[] chestPositions = new BlockPos[lanes];
        int lane = 0;
        for (int y = 1; y <= 7; y += 2) {
            for (int z = 1; z <= 7; z += 2) {
                BlockPos pipe1 = new BlockPos(1, y, z);
                BlockPos pipe2 = new BlockPos(2, y, z);
                BlockPos chestPos = new BlockPos(3, y, z);
                context.setBlock(chestPos, Blocks.CHEST);
                context.setBlock(pipe2, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
                context.setBlock(pipe1, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
                context.setBlock(pipe1.below(), Blocks.REDSTONE_BLOCK);
                context.setBlock(pipe2.below(), Blocks.REDSTONE_BLOCK);
                entries[lane] = (PipeBlockEntity) context.getBlockEntity(pipe1);
                exits[lane] = (PipeBlockEntity) context.getBlockEntity(pipe2);
                chestPositions[lane] = chestPos;
                lane++;
            }
        }
        for (int i = 0; i < lanes; i++) {
            if (entries[i] == null || exits[i] == null || !entries[i].isPowered() || !exits[i].isPowered()) {
                context.fail("Million-item stress lane setup failed at lane " + i);
                return;
            }
        }

        AtomicInteger acceptedStacks = new AtomicInteger();
        long[] deliveredItems = {0L};
        context.onEachTick(() -> {
            for (int i = 0; i < lanes; i++) {
                ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPositions[i]);
                if (chest != null) {
                    for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                        ItemStack stack = chest.getItem(slot);
                        if (stack.is(Items.DIAMOND)) {
                            deliveredItems[0] += stack.getCount();
                            chest.setItem(slot, ItemStack.EMPTY);
                        }
                    }
                }
            }
            if (acceptedStacks.get() >= targetStacks) {
                return;
            }
            for (PipeBlockEntity entry : entries) {
                if (acceptedStacks.get() >= targetStacks) {
                    break;
                }
                TravelingItem stack = new TravelingItem(new ItemStack(Items.DIAMOND, 64), Direction.WEST, 1.0f);
                // Capacity-refused offers were never inserted, so not counting them preserves exact input accounting.
                if (entry.forceAddItem(stack, Direction.WEST)) {
                    acceptedStacks.incrementAndGet();
                }
            }
        });

        // At full throughput injection finishes around tick 977. The remainder gives rejected-input
        // retries, draining, and several post-completion verification ticks without hiding failure.
        context.runAfterDelay(1_250, () -> {
            long inputItems = (long) acceptedStacks.get() * 64L;
            long inTransitItems = 0L;
            int travelingObjects = 0;
            for (int i = 0; i < lanes; i++) {
                for (PipeBlockEntity pipe : new PipeBlockEntity[] {entries[i], exits[i]}) {
                    travelingObjects += pipe.getTravelingItems().size();
                    for (TravelingItem item : pipe.getTravelingItems()) {
                        inTransitItems += item.getStack().getCount();
                    }
                }
            }
            BlockPos absMin = context.absolutePos(new BlockPos(0, 0, 0));
            BlockPos absMax = context.absolutePos(new BlockPos(7, 7, 7));
            AABB bounds = new AABB(absMin.getX(), absMin.getY(), absMin.getZ(),
                    absMax.getX() + 1.0, absMax.getY() + 1.0, absMax.getZ() + 1.0).inflate(1.0);
            long droppedItems = context.getLevel().getEntitiesOfClass(ItemEntity.class, bounds,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            long conserved = deliveredItems[0] + inTransitItems + droppedItems;
            if (acceptedStacks.get() != targetStacks) {
                context.fail("Stress accepted only " + acceptedStacks.get() + "/" + targetStacks + " stacks");
                return;
            }
            if (conserved != inputItems) {
                context.fail("Million-item conservation mismatch: inputItems=" + inputItems
                        + ", inputObjects=" + targetStacks + ", delivered=" + deliveredItems[0]
                        + ", inTransitItems=" + inTransitItems + ", travelingObjects=" + travelingObjects
                        + ", droppedItems=" + droppedItems + ", accounted=" + conserved);
                return;
            }
            if (inTransitItems != 0 || travelingObjects != 0 || droppedItems != 0) {
                context.fail("Transport drained without loss but left unexpected residue: inTransitItems="
                        + inTransitItems + ", travelingObjects=" + travelingObjects + ", droppedItems=" + droppedItems);
                return;
            }
            context.succeed();
        });
    }

    /** Redstone withdrawn mid-transit must slow the item immediately without losing it. */
    public static void testRedstonePowerRemovedMidTransit(GameTestHelper context) {
        BlockPos gold1 = new BlockPos(1, 2, 1);
        BlockPos gold2 = new BlockPos(2, 2, 1);
        BlockPos chestPos = new BlockPos(3, 2, 1);
        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(gold2, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(gold1, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE);
        context.setBlock(gold1.below(), Blocks.REDSTONE_BLOCK);
        context.setBlock(gold2.below(), Blocks.REDSTONE_BLOCK);
        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(gold1);
        PipeBlockEntity exit = (PipeBlockEntity) context.getBlockEntity(gold2);
        if (entry == null || exit == null || !entry.isPowered() || !exit.isPowered()) {
            context.fail("RS-switch lane setup failed");
            return;
        }
        if (!entry.forceAddItem(new TravelingItem(new ItemStack(Items.EMERALD), Direction.WEST, 1.0f), Direction.WEST)) {
            context.fail("RS-switch lane should accept emerald");
            return;
        }
        context.runAfterDelay(2, () -> context.setBlock(gold2.below(), Blocks.AIR));
        context.runAfterDelay(3, () -> {
            if (!exit.isPowered()) {
                return;
            }
            context.fail("Redstone block removal should unpower the downstream gold pipe");
        });
        context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.EMERALD));
    }

    /** A full destination chest creates backpressure/returned residue but must not delete cargo. */
    public static void testFullDestinationConservesBlockedCargo(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(1, 2, 1);
        BlockPos chestPos = new BlockPos(2, 2, 1);
        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        if (!pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND, 7), Direction.WEST, 0.2f), Direction.WEST)) {
            context.fail("Full-chest lane should accept diamond cargo");
            return;
        }
        context.runAfterDelay(40, () -> {
            int inPipe = pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
            int inChest = 0;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                ItemStack stack = chest.getItem(slot);
                if (stack.is(Items.DIAMOND)) inChest += stack.getCount();
            }
            AABB around = new AABB(context.absolutePos(pipePos)).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (inPipe + inChest + dropped != 7) {
                context.fail("Blocked cargo conservation mismatch: inPipe=" + inPipe + ", inChest=" + inChest
                        + ", dropped=" + dropped);
                return;
            }
            context.succeed();
        });
    }


    /** Breaking a pipe mid-transit drops its cargo as world entities; those drops are accounted, not loss. */
    public static void testBrokenPipeDropsAndConservesInTransitCargo(GameTestHelper context) {
        BlockPos pipe1 = new BlockPos(1, 2, 1);
        BlockPos pipe2 = new BlockPos(2, 2, 1);
        BlockPos chestPos = new BlockPos(3, 2, 1);
        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(pipe1, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity entry = (PipeBlockEntity) context.getBlockEntity(pipe1);
        if (!entry.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND, 5), Direction.WEST, 0.2f), Direction.WEST)) {
            context.fail("Broken-pipe lane should accept cargo");
            return;
        }
        boolean[] broken = {false};
        context.onEachTick(() -> {
            if (broken[0]) {
                return;
            }
            PipeBlockEntity middle = (PipeBlockEntity) context.getBlockEntity(pipe2);
            if (middle != null && !middle.getTravelingItems().isEmpty()) {
                context.setBlock(pipe2, Blocks.AIR);
                broken[0] = true;
            }
        });
        context.runAfterDelay(35, () -> {
            if (!broken[0]) {
                context.fail("Cargo never entered the pipe selected for destruction");
                return;
            }
            int inPipe = entry.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
            int inChest = 0;
            ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                ItemStack stack = chest.getItem(slot);
                if (stack.is(Items.DIAMOND)) inChest += stack.getCount();
            }
            AABB around = new AABB(context.absolutePos(pipe2)).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (dropped != 5 || inPipe + inChest + dropped != 5) {
                context.fail("Broken-pipe conservation mismatch: inPipe=" + inPipe + ", inChest=" + inChest
                        + ", dropped=" + dropped + " (expected all 5 as intentional drops)");
                return;
            }
            context.succeed();
        });
    }

    /** A nearly full destination accepts only the available remainder; every blocked item remains accounted. */
    public static void testPartialDestinationInsertionConservesRemainder(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(1, 2, 1);
        BlockPos chestPos = new BlockPos(2, 2, 1);
        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        chest.setItem(0, new ItemStack(Items.DIAMOND, 63));
        for (int slot = 1; slot < chest.getContainerSize(); slot++) {
            chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        if (!pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND, 64), Direction.WEST, 0.2f), Direction.WEST)) {
            context.fail("Partial-insertion lane should accept cargo");
            return;
        }
        context.runAfterDelay(40, () -> {
            int inPipe = pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
            int diamondsInChest = 0;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                ItemStack stack = chest.getItem(slot);
                if (stack.is(Items.DIAMOND)) diamondsInChest += stack.getCount();
            }
            int deliveredDelta = diamondsInChest - 63;
            AABB around = new AABB(context.absolutePos(pipePos)).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (deliveredDelta != 1 || inPipe + deliveredDelta + dropped != 64) {
                context.fail("Partial insertion conservation mismatch: deliveredDelta=" + deliveredDelta
                        + ", inPipe=" + inPipe + ", dropped=" + dropped
                        + " (expected exactly 1 delivered and 63 accounted)");
                return;
            }
            context.succeed();
        });
    }


    /**
     * Real chunk unload/reload conservation: cargo is frozen by removing the lane's forced-chunk
     * tickets, the test waits until the chunks stop entity-ticking, then reloads them and requires
     * the same five diamonds to complete with no drops or residue.
     */
    public static void testInTransitCargoSurvivesRealChunkUnloadReload(GameTestHelper context) {
        ServerLevel level = context.getLevel();
        BlockPos origin = context.absolutePos(new BlockPos(0, 0, 0)).offset(128, 2, 128);
        BlockPos pipe1 = origin;
        BlockPos pipe2 = origin.east();
        BlockPos pipe3 = origin.east(2);
        BlockPos chestPos = origin.east(3);
        List<Long> chunks = new ArrayList<>();
        for (int x = 0; x <= 3; x++) {
            BlockPos pos = origin.east(x);
            long key = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
            if (!chunks.contains(key)) chunks.add(key);
        }

        String[] phase = {"force"};
        int[] phaseTicks = {0};
        boolean[] unloadObserved = {false};
        boolean[] complete = {false};
        int[] inputObjects = {0};
        context.onEachTick(() -> {
            if (complete[0]) return;
            boolean ticking = chunks.stream().allMatch(key ->
                    level.isPositionEntityTicking(new BlockPos(ChunkPos.getX(key) * 16 + 8, 2, ChunkPos.getZ(key) * 16 + 8)));
            switch (phase[0]) {
                case "force" -> {
                    for (long key : chunks) level.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), true);
                    if (ticking) {
                        level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
                        level.setBlock(pipe3, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
                        level.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
                        level.setBlock(pipe1, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
                        PipeBlockEntity entry = (PipeBlockEntity) level.getBlockEntity(pipe1);
                        if (entry == null || !entry.forceAddItem(
                                new TravelingItem(new ItemStack(Items.DIAMOND, 5), Direction.WEST, 0.2f), Direction.WEST)) {
                            context.fail("Chunk-reload lane should accept cargo");
                            return;
                        }
                        inputObjects[0] = 1;
                        phase[0] = "waitMiddle";
                    }
                }
                case "waitMiddle" -> {
                    PipeBlockEntity middle = (PipeBlockEntity) level.getBlockEntity(pipe2);
                    if (middle != null && !middle.getTravelingItems().isEmpty()) {
                        for (long key : chunks) level.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), false);
                        phase[0] = "waitUnload";
                        phaseTicks[0] = 0;
                    }
                }
                case "waitUnload" -> {
                    phaseTicks[0]++;
                    if (!ticking) {
                        unloadObserved[0] = true;
                        phase[0] = "unloadedSettle";
                        phaseTicks[0] = 0;
                    }
                }
                case "unloadedSettle" -> {
                    if (++phaseTicks[0] >= 10) {
                        for (long key : chunks) level.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), true);
                        phase[0] = "waitReload";
                    }
                }
                case "waitReload" -> {
                    if (ticking) {
                        phase[0] = "drain";
                        phaseTicks[0] = 0;
                    }
                }
                case "drain" -> {
                    phaseTicks[0]++;
                    ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
                    int delivered = 0;
                    if (chest != null) {
                        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                            ItemStack stack = chest.getItem(slot);
                            if (stack.is(Items.DIAMOND)) delivered += stack.getCount();
                        }
                    }
                    if (delivered == 5) {
                        int inTransitItems = 0;
                        int objects = 0;
                        for (BlockPos pos : new BlockPos[] {pipe1, pipe2, pipe3}) {
                            PipeBlockEntity pipe = (PipeBlockEntity) level.getBlockEntity(pos);
                            if (pipe != null) {
                                objects += pipe.getTravelingItems().size();
                                for (TravelingItem item : pipe.getTravelingItems()) {
                                    inTransitItems += item.getStack().getCount();
                                }
                            }
                        }
                        if (inTransitItems == 0 && objects == 0) {
                            complete[0] = true;
                        } else {
                            context.fail("Chunk reload delivered cargo but left residue: items="
                                    + inTransitItems + ", objects=" + objects);
                            return;
                        }
                    }
                }
            }
        });

        context.runAfterDelay(240, () -> {
            for (long key : chunks) level.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), false);
            if (!unloadObserved[0]) {
                context.fail("Lane chunks never stopped entity-ticking after tickets were removed; phase=" + phase[0]);
                return;
            }
            if (!complete[0]) {
                context.fail("Chunk unload/reload cargo did not complete conserved delivery; phase=" + phase[0]
                        + ", inputItems=5, inputObjects=" + inputObjects[0]);
                return;
            }
            context.succeed();
        });
    }

    /**
     * Cargo already ordered to a dead-end pipe terminates there instead of reversing back into the
     * network. The leaf has no inventory arm, so the delivered packet is intentionally dropped there.
     */
    public static void testDeadEndDestinationDropsOrderedCargo(GameTestHelper context) {
        BlockPos junctionPos = new BlockPos(1, 1, 0);
        BlockPos leafPos = new BlockPos(2, 1, 0);

        context.setBlock(junctionPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(leafPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity leaf = (PipeBlockEntity) context.getBlockEntity(leafPos);
        TravelingItem diamond = new TravelingItem(
                new ItemStack(Items.DIAMOND), Direction.EAST, 0.2f, context.absolutePos(leafPos));
        if (!leaf.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Leaf pipe should accept destination-bound cargo");
            return;
        }

        context.runAfterDelay(25, () -> {
            if (!leaf.getTravelingItems().isEmpty()) {
                context.fail("Destination-bound cargo reversed instead of terminating at the leaf: "
                        + describeItems(leaf));
                return;
            }
            AABB around = new AABB(context.absolutePos(leafPos)).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (dropped != 1) {
                context.fail("Expected the dead-end destination to drop one diamond, got " + dropped);
                return;
            }
            context.succeed();
        });
    }

    /**
     * A merger must not reverse its one-way output rule for dead-end cargo. When that ingress is
     * impossible the packet drops once instead of being reinserted into the same dead end forever.
     */
    public static void testMergerOutputDeadEndDropsRejectedUTurn(GameTestHelper context) {
        BlockPos entryPos = new BlockPos(0, 1, 1);
        BlockPos mergerPos = new BlockPos(1, 1, 1);
        BlockPos leafPos = new BlockPos(2, 1, 1);

        context.setBlock(entryPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(mergerPos, LogisticsPipe.BLOCK.ITEM_MERGER_PIPE);
        context.setBlock(leafPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity mergerEntity = (PipeBlockEntity) context.getBlockEntity(mergerPos);
        PipeBlock mergerBlock = (PipeBlock) context.getBlockState(mergerPos).getBlock();
        MergerModule mergerModule = mergerBlock.getPipe().getModule(MergerModule.class, mergerEntity);
        PipeContext ctx = new PipeContext(
                context.getLevel(), context.absolutePos(mergerPos), context.getBlockState(mergerPos), mergerEntity);
        ctx.saveString(mergerModule, MergerModule.OUTPUT_DIRECTION, String.valueOf(Direction.EAST.get3DDataValue()));

        PipeBlockEntity leaf = (PipeBlockEntity) context.getBlockEntity(leafPos);
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.2f);
        if (!leaf.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Merger-output leaf should accept the injected diamond");
            return;
        }

        context.runAfterDelay(35, () -> {
            if (!leaf.getTravelingItems().isEmpty()) {
                context.fail("Rejected U-turn cargo is still cycling in the dead end: " + describeItems(leaf));
                return;
            }
            AABB around = new AABB(context.absolutePos(leafPos)).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (dropped != 1) {
                context.fail("Expected one rejected diamond drop at the dead end, got " + dropped);
                return;
            }
            context.succeed();
        });
    }

    /**
     * When a merger rejects cargo arriving through its output face, an upstream junction returns
     * it through the arm it came from so alternate storage can still receive it.
     *
     * <p>Layout: [chest] ← [input] ← [junction] → [merger output WEST]. The junction initially has
     * only the merger as a forward exit, while the input arm becomes available after the reversal.
     */
    public static void testMergerOutputRejectionReroutesAtJunction(GameTestHelper context) {
        BlockPos chestPos = new BlockPos(0, 1, 2);
        BlockPos inputPos = new BlockPos(1, 1, 2);
        BlockPos junctionPos = new BlockPos(2, 1, 2);
        BlockPos mergerPos = new BlockPos(3, 1, 2);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(inputPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(junctionPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(mergerPos, LogisticsPipe.BLOCK.ITEM_MERGER_PIPE);

        PipeBlockEntity mergerEntity = (PipeBlockEntity) context.getBlockEntity(mergerPos);
        PipeBlock mergerBlock = (PipeBlock) context.getBlockState(mergerPos).getBlock();
        MergerModule mergerModule = mergerBlock.getPipe().getModule(MergerModule.class, mergerEntity);
        PipeContext ctx = new PipeContext(
                context.getLevel(), context.absolutePos(mergerPos), context.getBlockState(mergerPos), mergerEntity);
        ctx.saveString(mergerModule, MergerModule.OUTPUT_DIRECTION, String.valueOf(Direction.WEST.get3DDataValue()));

        PipeBlockEntity junction = (PipeBlockEntity) context.getBlockEntity(junctionPos);
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.2f);
        if (!junction.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Junction should accept cargo aimed at the merger output");
            return;
        }

        context.runAfterDelay(40, () -> {
            context.assertContainerContains(chestPos, Items.DIAMOND);
            context.succeed();
        });
    }

    /**
     * The same one-way rejection remains terminal when the dead end is more than one pipe long:
     * the cargo drops once instead of shuttling between the branch pipes forever.
     */
    public static void testMergerOutputDeadEndBranchDoesNotShuttle(GameTestHelper context) {
        BlockPos mergerPos = new BlockPos(0, 1, 3);
        BlockPos branchPos = new BlockPos(1, 1, 3);
        BlockPos leafPos = new BlockPos(2, 1, 3);

        context.setBlock(mergerPos, LogisticsPipe.BLOCK.ITEM_MERGER_PIPE);
        context.setBlock(branchPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(leafPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity mergerEntity = (PipeBlockEntity) context.getBlockEntity(mergerPos);
        PipeBlock mergerBlock = (PipeBlock) context.getBlockState(mergerPos).getBlock();
        MergerModule mergerModule = mergerBlock.getPipe().getModule(MergerModule.class, mergerEntity);
        PipeContext ctx = new PipeContext(
                context.getLevel(), context.absolutePos(mergerPos), context.getBlockState(mergerPos), mergerEntity);
        ctx.saveString(mergerModule, MergerModule.OUTPUT_DIRECTION, String.valueOf(Direction.EAST.get3DDataValue()));

        PipeBlockEntity leaf = (PipeBlockEntity) context.getBlockEntity(leafPos);
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.2f);
        if (!leaf.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Two-pipe dead end should accept the injected diamond");
            return;
        }

        context.runAfterDelay(35, () -> {
            PipeBlockEntity branch = (PipeBlockEntity) context.getBlockEntity(branchPos);
            if (!leaf.getTravelingItems().isEmpty() || !branch.getTravelingItems().isEmpty()) {
                context.fail("Rejected cargo is shuttling in the dead-end branch: leaf="
                        + describeItems(leaf) + ", branch=" + describeItems(branch));
                return;
            }
            AABB around = new AABB(context.absolutePos(branchPos)).inflate(3.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (dropped != 1) {
                context.fail("Expected one rejected diamond drop in the dead-end branch, got " + dropped);
                return;
            }
            context.succeed();
        });
    }

    /** A void pipe is a valid terminal for cargo reversing out of a dead end. */
    public static void testDeadEndReverseCanTerminateInVoidPipe(GameTestHelper context) {
        BlockPos voidPos = new BlockPos(0, 1, 4);
        BlockPos junctionPos = new BlockPos(1, 1, 4);
        BlockPos leafPos = new BlockPos(2, 1, 4);

        context.setBlock(voidPos, LogisticsPipe.BLOCK.ITEM_VOID_PIPE);
        context.setBlock(junctionPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(leafPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity leaf = (PipeBlockEntity) context.getBlockEntity(leafPos);
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.2f);
        if (!leaf.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Void-terminal dead end should accept the injected diamond");
            return;
        }

        context.runAfterDelay(35, () -> {
            PipeBlockEntity junction = (PipeBlockEntity) context.getBlockEntity(junctionPos);
            PipeBlockEntity voidPipe = (PipeBlockEntity) context.getBlockEntity(voidPos);
            if (!leaf.getTravelingItems().isEmpty()
                    || !junction.getTravelingItems().isEmpty()
                    || !voidPipe.getTravelingItems().isEmpty()) {
                context.fail("Cargo did not terminate in the void pipe: leaf=" + describeItems(leaf)
                        + ", junction=" + describeItems(junction) + ", void=" + describeItems(voidPipe));
                return;
            }
            AABB around = new AABB(context.absolutePos(junctionPos)).inflate(3.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, around,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (dropped != 0) {
                context.fail("Void-terminal cargo should be discarded by the pipe, not dropped; dropped=" + dropped);
                return;
            }
            context.succeed();
        });
    }

    /**
     * Cargo misrouted into a dead-end pipe may reverse out through the only connected arm.
     *
     * <p>Layout (y=1): [chest] ← [junction_pipe] ← [leaf_pipe]. The item is injected into the
     * leaf travelling east, away from the junction. Its only possible exit is back west, so this
     * delivery can succeed only if dead-end routing permits that U-turn instead of dropping it.
     */
    public static void testDeadEndPipeCargoReversesOut(GameTestHelper context) {
        BlockPos chestPos = new BlockPos(0, 1, 0);
        BlockPos junctionPos = new BlockPos(1, 1, 0);
        BlockPos leafPos = new BlockPos(2, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(junctionPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(leafPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);

        PipeBlockEntity leaf = (PipeBlockEntity) context.getBlockEntity(leafPos);
        if (leaf == null) {
            context.fail("Leaf pipe should have a block entity");
            return;
        }

        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.2f);
        if (!leaf.forceAddItem(diamond, Direction.WEST)) {
            context.fail("Leaf pipe should accept the injected diamond");
            return;
        }

        context.runAfterDelay(35, () -> {
            context.assertContainerContains(chestPos, Items.DIAMOND);
            context.succeed();
        });
    }

    private static String describeItems(PipeBlockEntity pipe) {
        StringBuilder out = new StringBuilder("[");
        for (TravelingItem item : pipe.getTravelingItems()) {
            if (out.length() > 1) out.append(',');
            out.append(item.getStack().getItem()).append('x').append(item.getStack().getCount())
                    .append("@").append(item.getProgress()).append("->").append(item.getDirection());
        }
        return out.append(']').toString();
    }

    private static void assertChestCount(GameTestHelper context, BlockPos chestPos, net.minecraft.world.item.Item item, int expected) {
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        int count = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) {
                count += stack.getCount();
            }
        }
        if (count != expected) {
            throw new GameTestAssertException("Expected " + expected + " x " + item + " in destination chest, got " + count);
        }
    }

    private static void assertSwordVariantCount(GameTestHelper context, BlockPos chestPos, boolean enchanted, int expected) {
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        int count = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (!stack.is(Items.DIAMOND_SWORD)) {
                continue;
            }
            ItemEnchantments enchants = stack.get(DataComponents.ENCHANTMENTS);
            boolean hasEnchants = enchants != null && !enchants.isEmpty();
            if (hasEnchants == enchanted) {
                count += stack.getCount();
            }
        }
        if (count != expected) {
            throw new GameTestAssertException("Expected " + expected + (enchanted ? " enchanted" : " unenchanted")
                    + " diamond sword(s) in destination chest, got " + count);
        }
    }

    /** Direct structural mutations of the exposed render list must keep the cached item count exact. */
    public static void travelingItemCountTracksDirectListMutations(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);

        pipe.forceAddItem(new TravelingItem(new ItemStack(Items.DIAMOND, 64), Direction.EAST, 0.16F), Direction.WEST);
        context.assertTrue(pipe.totalTravelingItemCount() == 64, "initial insertion count mismatch");

        pipe.getTravelingItems().add(new TravelingItem(new ItemStack(Items.EMERALD, 32), Direction.EAST, 0.16F));
        context.assertTrue(pipe.totalTravelingItemCount() == 96, "direct add count mismatch");

        pipe.getTravelingItems().getFirst().shrinkStack(14);
        context.assertTrue(pipe.totalTravelingItemCount() == 82, "cargo stack shrink count mismatch");

        pipe.getTravelingItems().set(0, new TravelingItem(new ItemStack(Items.DIAMOND, 10), Direction.EAST, 0.16F));
        context.assertTrue(pipe.totalTravelingItemCount() == 42, "direct replacement count mismatch");

        TravelingItem removed = pipe.getTravelingItems().remove(1);
        context.assertTrue(pipe.totalTravelingItemCount() == 10, "direct removal count mismatch");
        removed.shrinkStack(8);
        context.assertTrue(pipe.totalTravelingItemCount() == 10,
                "removed cargo must no longer mutate the pipe aggregate");

        pipe.getTravelingItems().clear();
        context.assertTrue(pipe.totalTravelingItemCount() == 0, "direct clear count mismatch");
        context.succeed();
    }

    /** NBT loading recalculates the cached aggregate from the authoritative parcel list. */
    public static void travelingItemCountRecalculatesAfterNbtLoad(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
        pipe.getTravelingItems().add(new TravelingItem(new ItemStack(Items.DIAMOND, 16), Direction.EAST, 0.16F));
        pipe.getTravelingItems().add(new TravelingItem(new ItemStack(Items.EMERALD, 32), Direction.EAST, 0.16F));

        CompoundTag saved = pipe.saveWithFullMetadata(context.getLevel().registryAccess());
        pipe.getTravelingItems().clear();
        pipe.loadCustomOnly(saved, context.getLevel().registryAccess());

        context.assertTrue(pipe.totalTravelingItemCount() == 48, "NBT load aggregate mismatch");
        context.assertTrue(pipe.getTravelingItems().size() == 2, "NBT load cargo count mismatch");
        context.succeed();
    }

    /** Partial pipe-to-pipe handoff and congestion reinsertion must keep both cached aggregates exact. */
    public static void travelingItemCountSurvivesPartialHandoffBackpressure(GameTestHelper context) {
        BlockPos sourcePos = new BlockPos(0, 1, 0);
        BlockPos targetPos = new BlockPos(1, 1, 0);
        context.setBlock(sourcePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(targetPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity source = (PipeBlockEntity) context.getBlockEntity(sourcePos);
        PipeBlockEntity target = (PipeBlockEntity) context.getBlockEntity(targetPos);

        for (int i = 0; i < 19; i++) {
            TravelingItem preload = new TravelingItem(new ItemStack(Items.COBBLESTONE, 16), Direction.EAST, 0.16F);
            preload.setProgress(-10.0F);
            target.getTravelingItems().add(preload);
        }
        context.assertTrue(target.totalTravelingItemCount() == 304, "target preload mismatch");
        TravelingItem probe = new TravelingItem(new ItemStack(Items.DIAMOND, 64), Direction.EAST, 0.16F);
        long inserted = target.getItemStorage(Direction.WEST).insertTravelingItem(probe);
        context.assertTrue(inserted == 16, "congested target should accept exactly 16 items, got " + inserted);
        probe.shrinkStack((int) inserted);
        source.forceAddItem(probe, Direction.EAST);

        context.assertTrue(target.totalTravelingItemCount() == 320,
                "target should accept only its remaining 16 items, got " + target.totalTravelingItemCount());
        context.assertTrue(source.totalTravelingItemCount() == 48,
                "source should retain the congested remainder, got " + source.totalTravelingItemCount());
        assertAggregateMatchesList(context, source);
        assertAggregateMatchesList(context, target);

        CompoundTag sourceSaved = source.saveWithFullMetadata(context.getLevel().registryAccess());
        CompoundTag targetSaved = target.saveWithFullMetadata(context.getLevel().registryAccess());
        source.loadCustomOnly(sourceSaved, context.getLevel().registryAccess());
        target.loadCustomOnly(targetSaved, context.getLevel().registryAccess());
        context.assertTrue(source.totalTravelingItemCount() == 48,
                "same-tick partial handoff remainder should persist exactly once");
        context.assertTrue(target.totalTravelingItemCount() == 320,
                "same-tick partial handoff accepted count should persist exactly once");
        assertAggregateMatchesList(context, source);
        assertAggregateMatchesList(context, target);
        context.succeed();
    }

    /** Compaction must preserve the surviving cargo's count observer while unobserving removed cargo. */
    public static void travelingItemCountSurvivesTickCompaction(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);

        TravelingItem removed = new TravelingItem(new ItemStack(Items.DIAMOND, 20), Direction.EAST, 0.16F);
        removed.setProgress(0.95F);
        TravelingItem surviving = new TravelingItem(new ItemStack(Items.EMERALD, 30), Direction.EAST, 0.16F);
        pipe.getTravelingItems().add(removed);
        pipe.getTravelingItems().add(surviving);
        context.assertTrue(pipe.totalTravelingItemCount() == 50, "test preload aggregate mismatch");

        PipeRuntime.tick(context.getLevel(), pipe.getBlockPos(), pipe.getBlockState(), pipe);

        context.assertTrue(pipe.getTravelingItems().contains(surviving),
                "tick compaction should retain the surviving cargo object");
        context.assertTrue(pipe.totalTravelingItemCount() == 30,
                "compaction should remove only the completed cargo count, got " + pipe.totalTravelingItemCount());

        surviving.shrinkStack(7);
        context.assertTrue(pipe.totalTravelingItemCount() == 23,
                "surviving cargo shrink should update the aggregate after compaction");
        surviving.setStackCount(40);
        context.assertTrue(pipe.totalTravelingItemCount() == 40,
                "surviving cargo count replacement should update the aggregate after compaction");

        removed.setStackCount(5);
        context.assertTrue(pipe.totalTravelingItemCount() == 40,
                "removed cargo must stay unobserved after compaction");
        assertAggregateMatchesList(context, pipe);
        context.succeed();
    }

    private static void assertAggregateMatchesList(GameTestHelper context, PipeBlockEntity pipe) {
        int actual = pipe.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum();
        context.assertTrue(pipe.totalTravelingItemCount() == actual,
                "cached aggregate " + pipe.totalTravelingItemCount() + " != actual cargo count " + actual);
    }

}

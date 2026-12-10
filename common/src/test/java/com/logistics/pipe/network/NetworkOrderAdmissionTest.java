package com.logistics.pipe.network;

import com.logistics.core.lib.network.CrafterBufferState;
import com.logistics.core.lib.network.CrafterSnapshot;
import com.logistics.core.lib.network.IngredientChecker;
import com.logistics.core.lib.network.ProviderCanFulfill;
import com.logistics.core.lib.network.RecipeIngredient;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Manual-order admission dry runs against stock already committed to queued orders. */
class NetworkOrderAdmissionTest extends MinecraftTestEnvironment {
    private static final BlockPos PROVIDER = new BlockPos(1, 0, 0);
    private static final BlockPos CRAFTER = new BlockPos(2, 0, 0);
    private static final BlockPos REQUESTER = new BlockPos(9, 0, 0);

    @Test
    void queuedStockOrderPreventsASecondOrderFromOversellingTheSameStock() {
        NetworkController controller = new NetworkController();
        IItemKey diamond = new TestItemKey(Items.DIAMOND);
        controller.registerSupply(PROVIDER, Map.of(diamond, 1_000L), 1);

        controller.placeOrder(diamond, 576, REQUESTER);

        assertFalse(controller.getMissingIngredientsAfterQueuedOrders(diamond, 576).isEmpty());
        assertEquals(424, controller.maxOrderAmountAfterQueuedOrders(diamond, 576));
    }

    @Test
    void providerScanNetOfDispatchQueueSupersedesTheTransientReservation() {
        NetworkController controller = new NetworkController();
        IItemKey diamond = new TestItemKey(Items.DIAMOND);
        controller.registerSupply(PROVIDER, Map.of(diamond, 1_000L), 1);
        var orderId = controller.placeOrder(diamond, 576, REQUESTER);
        var dispatch = controller.nextDispatchable();
        assertNotNull(dispatch);
        controller.recordDispatched(orderId, 576);

        // Provider scans publish stock after subtracting their own unextracted dispatch queue.
        // The pre-scan network reservation must not subtract that committed amount a second time.
        controller.registerSupplyNetOfDispatchQueue(PROVIDER, Map.of(diamond, 424L), 1);

        assertEquals(424, controller.maxOrderAmountAfterQueuedOrders(diamond, 576));
    }

    @Test
    void maximumUsesStockBoundaryExactly() {
        NetworkController controller = new NetworkController();
        IItemKey diamond = new TestItemKey(Items.DIAMOND);
        controller.registerSupply(PROVIDER, Map.of(diamond, 10_000L), 1);

        assertEquals(10_000, controller.maxOrderAmountAfterQueuedOrders(diamond, 65_536));
        controller.placeOrder(diamond, 9_999, REQUESTER);
        assertEquals(1, controller.maxOrderAmountAfterQueuedOrders(diamond, 65_536));
    }

    @Test
    void maximumAggregatesStockAcrossMultipleProviders() {
        NetworkController controller = new NetworkController();
        IItemKey diamond = new TestItemKey(Items.DIAMOND);
        BlockPos secondProvider = new BlockPos(5, 0, 0);
        controller.registerSupply(PROVIDER, Map.of(diamond, 400L), 1);
        controller.registerSupply(secondProvider, Map.of(diamond, 600L), 1);

        assertEquals(1_000, controller.maxOrderAmountAfterQueuedOrders(diamond, 65_536));
    }

    @Test
    void queuedCraftOrderClaimsSharedIngredientsBeforeLaterCraftOrders() {
        NetworkController controller = new NetworkController();
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey planks = new TestItemKey(Items.OAK_PLANKS);
        controller.registerSupply(PROVIDER, Map.of(log, 2L), 1);
        installPlankCrafter(controller, planks, log);

        controller.placeOrder(planks, 8, REQUESTER); // consumes both logs in two batches

        assertFalse(controller.getMissingIngredientsAfterQueuedOrders(planks, 1).isEmpty());
        assertEquals(0, controller.maxOrderAmountAfterQueuedOrders(planks, 64));
    }


    @Test
    void multipleCraftersWithDistinctIngredientsCombineForOneMaximum() {
        NetworkController controller = new NetworkController();
        IItemKey output = new TestItemKey(Items.DIAMOND);
        IItemKey emerald = new TestItemKey(Items.EMERALD);
        IItemKey redstone = new TestItemKey(Items.REDSTONE);
        controller.registerSupply(PROVIDER, Map.of(emerald, 6L, redstone, 4L), 1);
        installCrafter(controller, new BlockPos(2, 0, 0), output, 1, emerald, 1);
        installCrafter(controller, new BlockPos(3, 0, 0), output, 1, redstone, 1);

        assertTrue(controller.getMissingIngredientsAfterQueuedOrders(output, 10).isEmpty());
        assertEquals(10, controller.maxOrderAmountAfterQueuedOrders(output, 64));
    }

    @Test
    void multipleCraftersSharingOneIngredientDoNotDoubleCountIt() {
        NetworkController controller = new NetworkController();
        IItemKey output = new TestItemKey(Items.DIAMOND);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 10L), 1);
        installCrafter(controller, new BlockPos(2, 0, 0), output, 1, log, 1);
        installCrafter(controller, new BlockPos(3, 0, 0), output, 1, log, 1);

        assertFalse(controller.getMissingIngredientsAfterQueuedOrders(output, 15).isEmpty());
        assertEquals(10, controller.maxOrderAmountAfterQueuedOrders(output, 64));
    }

    @Test
    void craftMaximumAccountsForOutputBatchRounding() {
        NetworkController controller = new NetworkController();
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey planks = new TestItemKey(Items.OAK_PLANKS);
        controller.registerSupply(PROVIDER, Map.of(log, 3L), 1);
        installPlankCrafter(controller, planks, log);

        assertEquals(12, controller.maxOrderAmountAfterQueuedOrders(planks, 64));
    }

    @Test
    void cyclicRecipesAreConservativelyUnorderableWithoutSeedStock() {
        NetworkController controller = new NetworkController();
        IItemKey diamond = new TestItemKey(Items.DIAMOND);
        IItemKey emerald = new TestItemKey(Items.EMERALD);
        BlockPos crafterA = new BlockPos(3, 0, 0);
        BlockPos crafterB = new BlockPos(4, 0, 0);
        controller.registerSupply(crafterA, Map.of(diamond, 0L), 5);
        controller.registerSupply(crafterB, Map.of(emerald, 0L), 5);
        controller.registerProviderCheck(crafterA, (amount, checker) ->
                checker.check(new net.minecraft.world.item.ItemStack(Items.EMERALD), amount));
        controller.registerProviderCheck(crafterB, (amount, checker) ->
                checker.check(new net.minecraft.world.item.ItemStack(Items.DIAMOND), amount));

        assertFalse(controller.getMissingIngredientsAfterQueuedOrders(diamond, 1).isEmpty());
        assertEquals(0, controller.maxOrderAmountAfterQueuedOrders(diamond, 64));

        controller.registerSupply(PROVIDER, Map.of(diamond, 1L), 1);
        assertTrue(controller.getMissingIngredientsAfterQueuedOrders(diamond, 1).isEmpty());
    }


    @Test
    void craftMaximumIncludesExistingOutputStockBeforeAdditionalCrafting() {
        NetworkController controller = new NetworkController();
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey planks = new TestItemKey(Items.OAK_PLANKS);
        controller.registerSupply(PROVIDER, Map.of(log, 3L, planks, 5L), 1);
        installPlankCrafter(controller, planks, log);

        // Five planks are already in stock and three logs can craft twelve more.
        assertEquals(17, controller.maxOrderAmountAfterQueuedOrders(planks, 64));
    }

    @Test
    void multistageCraftMaximumUsesIntermediateOutputBatches() {
        NetworkController controller = new NetworkController();
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey planks = new TestItemKey(Items.OAK_PLANKS);
        IItemKey table = new TestItemKey(Items.CRAFTING_TABLE);
        controller.registerSupply(PROVIDER, Map.of(log, 6L), 1);
        installCrafter(controller, new BlockPos(2, 0, 0), planks, 4, log, 1);
        installCrafter(controller, new BlockPos(3, 0, 0), table, 1, planks, 4);

        assertEquals(6, controller.maxOrderAmountAfterQueuedOrders(table, 64));
    }

    @Test
    void multistageCraftMaximumUsesExistingIntermediateStock() {
        NetworkController controller = new NetworkController();
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey planks = new TestItemKey(Items.OAK_PLANKS);
        IItemKey table = new TestItemKey(Items.CRAFTING_TABLE);
        controller.registerSupply(PROVIDER, Map.of(log, 6L, planks, 5L), 1);
        installCrafter(controller, new BlockPos(2, 0, 0), planks, 4, log, 1);
        installCrafter(controller, new BlockPos(3, 0, 0), table, 1, planks, 4);

        // Five existing planks plus twenty-four crafted from six logs make seven complete tables.
        assertEquals(7, controller.maxOrderAmountAfterQueuedOrders(table, 64));
    }

    @Test
    void queuedInternalIngredientOrderIsNotIgnoredWhenCalculatingAnotherMaximum() {
        NetworkController controller = new NetworkController();
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey planks = new TestItemKey(Items.OAK_PLANKS);
        controller.registerSupply(PROVIDER, Map.of(log, 3L), 1);
        installPlankCrafter(controller, planks, log);

        // Models the ingredient order a crafting pipe places after accepting a twelve-plank craft.
        controller.placeOrder(log, 3, CRAFTER);

        assertEquals(0, controller.maxOrderAmountAfterQueuedOrders(planks, 64));
    }

    @Test
    void maxCalculationForDeepCraftChainCompletesWithinAdmissionBudget() {
        NetworkController controller = new NetworkController();
        IItemKey[] chain = new IItemKey[24];
        for (int i = 0; i < chain.length; i++) {
            net.minecraft.world.item.ItemStack template = new net.minecraft.world.item.ItemStack(Items.DIAMOND);
            template.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("chain_" + i));
            chain[i] = TestItemKey.of(template);
        }
        controller.registerSupply(PROVIDER, Map.of(chain[0], 1_000L), 1);
        for (int i = 1; i < chain.length; i++) {
            installCrafter(controller, new BlockPos(100 + i, 0, 0), chain[i], 1, chain[i - 1], 1);
        }

        long started = System.nanoTime();
        long max = controller.maxOrderAmountAfterQueuedOrders(chain[chain.length - 1], 65_536);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

        assertEquals(1_000, max);
        assertTrue(elapsedMillis < 1_000L, "deep MAX dry run took " + elapsedMillis + " ms");
    }

    private static void installPlankCrafter(NetworkController controller, IItemKey planks, IItemKey log) {
        long outputCount = 4;
        controller.registerSupply(CRAFTER, Map.of(planks, 0L), 5);
        controller.registerCrafterSnapshot(CRAFTER, new CrafterSnapshot(
                CRAFTER, planks, outputCount, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED));
        controller.registerProviderCheck(CRAFTER, new ProviderCanFulfill() {
            @Override
            public List<IItemKey> getMissing(long amount, IngredientChecker checker) {
                long batches = (amount + outputCount - 1L) / outputCount;
                return new ArrayList<>(checker.check(log.toStack(1), batches));
            }
        });
    }

    private static void installCrafter(NetworkController controller, BlockPos pos, IItemKey output, long outputCount,
            IItemKey ingredient, long ingredientCount) {
        controller.registerSupply(pos, Map.of(output, 0L), 5);
        controller.registerCrafterSnapshot(pos, new CrafterSnapshot(
                pos, output, outputCount, List.of(new RecipeIngredient(ingredient, ingredientCount)), CrafterBufferState.UNLIMITED));
        controller.registerProviderCheck(pos, new ProviderCanFulfill() {
            @Override
            public List<IItemKey> getMissing(long amount, IngredientChecker checker) {
                long batches = (amount + outputCount - 1L) / outputCount;
                return new ArrayList<>(checker.check(ingredient.toStack(1), batches * ingredientCount));
            }
        });
    }
}

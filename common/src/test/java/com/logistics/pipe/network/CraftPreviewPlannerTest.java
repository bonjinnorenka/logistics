package com.logistics.pipe.network;

import com.logistics.core.lib.network.CrafterBufferState;
import com.logistics.core.lib.network.CrafterSnapshot;
import com.logistics.core.lib.network.RecipeIngredient;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CraftPreviewPlannerTest extends MinecraftTestEnvironment {
    private static final BlockPos CRAFTER = new BlockPos(1, 0, 0);
    private static final BlockPos PROVIDER = new BlockPos(2, 0, 0);

    @Test
    void recursivePreviewUsesStockAndSharedIngredientsWithoutDoubleCounting() {
        NetworkController controller = new NetworkController();
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        IItemKey stick = new TestItemKey(Items.STICK);
        controller.registerSupply(PROVIDER, Map.of(log, 3L), 1);
        controller.registerSupply(CRAFTER, Map.of(plank, 0L, stick, 0L), 5);
        controller.registerCrafterSnapshot(CRAFTER, new CrafterSnapshot(
                CRAFTER, plank, 4, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED));

        CraftPreviewPlanner.Result result = controller.previewCraft(plank, 8);
        assertTrue(result.canFulfill());
        assertEquals(8, result.craftNeeded());
        assertTrue(result.lines().stream().anyMatch(line -> line.item().equals(log) && line.stockUsed() == 2));
    }

    @Test
    void previewReportsMissingAndCapacityWithoutMutatingSupply() {
        NetworkController controller = new NetworkController();
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 1L), 1);
        controller.registerSupply(CRAFTER, Map.of(plank, 0L), 5);
        controller.registerCrafterSnapshot(CRAFTER, new CrafterSnapshot(
                CRAFTER, plank, 4, List.of(new RecipeIngredient(log, 1)), new CrafterBufferState(1, 1)));

        CraftPreviewPlanner.Result result = controller.previewCraft(plank, 16);
        assertFalse(result.canFulfill());
        assertTrue(result.capacityLimited());
        assertEquals(1L, controller.getAvailableAmount(log), "preview must not reserve or consume real stock");
    }
    @Test
    void simpleMultiOutputAndMixedStockPreviewAgreeWithOrderValidation() {
        NetworkController controller = new NetworkController();
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 2L, plank, 1L), 1);
        installCrafter(controller, plank, 4, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED);

        assertValidationMatchesPreview(controller, plank, 5); // one stock + one batch of four
        assertValidationMatchesPreview(controller, plank, 9); // second batch needs a missing second log
    }

    @Test
    void multiStageAndSharedIngredientPreviewAgreeWithOrderValidation() {
        NetworkController controller = new NetworkController();
        IItemKey table = new TestItemKey(Items.CRAFTING_TABLE);
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 1L), 1);
        installCrafter(controller, plank, 4, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED);
        installCrafter(controller, table, 1, List.of(new RecipeIngredient(plank, 4)), CrafterBufferState.UNLIMITED, new BlockPos(3, 0, 0));

        assertValidationMatchesPreview(controller, table, 1);
        assertValidationMatchesPreview(controller, table, 2);
    }

    @Test
    void capacityLimitIsReportedWithoutReducingEventualProduction() {
        NetworkController controller = new NetworkController();
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 8L), 1);
        installCrafter(controller, plank, 4, List.of(new RecipeIngredient(log, 1)), new CrafterBufferState(1, 1));

        CraftPreviewPlanner.Result preview = controller.previewCraft(plank, 8);
        assertTrue(preview.capacityLimited());
        assertFalse(preview.uncertain(), "buffer capacity is pacing information, not a cap on eventual production");
    }

    @Test
    void queuedOrdersOccupyStockInBothPreviewAndOrderValidation() {
        NetworkController controller = new NetworkController();
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 1L), 1);
        installCrafter(controller, plank, 4, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED);
        controller.placeOrder(log, 1, new BlockPos(50, 0, 0));

        assertValidationMatchesPreview(controller, plank, 4);
        assertFalse(controller.previewCraft(plank, 4).canFulfill());
    }

    @Test
    void multipleOrUnmodelledDynamicProvidersAreUncertainInsteadOfOverconfident() {
        NetworkController controller = new NetworkController();
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        controller.registerSupply(PROVIDER, Map.of(log, 8L), 1);
        installCrafter(controller, plank, 4, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED);
        installCrafter(controller, plank, 4, List.of(new RecipeIngredient(log, 1)), CrafterBufferState.UNLIMITED, new BlockPos(4, 0, 0));
        assertTrue(controller.previewCraft(plank, 4).uncertain());

        NetworkController unmodelled = new NetworkController();
        unmodelled.registerSupply(PROVIDER, Map.of(log, 8L), 1);
        unmodelled.registerSupply(CRAFTER, Map.of(plank, 0L), 5);
        assertTrue(unmodelled.previewCraft(plank, 4).uncertain());
    }

    @Test
    void pipeNetworkPreviewUsesQueuedOrderOccupationAndEffectiveTargetStock() {
        PipeNetwork network = new PipeNetwork(java.util.UUID.randomUUID());
        IItemKey log = new TestItemKey(Items.OAK_LOG);
        network.registerSupply(PROVIDER, Map.of(log, 1L), 1);
        network.placeOrder(log, 1, new BlockPos(50, 0, 0));

        CraftPreviewPlanner.Result preview = network.previewCraft(log, 1);
        assertEquals(0, preview.targetStock());
        assertEquals(1, preview.craftNeeded());
        assertFalse(preview.canFulfill());
    }

    private void assertValidationMatchesPreview(NetworkController controller, IItemKey item, long amount) {
        boolean orderCanFulfill = controller.getMissingIngredientsAfterQueuedOrders(item, amount).isEmpty();
        CraftPreviewPlanner.Result preview = controller.previewCraft(item, amount);
        assertEquals(orderCanFulfill, preview.canFulfill(),
                "preview/order mismatch for " + amount + " of " + item + ": " + preview.lines());
    }

    private void installCrafter(NetworkController controller, IItemKey output, long outputCount,
            List<RecipeIngredient> ingredients, CrafterBufferState buffer) {
        installCrafter(controller, output, outputCount, ingredients, buffer, CRAFTER);
    }

    private void installCrafter(NetworkController controller, IItemKey output, long outputCount,
            List<RecipeIngredient> ingredients, CrafterBufferState buffer, BlockPos pos) {
        controller.registerSupply(pos, Map.of(output, 0L), 5);
        CrafterSnapshot snapshot = new CrafterSnapshot(pos, output, outputCount, ingredients, buffer);
        controller.registerCrafterSnapshot(pos, snapshot);
        controller.registerProviderCheck(pos, new com.logistics.core.lib.network.ProviderCanFulfill() {
            @Override
            public List<IItemKey> getMissing(long amount, com.logistics.core.lib.network.IngredientChecker checker) {
                long batches = (amount + outputCount - 1L) / outputCount;
                List<IItemKey> missing = new java.util.ArrayList<>();
                for (RecipeIngredient ingredient : ingredients) {
                    missing.addAll(checker.check(ingredient.item().toStack(1), ingredient.amountPerBatch() * batches));
                }
                return missing;
            }
        });
    }

}

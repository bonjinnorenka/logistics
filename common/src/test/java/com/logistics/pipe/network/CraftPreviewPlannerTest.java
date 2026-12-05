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
}

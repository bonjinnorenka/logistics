package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.core.lib.pipe.TravelingItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;

/**
 * Opt-in two-process persistence harness. LOGISTICS_RESTART_PHASE=write leaves cargo in transit in
 * the persistent GameTest world; after that server exits, LOGISTICS_RESTART_PHASE=verify reloads the
 * same world and requires the cargo to finish exactly once. Without the env var the test is inert.
 */
public final class PipeRestartPersistenceGameTestBody {
    private static final BlockPos LANE_ORIGIN = new BlockPos(1024, 80, 1024);
    private static final int CARGO_ITEMS = 5;

    private PipeRestartPersistenceGameTestBody() {}

    public static void testCargoSurvivesActualServerRestart(GameTestHelper context) {
        String phase = System.getenv().getOrDefault("LOGISTICS_RESTART_PHASE", "off");
        if (!"write".equals(phase) && !"verify".equals(phase)) {
            context.succeed();
            return;
        }

        ServerLevel level = context.getLevel();
        BlockPos pipe1 = LANE_ORIGIN;
        BlockPos pipe2 = LANE_ORIGIN.east();
        BlockPos pipe3 = LANE_ORIGIN.east(2);
        BlockPos chestPos = LANE_ORIGIN.east(3);
        for (int x = 0; x <= 3; x++) {
            BlockPos pos = LANE_ORIGIN.east(x);
            level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
        }

        if ("write".equals(phase)) {
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(pipe3, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
            level.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
            level.setBlock(pipe1, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
            PipeBlockEntity entry = (PipeBlockEntity) level.getBlockEntity(pipe1);
            if (entry == null || !entry.forceAddItem(
                    new TravelingItem(new ItemStack(Items.DIAMOND, CARGO_ITEMS), Direction.WEST, 0.2f), Direction.WEST)) {
                context.fail("Restart persistence lane rejected its cargo");
                return;
            }
            // Leave after two ticks, long before copper-speed cargo can reach the chest. The automatic
            // GameTest server shutdown is the normal-stop half of this two-process verification.
            context.runAfterDelay(2, context::succeed);
            return;
        }

        context.runAfterDelay(100, () -> {
            int delivered = 0;
            ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
            if (chest != null) {
                for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                    ItemStack stack = chest.getItem(slot);
                    if (stack.is(Items.DIAMOND)) delivered += stack.getCount();
                }
            }
            int inTransitItems = 0;
            int inTransitObjects = 0;
            for (BlockPos pos : new BlockPos[] {pipe1, pipe2, pipe3}) {
                PipeBlockEntity pipe = (PipeBlockEntity) level.getBlockEntity(pos);
                if (pipe != null) {
                    inTransitObjects += pipe.getTravelingItems().size();
                    for (TravelingItem item : pipe.getTravelingItems()) {
                        inTransitItems += item.getStack().getCount();
                    }
                }
            }
            AABB laneBox = new AABB(
                    LANE_ORIGIN.getX() - 2, LANE_ORIGIN.getY() - 2, LANE_ORIGIN.getZ() - 2,
                    LANE_ORIGIN.getX() + 6, LANE_ORIGIN.getY() + 4, LANE_ORIGIN.getZ() + 3);
            long droppedItems = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, laneBox).stream()
                    .filter(entity -> entity.getItem().is(Items.DIAMOND))
                    .mapToInt(entity -> entity.getItem().getCount())
                    .sum();
            if (delivered == CARGO_ITEMS && inTransitItems == 0 && inTransitObjects == 0 && droppedItems == 0) {
                context.succeed();
                return;
            }
            context.fail("Actual restart conservation failed: inputItems=" + CARGO_ITEMS
                    + ", inputObjects=1, delivered=" + delivered
                    + ", inTransitItems=" + inTransitItems + ", inTransitObjects=" + inTransitObjects
                    + ", droppedItems=" + droppedItems + ", chestPresent=" + (chest != null));
        });
    }
}

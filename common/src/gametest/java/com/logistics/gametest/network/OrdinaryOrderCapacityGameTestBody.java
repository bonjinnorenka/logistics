package com.logistics.gametest.network;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.requester.OrderRequestResult;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.ui.ChassisInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;

import java.util.Iterator;

/** Real-world capacity/backpressure regression tests for ordinary committed orders. */
public final class OrdinaryOrderCapacityGameTestBody {
    private static final BlockPos SOURCE_CHEST = new BlockPos(0, 1, 0);
    private static final BlockPos PROVIDER = new BlockPos(1, 1, 0);
    private static final BlockPos TRANSPORT = new BlockPos(2, 1, 0);
    private static final BlockPos REQUESTER = new BlockPos(3, 1, 0);
    private static final BlockPos DESTINATION_CHEST = new BlockPos(4, 1, 0);
    private static final BlockPos DEAD_END_MIDDLE = new BlockPos(2, 1, 1);
    private static final BlockPos DEAD_END_LEAF = new BlockPos(2, 1, 2);

    private OrdinaryOrderCapacityGameTestBody() {}

    private static PowerJunctionBlockEntity placeChargedPowerJunction(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.POWER_JUNCTION);
        PowerJunctionBlockEntity junction = (PowerJunctionBlockEntity) context.getBlockEntity(pos);
        var energy = junction.energyStorage(null);
        long remaining = PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = energy.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
        return junction;
    }

    private static void fillEmptySlotsWithCobble(ChestBlockEntity chest) {
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            if (chest.getItem(slot).isEmpty()) {
                chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }
        }
    }

    private static void clearCobble(ChestBlockEntity chest) {
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            if (chest.getItem(slot).is(Items.COBBLESTONE)) {
                chest.setItem(slot, ItemStack.EMPTY);
            }
        }
    }

    private static int travelingCount(GameTestHelper context, BlockPos... positions) {
        BlockPos[] checked = positions.length == 0
                ? new BlockPos[] {PROVIDER, TRANSPORT, REQUESTER}
                : positions;
        int total = 0;
        for (BlockPos pos : checked) {
            if (context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof PipeBlockEntity pipe) {
                total += pipe.getTravelingItems().stream()
                        .filter(item -> item.getStack().is(Items.IRON_INGOT))
                        .mapToInt(item -> item.getStack().getCount())
                        .sum();
            }
        }
        return total;
    }

    private static TravelingItem removeProviderReturn(GameTestHelper context) {
        for (BlockPos pos : new BlockPos[] {REQUESTER, TRANSPORT}) {
            if (!(context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof PipeBlockEntity pipe)) {
                continue;
            }
            Iterator<TravelingItem> iterator = pipe.getTravelingItems().iterator();
            while (iterator.hasNext()) {
                TravelingItem item = iterator.next();
                if (item.isProviderReturnDelivery() && item.getStack().is(Items.IRON_INGOT)) {
                    iterator.remove();
                    return item;
                }
            }
        }
        return null;
    }

    private static long looseIronCount(GameTestHelper context) {
        AABB box = new AABB(context.absolutePos(TRANSPORT)).inflate(5.0);
        return context.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                .filter(entity -> entity.getItem().is(Items.IRON_INGOT))
                .mapToLong(entity -> entity.getItem().getCount())
                .sum();
    }

    private static RequesterModule requesterModule(GameTestHelper context) {
        PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(REQUESTER);
        if (entity == null || !(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)) {
            context.fail("requester pipe is missing");
            return null;
        }
        RequesterModule module = pipeBlock.getPipe().getModule(RequesterModule.class, entity);
        if (module == null) context.fail("requester module is missing");
        return module;
    }

    /**
     * A chest filled after ordinary cargo is already in flight may return that cargo once, but the
     * replacement order must wait for real capacity. Clearing the obstruction then resumes delivery
     * without cancelling the order or requiring another manual request.
     */
    public static void testOrdinaryOrderStopsWhileFullAndResumesWhenCapacityReturns(GameTestHelper context) {
        context.setBlock(SOURCE_CHEST, Blocks.CHEST);
        context.setBlock(PROVIDER, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        context.setBlock(TRANSPORT, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(DESTINATION_CHEST, Blocks.CHEST);
        context.setBlock(REQUESTER, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        PowerJunctionBlockEntity junction = placeChargedPowerJunction(context, TRANSPORT.above());

        ChestBlockEntity source = (ChestBlockEntity) context.getBlockEntity(SOURCE_CHEST);
        ChestBlockEntity destination = (ChestBlockEntity) context.getBlockEntity(DESTINATION_CHEST);
        PipeBlockEntity provider = (PipeBlockEntity) context.getBlockEntity(PROVIDER);
        if (source == null || destination == null || provider == null) {
            context.fail("ordinary capacity setup is missing a block entity");
            return;
        }
        source.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        new ChassisInventory(provider).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));

        boolean[] ordered = {false};
        boolean[] filled = {false};
        boolean[] returnedOnce = {false};
        boolean[] reopened = {false};
        int[] reextractedBeforeReopen = {0};
        int[] lastSource = {64};
        long[] energyAtQuiescence = {-1};
        int[] stable = {0};
        boolean[] succeeded = {false};

        context.runAfterDelay(20, () -> {
            RequesterModule requester = requesterModule(context);
            if (requester == null) return;
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(REQUESTER);
            OrderRequestResult result = requester.requestItem(
                    entity.createContext(), new ItemStack(Items.IRON_INGOT), 64);
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("ordinary order was not accepted: " + result.status());
                return;
            }
            ordered[0] = true;
        });

        context.onEachTick(() -> {
            if (!ordered[0]) return;
            if (!reopened[0]) {
                if (!filled[0] && travelingCount(context) > 0) {
                    fillEmptySlotsWithCobble(destination);
                    filled[0] = true;
                }
                int sourceIron = source.countItem(Items.IRON_INGOT);
                if (filled[0] && sourceIron == 64) returnedOnce[0] = true;
                if (filled[0] && returnedOnce[0] && lastSource[0] == 64 && sourceIron < 64) {
                    reextractedBeforeReopen[0]++;
                }
                if (filled[0] && returnedOnce[0] && travelingCount(context) == 0
                        && energyAtQuiescence[0] < 0) {
                    energyAtQuiescence[0] = junction.energyStorage(null).getAmount();
                } else if (energyAtQuiescence[0] >= 0
                        && junction.energyStorage(null).getAmount() < energyAtQuiescence[0]) {
                    context.fail("blocked ordinary order kept consuming network energy while quiescent");
                    return;
                }
                lastSource[0] = sourceIron;
                return;
            }
            int delivered = destination.countItem(Items.IRON_INGOT);
            if (delivered == 64) {
                stable[0]++;
                if (stable[0] >= 20 && !succeeded[0]) {
                    succeeded[0] = true;
                    context.succeed();
                }
            } else {
                stable[0] = 0;
            }
        });

        context.runAfterDelay(150, () -> {
            if (!filled[0]) {
                context.fail("ordinary capacity regression never filled the destination while cargo was traveling");
                return;
            }
            if (energyAtQuiescence[0] < 0) {
                context.fail("returned ordinary cargo never reached a quiescent provider state");
                return;
            }
            if (reextractedBeforeReopen[0] > 0) {
                context.fail("full ordinary destination kept re-shipping returned cargo: reextractions="
                        + reextractedBeforeReopen[0]);
                return;
            }
            reopened[0] = true;
            clearCobble(destination);
        });

        context.runAfterDelay(420, () -> {
            if (succeeded[0]) return;
            context.fail("ordinary order did not stop while full or resume after capacity returned: source="
                    + source.countItem(Items.IRON_INGOT)
                    + ", destination=" + destination.countItem(Items.IRON_INGOT)
                    + ", traveling=" + travelingCount(context)
                    + ", reextractionsBeforeReopen=" + reextractedBeforeReopen[0]);
        });
    }

    /**
     * Integration regression for the two routing fixes: an ordinary order refused by a full chest
     * becomes provider-return cargo; when that same physical packet is misrouted into a dead-end spur,
     * it must reverse out, resume network routing, and re-enter the provider inventory without dropping
     * or being extracted again while the original destination is still full.
     */
    public static void testProviderReturnReversesOutOfDeadEndWithoutReshipping(GameTestHelper context) {
        context.setBlock(SOURCE_CHEST, Blocks.CHEST);
        context.setBlock(PROVIDER, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        context.setBlock(TRANSPORT, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(DEAD_END_MIDDLE, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(DEAD_END_LEAF, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(DESTINATION_CHEST, Blocks.CHEST);
        context.setBlock(REQUESTER, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        placeChargedPowerJunction(context, TRANSPORT.above());

        ChestBlockEntity source = (ChestBlockEntity) context.getBlockEntity(SOURCE_CHEST);
        ChestBlockEntity destination = (ChestBlockEntity) context.getBlockEntity(DESTINATION_CHEST);
        PipeBlockEntity provider = (PipeBlockEntity) context.getBlockEntity(PROVIDER);
        PipeBlockEntity leaf = (PipeBlockEntity) context.getBlockEntity(DEAD_END_LEAF);
        if (source == null || destination == null || provider == null || leaf == null) {
            context.fail("provider-return dead-end setup is missing a block entity");
            return;
        }
        source.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        new ChassisInventory(provider).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));

        boolean[] ordered = {false};
        boolean[] filled = {false};
        boolean[] redirected = {false};
        int[] reextracted = {0};
        int[] lastSource = {64};
        int[] stable = {0};
        boolean[] succeeded = {false};

        context.runAfterDelay(20, () -> {
            RequesterModule requester = requesterModule(context);
            if (requester == null) return;
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(REQUESTER);
            OrderRequestResult result = requester.requestItem(
                    entity.createContext(), new ItemStack(Items.IRON_INGOT), 64);
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("ordinary order was not accepted: " + result.status());
                return;
            }
            ordered[0] = true;
        });

        context.onEachTick(() -> {
            if (!ordered[0] || succeeded[0]) return;
            if (!filled[0] && travelingCount(context) > 0) {
                fillEmptySlotsWithCobble(destination);
                filled[0] = true;
            }
            if (filled[0] && !redirected[0]) {
                TravelingItem providerReturn = removeProviderReturn(context);
                if (providerReturn != null) {
                    if (!leaf.forceAddItem(providerReturn, Direction.NORTH)) {
                        context.fail("dead-end leaf refused the provider-return packet");
                        return;
                    }
                    redirected[0] = true;
                }
            }

            int sourceIron = source.countItem(Items.IRON_INGOT);
            if (redirected[0] && lastSource[0] == 64 && sourceIron < 64) {
                reextracted[0]++;
            }
            lastSource[0] = sourceIron;
            if (redirected[0] && sourceIron == 64) {
                stable[0]++;
                if (stable[0] >= 20) {
                    if (reextracted[0] > 0) {
                        context.fail("provider return was re-extracted while the ordinary destination stayed full");
                        return;
                    }
                    if (looseIronCount(context) != 0) {
                        context.fail("provider-return cargo dropped instead of re-entering the provider inventory");
                        return;
                    }
                    int traveling = travelingCount(context,
                            PROVIDER, TRANSPORT, REQUESTER, DEAD_END_MIDDLE, DEAD_END_LEAF);
                    if (traveling != 0) {
                        context.fail("provider-return cargo remained in transit after reaching the source: " + traveling);
                        return;
                    }
                    succeeded[0] = true;
                    context.succeed();
                }
            } else {
                stable[0] = 0;
            }
        });

        context.runAfterDelay(430, () -> {
            if (succeeded[0]) return;
            context.fail("provider-return dead-end interaction failed: redirected=" + redirected[0]
                    + ", source=" + source.countItem(Items.IRON_INGOT)
                    + ", destination=" + destination.countItem(Items.IRON_INGOT)
                    + ", traveling=" + travelingCount(context,
                            PROVIDER, TRANSPORT, REQUESTER, DEAD_END_MIDDLE, DEAD_END_LEAF)
                    + ", loose=" + looseIronCount(context)
                    + ", reextracted=" + reextracted[0]);
        });
    }
}

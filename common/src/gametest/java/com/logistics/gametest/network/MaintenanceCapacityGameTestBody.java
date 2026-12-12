package com.logistics.gametest.network;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.pipe.Module;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.pipe.ChassisPipe;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.pipe.modules.ProviderModule;
import com.logistics.pipe.modules.SinkModule;
import com.logistics.pipe.modules.SupplierModule;
import com.logistics.pipe.ui.ChassisInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/** Real-world capacity/backpressure regression tests for stock-maintenance replenishment. */
public final class MaintenanceCapacityGameTestBody {
    private static final int TARGET = 64;
    private static final int[] MODULE_ORDER = {0, 1, 2};

    private MaintenanceCapacityGameTestBody() {}

    private record Warehouse(ChestBlockEntity chest, PipeBlockEntity chassis, int supplierSlot) {}

    private static void placeChargedPowerJunction(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.POWER_JUNCTION);
        PowerJunctionBlockEntity junction = (PowerJunctionBlockEntity) context.getBlockEntity(pos);
        var energy = junction.energyStorage(null);
        long remaining = PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = energy.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
    }

    private static PipeContext moduleContext(PipeBlockEntity entity, Module module, int slot) {
        ItemStack installed = new ChassisInventory(entity).getItem(slot);
        return entity.createContext().withModuleStateKey(module, ChassisPipe.moduleStateKey(installed, module));
    }

    private static <T extends Module> T module(GameTestHelper context, PipeBlockEntity entity, Class<T> type) {
        if (!(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock) || pipeBlock.getPipe() == null) {
            context.fail("chassis pipe is not a logistics pipe");
            return null;
        }
        T module = pipeBlock.getPipe().getModule(type, entity);
        if (module == null) context.fail("missing chassis module of type " + type.getSimpleName());
        return module;
    }

    private static Warehouse buildWarehouse(GameTestHelper context, int x) {
        BlockPos chestPos = new BlockPos(x, 1, 1);
        BlockPos chassisPos = new BlockPos(x, 1, 0);
        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(chassisPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK4);
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        PipeBlockEntity chassis = (PipeBlockEntity) context.getBlockEntity(chassisPos);
        if (chest == null || chassis == null) {
            context.fail("maintenance capacity warehouse setup is missing a block entity");
            return null;
        }

        ChassisInventory modules = new ChassisInventory(chassis);
        modules.setItem(MODULE_ORDER[0], new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));
        modules.setItem(MODULE_ORDER[1], new ItemStack(LogisticsPipe.ITEM.ITEM_SINK_MODULE));
        modules.setItem(MODULE_ORDER[2], new ItemStack(LogisticsPipe.ITEM.ACTIVE_SUPPLIER_MODULE));

        SinkModule sink = module(context, chassis, SinkModule.class);
        SupplierModule supplier = module(context, chassis, SupplierModule.class);
        ProviderModule provider = module(context, chassis, ProviderModule.class);
        if (sink == null || supplier == null || provider == null) return null;
        sink.setDefaultRoute(moduleContext(chassis, sink, MODULE_ORDER[1]), true);
        supplier.setSupplyConfig(moduleContext(chassis, supplier, MODULE_ORDER[2]),
                0, "minecraft:iron_ingot", TARGET);
        return new Warehouse(chest, chassis, MODULE_ORDER[2]);
    }

    private static List<Warehouse> buildWarehouses(GameTestHelper context) {
        List<Warehouse> warehouses = new ArrayList<>();
        Warehouse first = buildWarehouse(context, 0);
        Warehouse second = buildWarehouse(context, 2);
        if (first != null) warehouses.add(first);
        if (second != null) warehouses.add(second);
        placeChargedPowerJunction(context, new BlockPos(2, 2, 0));
        return warehouses;
    }

    private static int travelingCount(GameTestHelper context, Item item, BlockPos... positions) {
        int total = 0;
        for (BlockPos pos : positions) {
            if (context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof PipeBlockEntity pipe) {
                total += pipe.getTravelingItems().stream()
                        .filter(traveling -> traveling.getStack().is(item))
                        .mapToInt(traveling -> traveling.getStack().getCount())
                        .sum();
            }
        }
        return total;
    }

    private static long looseCount(GameTestHelper context, Item item, BlockPos center, double radius) {
        AABB box = new AABB(context.absolutePos(center)).inflate(radius);
        return context.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                .filter(entity -> entity.getItem().is(item))
                .mapToInt(entity -> entity.getItem().getCount())
                .sum();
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

    private static void insertItems(ChestBlockEntity chest, Item item, int amount) {
        int remaining = amount;
        for (int slot = 0; slot < chest.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) {
                int moved = Math.min(remaining, stack.getMaxStackSize() - stack.getCount());
                stack.grow(moved);
                chest.setItem(slot, stack);
                remaining -= moved;
            }
        }
        for (int slot = 0; slot < chest.getContainerSize() && remaining > 0; slot++) {
            if (!chest.getItem(slot).isEmpty()) continue;
            int moved = Math.min(remaining, item.getDefaultMaxStackSize());
            chest.setItem(slot, new ItemStack(item, moved));
            remaining -= moved;
        }
    }

    /**
     * A destination filled while maintenance cargo is in flight may be returned exactly once, but
     * must not be re-shipped until real destination capacity returns. Reopening the chest and adding
     * enough external stock must then resume replenishment without a manual order reset.
     */
    public static void testMaintenanceReplenishmentStopsWhileFullAndResumesWhenCapacityReturns(GameTestHelper context) {
        List<Warehouse> warehouses = buildWarehouses(context);
        if (warehouses.size() != 2) return;
        warehouses.get(1).chest().setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        warehouses.get(1).chest().setItem(1, new ItemStack(Items.IRON_INGOT, 4));
        context.runAfterDelay(12, () -> {
            context.setBlock(new BlockPos(1, 1, 0), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        });

        boolean[] filled = {false};
        boolean[] reopened = {false};
        int[] lastB = {-1};
        int[] returnsBeforeReopen = {0};
        int[] stable = {0};
        boolean[] succeeded = {false};
        context.onEachTick(() -> {
            int currentB = warehouses.get(1).chest().countItem(Items.IRON_INGOT);
            if (!reopened[0] && lastB[0] == 64 && currentB == 68) returnsBeforeReopen[0]++;
            lastB[0] = currentB;
            if (!filled[0] && travelingCount(context, Items.IRON_INGOT,
                    new BlockPos(0, 1, 0), new BlockPos(1, 1, 0), new BlockPos(2, 1, 0)) > 0) {
                fillEmptySlotsWithCobble(warehouses.get(0).chest());
                filled[0] = true;
            }
            if (reopened[0]) {
                int inA = warehouses.get(0).chest().countItem(Items.IRON_INGOT);
                int inB = warehouses.get(1).chest().countItem(Items.IRON_INGOT);
                if (inA == TARGET && inB == TARGET) {
                    stable[0]++;
                    if (stable[0] >= 20 && !succeeded[0]) {
                        succeeded[0] = true;
                        context.succeed();
                    }
                } else {
                    stable[0] = 0;
                }
            }
        });
        context.runAfterDelay(150, () -> {
            if (!filled[0]) {
                context.fail("maintenance capacity regression never filled the destination while cargo was traveling");
                return;
            }
            if (returnsBeforeReopen[0] > 1) {
                context.fail("full maintenance destination kept re-shipping returned surplus before capacity returned: cycles="
                        + returnsBeforeReopen[0]);
                return;
            }
            reopened[0] = true;
            clearCobble(warehouses.get(0).chest());
            insertItems(warehouses.get(1).chest(), Items.IRON_INGOT, 60);
        });
        context.runAfterDelay(420, () -> {
            if (succeeded[0]) return;
            int inA = warehouses.get(0).chest().countItem(Items.IRON_INGOT);
            int inB = warehouses.get(1).chest().countItem(Items.IRON_INGOT);
            int traveling = travelingCount(context, Items.IRON_INGOT,
                    new BlockPos(0, 1, 0), new BlockPos(1, 1, 0), new BlockPos(2, 1, 0));
            context.fail("maintenance replenishment did not stop while full or resume after capacity returned: A=" + inA
                    + ", B=" + inB + ", traveling=" + traveling
                    + ", loose=" + looseCount(context, Items.IRON_INGOT, new BlockPos(1, 1, 0), 5)
                    + ", cyclesBeforeReopen=" + returnsBeforeReopen[0]);
        });
    }
    /**
     * A partially accepting destination may keep the part that fit, but the refused remainder must
     * wait for real capacity instead of shuttling back and forth. The partial space comes from
     * externally inserted iron, so two surplus items legitimately overshoot the original target under
     * committed-order semantics; reopening the inventory must resume only that bounded amount.
     */
    public static void testMaintenanceReplenishmentPartialAcceptanceDoesNotLivelock(GameTestHelper context) {
        List<Warehouse> warehouses = buildWarehouses(context);
        if (warehouses.size() != 2) return;
        warehouses.get(1).chest().setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        warehouses.get(1).chest().setItem(1, new ItemStack(Items.IRON_INGOT, 4));
        context.runAfterDelay(12, () -> {
            context.setBlock(new BlockPos(1, 1, 0), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        });

        boolean[] constrained = {false};
        boolean[] reopened = {false};
        int[] lastB = {-1};
        int[] returnsBeforeReopen = {0};
        int[] stable = {0};
        boolean[] succeeded = {false};
        context.onEachTick(() -> {
            int currentB = warehouses.get(1).chest().countItem(Items.IRON_INGOT);
            if (!reopened[0] && lastB[0] == 64 && currentB > 64) returnsBeforeReopen[0]++;
            lastB[0] = currentB;
            if (!constrained[0] && travelingCount(context, Items.IRON_INGOT,
                    new BlockPos(0, 1, 0), new BlockPos(1, 1, 0), new BlockPos(2, 1, 0)) > 0) {
                warehouses.get(0).chest().setItem(0, new ItemStack(Items.IRON_INGOT, 62));
                for (int slot = 1; slot < warehouses.get(0).chest().getContainerSize(); slot++) {
                    warehouses.get(0).chest().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
                }
                constrained[0] = true;
            }
            if (reopened[0]) {
                int inA = warehouses.get(0).chest().countItem(Items.IRON_INGOT);
                int inB = warehouses.get(1).chest().countItem(Items.IRON_INGOT);
                if (inA == TARGET + 2 && inB == TARGET) {
                    stable[0]++;
                    if (stable[0] >= 20 && !succeeded[0]) {
                        succeeded[0] = true;
                        context.succeed();
                    }
                } else {
                    stable[0] = 0;
                }
            }
        });
        context.runAfterDelay(150, () -> {
            if (!constrained[0]) {
                context.fail("partial-capacity regression never constrained the destination while cargo was traveling");
                return;
            }
            if (returnsBeforeReopen[0] > 1) {
                context.fail("partially full maintenance destination kept re-shipping returned surplus: cycles="
                        + returnsBeforeReopen[0]);
                return;
            }
            reopened[0] = true;
            clearCobble(warehouses.get(0).chest());
        });
        context.runAfterDelay(420, () -> {
            if (succeeded[0]) return;
            int inA = warehouses.get(0).chest().countItem(Items.IRON_INGOT);
            int inB = warehouses.get(1).chest().countItem(Items.IRON_INGOT);
            int traveling = travelingCount(context, Items.IRON_INGOT,
                    new BlockPos(0, 1, 0), new BlockPos(1, 1, 0), new BlockPos(2, 1, 0));
            context.fail("partially accepted maintenance replenishment did not stop or resume correctly: A=" + inA
                    + ", B=" + inB + ", traveling=" + traveling
                    + ", loose=" + looseCount(context, Items.IRON_INGOT, new BlockPos(1, 1, 0), 5)
                    + ", cyclesBeforeReopen=" + returnsBeforeReopen[0]);
        });
    }

}

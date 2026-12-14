package com.logistics.neoforge.benchmark;

import com.logistics.LogisticsCore;
import com.logistics.LogisticsMod;
import com.logistics.LogisticsPipe;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.fluids.SimpleFluidKey;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.TravelingFluid;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.modules.CraftingModule;
import com.logistics.pipe.modules.ProcessModule;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.modules.SupplierModule;
import com.logistics.pipe.requester.OrderRequestResult;
import com.logistics.pipe.ui.ChassisInventory;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Optional deterministic world/traffic generator for the pipe render benchmark. Layout generation is
 * enabled with {@code -Dlogistics.renderBenchmarkScale=empty|100|1000|5000|10000}; traffic is enabled with
 * {@code -Dlogistics.renderBenchmarkTraffic=true}. Item ingress is forced so every pipe stays occupied
 * without source machines; downstream transport behavior is the real simulation. Fluid uses the normal
 * acceptance method.
 */
public final class RenderBenchmarkTraffic {
    private static final boolean ENABLED = Boolean.getBoolean("logistics.renderBenchmarkTraffic");
    private static final int INJECTION_INTERVAL_TICKS = Integer.getInteger("logistics.renderBenchmarkTrafficInterval", 20);
    private static final long FLUID_MB_PER_INJECTION = Long.getLong("logistics.renderBenchmarkTrafficFluidMb", 100L);
    private static final int TRAFFIC_STOP_TICK = Integer.getInteger("logistics.renderBenchmarkTrafficStopTick", 0);
    private static final String SCALE = System.getProperty("logistics.renderBenchmarkScale", "");
    private static final String POWER_STRESS_MODE = System.getProperty("logistics.renderBenchmarkPowerStress", "");
    private static final boolean POWER_STRESS_MARKING = Boolean.parseBoolean(
            System.getProperty("logistics.renderBenchmarkPowerStressMarking", "true"));
    private static final int POWER_STRESS_INTERVAL = Math.max(1, Integer.getInteger("logistics.renderBenchmarkPowerStressInterval", 20));
    private static final int WRENCH_TOGGLE_INTERVAL = Math.max(0, Integer.getInteger("logistics.renderBenchmarkWrenchToggleInterval", 0));
    private static final Field PARCELS_FIELD = parcelsField();
    private static final Field TOTAL_MILLIBUCKETS_FIELD = totalMillibucketsField();
    private static final String WORLD_MARKER_FILE = "logistics-render-benchmark-world.marker";
    private static final String LAYOUT_MARKER_FILE = "logistics-render-benchmark-layout.marker";
    private static final BlockPos POWER_STRESS_JUNCTION_POS = new BlockPos(0, 102, -10);
    private static final int REPRESENTATIVE_CELLS = Math.max(1, Integer.getInteger("logistics.representativeBenchmarkCells", 32));
    private static final int REPRESENTATIVE_DRAIN_INTERVAL = 20;
    private static final int REPRESENTATIVE_PROBE_INTERVAL = 200;

    private static boolean warnedMissingMarker;
    private static int[] representativeProbeStartTicks = new int[0];
    private static long representativeDrainedItems;
    private static long representativeProbeCompleted;
    private static long representativeProbeFailed;
    private static long representativeProbeLatencyTicks;
    private static int lastAppliedPowerState = -1;

    private RenderBenchmarkTraffic() {}

    public static boolean active() {
        return ENABLED || !SCALE.isEmpty() || !POWER_STRESS_MODE.isEmpty() || WRENCH_TOGGLE_INTERVAL > 0;
    }

    public static void onServerTick(MinecraftServer server) {
        if (!ENABLED && SCALE.isEmpty() && POWER_STRESS_MODE.isEmpty() && WRENCH_TOGGLE_INTERVAL <= 0) {
            return;
        }
        if (!isBenchmarkWorld(server)) {
            return;
        }
        ServerLevel level = server.overworld();
        if (SCALE.equals("representative")) {
            maintainRepresentativeFactory(level, server.getTickCount());
        }
        if (server.getTickCount() == 1 && !SCALE.isEmpty()) {
            // Rebuild only a fresh benchmark save. Reusing a saved benchmark world for restart or
            // before/after comparison must not erase the cargo state being measured.
            java.nio.file.Path layoutMarker = server.getWorldPath(LevelResource.ROOT).resolve(LAYOUT_MARKER_FILE);
            if (!Files.isRegularFile(layoutMarker)) {
                applyScale(level, SCALE);
                try {
                    Files.createFile(layoutMarker);
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("Could not write render benchmark layout marker", e);
                }
            }
        }
        if (ENABLED && TRAFFIC_STOP_TICK > 0 && server.getTickCount() == TRAFFIC_STOP_TICK) {
            drainFluidPipes(level);
        }
        applyPowerStress(level, server.getTickCount());
        applyWrenchToggle(server, server.getTickCount());
        boolean inject = ENABLED && (TRAFFIC_STOP_TICK <= 0 || server.getTickCount() < TRAFFIC_STOP_TICK);
        if (!inject || server.getTickCount() % INJECTION_INTERVAL_TICKS != 0) {
            return;
        }
        if (SCALE.equals("powerstress")) {
            for (int x = -49; x <= 50; x++) {
                for (int z = -25; z < 25; z++) {
                    if (x % 10 != 0) {
                        continue;
                    }
                    BlockEntity blockEntity = level.getBlockEntity(new BlockPos(x, 101, z));
                    if (blockEntity instanceof PipeBlockEntity pipe && pipe.getTravelingItems().isEmpty()) {
                        pipe.forceAddItem(
                                new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.05f),
                                Direction.WEST);
                    }
                }
            }
            return;
        }
        int[] grid = pipeGridBounds(SCALE);
        if (grid == null) {
            return;
        }
        for (int x = grid[0]; x <= grid[1]; x++) {
            for (int z = grid[2]; z <= grid[3]; z++) {
                BlockEntity blockEntity = level.getBlockEntity(new BlockPos(x, 101, z));
                if (blockEntity instanceof PipeBlockEntity pipe && pipe.getTravelingItems().isEmpty()) {
                    pipe.forceAddItem(
                            new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.05f),
                            Direction.WEST);
                }
            }
            for (int z = grid[4]; z <= grid[5]; z++) {
                BlockEntity blockEntity = level.getBlockEntity(new BlockPos(x, 101, z));
                if (blockEntity instanceof FluidPipeBlockEntity pipe) {
                    pipe.acceptFluid(SimpleFluidKey.of(Fluids.WATER), FLUID_MB_PER_INJECTION, Direction.WEST);
                }
            }
        }
    }



    /** Alternate the integrated player's main hand between wrench and empty for client mesh-toggle benchmarks. */
    private static void applyWrenchToggle(MinecraftServer server, int tick) {
        if (WRENCH_TOGGLE_INTERVAL <= 0 || tick < 20 || tick % WRENCH_TOGGLE_INTERVAL != 0) {
            return;
        }
        if (server.getPlayerList().getPlayers().isEmpty() || LogisticsCore.ITEM.WRENCH == null) {
            return;
        }
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        boolean holdWrench = (tick / WRENCH_TOGGLE_INTERVAL) % 2 == 0;
        player.setItemInHand(
                InteractionHand.MAIN_HAND,
                holdWrench ? new ItemStack(LogisticsCore.ITEM.WRENCH) : ItemStack.EMPTY);
        player.inventoryMenu.broadcastChanges();
        if (tick <= 200) {
            LogisticsMod.LOGGER.info(
                    "Render benchmark wrench toggle at tick {}: hold={}, hand={}",
                    tick,
                    holdWrench,
                    player.getMainHandItem().getItem());
        }
    }

    /**
     * Drive power-overlay and marking transitions through the same synced block-entity state the real
     * simulation uses. This is a render stress harness, not a power-network correctness test.
     */
    private static void applyPowerStress(ServerLevel level, int tick) {
        if (POWER_STRESS_MODE.isEmpty() || tick < 20) {
            return;
        }
        boolean powered = switch (POWER_STRESS_MODE) {
            case "stable" -> true;
            case "pulse", "fast" -> (tick / POWER_STRESS_INTERVAL) % 2 == 0;
            default -> {
                if (tick == 20) {
                    LogisticsMod.LOGGER.warn("Unknown render benchmark power stress mode '{}'", POWER_STRESS_MODE);
                }
                yield true;
            }
        };
        if (!POWER_STRESS_MODE.equals("stable") && !POWER_STRESS_MODE.equals("pulse") && !POWER_STRESS_MODE.equals("fast")) {
            return;
        }

        int powerTransitions = 0;
        int markingChanges = 0;
        int powerState = powered ? 1 : 0;
        if (level.getBlockEntity(POWER_STRESS_JUNCTION_POS) instanceof PowerJunctionBlockEntity junction) {
            IEnergyStorage storage = junction.networkEnergyStorage();
            if (powered) {
                // Fill through the real insert path. The per-call cap is the junction's normal input
                // limit, so repeat it; the total is still bounded by the junction capacity.
                while (storage.insert(PowerJunctionBlockEntity.CAPACITY, false) > 0) {}
            } else {
                storage.extract(storage.getAmount(), false);
            }
        }
        if (powerState != lastAppliedPowerState) {
            powerTransitions = 1;
            lastAppliedPowerState = powerState;
        }
        if (POWER_STRESS_MARKING) {
            for (int x = -49; x <= 50; x++) {
                for (int z = 0; z < 25; z++) {
                    BlockPos pos = new BlockPos(x, 101, z);
                    if (level.getBlockEntity(pos) instanceof PipeBlockEntity pipe) {
                        CompoundTag markingState = pipe.getOrCreateModuleState("pipemarkingmodule");
                        String color = powered ? "red" : "";
                        if (!color.equals(markingState.getString("pipe_color"))) {
                            markingState.putString("pipe_color", color);
                            pipe.setChanged();
                            level.sendBlockUpdated(pos, pipe.getBlockState(), pipe.getBlockState(), Block.UPDATE_ALL);
                            markingChanges++;
                        }
                    }
                }
            }
        }
        if (powerTransitions + markingChanges > 0) {
            LogisticsMod.LOGGER.info(
                    "Render benchmark appearance stress tick {}: {} power-energy transitions, {} marking changes",
                    tick, powerTransitions, markingChanges);
        }
    }

    /** Empty the dense fluid half once so drain benchmarks measure the render fade/stop transition. */
    @SuppressWarnings("unchecked")
    private static void drainFluidPipes(ServerLevel level) {
        if (PARCELS_FIELD == null) {
            LogisticsMod.LOGGER.warn("Render benchmark fluid drain is unavailable: parcel field lookup failed");
            return;
        }
        int drained = 0;
        try {
            for (int x = -49; x <= 50; x++) {
                for (int z = 0; z < 25; z++) {
                    BlockPos pos = new BlockPos(x, 101, z);
                    if (level.getBlockEntity(pos) instanceof FluidPipeBlockEntity pipe) {
                        List<TravelingFluid> parcels = (List<TravelingFluid>) PARCELS_FIELD.get(pipe);
                        if (!parcels.isEmpty()) {
                            parcels.clear();
                            // PR #34 maintains this aggregate incrementally; the benchmark-only
                            // destructive drain must reset it together with the reflected parcel list.
                            // The field is absent when this benchmark branch runs without that PR.
                            if (TOTAL_MILLIBUCKETS_FIELD != null) {
                                TOTAL_MILLIBUCKETS_FIELD.setLong(pipe, 0L);
                            }
                            pipe.setChanged();
                            drained++;
                        }
                        level.sendBlockUpdated(pos, pipe.getBlockState(), pipe.getBlockState(), Block.UPDATE_ALL);
                    }
                }
            }
        } catch (IllegalAccessException e) {
            LogisticsMod.LOGGER.warn("Render benchmark fluid drain failed", e);
            return;
        }
        LogisticsMod.LOGGER.info("Drained {} fluid pipes for render benchmark", drained);
    }

    private static Field parcelsField() {
        try {
            Field field = FluidPipeBlockEntity.class.getDeclaredField("parcels");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }


    private static Field totalMillibucketsField() {
        try {
            Field field = FluidPipeBlockEntity.class.getDeclaredField("totalMillibuckets");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * Fail closed unless the save directory explicitly opts in to destructive benchmark setup. The
     * marker file is copied with prepared benchmark world backups, but is absent from normal saves.
     */
    private static boolean isBenchmarkWorld(MinecraftServer server) {
        boolean marked = Files.isRegularFile(server.getWorldPath(LevelResource.ROOT).resolve(WORLD_MARKER_FILE));
        if (!marked && !warnedMissingMarker) {
            warnedMissingMarker = true;
            LogisticsMod.LOGGER.warn(
                    "Render benchmark world mutation/traffic is disabled because {} is missing in the world save",
                    WORLD_MARKER_FILE);
        }
        return marked;
    }


    /** Public cumulative counters sampled into dedicated-server metric windows. */
    static long representativeDrainedItems() {
        return representativeDrainedItems;
    }

    static long representativeProbeCompleted() {
        return representativeProbeCompleted;
    }

    static long representativeProbeFailed() {
        return representativeProbeFailed;
    }

    static long representativeProbeLatencyTicks() {
        return representativeProbeLatencyTicks;
    }

    /** One small but complete factory cell, repeated horizontally so the shared trunk stays congested. */
    private static void applyRepresentativeLayout(ServerLevel level) {
        fill(level, -55, 55, 99, 105, -55, 55, Blocks.AIR.defaultBlockState());
        fill(level, -55, 55, 100, 100, -55, 55, Blocks.STONE.defaultBlockState());
        representativeDrainedItems = 0;
        representativeProbeCompleted = 0;
        representativeProbeFailed = 0;
        representativeProbeLatencyTicks = 0;
        representativeProbeStartTicks = new int[REPRESENTATIVE_CELLS];
        java.util.Arrays.fill(representativeProbeStartTicks, -1);
        for (int cell = 0; cell < REPRESENTATIVE_CELLS; cell++) {
            placeRepresentativeCell(level, representativeBase(cell));
        }
        for (int cx = -4; cx <= 3; cx++) {
            for (int cz = -4; cz <= 3; cz++) {
                level.setChunkForced(cx, cz, true);
            }
        }
        LogisticsMod.LOGGER.info("Applied representative factory benchmark with {} cells", REPRESENTATIVE_CELLS);
    }

    private static BlockPos representativeBase(int cell) {
        return new BlockPos(-48 + (cell % 4) * 16, 101, -48 + (cell / 4) * 6);
    }

    private static void placeRepresentativeCell(ServerLevel level, BlockPos base) {
        int x = base.getX();
        int z = base.getZ();
        level.setBlock(base, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 1, 101, z), LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK4.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 2, 101, z), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 3, 101, z), LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 4, 101, z), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 5, 101, z), LogisticsPipe.BLOCK.CRAFTING_LOGISTICS_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 6, 101, z), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 7, 101, z), LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 8, 101, z), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 9, 101, z), LogisticsPipe.BLOCK.PROCESS_LOGISTICS_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 10, 101, z), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 11, 101, z), LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 12, 101, z), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE.defaultBlockState(), Block.UPDATE_ALL);

        level.setBlock(new BlockPos(x + 3, 101, z - 1), Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 5, 101, z - 1), Blocks.CRAFTER.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 7, 101, z - 1), Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 9, 101, z - 1), Blocks.BLAST_FURNACE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 11, 101, z - 1), Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 12, 101, z - 1), Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(x + 1, 102, z), LogisticsPipe.BLOCK.POWER_JUNCTION.defaultBlockState(), Block.UPDATE_ALL);

        if (level.getBlockEntity(base) instanceof ChestBlockEntity source) {
            stockRepresentativeSource(source);
        }
        constrainDestinationChest(level, new BlockPos(x + 3, 101, z - 1));
        constrainDestinationChest(level, new BlockPos(x + 7, 101, z - 1));
        constrainDestinationChest(level, new BlockPos(x + 11, 101, z - 1));
        if (level.getBlockEntity(new BlockPos(x + 1, 101, z)) instanceof PipeBlockEntity provider) {
            new ChassisInventory(provider).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));
        }
        configureSupplier(level, new BlockPos(x + 3, 101, z), "minecraft:cobblestone", 192);
        configureSupplier(level, new BlockPos(x + 7, 101, z), "minecraft:oak_planks", 128);
        configureSupplier(level, new BlockPos(x + 11, 101, z), "minecraft:iron_ingot", 128);
        configureCrafting(level, new BlockPos(x + 5, 101, z));
        configureProcess(level, new BlockPos(x + 9, 101, z));
        rechargeJunction(level, new BlockPos(x + 1, 102, z));
        if (level.getBlockEntity(new BlockPos(x + 9, 101, z - 1)) instanceof BlastFurnaceBlockEntity furnace) {
            furnace.setItem(1, new ItemStack(Items.COAL, 64));
        }
    }

    private static void configureSupplier(ServerLevel level, BlockPos pos, String itemId, int target) {
        if (!(level.getBlockEntity(pos) instanceof PipeBlockEntity entity)
                || !(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)
                || !(pipeBlock.getPipe() instanceof com.logistics.pipe.ItemPipe pipe)) {
            return;
        }
        SupplierModule supplier = pipe.getModule(SupplierModule.class, entity);
        if (supplier != null) {
            supplier.setSupplyConfig(entity.createContext(), 0, itemId, target);
        }
    }

    private static void configureCrafting(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof PipeBlockEntity entity)
                || !(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)
                || !(pipeBlock.getPipe() instanceof com.logistics.pipe.ItemPipe pipe)) {
            return;
        }
        CraftingModule crafting = pipe.getModule(CraftingModule.class, entity);
        if (crafting != null) {
            PipeContext ctx = entity.createContext();
            crafting.setIngredient(ctx, 0, "minecraft:oak_log", 1);
            crafting.setResult(ctx, "minecraft:oak_planks", 4);
        }
    }

    private static void configureProcess(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof PipeBlockEntity entity)
                || !(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)
                || !(pipeBlock.getPipe() instanceof com.logistics.pipe.ItemPipe pipe)) {
            return;
        }
        ProcessModule process = pipe.getModule(ProcessModule.class, entity);
        if (process != null) {
            PipeContext ctx = entity.createContext();
            process.setInput(ctx, 0, "minecraft:raw_iron", 1, "");
            process.setOutput(ctx, 0, "minecraft:iron_ingot", 1);
        }
    }

    /** Infinite boundary chests and limited drains make continuous orders with real inventory backpressure. */
    private static void maintainRepresentativeFactory(ServerLevel level, int tick) {
        if (tick % REPRESENTATIVE_DRAIN_INTERVAL == 0) {
            for (int cell = 0; cell < REPRESENTATIVE_CELLS; cell++) {
                BlockPos base = representativeBase(cell);
                if (level.getBlockEntity(base) instanceof ChestBlockEntity source) {
                    stockRepresentativeSource(source);
                }
                rechargeJunction(level, base.offset(1, 1, 0));
                if (level.getBlockEntity(base.offset(9, 0, -1)) instanceof BlastFurnaceBlockEntity furnace
                        && furnace.getItem(1).getCount() < 32) {
                    furnace.setItem(1, new ItemStack(Items.COAL, 64));
                }
                representativeDrainedItems += drainItems(level, base.offset(3, 0, -1), Items.COBBLESTONE, 16);
                representativeDrainedItems += drainItems(level, base.offset(7, 0, -1), Items.OAK_PLANKS, 8);
                representativeDrainedItems += drainItems(level, base.offset(11, 0, -1), Items.IRON_INGOT, 8);
            }
        }
        for (int cell = 0; cell < REPRESENTATIVE_CELLS; cell++) {
            maintainRepresentativeProbe(level, cell, tick);
        }
    }

    /** A one-redstone manual order measures end-to-end latency without changing the transport model. */
    private static void maintainRepresentativeProbe(ServerLevel level, int cell, int tick) {
        if (cell >= representativeProbeStartTicks.length) return;
        BlockPos base = representativeBase(cell);
        BlockPos requesterPos = base.offset(12, 0, 0);
        BlockPos probeChestPos = base.offset(12, 0, -1);
        int started = representativeProbeStartTicks[cell];
        if (started >= 0) {
            if (countItems(level, probeChestPos, Items.REDSTONE) > 0) {
                representativeProbeCompleted++;
                representativeProbeLatencyTicks += tick - started;
                representativeProbeStartTicks[cell] = -1;
            } else if (tick - started > REPRESENTATIVE_PROBE_INTERVAL) {
                representativeProbeFailed++;
                representativeProbeStartTicks[cell] = -1;
            }
            return;
        }
        if (tick % REPRESENTATIVE_PROBE_INTERVAL != REPRESENTATIVE_DRAIN_INTERVAL) {
            return;
        }
        if (level.getBlockEntity(probeChestPos) instanceof ChestBlockEntity probeChest) {
            for (int slot = 0; slot < probeChest.getContainerSize(); slot++) {
                ItemStack stack = probeChest.getItem(slot);
                if (stack.is(Items.REDSTONE)) {
                    representativeDrainedItems += stack.getCount();
                    probeChest.setItem(slot, ItemStack.EMPTY);
                }
            }
        }
        if (!(level.getBlockEntity(requesterPos) instanceof PipeBlockEntity entity)
                || !(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)
                || !(pipeBlock.getPipe() instanceof com.logistics.pipe.ItemPipe pipe)) {
            return;
        }
        RequesterModule requester = pipe.getModule(RequesterModule.class, entity);
        if (requester == null) return;
        OrderRequestResult result = requester.requestItem(entity.createContext(), new ItemStack(Items.REDSTONE), 1);
        if (result.status() == OrderRequestResult.Status.ACCEPTED) {
            representativeProbeStartTicks[cell] = tick;
        } else if (tick > REPRESENTATIVE_PROBE_INTERVAL) {
            representativeProbeFailed++;
        }
    }


    /** Leave one open destination slot so demand continues against real inventory capacity. */
    private static void constrainDestinationChest(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return;
        for (int slot = 1; slot < chest.getContainerSize(); slot++) {
            chest.setItem(slot, new ItemStack(Items.STONE, 64));
        }
    }

    private static void stockRepresentativeSource(ChestBlockEntity source) {
        source.setItem(0, new ItemStack(Items.OAK_LOG, 64));
        source.setItem(1, new ItemStack(Items.COBBLESTONE, 64));
        source.setItem(2, new ItemStack(Items.RAW_IRON, 64));
        source.setItem(3, new ItemStack(Items.REDSTONE, 64));
    }

    private static void rechargeJunction(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof PowerJunctionBlockEntity junction) {
            IEnergyStorage storage = junction.networkEnergyStorage();
            while (storage.insert(PowerJunctionBlockEntity.CAPACITY, false) > 0) {}
        }
    }

    private static int drainItems(ServerLevel level, BlockPos pos, net.minecraft.world.item.Item item, int maximum) {
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return 0;
        int remaining = maximum;
        int drained = 0;
        for (int slot = 0; slot < chest.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = chest.getItem(slot);
            if (!stack.is(item)) continue;
            int amount = Math.min(remaining, stack.getCount());
            stack.shrink(amount);
            if (stack.isEmpty()) chest.setItem(slot, ItemStack.EMPTY);
            remaining -= amount;
            drained += amount;
        }
        return drained;
    }

    private static int countItems(ServerLevel level, BlockPos pos, net.minecraft.world.item.Item item) {
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return 0;
        int count = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    /** Inclusive x/z bounds for the item and fluid grids: x0, x1, item z0/z1, fluid z0/z1. */
    private static int[] pipeGridBounds(String scale) {
        return switch (scale) {
            case "empty" -> new int[]{0, 0, 0, 0, 0, 0};
            case "100" -> new int[]{-4, 5, -5, -1, 0, 4};
            case "1000" -> new int[]{-24, 25, -10, -1, 0, 9};
            case "5000", "powerstress" -> new int[]{-49, 50, -25, -1, 0, 24};
            case "10000" -> new int[]{-49, 50, -50, -1, 0, 49};
            default -> null;
        };
    }

    /** Rebuild the fixed benchmark platform at server tick 1, after the overworld chunks exist. */
    private static void applyScale(ServerLevel level, String scale) {
        if (scale.equals("appearance")) {
            applyAppearanceLayout(level);
            return;
        }
        if (scale.equals("representative")) {
            applyRepresentativeLayout(level);
            return;
        }
        int[] grid = pipeGridBounds(scale);
        if (grid == null) {
            LogisticsMod.LOGGER.warn("Unknown render benchmark scale '{}'", scale);
            return;
        }
        int itemX0 = grid[0];
        int itemX1 = grid[1];
        int itemZ0 = grid[2];
        int itemZ1 = grid[3];
        int fluidZ0 = grid[4];
        int fluidZ1 = grid[5];

        fill(level, -55, 55, 99, 105, -55, 55, Blocks.AIR.defaultBlockState());
        fill(level, -55, 55, 100, 100, -55, 55, Blocks.STONE.defaultBlockState());
        if (scale.equals("powerstress")) {
            fill(level, itemX0, itemX1, 101, 101, itemZ0, itemZ1,
                    LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE.defaultBlockState());
            fill(level, itemX0, itemX1, 101, 101, fluidZ0, fluidZ1,
                    LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState());
            level.setBlock(POWER_STRESS_JUNCTION_POS, LogisticsPipe.BLOCK.POWER_JUNCTION.defaultBlockState(), Block.UPDATE_ALL);
        } else if (!scale.equals("empty")) {
            fill(level, itemX0, itemX1, 101, 101, itemZ0, itemZ1,
                    LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState());
            fill(level, itemX0, itemX1, 101, 101, fluidZ0, fluidZ1,
                    LogisticsPipe.BLOCK.COPPER_FLUID_PIPE.defaultBlockState());
        }
        // Dedicated-server benchmarks have no nearby player to keep the platform entity-ticking.
        // Force exactly the generated rectangle's chunks; normal worlds never execute this dev-only path.
        for (int cx = -4; cx <= 3; cx++) {
            for (int cz = -4; cz <= 3; cz++) {
                level.setChunkForced(cx, cz, true);
            }
        }
        LogisticsMod.LOGGER.info("Applied render benchmark scale {}", scale);
    }


    /** Small representative rows used for visual contract screenshots rather than throughput measurement. */
    private static void applyAppearanceLayout(ServerLevel level) {
        fill(level, -55, 55, 99, 105, -55, 55, Blocks.AIR.defaultBlockState());
        fill(level, -55, 55, 100, 100, -55, 55, Blocks.STONE.defaultBlockState());
        for (int x = -4; x <= 4; x++) {
            setPipe(level, x, -6, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE.defaultBlockState());
            setPipe(level, x, -5, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE.defaultBlockState()
                    .setValue(PipeBlock.POWERED, x >= 0));
            setPipe(level, x, -4, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState());
            setPipe(level, x, -3, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState());
            setPipe(level, x, -2, LogisticsPipe.BLOCK.ITEM_FILTER_PIPE.defaultBlockState());
            setPipe(level, x, -1, LogisticsPipe.BLOCK.ITEM_MERGER_PIPE.defaultBlockState());
        }
        String[] markingColors = {"", "red", "blue", "green", "yellow", "orange", "purple", "white", "black"};
        // Keep the powered half of the gold row redstone-powered without covering the pipe row.
        for (int x = 0; x <= 4; x++) {
            level.setBlock(new BlockPos(x, 100, -5), Blocks.REDSTONE_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
        }
        // Power the contiguous Basic Logistics Pipe network through a real junction hidden in the floor.
        level.setBlock(new BlockPos(-4, 100, -6), LogisticsPipe.BLOCK.POWER_JUNCTION.defaultBlockState(), Block.UPDATE_ALL);
        if (level.getBlockEntity(new BlockPos(-4, 100, -6)) instanceof PowerJunctionBlockEntity junction) {
            IEnergyStorage storage = junction.networkEnergyStorage();
            while (storage.insert(PowerJunctionBlockEntity.CAPACITY, false) > 0) {}
        }
        for (int x = -4; x <= 4; x++) {
            int oxidationStage = x < -1 ? 0 : x <= 1 ? 2 : 3;
            mutatePipe(level, x, -4, pipe -> {
                pipe.getOrCreateModuleState("weatheringmodule").putInt("oxidation_stage", oxidationStage);
                return true;
            });
            String color = markingColors[x + 4];
            mutatePipe(level, x, -3, pipe -> {
                pipe.getOrCreateModuleState("pipemarkingmodule").putString("pipe_color", color);
                return true;
            });
            mutatePipe(level, x, -1, pipe -> {
                pipe.getOrCreateModuleState("mergermodule").putString("output_direction", String.valueOf(Direction.EAST.get3DDataValue()));
                return true;
            });
        }
        LogisticsMod.LOGGER.info("Applied render benchmark scale appearance");
    }

    private static void setPipe(ServerLevel level, int x, int z, net.minecraft.world.level.block.state.BlockState state) {
        level.setBlock(new BlockPos(x, 101, z), state, Block.UPDATE_ALL);
    }

    private static void mutatePipe(ServerLevel level, int x, int z, java.util.function.Function<PipeBlockEntity, Boolean> mutation) {
        BlockPos pos = new BlockPos(x, 101, z);
        if (level.getBlockEntity(pos) instanceof PipeBlockEntity pipe && mutation.apply(pipe)) {
            pipe.setChanged();
            level.sendBlockUpdated(pos, pipe.getBlockState(), pipe.getBlockState(), Block.UPDATE_ALL);
        }
    }

    private static void fill(
            ServerLevel level,
            int x0,
            int x1,
            int y0,
            int y1,
            int z0,
            int z1,
            net.minecraft.world.level.block.state.BlockState state) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    level.setBlock(pos.set(x, y, z), state, Block.UPDATE_ALL);
                }
            }
        }
    }
}

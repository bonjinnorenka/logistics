package com.logistics.neoforge.benchmark;

import com.logistics.LogisticsCore;
import com.logistics.LogisticsMod;
import com.logistics.LogisticsPipe;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.fluids.SimpleFluidKey;
import com.logistics.core.lib.pipe.TravelingFluid;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.PipeBlock;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Optional deterministic world/traffic generator for the pipe render benchmark. Layout generation is
 * enabled with {@code -Dlogistics.renderBenchmarkScale=empty|100|1000|5000}; traffic is enabled with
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
    private static final String WORLD_MARKER_FILE = "logistics-render-benchmark-world.marker";
    private static final String LAYOUT_MARKER_FILE = "logistics-render-benchmark-layout.marker";
    private static final BlockPos POWER_STRESS_JUNCTION_POS = new BlockPos(0, 102, -10);

    private static boolean warnedMissingMarker;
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
        for (int x = -49; x <= 50; x++) {
            for (int z = -25; z < 0; z++) {
                BlockEntity blockEntity = level.getBlockEntity(new BlockPos(x, 101, z));
                if (blockEntity instanceof PipeBlockEntity pipe && pipe.getTravelingItems().isEmpty()) {
                    pipe.forceAddItem(
                            new TravelingItem(new ItemStack(Items.DIAMOND), Direction.EAST, 0.05f),
                            Direction.WEST);
                }
            }
            for (int z = 0; z < 25; z++) {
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

    /** Rebuild the fixed benchmark platform at server tick 1, after the overworld chunks exist. */
    private static void applyScale(ServerLevel level, String scale) {
        if (scale.equals("appearance")) {
            applyAppearanceLayout(level);
            return;
        }
        int itemX0;
        int itemX1;
        int itemZ0;
        int itemZ1;
        int fluidZ0;
        int fluidZ1;
        switch (scale) {
            case "empty" -> {
                itemX0 = itemX1 = itemZ0 = itemZ1 = fluidZ0 = fluidZ1 = 0;
            }
            case "100" -> {
                itemX0 = -4;
                itemX1 = 5;
                itemZ0 = -5;
                itemZ1 = -1;
                fluidZ0 = 0;
                fluidZ1 = 4;
            }
            case "1000" -> {
                itemX0 = -24;
                itemX1 = 25;
                itemZ0 = -10;
                itemZ1 = -1;
                fluidZ0 = 0;
                fluidZ1 = 9;
            }
            case "5000", "powerstress" -> {
                itemX0 = -49;
                itemX1 = 50;
                itemZ0 = -25;
                itemZ1 = -1;
                fluidZ0 = 0;
                fluidZ1 = 24;
            }
            default -> {
                LogisticsMod.LOGGER.warn("Unknown render benchmark scale '{}'", scale);
                return;
            }
        }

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

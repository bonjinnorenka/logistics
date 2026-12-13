package com.logistics.pipe.render;

import com.logistics.LogisticsMod;
import com.logistics.LogisticsPipe;
import com.logistics.core.lib.fluids.SimpleFluidKey;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;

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
    private static final String SCALE = System.getProperty("logistics.renderBenchmarkScale", "");

    private RenderBenchmarkTraffic() {}

    public static boolean active() {
        return ENABLED || !SCALE.isEmpty();
    }

    public static void onServerTick(MinecraftServer server) {
        if (!ENABLED && SCALE.isEmpty()) {
            return;
        }
        ServerLevel level = server.overworld();
        if (server.getTickCount() == 1 && !SCALE.isEmpty()) {
            applyScale(level, SCALE);
        }
        if (!ENABLED || server.getTickCount() % INJECTION_INTERVAL_TICKS != 0) {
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

    /** Rebuild the fixed benchmark platform at server tick 1, after the overworld chunks exist. */
    private static void applyScale(ServerLevel level, String scale) {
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
            case "5000" -> {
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
        if (!scale.equals("empty")) {
            fill(level, itemX0, itemX1, 101, 101, itemZ0, itemZ1,
                    LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState());
            fill(level, itemX0, itemX1, 101, 101, fluidZ0, fluidZ1,
                    LogisticsPipe.BLOCK.COPPER_FLUID_PIPE.defaultBlockState());
        }
        LogisticsMod.LOGGER.info("Applied render benchmark scale {}", scale);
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

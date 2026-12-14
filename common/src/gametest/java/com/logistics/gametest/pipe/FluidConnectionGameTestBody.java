package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.fluids.SimpleFluidKey;
import com.logistics.core.lib.pipe.TravelingFluid;
import com.logistics.pipe.block.FluidConnection;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.material.Fluids;
import java.lang.reflect.Field;
import java.util.List;

public class FluidConnectionGameTestBody {

    /**
     * Two fluid extractors placed side by side must not connect to each other — each extractor is an
     * independent endpoint that only reaches its source handler and downstream transport pipes.
     * Regression test for #676.
     */
    public static void fluidExtractorsDoNotConnectToEachOther(GameTestHelper context) {
        BlockPos a = new BlockPos(0, 1, 0);
        BlockPos b = a.east();
        context.setBlock(a, LogisticsPipe.BLOCK.FLUID_EXTRACTOR_PIPE);
        context.setBlock(b, LogisticsPipe.BLOCK.FLUID_EXTRACTOR_PIPE);

        context.succeedWhen(() -> {
            FluidPipeBlockEntity pipe = (FluidPipeBlockEntity) context.getBlockEntity(a);
            context.assertTrue(pipe != null, "Fluid extractor should have a block entity");
            context.assertTrue(
                    pipe.connection(Direction.EAST) == FluidConnection.NONE,
                    "Fluid extractors must not connect to each other");
        });
    }

    /**
     * A fluid extractor still connects to a downstream transport pipe (positive control for the
     * connection veto above).
     */
    public static void fluidExtractorConnectsToTransportPipe(GameTestHelper context) {
        BlockPos a = new BlockPos(0, 1, 0);
        BlockPos b = a.east();
        context.setBlock(a, LogisticsPipe.BLOCK.FLUID_EXTRACTOR_PIPE);
        context.setBlock(b, LogisticsPipe.BLOCK.STONE_FLUID_PIPE);

        context.succeedWhen(() -> {
            FluidPipeBlockEntity pipe = (FluidPipeBlockEntity) context.getBlockEntity(a);
            context.assertTrue(pipe != null, "Fluid extractor should have a block entity");
            context.assertTrue(
                    pipe.connection(Direction.EAST) == FluidConnection.PIPE,
                    "Fluid extractor should connect to a transport pipe");
        });
    }
    /** Merge and NBT-load paths must keep the incremental total identical to the authoritative parcels. */
    public static void fluidTotalSurvivesMergeAndNbtLoad(GameTestHelper context) {
        BlockPos pos = new BlockPos(0, 1, 0);
        context.setBlock(pos, LogisticsPipe.BLOCK.STONE_FLUID_PIPE);
        FluidPipeBlockEntity pipe = (FluidPipeBlockEntity) context.getBlockEntity(pos);
        SimpleFluidKey water = SimpleFluidKey.of(Fluids.WATER);

        pipe.acceptFluid(water, 100, Direction.WEST);
        pipe.acceptFluid(water, 50, Direction.WEST);
        context.assertTrue(pipe.totalMillibuckets() == 150, "merged insertion total mismatch");
        assertFluidAggregateMatchesParcels(context, pipe);

        CompoundTag saved = pipe.saveWithFullMetadata(context.getLevel().registryAccess());
        pipe.loadCustomOnly(saved, context.getLevel().registryAccess());
        context.assertTrue(pipe.totalMillibuckets() == 150, "NBT total mismatch");
        assertFluidAggregateMatchesParcels(context, pipe);
        context.succeed();
    }

    /** Partial transfer into a congested neighbour must not desynchronise either incremental total. */
    public static void fluidTotalSurvivesPartialTransferBackpressure(GameTestHelper context) {
        BlockPos sourcePos = new BlockPos(0, 1, 0);
        BlockPos targetPos = sourcePos.east();
        context.setBlock(sourcePos, LogisticsPipe.BLOCK.STONE_FLUID_PIPE);
        context.setBlock(targetPos, LogisticsPipe.BLOCK.STONE_FLUID_PIPE);
        FluidPipeBlockEntity source = (FluidPipeBlockEntity) context.getBlockEntity(sourcePos);
        FluidPipeBlockEntity target = (FluidPipeBlockEntity) context.getBlockEntity(targetPos);
        SimpleFluidKey water = SimpleFluidKey.of(Fluids.WATER);

        context.runAfterDelay(5, () -> {
            target.acceptFluid(water, 230, Direction.WEST);
            setFluidCountdowns(target, 60);
            source.acceptFluid(water, 200, Direction.WEST);
            context.runAfterDelay(30, () -> {
                long total = source.totalMillibuckets() + target.totalMillibuckets();
                context.assertTrue(total == 430, "fluid conservation mismatch: " + total);
                context.assertTrue(target.totalMillibuckets() > 230,
                        "congested target should receive a partial transfer");
                assertFluidAggregateMatchesParcels(context, source);
                assertFluidAggregateMatchesParcels(context, target);
                context.succeed();
            });
        });
    }


    @SuppressWarnings("unchecked")
    private static void setFluidCountdowns(FluidPipeBlockEntity pipe, int countdown) {
        try {
            Field parcelsField = FluidPipeBlockEntity.class.getDeclaredField("parcels");
            parcelsField.setAccessible(true);
            Field countdownField = TravelingFluid.class.getDeclaredField("countdown");
            countdownField.setAccessible(true);
            for (TravelingFluid parcel : (List<TravelingFluid>) parcelsField.get(pipe)) {
                countdownField.setInt(parcel, countdown);
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("fluid countdown test setup reflection failed", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertFluidAggregateMatchesParcels(GameTestHelper context, FluidPipeBlockEntity pipe) {
        try {
            Field field = FluidPipeBlockEntity.class.getDeclaredField("parcels");
            field.setAccessible(true);
            long actual = 0;
            for (TravelingFluid parcel : (List<TravelingFluid>) field.get(pipe)) {
                actual += parcel.amount();
            }
            context.assertTrue(pipe.totalMillibuckets() == actual,
                    "cached fluid total " + pipe.totalMillibuckets() + " != parcel sum " + actual);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("fluid parcel invariant reflection failed", e);
        }
    }

}

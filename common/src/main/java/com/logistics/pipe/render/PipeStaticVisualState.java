package com.logistics.pipe.render;

import com.logistics.LogisticsMod;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.pipe.CoreDecoration;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.resource.ResourceId;
import com.logistics.pipe.FluidPipe;
import com.logistics.pipe.ItemPipe;
import com.logistics.pipe.block.FluidConnection;
import com.logistics.pipe.block.FluidPipeBlock;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Immutable snapshot of the pipe geometry that depends only on pipe state, not on the payload
 * moving through it. Client block entities publish this after each sync; the NeoForge chunk model
 * can then read one volatile reference from a mesh-building thread without evaluating modules there.
 */
public final class PipeStaticVisualState {
    private static final String FLUID_MODEL_PREFIX = "block/pipe/";

    /** One core/arm/decoration part. Colors are RGB; the alpha channel is added when quads are baked. */
    public record Part(ResourceId modelId, int color, @Nullable Direction armDirection) {
        public Part {
            color &= 0xFFFFFF;
        }
    }

    private final List<Part> parts;
    private final BlockState sourceState;

    private PipeStaticVisualState(List<Part> parts, BlockState sourceState) {
        this.parts = List.copyOf(parts);
        this.sourceState = sourceState;
    }

    public List<Part> parts() {
        return parts;
    }

    /** The block state whose properties were visible when this snapshot was collected. */
    public BlockState sourceState() {
        return sourceState;
    }

    public static PipeStaticVisualState empty(BlockState sourceState) {
        return new PipeStaticVisualState(List.of(), sourceState);
    }

    public static PipeStaticVisualState forItemPipe(PipeBlockEntity entity) {
        BlockState state = entity.getBlockState();
        if (!(state.getBlock() instanceof PipeBlock pipeBlock) || entity.getLevel() == null) {
            return empty(state);
        }
        ItemPipe pipe = pipeBlock.getPipe();
        if (pipe == null) {
            return empty(state);
        }

        PipeContext ctx = entity.createContext();
        List<Part> parts = new ArrayList<>();
        Integer coreTint = pipe.getCoreTint(ctx);
        parts.add(new Part(pipe.getCoreModelId(ctx), coreTint != null ? coreTint : 0xFFFFFF, null));
        for (CoreDecoration decoration : pipe.getCoreDecorations(ctx)) {
            parts.add(new Part(decoration.modelId(), decoration.color(), null));
        }

        for (Direction direction : Direction.values()) {
            if (entity.getCachedConnectionType(direction) == PipeConnection.Type.NONE) {
                continue;
            }
            Integer armTint = pipe.getArmTint(ctx, direction);
            parts.add(new Part(
                    pipe.getPipeArm(ctx, direction),
                    armTint != null ? armTint : 0xFFFFFF,
                    direction));
            for (ResourceId decoration : pipe.getPipeDecorations(ctx, direction)) {
                parts.add(new Part(decoration, 0xFFFFFF, direction));
            }
        }
        return new PipeStaticVisualState(parts, state);
    }

    public static PipeStaticVisualState forFluidPipe(FluidPipeBlockEntity entity) {
        BlockState state = entity.getBlockState();
        if (!(state.getBlock() instanceof FluidPipeBlock) || entity.getLevel() == null) {
            return empty(state);
        }
        FluidPipe def = entity.fluidPipe();
        List<Part> parts = new ArrayList<>();
        String base = def != null ? def.modelBase() : "";
        Direction feature = def != null && def.usesFeatureFace() ? entity.featureDirection() : null;
        PipeContext ctx = def != null ? entity.createContext() : null;

        ResourceId coreOverride = ctx != null ? def.coreModelOverride(ctx) : null;
        parts.add(new Part(
                coreOverride != null ? coreOverride : fluidModel(base + "_core"),
                0xFFFFFF,
                null));
        if (ctx != null) {
            for (CoreDecoration decoration : def.getCoreDecorations(ctx)) {
                parts.add(new Part(decoration.modelId(), decoration.color(), null));
            }
        }
        for (Direction direction : Direction.values()) {
            if (entity.connection(direction) == FluidConnection.NONE) {
                continue;
            }
            ResourceId armOverride = ctx != null ? def.armModelOverride(ctx, direction) : null;
            if (armOverride != null) {
                parts.add(new Part(armOverride, 0xFFFFFF, direction));
            } else {
                String armBase = direction == feature ? base + "_feature" : base + "_arm";
                parts.add(new Part(fluidModel(armBase), 0xFFFFFF, direction));
            }
        }
        return new PipeStaticVisualState(parts, state);
    }

    private static ResourceId fluidModel(String base) {
        return LogisticsMod.modId(FLUID_MODEL_PREFIX + base);
    }

    /** Visual output equality intentionally excludes {@link #sourceState}; it is invalidation input only. */
    @Override
    public boolean equals(Object other) {
        return this == other
                || other instanceof PipeStaticVisualState state && parts.equals(state.parts);
    }

    @Override
    public int hashCode() {
        return Objects.hash(parts);
    }
}

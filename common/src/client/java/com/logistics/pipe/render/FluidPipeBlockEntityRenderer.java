package com.logistics.pipe.render;

import com.logistics.core.config.ClientRenderSettings;
import com.logistics.core.lib.client.render.FluidBoxRenderer;
import com.logistics.core.lib.pipe.FluidColumnGeometry;
import com.logistics.pipe.block.FluidConnection;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Renders only the fluid contained in fluid pipes. Static pipe bodies and connection arms are
 * rendered by the NeoForge chunk mesh model; this renderer performs no body-model collection,
 * sprite lookup, or buffer acquisition for empty pipes.
 */
public class FluidPipeBlockEntityRenderer implements BlockEntityRenderer<FluidPipeBlockEntity> {

    // Pipe geometry in block units: the core spans 4..12 px (0.25..0.75); arms run from the core face
    // to the block edge. The fluid is inset 0.1 px from the inner walls on all four longitudinal sides.
    private static final float INSET = 0.1F / 16F;
    private static final float CORE_MIN = 4.0F / 16F;
    private static final float CORE_MAX = 12.0F / 16F;
    private static final float A = CORE_MIN + INSET; // inset inner wall (low side)
    private static final float B = CORE_MAX - INSET; // inset inner wall (high side)
    // Minimum fluid thickness/width to draw; below this it reads as a flat plane / hairline, so skip it.
    private static final float MIN_VISIBLE_THICKNESS = 0.4F / 16F;
    // Vertical columns use UVs from their shrinking cross-section; skip before they collapse below one pixel.
    private static final float MIN_VISIBLE_COLUMN_WIDTH = 1.0F / 16F;
    // Floor for the horizontal rising-level thickness when the pipe holds any fluid. A linear level vanishes at
    // a few percent fill (a 20 mB pulse is ~0.6 px), whereas the vertical column stays visible via its
    // area-proportional (sqrt) width — this keeps a small moving pulse readable in horizontal runs too.
    private static final float MIN_FLUID_LEVEL = 1.5F / 16F;
    // Half the inset cross-section — the column's half-width when the pipe is full.
    private static final float MAX_HALF_WIDTH = (B - A) / 2.0F;
    // A pipe with less display fill than this reads as empty (the eased fill decays toward 0 but never hits it).
    private static final float EMPTY_EPSILON = 0.004F;

    public FluidPipeBlockEntityRenderer(BlockEntityRendererProvider.Context ctx) {}

    @Override
    public boolean shouldRender(FluidPipeBlockEntity entity, Vec3 cameraPos) {
        double distance = ClientRenderSettings.dynamicRenderDistance();
        double dx = entity.getBlockPos().getX() + 0.5 - cameraPos.x;
        double dy = entity.getBlockPos().getY() + 0.5 - cameraPos.y;
        double dz = entity.getBlockPos().getZ() + 0.5 - cameraPos.z;
        return ClientRenderSettings.renderTransportFluids()
                && entity.hasDisplayFluidForRender()
                && dx * dx + dy * dy + dz * dz <= distance * distance;
    }

    @Override
    public void render(
            FluidPipeBlockEntity entity,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay) {

        RenderBenchmark.recordFluidBerCall();
        long benchmarkStart = RenderBenchmark.start();
        boolean renderedFluid = false;
        try {
            Level level = entity.getLevel();
            if (level == null
                    || !ClientRenderSettings.renderTransportFluids()
                    || !ClientRenderSettings.withinDynamicRenderDistance(entity.getBlockPos())) {
                return;
            }

            renderedFluid = renderFluid(entity, poseStack, bufferSource, packedLight, level, partialTick);
        } finally {
            RenderBenchmark.endFluidPipe(benchmarkStart, renderedFluid);
        }
    }

    private boolean renderFluid(
            FluidPipeBlockEntity entity,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int light,
            Level level,
            float partialTick) {
        long amount = entity.totalMillibuckets();
        long capacity = entity.capacityMillibuckets();
        float target = amount > 0 && capacity > 0 ? Math.min(1.0F, (float) amount / capacity) : 0.0F;
        // Ease toward the (coarsely synced) target so the fill moves fluidly between steps instead of jittering.
        float nowTicks = level.getGameTime() + partialTick;
        float ratio = entity.advanceDisplayFill(target, nowTicks);
        if (ratio <= EMPTY_EPSILON) {
            return false;
        }

        boolean[] connectedArms = new boolean[6];
        for (Direction direction : Direction.values()) {
            connectedArms[direction.get3DDataValue()] = entity.connection(direction) != FluidConnection.NONE;
        }

        FluidBoxRenderer.Appearance appearance =
                FluidBoxRenderer.resolve(entity.advanceDisplayFluid().getFluid(), level, entity.getBlockPos());
        if (appearance == null) {
            return false;
        }
        TextureAtlasSprite sprite = appearance.sprite();
        int color = FluidBoxRenderer.opaque(appearance.tint());
        VertexConsumer buffer = bufferSource.getBuffer(RenderType.translucent());

        float coreBottom = CORE_MIN + INSET;
        float coreTop = CORE_MAX - INSET;
        float floor = INSET;
        float ceiling = 1.0F - INSET;

        boolean down = connectedArms[Direction.DOWN.get3DDataValue()];
        boolean up = connectedArms[Direction.UP.get3DDataValue()];
        boolean hasVertical = down || up;
        boolean hasHorizontal = connectedArms[Direction.NORTH.get3DDataValue()]
                || connectedArms[Direction.SOUTH.get3DDataValue()]
                || connectedArms[Direction.WEST.get3DDataValue()]
                || connectedArms[Direction.EAST.get3DDataValue()];

        // Vertical run: an expanding column whose square cross-section grows from the center toward the
        // walls as it fills (area-proportional, so the cross-section tracks %full). Its vertical extent
        // spans only the connected arms: down-only fills the down arm (floor..coreBottom), up-only fills
        // the up arm (coreBottom..ceiling), both span the whole block.
        if (hasVertical) {
            float halfWidth = FluidColumnGeometry.halfWidth(ratio, MAX_HALF_WIDTH);
            if (halfWidth * 2.0F >= MIN_VISIBLE_COLUMN_WIDTH) {
                float columnBottom = down ? floor : coreBottom;
                float columnTop = up ? ceiling : coreBottom;
                float c0 = 0.5F - halfWidth;
                float c1 = 0.5F + halfWidth;
                FluidBoxRenderer.renderBox(
                        poseStack.last(), buffer, sprite, color, light,
                        c0, columnBottom, c0, c1, columnTop, c1, true, true);
            }
        }

        // Horizontal run (and the isolated-pipe core): a rising level over the core span, floored to a
        // visible thickness so a small pulse reads here the way the sqrt column keeps it visible vertically.
        float surface = Math.max(
                FluidColumnGeometry.surface(ratio, coreBottom, coreTop), coreBottom + MIN_FLUID_LEVEL);
        if (surface - coreBottom >= MIN_VISIBLE_THICKNESS) {
            // Core level-box: bridges horizontal arms through the core / shows a lone pipe's level. Skipped
            // only for a purely vertical run (the narrow column already represents that fluid); any
            // horizontal arm needs the level-box so the arm fluid connects across the core.
            if (hasHorizontal || !hasVertical) {
                FluidBoxRenderer.renderBox(
                        poseStack.last(), buffer, sprite, color, light,
                        A, coreBottom, A, B, surface, B, true, true);
            }
            if (hasHorizontal) {
                renderHorizontalArm(connectedArms, poseStack, buffer, sprite, color, light, Direction.NORTH, coreBottom, surface);
                renderHorizontalArm(connectedArms, poseStack, buffer, sprite, color, light, Direction.SOUTH, coreBottom, surface);
                renderHorizontalArm(connectedArms, poseStack, buffer, sprite, color, light, Direction.WEST, coreBottom, surface);
                renderHorizontalArm(connectedArms, poseStack, buffer, sprite, color, light, Direction.EAST, coreBottom, surface);
            }
        }
        return true;
    }

    private static void renderHorizontalArm(
            boolean[] connectedArms, PoseStack poseStack, VertexConsumer buffer,
            TextureAtlasSprite sprite, int color, int light, Direction direction, float hBottom, float hTop) {
        if (!connectedArms[direction.get3DDataValue()]) {
            return;
        }
        float x0;
        float z0;
        float x1;
        float z1;
        switch (direction) {
            case NORTH -> { x0 = A; z0 = 0.0F; x1 = B; z1 = A; }
            case SOUTH -> { x0 = A; z0 = B; x1 = B; z1 = 1.0F; }
            case WEST -> { x0 = 0.0F; z0 = A; x1 = A; z1 = B; }
            case EAST -> { x0 = B; z0 = A; x1 = 1.0F; z1 = B; }
            default -> { return; }
        }
        FluidBoxRenderer.renderBox(poseStack.last(), buffer, sprite, color, light, x0, hBottom, z0, x1, hTop, z1, true, true);
    }

}

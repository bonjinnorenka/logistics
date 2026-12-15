package com.logistics.pipe.render;

import com.logistics.core.DebugLog;
import com.logistics.core.config.ClientRenderSettings;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.ItemPipe;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Renders items traveling through item pipes. Static pipe cores, arms, decorations, markings,
 * and power-state overlays are rendered by the NeoForge chunk mesh model instead; this renderer
 * exits before allocating render state or buffers for empty pipes.
 */
public class PipeBlockEntityRenderer implements BlockEntityRenderer<PipeBlockEntity> {
    private static final float BLOCK_OFFSET = 0.3125f;
    private static final float ITEM_OFFSET = 0.375f;

    private final RenderProfiler profiler = new RenderProfiler();

    public PipeBlockEntityRenderer(BlockEntityRendererProvider.Context ctx) {
    }

    @Override
    public boolean shouldRender(PipeBlockEntity entity, Vec3 cameraPos) {
        double distance = ClientRenderSettings.dynamicRenderDistance();
        double dx = entity.getBlockPos().getX() + 0.5 - cameraPos.x;
        double dy = entity.getBlockPos().getY() + 0.5 - cameraPos.y;
        double dz = entity.getBlockPos().getZ() + 0.5 - cameraPos.z;
        return ClientRenderSettings.renderTransportItems()
                && !entity.getTravelingItems().isEmpty()
                && dx * dx + dy * dy + dz * dz <= distance * distance;
    }

    @Override
    public void render(
            PipeBlockEntity entity,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay) {
        RenderBenchmark.recordItemBerCall();
        long benchmarkStart = RenderBenchmark.start();
        long benchmarkCpuStart = RenderBenchmark.startCpu();
        int benchmarkItemCount = 0;
        try {
            if (!ClientRenderSettings.renderTransportItems()
                    || !ClientRenderSettings.withinDynamicRenderDistance(entity.getBlockPos())) {
                return;
            }
            List<TravelingItem> travelingItems = entity.getTravelingItems();
            benchmarkItemCount = travelingItems.size();
            if (travelingItems.isEmpty()) {
                return;
            }

            BlockState state = entity.getBlockState();
            if (!(state.getBlock() instanceof PipeBlock pipeBlock)) return;

            ItemPipe pipe = pipeBlock.getPipe();
            if (pipe == null || entity.getLevel() == null) return;

            boolean debugRender = DebugLog.isEnabled("render");
            long t0 = debugRender ? profiler.startSubmit() : 0;

            PipeContext ctx = new PipeContext(entity.getLevel(), entity.getBlockPos(), state, entity);
            float fixedSpeed = pipe.getMaxSpeed(ctx);
            for (TravelingItem item : travelingItems) {
                renderTravelingItem(item, partialTick, fixedSpeed,
                        poseStack, bufferSource, packedLight, packedOverlay, entity);
            }

            if (debugRender) profiler.endSubmit(t0);
        } finally {
            RenderBenchmark.endItemPipe(benchmarkStart, benchmarkCpuStart, benchmarkItemCount);
        }
    }

    /**
     * Renders a traveling item at its interpolated position within the pipe.
     * Items move from the entry face (progress=0) to the exit face (progress=1).
     */
    private void renderTravelingItem(
            TravelingItem item,
            float partialTick,
            float fixedSpeed,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay,
            PipeBlockEntity entity) {
        poseStack.pushPose();

        float yOffset = item.getStack().getItem() instanceof BlockItem ? BLOCK_OFFSET : ITEM_OFFSET;
        poseStack.translate(0.5, yOffset, 0.5);

        // Fixed-speed interpolation: progress is advanced by whole server ticks, while the
        // partial render tick fills only the visual fraction between those authoritative positions.
        float interpolatedSpeed = Math.min(fixedSpeed, TravelingItem.SERVER_EXIT_THRESHOLD);
        float interpolatedProgress = Math.min(
                item.getProgress() + (interpolatedSpeed * partialTick),
                TravelingItem.SERVER_EXIT_THRESHOLD);
        float travelOffset = interpolatedProgress - 0.5f;

        Direction dir = item.getDirection();
        poseStack.translate(
                dir.getStepX() * travelOffset,
                dir.getStepY() * travelOffset,
                dir.getStepZ() * travelOffset);

        Minecraft.getInstance().getItemRenderer().renderStatic(
                item.getStack(),
                ItemDisplayContext.GROUND,
                packedLight,
                packedOverlay,
                poseStack,
                bufferSource,
                entity.getLevel(),
                0);

        poseStack.popPose();
    }
}

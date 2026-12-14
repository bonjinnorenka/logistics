package com.logistics.neoforge.client.render;

import com.logistics.LogisticsMod;
import com.logistics.core.config.ClientRenderSettings;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.render.PipeStaticVisualState;
import com.logistics.pipe.render.RenderBenchmark;
import com.logistics.pipe.render.model.PipeGeometry;
import com.logistics.pipe.render.model.PipeModelResolver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.model.IDynamicBakedModel;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import net.neoforged.neoforge.client.model.pipeline.QuadBakingVertexConsumer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Chunk-mesh pipe model. Dynamic payloads stay in the block entity renderers. */
public final class NeoForgePipeModel implements IDynamicBakedModel {
    public static final ModelProperty<PipeStaticVisualState> VISUAL_STATE = new ModelProperty<>();

    private static final String PIPE_MODEL_PREFIX = "block/pipe/";
    private static final int MAX_GEOMETRY_CACHE_ENTRIES = 512;
    private static final ChunkRenderTypeSet RENDER_TYPES = ChunkRenderTypeSet.of(RenderType.cutout());

    private final TextureAtlasSprite particleSprite;
    private final Map<String, TextureAtlasSprite> sprites;
    private final Map<PipeStaticVisualState, List<BakedQuad>> geometryCache = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<PipeStaticVisualState, List<BakedQuad>> eldest) {
                    return size() > MAX_GEOMETRY_CACHE_ENTRIES;
                }
            });
    private final AtomicInteger modelDataDebugCount = new AtomicInteger();
    private final AtomicInteger quadDebugCount = new AtomicInteger();

    public NeoForgePipeModel(TextureAtlasSprite particleSprite, Map<String, TextureAtlasSprite> sprites) {
        this.particleSprite = particleSprite;
        this.sprites = Map.copyOf(sprites);
    }

    @Override
    public TextureAtlasSprite getParticleIcon() {
        return particleSprite;
    }

    @Override
    public TextureAtlasSprite getParticleIcon(ModelData data) {
        PipeStaticVisualState state = data.get(VISUAL_STATE);
        if (state != null && !state.parts().isEmpty()) {
            TextureAtlasSprite sprite = spriteForModel(state.parts().getFirst().modelId().getPath());
            if (sprite != null) {
                return sprite;
            }
        }
        return particleSprite;
    }

    @Override
    public boolean useAmbientOcclusion() {
        // The BER path did not apply ambient occlusion. Keep the chunk-mesh appearance identical
        // instead of darkening dense adjacent pipes after the architectural migration.
        return false;
    }

    @Override
    public boolean isGui3d() {
        return false;
    }

    @Override
    public boolean usesBlockLight() {
        return true;
    }

    @Override
    public boolean isCustomRenderer() {
        return false;
    }

    @Override
    public ItemOverrides getOverrides() {
        return ItemOverrides.EMPTY;
    }

    @Override
    public @NotNull ChunkRenderTypeSet getRenderTypes(
            @NotNull BlockState state, @NotNull RandomSource rand, @NotNull ModelData data) {
        return RENDER_TYPES;
    }

    @Override
    public ModelData getModelData(
            BlockAndTintGetter level,
            BlockPos pos,
            BlockState state,
            ModelData modelData) {
        PipeStaticVisualState visualState = null;
        if (level.getBlockEntity(pos) instanceof PipeBlockEntity itemPipe) {
            visualState = itemPipe.getStaticVisualState();
        } else if (level.getBlockEntity(pos) instanceof FluidPipeBlockEntity fluidPipe) {
            visualState = fluidPipe.getStaticVisualState();
        }
        if (Boolean.getBoolean("logistics.pipeRenderDebug")
                && modelDataDebugCount.incrementAndGet() % 200 == 1) {
            LogisticsMod.LOGGER.info("Pipe model data at {}: {}", pos,
                    visualState == null ? "null" : visualState.parts().size() + " parts");
        }
        if (visualState != null) {
            return modelData.derive().with(VISUAL_STATE, visualState).build();
        }
        return modelData;
    }

    @Override
    public List<BakedQuad> getQuads(
            @Nullable BlockState state,
            @Nullable Direction side,
            RandomSource random,
            ModelData modelData,
            @Nullable RenderType renderType) {
        RenderBenchmark.recordPipeMeshEvaluation();
        if (side != null || !ClientRenderSettings.renderPipeBodies()) {
            return List.of();
        }
        long benchmarkStart = RenderBenchmark.start();
        long benchmarkCpuStart = RenderBenchmark.startCpu();
        PipeStaticVisualState visualState = modelData.get(VISUAL_STATE);
        if (Boolean.getBoolean("logistics.pipeRenderDebug")
                && quadDebugCount.incrementAndGet() % 500 == 1) {
            LogisticsMod.LOGGER.info("Pipe model quads: {}", visualState == null ? "null" : visualState.parts().size() + " parts");
        }
        if (visualState == null || visualState.parts().isEmpty()) {
            return List.of();
        }
        List<BakedQuad> quads = geometryCache.computeIfAbsent(visualState, this::bakeGeometry);
        RenderBenchmark.endPipeMesh(benchmarkStart, benchmarkCpuStart, quads.size());
        return quads;
    }

    private List<BakedQuad> bakeGeometry(PipeStaticVisualState visualState) {
        RenderBenchmark.recordPipeMeshBake();
        List<BakedQuad> quads = new ArrayList<>();
        for (PipeStaticVisualState.Part part : visualState.parts()) {
            String path = part.modelId().getPath();
            if (!path.startsWith(PIPE_MODEL_PREFIX)) {
                continue;
            }
            String base = path.substring(PIPE_MODEL_PREFIX.length());
            for (PipeModelResolver.Layer layer : PipeModelResolver.resolve(base)) {
                TextureAtlasSprite sprite = sprites.get(layer.textureBase());
                if (sprite == null) {
                    continue;
                }
                int color = layer.tintIndex() >= 0 ? part.color() : 0xFFFFFF;
                PipeGeometry.emit(
                        (face, cullFace,
                                x0, y0, z0, u0, v0,
                                x1, y1, z1, u1, v1,
                                x2, y2, z2, u2, v2,
                                x3, y3, z3, u3, v3) -> quads.add(bakeQuad(
                                sprite,
                                rotate(face, part.armDirection()),
                                part.armDirection(),
                                color,
                                x0, y0, z0, u0, v0,
                                x1, y1, z1, u1, v1,
                                x2, y2, z2, u2, v2,
                                x3, y3, z3, u3, v3)),
                        layer.shape(),
                        sprite);
            }
        }
        if (Boolean.getBoolean("logistics.pipeRenderDebug")) {
            LogisticsMod.LOGGER.info("Baked pipe geometry: {} parts, {} quads, {} sprites", visualState.parts().size(), quads.size(), sprites.size());
        }
        return List.copyOf(quads);
    }

    private BakedQuad bakeQuad(
            TextureAtlasSprite sprite,
            Direction face,
            @Nullable Direction armDirection,
            int color,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3) {
        int r = color >> 16 & 0xFF;
        int g = color >> 8 & 0xFF;
        int b = color & 0xFF;
        QuadBakingVertexConsumer baker = new QuadBakingVertexConsumer();
        baker.setTintIndex(-1);
        baker.setDirection(face);
        baker.setSprite(sprite);
        // BER submission had neither directional shading nor ambient occlusion. Disable both here
        // so moving the same geometry into the chunk mesh does not change pipe brightness.
        baker.setShade(false);
        baker.setHasAmbientOcclusion(false);
        addVertex(baker, armDirection, face, x0, y0, z0, u0, v0, r, g, b);
        addVertex(baker, armDirection, face, x1, y1, z1, u1, v1, r, g, b);
        addVertex(baker, armDirection, face, x2, y2, z2, u2, v2, r, g, b);
        addVertex(baker, armDirection, face, x3, y3, z3, u3, v3, r, g, b);
        return baker.bakeQuad();
    }

    private static void addVertex(
            QuadBakingVertexConsumer baker,
            @Nullable Direction armDirection,
            Direction face,
            float x,
            float y,
            float z,
            float u,
            float v,
            int r,
            int g,
            int b) {
        float[] rotated = rotatePosition(x, y, z, armDirection);
        baker.addVertex(rotated[0], rotated[1], rotated[2])
                .setUv(u, v)
                .setColor(r, g, b, 255)
                .setNormal(face.getStepX(), face.getStepY(), face.getStepZ());
    }

    private static Direction rotate(Direction face, @Nullable Direction armDirection) {
        if (armDirection == null || armDirection == Direction.NORTH) {
            return face;
        }
        float[] rotated = rotateVector(face.getStepX(), face.getStepY(), face.getStepZ(), armDirection);
        return Direction.getNearest(rotated[0], rotated[1], rotated[2]);
    }

    private static float[] rotatePosition(float x, float y, float z, @Nullable Direction direction) {
        if (direction == null || direction == Direction.NORTH) {
            return new float[] {x, y, z};
        }
        float[] rotated = rotateVector(x - 0.5f, y - 0.5f, z - 0.5f, direction);
        return new float[] {rotated[0] + 0.5f, rotated[1] + 0.5f, rotated[2] + 0.5f};
    }

    private static float[] rotateVector(float x, float y, float z, Direction direction) {
        return switch (direction) {
            case SOUTH -> new float[] {-x, y, -z};
            case EAST -> new float[] {-z, y, x};
            case WEST -> new float[] {z, y, -x};
            case UP -> new float[] {x, -z, y};
            case DOWN -> new float[] {x, z, -y};
            case NORTH -> new float[] {x, y, z};
        };
    }

    @Nullable
    private TextureAtlasSprite spriteForModel(String path) {
        if (!path.startsWith(PIPE_MODEL_PREFIX)) {
            return null;
        }
        String base = path.substring(PIPE_MODEL_PREFIX.length());
        List<PipeModelResolver.Layer> layers = PipeModelResolver.resolve(base);
        return layers.isEmpty() ? null : sprites.get(layers.getFirst().textureBase());
    }
}

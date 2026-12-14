package com.logistics.neoforge.client.render;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.logistics.LogisticsMod;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelState;
import net.neoforged.neoforge.client.model.geometry.IGeometryBakingContext;
import net.neoforged.neoforge.client.model.geometry.IGeometryLoader;
import net.neoforged.neoforge.client.model.geometry.IUnbakedGeometry;

/** NeoForge geometry loader for chunk-mesh pipe bodies. Loader id: {@code logistics:pipe_model}. */
public final class NeoForgePipeBlockModelDefinition
        implements IGeometryLoader<NeoForgePipeBlockModelDefinition.PipeGeometryDefinition> {
    public static final NeoForgePipeBlockModelDefinition INSTANCE = new NeoForgePipeBlockModelDefinition();

    private NeoForgePipeBlockModelDefinition() {}

    @Override
    public PipeGeometryDefinition read(JsonObject jsonObject, JsonDeserializationContext context) {
        return new PipeGeometryDefinition();
    }

    public static final class PipeGeometryDefinition implements IUnbakedGeometry<PipeGeometryDefinition> {
        private PipeGeometryDefinition() {}

        @Override
        public BakedModel bake(
                IGeometryBakingContext context,
                ModelBaker baker,
                Function<Material, TextureAtlasSprite> spriteGetter,
                ModelState modelState,
                ItemOverrides overrides) {
            TextureAtlasSprite particle = spriteGetter.apply(context.getMaterial("particle"));
            Map<String, TextureAtlasSprite> sprites = new HashMap<>();
            for (String textureBase : PipeTextureBases.ALL) {
                if (context.hasMaterial(textureBase)) {
                    sprites.put(textureBase, spriteGetter.apply(context.getMaterial(textureBase)));
                }
            }
            if (Boolean.getBoolean("logistics.pipeRenderDebug")) {
                LogisticsMod.LOGGER.info("Pipe model baked with {} procedural sprites", sprites.size());
            }
            return new NeoForgePipeModel(particle, sprites);
        }
    }
}

package com.logistics.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.logistics.LogisticsCore;
import com.logistics.LogisticsMod;
import com.logistics.core.lib.platform.PlatformService;
import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.render.RenderBenchmark;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

/**
 * Per-client pipe rendering preferences. This is deliberately separate from the domain configs:
 * those are exposed through ConfigSyncPacket and are server-authoritative in multiplayer, while
 * these visual choices must remain local to each client.
 */
public final class ClientRenderSettings {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = PlatformService.INSTANCE.configDir().resolve("logistics-client-render.json");

    private static volatile boolean renderTransportItems = true;
    private static volatile boolean renderTransportFluids = true;
    private static volatile boolean renderPipeBodies = true;
    private static volatile int dynamicRenderDistance = 64;
    private static volatile boolean loaded;
    private static volatile boolean effectivePipeBodyVisibility = true;

    private ClientRenderSettings() {}

    public static void load() {
        if (loaded) {
            return;
        }
        synchronized (ClientRenderSettings.class) {
            if (loaded) {
                return;
            }
            if (Files.isRegularFile(FILE)) {
                try (Reader reader = Files.newBufferedReader(FILE)) {
                    JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                    renderTransportItems = getBoolean(json, "renderTransportItems", true);
                    renderTransportFluids = getBoolean(json, "renderTransportFluids", true);
                    renderPipeBodies = getBoolean(json, "renderPipeBodies", true);
                    dynamicRenderDistance = clampDistance(getInt(json, "dynamicRenderDistance", 64));
                } catch (Exception e) {
                    LogisticsMod.LOGGER.warn("Could not read client pipe render settings; using defaults", e);
                }
            }
            effectivePipeBodyVisibility = renderPipeBodies;
            loaded = true;
        }
    }

    public static boolean renderTransportItems() {
        load();
        return renderTransportItems;
    }

    public static boolean renderTransportFluids() {
        load();
        return renderTransportFluids;
    }

    /** Effective body visibility. Safe for chunk mesh worker threads because it is a volatile snapshot. */
    public static boolean renderPipeBodies() {
        load();
        return effectivePipeBodyVisibility;
    }

    /** Configured body visibility without the temporary wrench reveal. */
    public static boolean pipeBodiesConfigured() {
        load();
        return renderPipeBodies;
    }

    /** Rebuilds pipe chunks when picking up or putting away a wrench changes the temporary reveal. */
    public static void onClientTick() {
        load();
        updateEffectivePipeBodyVisibility();
    }

    private static void updateEffectivePipeBodyVisibility() {
        boolean visible = renderPipeBodies || isWrenchHeld();
        if (visible != effectivePipeBodyVisibility) {
            effectivePipeBodyVisibility = visible;
            refreshChunkMeshes();
        }
    }

    private static boolean isWrenchHeld() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || LogisticsCore.ITEM.WRENCH == null) {
            return false;
        }
        return minecraft.player.getItemInHand(InteractionHand.MAIN_HAND).is(LogisticsCore.ITEM.WRENCH)
                || minecraft.player.getItemInHand(InteractionHand.OFF_HAND).is(LogisticsCore.ITEM.WRENCH);
    }

    public static int dynamicRenderDistance() {
        load();
        return dynamicRenderDistance;
    }

    public static boolean withinDynamicRenderDistance(BlockPos pos) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.gameRenderer == null) {
            return true;
        }
        int distance = dynamicRenderDistance();
        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        double dx = camera.x - (pos.getX() + 0.5);
        double dy = camera.y - (pos.getY() + 0.5);
        double dz = camera.z - (pos.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz <= (double) distance * distance;
    }

    public static synchronized void setRenderTransportItems(boolean value) {
        load();
        renderTransportItems = value;
        save();
    }

    public static synchronized void setRenderTransportFluids(boolean value) {
        load();
        renderTransportFluids = value;
        save();
    }

    public static synchronized void setRenderPipeBodies(boolean value) {
        load();
        if (renderPipeBodies == value) {
            return;
        }
        renderPipeBodies = value;
        save();
        updateEffectivePipeBodyVisibility();
    }

    public static synchronized void setDynamicRenderDistance(int value) {
        load();
        dynamicRenderDistance = clampDistance(value);
        save();
    }

    private static void refreshChunkMeshes() {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (minecraft.levelRenderer == null || level == null) {
            return;
        }

        int chunkRadius = minecraft.options.getEffectiveRenderDistance();
        BlockPos cameraPos = minecraft.gameRenderer.getMainCamera().getBlockPosition();
        int centerChunkX = SectionPos.blockToSectionCoord(cameraPos.getX());
        int centerChunkZ = SectionPos.blockToSectionCoord(cameraPos.getZ());
        Set<Long> pipeSections = new HashSet<>();
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(centerChunkX + dx, centerChunkZ + dz);
                if (chunk == null) {
                    continue;
                }
                chunk.getBlockEntities().values().stream()
                        .filter(blockEntity -> blockEntity instanceof PipeBlockEntity || blockEntity instanceof FluidPipeBlockEntity)
                        .forEach(blockEntity -> pipeSections.add(SectionPos.asLong(blockEntity.getBlockPos())));
            }
        }
        for (long section : pipeSections) {
            minecraft.levelRenderer.setSectionDirty(SectionPos.x(section), SectionPos.y(section), SectionPos.z(section));
        }
        RenderBenchmark.recordPipeMeshInvalidations(pipeSections.size());
    }

    private static int clampDistance(int value) {
        return Math.max(8, Math.min(256, value));
    }

    private static boolean getBoolean(JsonObject json, String key, boolean fallback) {
        return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsBoolean() : fallback;
    }

    private static int getInt(JsonObject json, String key, int fallback) {
        return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsInt() : fallback;
    }

    private static void save() {
        JsonObject json = new JsonObject();
        json.addProperty("renderTransportItems", renderTransportItems);
        json.addProperty("renderTransportFluids", renderTransportFluids);
        json.addProperty("renderPipeBodies", renderPipeBodies);
        json.addProperty("dynamicRenderDistance", dynamicRenderDistance);
        try {
            Files.createDirectories(FILE.getParent());
            Path temp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(temp)) {
                GSON.toJson(json, writer);
            }
            Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LogisticsMod.LOGGER.warn("Could not save client pipe render settings", e);
        }
    }
}

package com.logistics.pipe.render;

import com.logistics.LogisticsMod;
import java.io.IOException;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/**
 * Opt-in render benchmark recorder. Enable with {@code -Dlogistics.renderBenchmark=true};
 * raw per-frame CSV rows are written inside the client run directory. The counters cover only
 * Logistics pipe render entry points, so they can be compared before and after renderer changes.
 */
public final class RenderBenchmark {
    private static final boolean ENABLED = Boolean.getBoolean("logistics.renderBenchmark");
    private static final String LABEL = System.getProperty("logistics.renderBenchmarkLabel", "run");
    private static final int WARMUP_FRAMES = Integer.getInteger("logistics.renderBenchmarkWarmup", 300);
    private static final int MEASURE_FRAMES = Integer.getInteger("logistics.renderBenchmarkFrames", 900);
    private static final int START_SERVER_TICK = Integer.getInteger("logistics.renderBenchmarkStartTick", 0);
    private static final int MEASURE_SERVER_TICKS = Integer.getInteger("logistics.renderBenchmarkServerTicks", 0);
    private static final Path OUTPUT = Path.of(System.getProperty(
            "logistics.renderBenchmarkFile", "logistics-render-benchmark-" + LABEL + ".csv"));

    private static final AtomicInteger itemBerCalls = new AtomicInteger();
    private static final AtomicInteger fluidBerCalls = new AtomicInteger();
    private static final AtomicInteger travelingItems = new AtomicInteger();
    private static final AtomicInteger nonEmptyFluidPipes = new AtomicInteger();
    private static final AtomicInteger meshQuadCount = new AtomicInteger();
    private static final AtomicLong itemRenderNanos = new AtomicLong();
    private static final AtomicLong fluidRenderNanos = new AtomicLong();
    private static final AtomicLong pipeMeshNanos = new AtomicLong();

    private static Writer writer;
    private static int frameIndex = -1;
    private static long frameStartNanos;
    private static long frameCpuStartNanos;
    private static long frameAllocationStartBytes;
    private static int firstServerTick = -1;
    private static boolean finished;

    private RenderBenchmark() {}

    public static boolean enabled() {
        return ENABLED;
    }

    public static void onFrameStart() {
        if (!ENABLED || finished) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server != null && server.getTickCount() < START_SERVER_TICK) {
            return;
        }
        frameIndex++;
        if (frameIndex == 0) {
            firstServerTick = server == null ? -1 : server.getTickCount();
        }
        frameStartNanos = System.nanoTime();
        frameCpuStartNanos = currentThreadCpuTime();
        frameAllocationStartBytes = currentThreadAllocatedBytes();
        itemBerCalls.set(0);
        fluidBerCalls.set(0);
        travelingItems.set(0);
        nonEmptyFluidPipes.set(0);
        meshQuadCount.set(0);
        itemRenderNanos.set(0);
        fluidRenderNanos.set(0);
        pipeMeshNanos.set(0);
    }

    public static void onFrameEnd() {
        if (!ENABLED || finished || frameIndex < 0) {
            return;
        }
        long frameNanos = System.nanoTime() - frameStartNanos;
        long frameCpuNanos = currentThreadCpuTime() - frameCpuStartNanos;
        long allocatedBytes = currentThreadAllocatedBytes() - frameAllocationStartBytes;
        if (frameIndex < WARMUP_FRAMES) {
            return;
        }
        int measured = frameIndex - WARMUP_FRAMES;
        if (measured >= MEASURE_FRAMES) {
            finish();
            return;
        }
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        if (MEASURE_SERVER_TICKS > 0
                && server != null
                && firstServerTick >= 0
                && server.getTickCount() - firstServerTick >= MEASURE_SERVER_TICKS) {
            finish();
            return;
        }
        try {
            writer().write(LABEL + ',' + measured + ',' + frameNanos + ',' + frameCpuNanos + ',' + allocatedBytes + ','
                    + itemRenderNanos.get() + ',' + fluidRenderNanos.get() + ',' + pipeMeshNanos.get() + ','
                    + itemBerCalls.get() + ',' + fluidBerCalls.get() + ',' + travelingItems.get() + ','
                    + nonEmptyFluidPipes.get() + ',' + meshQuadCount.get() + ',' + heapUsedBytes() + ','
                    + gcCount() + ',' + gcTimeMillis() + ',' + serverTickNanos() + '\n');
            writer.flush();
        } catch (IOException e) {
            LogisticsMod.LOGGER.warn("Could not write render benchmark row", e);
            finish();
        }
    }

    public static void recordItemBerCall() {
        if (ENABLED) itemBerCalls.incrementAndGet();
    }

    public static void recordFluidBerCall() {
        if (ENABLED) fluidBerCalls.incrementAndGet();
    }

    public static long start() {
        return ENABLED ? System.nanoTime() : 0L;
    }

    public static void endItemPipe(long start, int itemCount) {
        if (ENABLED) {
            itemRenderNanos.addAndGet(System.nanoTime() - start);
            travelingItems.addAndGet(itemCount);
        }
    }

    public static void endFluidPipe(long start, boolean renderedFluid) {
        if (ENABLED) {
            fluidRenderNanos.addAndGet(System.nanoTime() - start);
            if (renderedFluid) nonEmptyFluidPipes.incrementAndGet();
        }
    }

    public static void endPipeMesh(long start, int quadCount) {
        if (ENABLED) {
            pipeMeshNanos.addAndGet(System.nanoTime() - start);
            meshQuadCount.addAndGet(quadCount);
        }
    }

    private static Writer writer() throws IOException {
        if (writer == null) {
            if (OUTPUT.getParent() != null) Files.createDirectories(OUTPUT.getParent());
            writer = Files.newBufferedWriter(OUTPUT);
            writer.write("label,frame,frame_nanos,render_thread_cpu_nanos,render_thread_allocated_bytes,"
                    + "item_ber_nanos,fluid_ber_nanos,pipe_mesh_nanos,"
                    + "item_ber_calls,fluid_ber_calls,traveling_items,nonempty_fluid_pipes,mesh_quads,"
                    + "heap_used_bytes,gc_count,gc_time_ms,server_avg_tick_nanos\n");
            LogisticsMod.LOGGER.info("Writing render benchmark raw frames to {}", OUTPUT.toAbsolutePath());
        }
        return writer;
    }

    private static void finish() {
        if (finished) return;
        finished = true;
        if (writer != null) {
            try {
                writer.close();
                LogisticsMod.LOGGER.info("Render benchmark finished: {}", OUTPUT.toAbsolutePath());
            } catch (IOException ignored) {
            }
        }
    }

    private static long currentThreadCpuTime() {
        return ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
    }

    private static long currentThreadAllocatedBytes() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sunBean) {
            return sunBean.getCurrentThreadAllocatedBytes();
        }
        return -1L;
    }

    private static long heapUsedBytes() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static long gcCount() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(gc -> gc.getCollectionCount()).sum();
    }

    private static long gcTimeMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(gc -> gc.getCollectionTime()).sum();
    }

    private static long serverTickNanos() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? -1L : server.getAverageTickTimeNanos();
    }
}

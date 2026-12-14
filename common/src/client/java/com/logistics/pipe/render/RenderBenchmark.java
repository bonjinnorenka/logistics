package com.logistics.pipe.render;

import com.logistics.LogisticsMod;
import java.io.IOException;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/**
 * Opt-in render benchmark recorder. Enable with {@code -Dlogistics.renderBenchmark=true};
 * raw per-frame CSV rows are written inside the client run directory. The counters cover only
 * Logistics pipe render entry points, so they can be compared before and after renderer changes.
 * Pipe-mesh counters are cumulative because chunk-worker completion is asynchronous with render frames.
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
    private static final AtomicLong itemRenderCpuNanos = new AtomicLong();
    private static final AtomicLong fluidRenderCpuNanos = new AtomicLong();
    private static final AtomicLong pipeMeshCpuNanos = new AtomicLong();
    private static final AtomicInteger pipeMeshInvalidations = new AtomicInteger();
    private static final AtomicInteger pipeMeshEvaluations = new AtomicInteger();
    private static final AtomicInteger pipeMeshBakes = new AtomicInteger();

    private static Writer writer;
    private static int frameIndex = -1;
    private static long frameStartNanos;
    private static long frameCpuStartNanos;
    private static long frameAllocationStartBytes;
    private static int measurementStartServerTick = -1;
    private static long measurementStartWallNanos = -1L;
    private static final Map<Long, Long> workerThreadCpuNanos = new HashMap<>();
    private static long workerCpuTotalNanos;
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
        frameStartNanos = System.nanoTime();
        frameCpuStartNanos = currentThreadCpuTime();
        frameAllocationStartBytes = currentThreadAllocatedBytes();
        itemBerCalls.set(0);
        fluidBerCalls.set(0);
        travelingItems.set(0);
        nonEmptyFluidPipes.set(0);
        itemRenderNanos.set(0);
        fluidRenderNanos.set(0);
        itemRenderCpuNanos.set(0);
        fluidRenderCpuNanos.set(0);
        if (frameIndex == WARMUP_FRAMES) {
            workerCpuTimeNanos();
            workerCpuTotalNanos = 0L;
            pipeMeshNanos.set(0);
            pipeMeshCpuNanos.set(0);
            meshQuadCount.set(0);
            pipeMeshInvalidations.set(0);
            pipeMeshEvaluations.set(0);
            pipeMeshBakes.set(0);
        }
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
        if (measurementStartServerTick < 0) {
            measurementStartServerTick = server == null ? -1 : server.getTickCount();
            measurementStartWallNanos = System.nanoTime();
        }
        if (MEASURE_SERVER_TICKS > 0
                && server != null
                && measurementStartServerTick >= 0
                && server.getTickCount() - measurementStartServerTick >= MEASURE_SERVER_TICKS) {
            finish();
            return;
        }
        try {
            writer().write(LABEL + ',' + measured + ',' + frameNanos + ',' + frameCpuNanos + ',' + allocatedBytes + ','
                    + itemRenderNanos.get() + ',' + itemRenderCpuNanos.get() + ','
                    + fluidRenderNanos.get() + ',' + fluidRenderCpuNanos.get() + ','
                    + pipeMeshNanos.get() + ',' + pipeMeshCpuNanos.get() + ','
                    + itemBerCalls.get() + ',' + fluidBerCalls.get() + ',' + travelingItems.get() + ','
                    + nonEmptyFluidPipes.get() + ',' + meshQuadCount.get() + ',' + pipeMeshInvalidations.get() + ','
                    + pipeMeshEvaluations.get() + ',' + pipeMeshBakes.get() + ',' + workerCpuTimeNanos() + ','
                    + heapUsedBytes() + ',' + gcCount() + ',' + gcTimeMillis() + ',' + serverTickNanos() + ','
                    + measurementWallNanos() + '\n');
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

    public static long startCpu() {
        return ENABLED ? currentThreadCpuTime() : 0L;
    }

    public static void endItemPipe(long start, long cpuStart, int itemCount) {
        if (ENABLED) {
            itemRenderNanos.addAndGet(System.nanoTime() - start);
            itemRenderCpuNanos.addAndGet(currentThreadCpuTime() - cpuStart);
            travelingItems.addAndGet(itemCount);
        }
    }

    public static void endFluidPipe(long start, long cpuStart, boolean renderedFluid) {
        if (ENABLED) {
            fluidRenderNanos.addAndGet(System.nanoTime() - start);
            fluidRenderCpuNanos.addAndGet(currentThreadCpuTime() - cpuStart);
            if (renderedFluid) nonEmptyFluidPipes.incrementAndGet();
        }
    }

    public static void endPipeMesh(long start, long cpuStart, int quadCount) {
        if (ENABLED) {
            pipeMeshNanos.addAndGet(System.nanoTime() - start);
            pipeMeshCpuNanos.addAndGet(currentThreadCpuTime() - cpuStart);
            meshQuadCount.addAndGet(quadCount);
        }
    }

    public static void recordPipeMeshInvalidations(int count) {
        if (ENABLED) pipeMeshInvalidations.addAndGet(count);
    }

    public static void recordPipeMeshEvaluation() {
        if (ENABLED) pipeMeshEvaluations.incrementAndGet();
    }

    public static void recordPipeMeshBake() {
        if (ENABLED) pipeMeshBakes.incrementAndGet();
    }

    private static Writer writer() throws IOException {
        if (writer == null) {
            if (OUTPUT.getParent() != null) Files.createDirectories(OUTPUT.getParent());
            writer = Files.newBufferedWriter(OUTPUT);
            writer.write("label,frame,frame_nanos,render_thread_cpu_nanos,render_thread_allocated_bytes,"
                    + "item_ber_nanos,item_ber_cpu_nanos,fluid_ber_nanos,fluid_ber_cpu_nanos,pipe_mesh_nanos_cumulative,pipe_mesh_cpu_nanos_cumulative,"
                    + "item_ber_calls,fluid_ber_calls,traveling_items,nonempty_fluid_pipes,mesh_quads_cumulative,pipe_mesh_invalidations_cumulative,pipe_mesh_evaluations_cumulative,pipe_mesh_bakes_cumulative,worker_cpu_nanos_cumulative,"
                    + "heap_used_bytes,gc_count,gc_time_ms,server_avg_tick_nanos,measurement_wall_nanos\n");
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

    /**
     * Cumulative CPU time of shared worker-pool threads, accumulated per thread so disappearing workers do
     * not make the total non-monotonic. Includes non-chunk work, so it is an upper-bound proxy.
     */
    private static long workerCpuTimeNanos() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        for (long threadId : bean.getAllThreadIds()) {
            java.lang.management.ThreadInfo info = bean.getThreadInfo(threadId);
            if (info == null || !info.getThreadName().startsWith("Worker-")) {
                continue;
            }
            long cpu = bean.getThreadCpuTime(threadId);
            if (cpu < 0L) {
                continue;
            }
            Long previous = workerThreadCpuNanos.put(threadId, cpu);
            if (previous == null || cpu < previous) {
                workerCpuTotalNanos += cpu;
            } else {
                workerCpuTotalNanos += cpu - previous;
            }
        }
        return workerCpuTotalNanos;
    }

    private static long measurementWallNanos() {
        return measurementStartWallNanos < 0L ? 0L : System.nanoTime() - measurementStartWallNanos;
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

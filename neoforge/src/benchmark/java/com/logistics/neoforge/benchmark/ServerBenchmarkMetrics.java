package com.logistics.neoforge.benchmark;

import com.logistics.pipe.block.entity.FluidPipeBlockEntity;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dedicated-server metrics recorder for the development-only benchmark mod. It is enabled explicitly
 * with {@code -Dlogistics.serverBenchmark=true}; production jars do not contain this source set.
 */
public final class ServerBenchmarkMetrics {
    private static final boolean ENABLED = Boolean.getBoolean("logistics.serverBenchmark");
    private static final int WINDOW_TICKS = Math.max(20, Integer.getInteger("logistics.serverBenchmarkWindowTicks", 200));
    private static final Path OUTPUT = Path.of(System.getProperty(
            "logistics.serverBenchmarkOutput", "benchmark-results/dedicated-server-metrics.jsonl"));
    private static final String LABEL = System.getProperty("logistics.serverBenchmarkLabel", "unlabelled");

    private static final AtomicLong outboundPackets = new AtomicLong();
    private static final AtomicLong outboundByteBufWrites = new AtomicLong();
    private static final AtomicLong outboundBytes = new AtomicLong();
    private static final AtomicLong outboundBlockEntityPackets = new AtomicLong();
    private static final AtomicLong outboundCustomPayloadPackets = new AtomicLong();
    private static final AtomicLong outboundChunkPackets = new AtomicLong();

    private static long tickStartNanos;
    private static long tickStartCpuNanos;
    private static long tickStartAllocatedBytes;
    private static long serverThreadId = -1;
    private static long firstTick = -1;
    private static int windowStartTick;
    private static long windowCpuNanos;
    private static long windowWallNanos;
    private static long windowAllocatedBytes = -1;
    private static long windowPacketsStart;
    private static long windowByteBufWritesStart;
    private static long windowBytesStart;
    private static long windowBlockEntityPacketsStart;
    private static long windowCustomPayloadPacketsStart;
    private static long windowChunkPacketsStart;
    private static long windowGcCountStart;
    private static long windowGcTimeStart;
    private static long windowRepresentativeDrainedStart;
    private static long windowRepresentativeCompletedStart;
    private static long windowRepresentativeFailedStart;
    private static long windowRepresentativeLatencyStart;
    private static final List<Double> windowWallMs = new ArrayList<>();
    private static final List<Double> windowCpuMs = new ArrayList<>();
    private static boolean writtenHeader;

    private ServerBenchmarkMetrics() {}

    public static boolean active() {
        return ENABLED;
    }

    public static void onServerTickPre(ServerTickEvent.Pre event) {
        if (!ENABLED) return;
        Thread thread = Thread.currentThread();
        serverThreadId = thread.getId();
        tickStartNanos = System.nanoTime();
        tickStartCpuNanos = threadCpuTime(serverThreadId);
        tickStartAllocatedBytes = threadAllocatedBytes(serverThreadId);
    }

    public static void onServerTickPost(ServerTickEvent.Post event) {
        if (!ENABLED) return;
        long wallNanos = System.nanoTime() - tickStartNanos;
        long cpuNanos = Math.max(0, threadCpuTime(serverThreadId) - tickStartCpuNanos);
        long allocated = threadAllocatedBytes(serverThreadId);
        long allocatedDelta = allocated >= 0 && tickStartAllocatedBytes >= 0
                ? Math.max(0, allocated - tickStartAllocatedBytes)
                : -1;

        MinecraftServer server = event.getServer();
        int tick = server.getTickCount();
        if (firstTick < 0) {
            firstTick = tick;
            windowStartTick = tick;
            windowPacketsStart = outboundPackets.get();
            windowByteBufWritesStart = outboundByteBufWrites.get();
            windowBytesStart = outboundBytes.get();
            windowBlockEntityPacketsStart = outboundBlockEntityPackets.get();
            windowCustomPayloadPacketsStart = outboundCustomPayloadPackets.get();
            windowChunkPacketsStart = outboundChunkPackets.get();
            windowGcCountStart = gcCount();
            windowGcTimeStart = gcTimeMs();
            resetRepresentativeWindowStarts();
            windowAllocatedBytes = allocatedDelta >= 0 ? allocatedDelta : 0;
        } else if (allocatedDelta >= 0) {
            windowAllocatedBytes += allocatedDelta;
        }
        windowWallMs.add(wallNanos / 1_000_000.0);
        windowCpuMs.add(cpuNanos / 1_000_000.0);
        windowCpuNanos += cpuNanos;
        windowWallNanos += wallNanos;

        if (tick - windowStartTick >= WINDOW_TICKS) {
            writeWindow(server, windowStartTick, tick, false);
            windowStartTick = tick;
            windowWallMs.clear();
            windowCpuMs.clear();
            windowCpuNanos = 0;
            windowWallNanos = 0;
            windowAllocatedBytes = allocatedDelta >= 0 ? allocatedDelta : 0;
            windowPacketsStart = outboundPackets.get();
            windowByteBufWritesStart = outboundByteBufWrites.get();
            windowBytesStart = outboundBytes.get();
            windowBlockEntityPacketsStart = outboundBlockEntityPackets.get();
            windowCustomPayloadPacketsStart = outboundCustomPayloadPackets.get();
            windowChunkPacketsStart = outboundChunkPackets.get();
            windowGcCountStart = gcCount();
            windowGcTimeStart = gcTimeMs();
            resetRepresentativeWindowStarts();
        }
    }

    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!ENABLED || !(event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player)) return;
        Channel channel = player.connection.getConnection().channel();
        if (channel.pipeline().get("logistics_server_benchmark_metrics") == null) {
            channel.pipeline().addBefore("encoder", "logistics_server_benchmark_bytes", new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                    if (msg instanceof ByteBuf buf) {
                        outboundByteBufWrites.incrementAndGet();
                        outboundBytes.addAndGet(buf.readableBytes());
                    }
                    super.write(ctx, msg, promise);
                }
            });
            channel.pipeline().addAfter("encoder", "logistics_server_benchmark_packets", new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                    if (msg instanceof Packet<?> packet) {
                        outboundPackets.incrementAndGet();
                        String className = packet.getClass().getSimpleName();
                        if (className.equals("ClientboundBlockEntityDataPacket")) {
                            outboundBlockEntityPackets.incrementAndGet();
                        } else if (className.equals("ClientboundCustomPayloadPacket")) {
                            outboundCustomPayloadPackets.incrementAndGet();
                        } else if (className.equals("ClientboundLevelChunkWithLightPacket")) {
                            outboundChunkPackets.incrementAndGet();
                        }
                    }
                    super.write(ctx, msg, promise);
                }
            });
        }
    }

    public static void onServerStopping(ServerStoppingEvent event) {
        if (!ENABLED || windowWallMs.isEmpty()) return;
        writeWindow(event.getServer(), windowStartTick, event.getServer().getTickCount(), true);
    }

    private static void writeWindow(MinecraftServer server, int startTick, int endTick, boolean finalWindow) {
        int ticks = Math.max(1, endTick - startTick);
        int[] contents = sampleBenchmarkContents(server.overworld());
        long gcCountEnd = gcCount();
        long gcTimeEnd = gcTimeMs();
        double wallMean = mean(windowWallMs);
        double cpuMean = mean(windowCpuMs);
        long representativeCompletedDelta = RenderBenchmarkTraffic.representativeProbeCompleted() - windowRepresentativeCompletedStart;
        long representativeFailedDelta = RenderBenchmarkTraffic.representativeProbeFailed() - windowRepresentativeFailedStart;
        long representativeFinishedDelta = representativeCompletedDelta + representativeFailedDelta;
        String json = "{"
                + "\"label\":\"" + escape(LABEL) + "\","
                + "\"finalWindow\":" + finalWindow + ","
                + "\"tickStart\":" + startTick + ","
                + "\"tickEnd\":" + endTick + ","
                + "\"ticks\":" + ticks + ","
                + "\"msptMean\":" + wallMean + ","
                + "\"msptMedian\":" + percentile(windowWallMs, 0.50) + ","
                + "\"msptP95\":" + percentile(windowWallMs, 0.95) + ","
                + "\"msptP99\":" + percentile(windowWallMs, 0.99) + ","
                + "\"serverThreadCpuMsMean\":" + cpuMean + ","
                + "\"serverThreadCpuMsP95\":" + percentile(windowCpuMs, 0.95) + ","
                + "\"serverThreadCpuRatio\":" + (windowWallNanos == 0 ? Double.NaN : windowCpuNanos / (double) windowWallNanos) + ","
                + "\"allocatedBytes\":" + windowAllocatedBytes + ","
                + "\"allocatedBytesPerTick\":" + windowAllocatedBytes / (double) ticks + ","
                + "\"gcCount\":" + (gcCountEnd - windowGcCountStart) + ","
                + "\"gcTimeMs\":" + (gcTimeEnd - windowGcTimeStart) + ","
                + "\"outboundPackets\":" + (outboundPackets.get() - windowPacketsStart) + ","
                + "\"outboundByteBufWrites\":" + (outboundByteBufWrites.get() - windowByteBufWritesStart) + ","
                + "\"outboundBytes\":" + (outboundBytes.get() - windowBytesStart) + ","
                + "\"outboundBlockEntityPackets\":" + (outboundBlockEntityPackets.get() - windowBlockEntityPacketsStart) + ","
                + "\"outboundCustomPayloadPackets\":" + (outboundCustomPayloadPackets.get() - windowCustomPayloadPacketsStart) + ","
                + "\"outboundChunkPackets\":" + (outboundChunkPackets.get() - windowChunkPacketsStart) + ","
                + "\"travelingItems\":" + contents[0] + ","
                + "\"activeItemPipes\":" + contents[1] + ","
                + "\"fluidMillibuckets\":" + contents[2] + ","
                + "\"activeFluidPipes\":" + contents[3] + ","
                + "\"representativeTransportedItems\":" + (RenderBenchmarkTraffic.representativeDrainedItems() - windowRepresentativeDrainedStart)  + ","
                + "\"representativeOrdersCompleted\":" + representativeCompletedDelta  + ","
                + "\"representativeOrdersFailed\":" + representativeFailedDelta  + ","
                + "\"representativeOrderCompletionRate\":" + (representativeFinishedDelta == 0 ? Double.NaN : representativeCompletedDelta / (double) representativeFinishedDelta)  + ","
                + "\"representativeMeanDeliveryLatencyTicks\":" + (representativeCompletedDelta == 0 ? Double.NaN : (RenderBenchmarkTraffic.representativeProbeLatencyTicks() - windowRepresentativeLatencyStart) / (double) representativeCompletedDelta)  + ","
                + "\"heapUsedBytes\":" + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()
                + "}\n";
        try {
            Files.createDirectories(OUTPUT.toAbsolutePath().getParent());
            if (!writtenHeader) {
                writtenHeader = true;
                Files.writeString(OUTPUT, "", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            Files.writeString(OUTPUT, json, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("Could not write dedicated-server benchmark metrics", e);
        }
    }


    private static void resetRepresentativeWindowStarts() {
        windowRepresentativeDrainedStart = RenderBenchmarkTraffic.representativeDrainedItems();
        windowRepresentativeCompletedStart = RenderBenchmarkTraffic.representativeProbeCompleted();
        windowRepresentativeFailedStart = RenderBenchmarkTraffic.representativeProbeFailed();
        windowRepresentativeLatencyStart = RenderBenchmarkTraffic.representativeProbeLatencyTicks();
    }

    /** Sample the fixed render-benchmark rectangle. Kept cheap: one scan per output window. */
    private static int[] sampleBenchmarkContents(ServerLevel level) {
        int travelingItems = 0;
        int activeItemPipes = 0;
        int fluidMillibuckets = 0;
        int activeFluidPipes = 0;
        for (int x = -49; x <= 50; x++) {
            for (int z = -25; z < 25; z++) {
                BlockEntity blockEntity = level.getBlockEntity(new BlockPos(x, 101, z));
                if (blockEntity instanceof PipeBlockEntity pipe) {
                    int count = pipe.getTravelingItems().size();
                    travelingItems += count;
                    if (count > 0) activeItemPipes++;
                } else if (blockEntity instanceof FluidPipeBlockEntity fluidPipe) {
                    long amount = fluidPipe.totalMillibuckets();
                    fluidMillibuckets += (int) Math.min(Integer.MAX_VALUE, amount);
                    if (amount > 0) activeFluidPipes++;
                }
            }
        }
        return new int[] {travelingItems, activeItemPipes, fluidMillibuckets, activeFluidPipes};
    }

    private static long threadCpuTime(long threadId) {
        return ManagementFactory.getThreadMXBean().getThreadCpuTime(threadId);
    }

    private static long threadAllocatedBytes(long threadId) {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sunBean) {
            return sunBean.getThreadAllocatedBytes(threadId);
        }
        return -1;
    }

    private static long gcCount() {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, bean.getCollectionCount());
        }
        return total;
    }

    private static long gcTimeMs() {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, bean.getCollectionTime());
        }
        return total;
    }

    private static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
    }

    private static double percentile(List<Double> values, double fraction) {
        if (values.isEmpty()) return Double.NaN;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int index = Math.min(sorted.size() - 1, (int) Math.ceil(fraction * sorted.size()) - 1);
        return sorted.get(Math.max(0, index));
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}

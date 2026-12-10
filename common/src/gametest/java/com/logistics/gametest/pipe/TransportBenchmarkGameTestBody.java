package com.logistics.gametest.pipe;

import com.indemnity83.configory.Config;
import com.indemnity83.configory.ConfigKey;
import com.indemnity83.configory.ConfigRegistry;
import com.logistics.LogisticsPipe;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.NetworkGraph;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.network.MinecraftWorldView;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.ChunkPos;

/**
 * Dedicated transport benchmark harness. It is inert in normal GameTest runs unless
 * LOGISTICS_BENCHMARK=1 is present in the server process environment, and writes one JSON line per
 * scenario to LOGISTICS_BENCHMARK_OUTPUT. The harness intentionally uses real block entities and a
 * real ServerLevel; tick deltas are measured in the unthrottled GameTest server, so they represent
 * compute time rather than real-time 50 ms scheduling.
 */
public final class TransportBenchmarkGameTestBody {
    private static final int MEASURE_TICKS = 300;

    private TransportBenchmarkGameTestBody() {}

    private record Scenario(int distance, String speedSetting, String load, int repetition) {}

    private static final class State {
        List<Scenario> scenarios = new ArrayList<>();
        int scenarioIndex;
        String phase = "setup";
        int phaseTick;
        PipeBlockEntity[] pipes = new PipeBlockEntity[0];
        BlockPos[] pipePositions = new BlockPos[0];
        BlockPos chestPosition = BlockPos.ZERO;
        long markerPipeTick = -1;
        int markerPipeIndex = -1;
        long markerChestTick = -1;
        int markerFirstHandoffIndex = -1;
        long markerFirstHandoffTick = -1;
        int markerLastHandoffIndex = -1;
        long markerLastHandoffTick = -1;
        long inputItems;
        long deliveredItems;
        long measurementDeliveredStart;
        long measurementGcCountStart;
        long measurementGcTimeStart;
        long measurementDeliveredEnd;
        long measurementGcCountEnd;
        long measurementGcTimeEnd;
        long lastNano;
        List<Double> mspt = new ArrayList<>();
        List<Long> forcedChunks = new ArrayList<>();
        long inFlightSum;
        int inFlightSamples;
        int maxInFlight;
        int activeOrderCount;
        double syncLedgerMs;
        double restoreLedgerMs;
        long syncAllocatedBytes;
        long restoreAllocatedBytes;
    }

    public static void testTransportBenchmarkHarness(GameTestHelper context) {
        if (!"1".equals(System.getenv("LOGISTICS_BENCHMARK"))) {
            context.succeed();
            return;
        }

        State state = new State();
        String[] speeds = env("LOGISTICS_BENCHMARK_SPEEDS", "0.5,0.8,1.0").split(",");
        String[] loads = env("LOGISTICS_BENCHMARK_LOADS", "fixed,saturated").split(",");
        String[] distances = env("LOGISTICS_BENCHMARK_DISTANCES", "10,50,100,200").split(",");
        int repetitions = Integer.parseInt(env("LOGISTICS_BENCHMARK_REPETITIONS", "2"));
        for (String distance : distances) {
            for (String speed : speeds) {
                for (String load : loads) {
                    for (int repetition = 0; repetition < repetitions; repetition++) {
                        state.scenarios.add(new Scenario(
                                Integer.parseInt(distance.trim()), speed.trim(), load.trim(), repetition));
                    }
                }
            }
        }

        context.onEachTick(() -> {
            if (state.scenarioIndex >= state.scenarios.size()) {
                return;
            }
            Scenario scenario = state.scenarios.get(state.scenarioIndex);
            if ("setup".equals(state.phase)) {
                setupScenario(context, state, scenario);
            } else {
                tickScenario(context, state, scenario);
            }
        });

        // The scenario count is configurable. This timeout is intentionally large; the harness is
        // inert without the environment flag, so normal CI never pays it.
        context.runAfterDelay(90_000, () -> context.fail("Transport benchmark did not finish within 90000 ticks"));
        context.succeedWhen(() -> {
            if (state.scenarioIndex < state.scenarios.size()) {
                throw new net.minecraft.gametest.framework.GameTestAssertException("Waiting for benchmark scenarios");
            }
        });
    }

    private static void setupScenario(GameTestHelper context, State state, Scenario scenario) {
        configureGoldSpeed(scenario.speedSetting);
        state.phaseTick = 0;
        state.inputItems = 0;
        state.deliveredItems = 0;
        state.markerPipeTick = -1;
        state.markerPipeIndex = -1;
        state.markerChestTick = -1;
        state.markerFirstHandoffIndex = -1;
        state.markerFirstHandoffTick = -1;
        state.markerLastHandoffIndex = -1;
        state.markerLastHandoffTick = -1;
        state.mspt.clear();
        state.inFlightSum = 0;
        state.inFlightSamples = 0;
        state.maxInFlight = 0;
        state.pipes = new PipeBlockEntity[scenario.distance()];
        state.pipePositions = new BlockPos[scenario.distance()];
        state.activeOrderCount = Integer.parseInt(env("LOGISTICS_BENCHMARK_ACTIVE_ORDERS", "0"));
        state.syncLedgerMs = Double.NaN;
        state.restoreLedgerMs = Double.NaN;
        state.syncAllocatedBytes = -1;
        state.restoreAllocatedBytes = -1;

        BlockPos origin = context.absolutePos(new BlockPos(0, 0, 0));
        int z = 10;
        // Benchmark lanes intentionally extend beyond the tiny empty template. Keep every chunk
        // they cross entity-ticking; otherwise later/s longer lanes silently freeze in unloaded chunks.
        for (int i = 0; i <= scenario.distance() + 1; i++) {
            BlockPos pos = origin.offset(i + 1, 2, z);
            int cx = pos.getX() >> 4;
            int cz = pos.getZ() >> 4;
            long key = ChunkPos.asLong(cx, cz);
            if (!state.forcedChunks.contains(key)) {
                context.getLevel().setChunkForced(cx, cz, true);
                state.forcedChunks.add(key);
            }
        }
        if (state.activeOrderCount > 0) {
            BlockPos requester = origin.offset(1, 2, z);
            for (int i = 0; i < state.activeOrderCount; i++) {
                LogisticsWorldData.upsertActiveOrder(context.getLevel(), UUID.randomUUID(),
                        new ItemStack(Items.DIAMOND), 1, 0, requester, FulfillmentMode.PARTIAL);
            }
        }
        for (int i = 0; i < scenario.distance(); i++) {
            BlockPos pos = origin.offset(i + 1, 2, z);
            state.pipePositions[i] = pos;
            context.getLevel().setBlock(pos, LogisticsPipe.BLOCK.GOLD_TRANSPORT_PIPE.defaultBlockState(), 3);
        }
        // Redstone is placed after the pipes because direct level placement does not run the pipe's
        // player-placement power detection path.
        for (int i = 0; i < scenario.distance(); i++) {
            context.getLevel().setBlock(state.pipePositions[i].below(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
        }
        state.chestPosition = origin.offset(scenario.distance() + 1, 2, z);
        context.getLevel().setBlock(state.chestPosition, Blocks.CHEST.defaultBlockState(), 3);
        for (int i = 0; i < scenario.distance(); i++) {
            state.pipes[i] = (PipeBlockEntity) context.getLevel().getBlockEntity(state.pipePositions[i]);
            if (state.pipes[i] == null || !state.pipes[i].isPowered()) {
                throw new IllegalStateException("Benchmark lane setup failed at pipe " + i);
            }
        }

        // A lone emerald is the velocity tracer. Diamond load starts after it is unmistakably in transit.
        TravelingItem marker = new TravelingItem(new ItemStack(Items.EMERALD), Direction.WEST, 1.0f);
        if (!state.pipes[0].forceAddItem(marker, Direction.WEST)) {
            throw new IllegalStateException("Benchmark lane rejected its velocity tracer");
        }
        state.inputItems++;
        state.phase = "warmup";
    }

    private static void tickScenario(GameTestHelper context, State state, Scenario scenario) {
        long nowTick = context.getLevel().getGameTime();
        trackMarkerAndChest(context, state);
        offerLoad(state, scenario);

        // The marker itself establishes end-to-end warmup. A configured-speed estimate is misleading
        // both for the old accelerating physics and for fractional fixed speeds that need two ticks
        // to cross a pipe; waiting for the tracer plus a settling margin reaches steady state directly.
        if ("warmup".equals(state.phase)) {
            if (++state.phaseTick >= 20 && state.markerChestTick >= 0 && nowTick - state.markerChestTick >= 20) {
                state.phase = "measure";
                state.phaseTick = 0;
                state.lastNano = System.nanoTime();
                state.measurementDeliveredStart = state.deliveredItems;
                state.measurementGcCountStart = gcCount();
                state.measurementGcTimeStart = gcTimeMs();
                state.mspt.clear();
                state.inFlightSum = 0;
                state.inFlightSamples = 0;
                state.maxInFlight = 0;
            }
            return;
        }

        if ("measure".equals(state.phase)) {
            long nano = System.nanoTime();
            state.mspt.add((nano - state.lastNano) / 1_000_000.0);
            state.lastNano = nano;
            int inFlight = 0;
            for (PipeBlockEntity pipe : state.pipes) {
                inFlight += pipe.getTravelingItems().size();
            }
            state.inFlightSum += inFlight;
            state.inFlightSamples++;
            state.maxInFlight = Math.max(state.maxInFlight, inFlight);
            if (++state.phaseTick >= MEASURE_TICKS) {
                measureLedgerScaling(context, state);
                state.measurementDeliveredEnd = state.deliveredItems;
                state.measurementGcCountEnd = gcCount();
                state.measurementGcTimeEnd = gcTimeMs();
                state.phase = "drain";
                state.phaseTick = 0;
            }
            return;
        }

        if ("drain".equals(state.phase)) {
            state.phaseTick++;
            if (!allPipesEmpty(state) && state.phaseTick < scenario.distance() * 3 + 100) {
                return;
            }
            writeResult(context, state, scenario);
            teardown(context, state);
            state.scenarioIndex++;
            state.phase = "setup";
        }
    }

    private static void offerLoad(State state, Scenario scenario) {
        if ("drain".equals(state.phase) || state.phaseTick < 10) {
            return;
        }
        int interval = "fixed".equals(scenario.load()) ? 5 : 1;
        if (state.phaseTick % interval != 0) {
            return;
        }
        ItemStack offer = new ItemStack(Items.DIAMOND, 64);
        // Rejected forceAddItem input would be dropped by PipeBlockEntity; prechecking capacity keeps
        // saturated input inside the measured system instead of contaminating the world with entities.
        if (state.pipes[0].canAcceptEntireStack(offer, Direction.WEST, true)) {
            TravelingItem item = new TravelingItem(offer, Direction.WEST, 1.0f);
            if (state.pipes[0].forceAddItem(item, Direction.WEST)) {
                state.inputItems += offer.getCount();
            }
        }
    }

    private static void trackMarkerAndChest(GameTestHelper context, State state) {
        long now = context.getLevel().getGameTime();
        for (int i = 0; i < state.pipes.length; i++) {
            TravelingItem marker = state.pipes[i].getTravelingItems().stream()
                    .filter(item -> item.getStack().is(Items.EMERALD))
                    .findFirst()
                    .orElse(null);
            if (marker != null) {
                if (state.markerPipeTick < 0) {
                    state.markerPipeTick = now;
                    state.markerPipeIndex = i;
                }
                if (i != state.markerLastHandoffIndex) {
                    if (state.markerFirstHandoffIndex < 0) {
                        state.markerFirstHandoffIndex = i;
                        state.markerFirstHandoffTick = marker.getInsertedAtGameTime();
                    }
                    state.markerLastHandoffIndex = i;
                    state.markerLastHandoffTick = marker.getInsertedAtGameTime();
                }
                break;
            }
        }
        ChestBlockEntity chest = (ChestBlockEntity) context.getLevel().getBlockEntity(state.chestPosition);
        if (chest == null) {
            return;
        }
        boolean markerFound = false;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(Items.DIAMOND) || stack.is(Items.EMERALD)) {
                state.deliveredItems += stack.getCount();
                if (stack.is(Items.EMERALD)) {
                    markerFound = true;
                }
                chest.setItem(slot, ItemStack.EMPTY);
            }
        }
        if (markerFound && state.markerChestTick < 0) {
            state.markerChestTick = now;
        }
    }

    /** Measure the two ledger hot paths directly while the real benchmark measures MSPT/GC. */
    private static void measureLedgerScaling(GameTestHelper context, State state) {
        if (state.activeOrderCount <= 0 || state.pipePositions.length == 0) return;
        try {
            PipeNetwork live = NetworkRegistry.getNetwork(context.getLevel(), state.pipePositions[0]);
            if (live == null) return;
            Method sync = PipeNetwork.class.getDeclaredMethod("syncActiveOrderLedger");
            sync.setAccessible(true);
            int iterations = 20;
            long allocatedStart = threadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                sync.invoke(live);
            }
            state.syncLedgerMs = (System.nanoTime() - start) / 1_000_000.0 / iterations;
            state.syncAllocatedBytes = Math.max(0, threadAllocatedBytes() - allocatedStart) / iterations;

            PipeNetwork reconstruction = new PipeNetwork(
                    UUID.randomUUID(), new NetworkGraph(), new MinecraftWorldView(context.getLevel()));
            Method restore = PipeNetwork.class.getDeclaredMethod("restorePersistedOrdersFor", BlockPos.class);
            restore.setAccessible(true);
            allocatedStart = threadAllocatedBytes();
            start = System.nanoTime();
            restore.invoke(reconstruction, state.pipePositions[0]);
            state.restoreLedgerMs = (System.nanoTime() - start) / 1_000_000.0;
            state.restoreAllocatedBytes = Math.max(0, threadAllocatedBytes() - allocatedStart);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Ledger scaling measurement failed", e);
        }
    }

    private static long threadAllocatedBytes() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sunBean) {
            return sunBean.getThreadAllocatedBytes(Thread.currentThread().getId());
        }
        return -1;
    }

    private static void writeResult(GameTestHelper context, State state, Scenario scenario) {
        double measuredSpeed = state.markerFirstHandoffIndex >= 0
                        && state.markerLastHandoffIndex > state.markerFirstHandoffIndex
                        && state.markerLastHandoffTick > state.markerFirstHandoffTick
                ? (state.markerLastHandoffIndex - state.markerFirstHandoffIndex)
                        / (double) (state.markerLastHandoffTick - state.markerFirstHandoffTick)
                : state.markerPipeTick >= 0 && state.markerChestTick > state.markerPipeTick
                        ? (scenario.distance() - state.markerPipeIndex) / (double) (state.markerChestTick - state.markerPipeTick)
                        : Double.NaN;
        long measuredDelivered = state.measurementDeliveredEnd - state.measurementDeliveredStart;
        double itemsPerSecond = measuredDelivered * 20.0 / MEASURE_TICKS;
        double avgMspt = state.mspt.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
        List<Double> sorted = new ArrayList<>(state.mspt);
        java.util.Collections.sort(sorted);
        double p50 = percentile(sorted, 0.50);
        double p95 = percentile(sorted, 0.95);
        double p99 = percentile(sorted, 0.99);
        double avgInFlight = state.inFlightSamples == 0 ? 0.0 : state.inFlightSum / (double) state.inFlightSamples;
        String json = "{"
                + "\"label\":\"" + jsonEscape(env("LOGISTICS_BENCHMARK_LABEL", "unlabelled")) + "\","
                + "\"distance\":" + scenario.distance() + ","
                + "\"speedSetting\":\"" + scenario.speedSetting() + "\","
                + "\"load\":\"" + scenario.load() + "\","
                + "\"repetition\":" + scenario.repetition() + ","
                + "\"measuredSpeed\":" + measuredSpeed + ","
                + "\"itemsPerSecond\":" + itemsPerSecond + ","
                + "\"avgMspt\":" + avgMspt + ","
                + "\"p50Mspt\":" + p50 + ","
                + "\"p95Mspt\":" + p95 + ","
                + "\"p99Mspt\":" + p99 + ","
                + "\"avgInFlightObjects\":" + avgInFlight + ","
                + "\"maxInFlightObjects\":" + state.maxInFlight + ","
                + "\"gcCount\":" + (state.measurementGcCountEnd - state.measurementGcCountStart) + ","
                + "\"gcTimeMs\":" + (state.measurementGcTimeEnd - state.measurementGcTimeStart) + ","
                + "\"activeOrders\":" + state.activeOrderCount + ","
                + "\"syncLedgerMs\":" + state.syncLedgerMs + ","
                + "\"restoreLedgerMs\":" + state.restoreLedgerMs + ","
                + "\"syncAllocatedBytes\":" + state.syncAllocatedBytes + ","
                + "\"restoreAllocatedBytes\":" + state.restoreAllocatedBytes + ","
                + "\"inputItems\":" + state.inputItems + ","
                + "\"deliveredItems\":" + state.deliveredItems
                + "}\n";
        Path output = Path.of(env("LOGISTICS_BENCHMARK_OUTPUT", "/home/ubuntu/transport-benchmark.jsonl"));
        try {
            Files.createDirectories(output.toAbsolutePath().getParent());
            Files.writeString(output, json, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("Could not write benchmark result", e);
        }
    }

    private static void teardown(GameTestHelper context, State state) {
        for (BlockPos pos : state.pipePositions) {
            context.getLevel().setBlock(pos.below(), Blocks.AIR.defaultBlockState(), 3);
            context.getLevel().setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        }
        context.getLevel().setBlock(state.chestPosition, Blocks.AIR.defaultBlockState(), 3);
        for (long key : state.forcedChunks) {
            context.getLevel().setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), false);
        }
        state.forcedChunks.clear();
    }

    private static boolean allPipesEmpty(State state) {
        for (PipeBlockEntity pipe : state.pipes) {
            if (!pipe.getTravelingItems().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void configureGoldSpeed(String speedSetting) {
        if ("before".equals(speedSetting)) {
            return;
        }
        try {
            Field field = LogisticsPipe.CONFIG.class.getField("PIPE_GOLD_POWERED_SPEED");
            ConfigKey<Float> key = (ConfigKey<Float>) field.get(null);
            Config config = ConfigRegistry.config(key.configId());
            config.set((ConfigKey) key, Float.parseFloat(speedSetting));
        } catch (NoSuchFieldException | IllegalAccessException | RuntimeException ignored) {
            // The pre-fixed-speed baseline does not have this key; it intentionally keeps stock physics.
        }
    }

    private static double percentile(List<Double> sorted, double fraction) {
        if (sorted.isEmpty()) {
            return Double.NaN;
        }
        int index = Math.min(sorted.size() - 1, (int) Math.ceil(fraction * sorted.size()) - 1);
        return sorted.get(Math.max(0, index));
    }

    private static long gcCount() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(bean -> bean.getCollectionCount()).sum();
    }

    private static long gcTimeMs() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(bean -> bean.getCollectionTime()).sum();
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}

package com.logistics.gametest.network;

import com.indemnity83.configory.Config;
import com.indemnity83.configory.ConfigRegistry;
import com.logistics.LogisticsPipe;
import com.logistics.gametest.GameTestPlayers;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.pipe.Module;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.pipe.ChassisPipe;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.pipe.modules.ProviderModule;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.pipe.network.MinecraftWorldView;
import com.logistics.core.lib.network.NetworkGraph;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.requester.OrderRequestResult;
import com.logistics.pipe.ui.ChassisInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.entity.item.ItemEntity;
import java.lang.reflect.Method;
import java.util.UUID;

/** Real-server requester bulk-order admission and delivery tests. */
public class RequesterBulkOrderGameTestBody {
    private static final BlockPos SOURCE = new BlockPos(0, 1, 1);
    private static final BlockPos PROVIDER = new BlockPos(1, 1, 1);
    private static final BlockPos REQUESTER = new BlockPos(2, 1, 1);
    private static final BlockPos DESTINATION = new BlockPos(3, 1, 1);

    private static void placeChargedPowerJunction(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.POWER_JUNCTION);
        PowerJunctionBlockEntity junction = (PowerJunctionBlockEntity) context.getBlockEntity(pos);
        IEnergyStorage storage = junction.energyStorage(null);
        long remaining = PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = storage.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
    }

    private static <T extends Module> T module(GameTestHelper context, BlockPos pos, Class<T> type) {
        PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(pos);
        if (!(entity.getBlockState().getBlock() instanceof PipeBlock block) || block.getPipe() == null) {
            throw new IllegalStateException("No pipe at " + pos);
        }
        T module = block.getPipe().getModule(type, entity);
        if (module == null) throw new IllegalStateException(type.getSimpleName() + " missing at " + pos);
        return module;
    }

    private static void fillChest(GameTestHelper context, BlockPos pos, Item item, int amount) {
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(pos);
        int remaining = amount;
        for (int slot = 0; slot < chest.getContainerSize() && remaining > 0; slot++) {
            int count = Math.min(64, remaining);
            chest.setItem(slot, new ItemStack(item, count));
            remaining -= count;
        }
        if (remaining > 0) throw new IllegalStateException("chest does not fit " + amount + " items");
    }

    private static int count(GameTestHelper context, BlockPos pos, Item item) {
        Container container = (Container) context.getLevel().getBlockEntity(context.absolutePos(pos));
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    private static void fillChestPart(GameTestHelper context, BlockPos pos, Item item, int amount) {
        if (amount > 0) fillChest(context, pos, item, amount);
    }

    private static void installMultiProviderNetwork(GameTestHelper context, int totalStock) {
        for (int i = 0; i < bulkProviderCount(); i++) {
            BlockPos provider = bulkProvider(i);
            context.setBlock(provider, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(provider);
            new ChassisInventory(entity).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));
            for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.UP, Direction.DOWN}) {
                context.setBlock(provider.relative(direction), Blocks.CHEST);
            }
        }
        stockMultiProviderChests(context, totalStock);
        context.setBlock(bulkRequester(), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(bulkDestination(), Blocks.CHEST);
        placeChargedPowerJunction(context, bulkRequester().above());
    }

    private static void stockMultiProviderChests(GameTestHelper context, int totalStock) {
        int providers = bulkProviderCount();
        int base = totalStock / providers;
        int extra = totalStock % providers;
        for (int i = 0; i < providers; i++) {
            int providerStock = base + (i < extra ? 1 : 0);
            for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.UP, Direction.DOWN}) {
                BlockPos chestPos = bulkProvider(i).relative(direction);
                clearContainer(context, chestPos);
                int chestStock = Math.min(1_728, providerStock);
                fillChestPart(context, chestPos, Items.DIAMOND, chestStock);
                providerStock -= chestStock;
            }
            if (providerStock != 0) throw new IllegalStateException("provider stock does not fit its four chests");
        }
    }

    private static void clearContainer(GameTestHelper context, BlockPos pos) {
        Container container = (Container) context.getLevel().getBlockEntity(context.absolutePos(pos));
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            container.setItem(slot, ItemStack.EMPTY);
        }
    }

    private static void refreshMultiProviderSupply(GameTestHelper context) {
        for (int i = 0; i < bulkProviderCount(); i++) {
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(bulkProvider(i));
            ProviderModule provider = module(context, bulkProvider(i), ProviderModule.class);
            provider.refreshSupply(providerContext(entity, provider));
        }
    }

    private static int bulkProviderCount() {
        return 10;
    }

    private static BlockPos bulkProvider(int index) {
        return new BlockPos(1 + index, 4, 7);
    }

    private static BlockPos bulkRequester() {
        return new BlockPos(11, 4, 7);
    }

    private static BlockPos bulkDestination() {
        return new BlockPos(12, 4, 7);
    }

    private static OrderRequestResult orderAt(GameTestHelper context, BlockPos requester, int amount) {
        return module(context, requester, RequesterModule.class).requestItem(
                ((PipeBlockEntity) context.getBlockEntity(requester)).createContext(),
                new ItemStack(Items.DIAMOND), amount);
    }

    private static int totalMultiProviderStock(GameTestHelper context) {
        int total = 0;
        for (int i = 0; i < bulkProviderCount(); i++) {
            for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.UP, Direction.DOWN}) {
                total += count(context, bulkProvider(i).relative(direction), Items.DIAMOND);
            }
        }
        return total;
    }

    private static int travelingInBulkLane(GameTestHelper context) {
        int total = 0;
        for (int i = 0; i < bulkProviderCount(); i++) {
            total += travelingAt(context, bulkProvider(i));
        }
        total += travelingAt(context, bulkRequester());
        return total;
    }

    private static int travelingAt(GameTestHelper context, BlockPos pos) {
        if (!(context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof PipeBlockEntity pipe)) return 0;
        return pipe.getTravelingItems().stream()
                .filter(item -> item.getStack().is(Items.DIAMOND))
                .mapToInt(item -> item.getStack().getCount()).sum();
    }

    private static void collectDestination(GameTestHelper context, BlockPos destination, int[] delivered) {
        Container container = (Container) context.getLevel().getBlockEntity(context.absolutePos(destination));
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(Items.DIAMOND)) {
                delivered[0] += stack.getCount();
                container.setItem(slot, ItemStack.EMPTY);
            }
        }
    }

    private static void collectDestinationItem(GameTestHelper context, BlockPos destination, Item item, int[] delivered) {
        Container container = (Container) context.getLevel().getBlockEntity(context.absolutePos(destination));
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) {
                delivered[0] += stack.getCount();
                container.setItem(slot, ItemStack.EMPTY);
            }
        }
    }

    private static int travelingItemAt(GameTestHelper context, BlockPos pos, Item item) {
        if (!(context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof PipeBlockEntity pipe)) return 0;
        return pipe.getTravelingItems().stream()
                .filter(traveling -> traveling.getStack().is(item))
                .mapToInt(traveling -> traveling.getStack().getCount()).sum();
    }

    private static void awaitBulkDelivery(GameTestHelper context, int amount, BlockPos requester, BlockPos destination,
            java.util.function.IntSupplier sourceRemaining, java.util.function.IntSupplier traveling) {
        int[] delivered = {0};
        long[] acceptedAt = {-1};
        long[] lastNano = {System.nanoTime()};
        long[] orderNanos = {-1};
        long[] maxProviderQueue = {0};
        java.util.List<Double> tickMillis = new java.util.ArrayList<>();
        context.onEachTick(() -> {
            long now = System.nanoTime();
            tickMillis.add((now - lastNano[0]) / 1_000_000.0);
            lastNano[0] = now;
            collectDestination(context, destination, delivered);
            if (destination.equals(bulkDestination())) {
                long queued = 0;
                for (int i = 0; i < bulkProviderCount(); i++) {
                    ProviderModule provider = module(context, bulkProvider(i), ProviderModule.class);
                    if (provider != null) {
                        queued += provider.pendingDispatchAmount(
                                ((PipeBlockEntity) context.getBlockEntity(bulkProvider(i))).createContext());
                    }
                }
                maxProviderQueue[0] = Math.max(maxProviderQueue[0], queued);
            }
        });
        context.runAfterDelay(10, () -> {
            long started = System.nanoTime();
            OrderRequestResult result = orderAt(context, requester, amount);
            orderNanos[0] = System.nanoTime() - started;
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail(amount + " item order was not accepted: " + result.status());
                return;
            }
            acceptedAt[0] = context.getLevel().getGameTime();
        });
        context.succeedWhen(() -> {
            if (delivered[0] < amount) {
                throw new GameTestAssertException("waiting for bulk delivery: delivered=" + delivered[0]
                        + ", source=" + sourceRemaining.getAsInt());
            }
            if (delivered[0] != amount || sourceRemaining.getAsInt() != 0 || traveling.getAsInt() != 0) {
                context.fail("bulk conservation mismatch: delivered=" + delivered[0]
                        + ", source=" + sourceRemaining.getAsInt() + ", traveling=" + traveling.getAsInt());
                return;
            }
            if (destination.equals(bulkDestination())) {
                assertNoOutstandingAccounting(context, requester, Items.DIAMOND,
                        java.util.stream.IntStream.range(0, bulkProviderCount())
                                .mapToObj(RequesterBulkOrderGameTestBody::bulkProvider).toArray(BlockPos[]::new));
            } else {
                assertNoOutstandingAccounting(context, requester, Items.DIAMOND, PROVIDER);
            }
            double avgMspt = tickMillis.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double maxMspt = tickMillis.stream().mapToDouble(Double::doubleValue).max().orElse(0);
            Runtime runtime = Runtime.getRuntime();
            long usedMemory = runtime.totalMemory() - runtime.freeMemory();
            LogisticsPipe.LOGGER.info(
                    "[BulkOrderTest] delivered {} items in {} ticks; order admission {} us; avg tick {} ms; max tick {} ms; theoretical tps {}; max provider queue {}; heap {} MiB",
                    amount, context.getLevel().getGameTime() - acceptedAt[0], orderNanos[0] / 1_000L,
                    String.format(java.util.Locale.ROOT, "%.3f", avgMspt),
                    String.format(java.util.Locale.ROOT, "%.3f", maxMspt),
                    String.format(java.util.Locale.ROOT, "%.1f", avgMspt <= 0 ? 0 : 1000.0 / avgMspt),
                    maxProviderQueue[0], usedMemory / (1024 * 1024));
        });
    }

    private static long pendingProviderQueue(GameTestHelper context, BlockPos... providers) {
        long total = 0;
        for (BlockPos providerPos : providers) {
            ProviderModule provider = module(context, providerPos, ProviderModule.class);
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(providerPos);
            total += provider.pendingDispatchAmount(providerContext(entity, provider));
        }
        return total;
    }

    private static PipeContext providerContext(PipeBlockEntity entity, ProviderModule provider) {
        ItemStack installed = new ChassisInventory(entity).getItem(0);
        return entity.createContext().withModuleStateKey(provider, ChassisPipe.moduleStateKey(installed, provider));
    }

    private static void assertNoOutstandingAccounting(
            GameTestHelper context, BlockPos requester, Item item, BlockPos... providers) {
        PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(requester));
        if (network != null && network.snapshotOrders(16, false).stream()
                .anyMatch(order -> order.queued() > 0 || order.inTransit() > 0)) {
            throw new GameTestAssertException("order book still has active entries after physical delivery");
        }
        long reserved = network == null ? -1 : network.activeReservedAmount(ItemStorageLookup.of(new ItemStack(item)));
        long providerQueue = pendingProviderQueue(context, providers);
        if (reserved != 0 || providerQueue != 0) {
            throw new GameTestAssertException("reservation/provider queue not settled: reserved="
                    + reserved + ", providerQueue=" + providerQueue);
        }
    }

    private static void installSimpleNetwork(GameTestHelper context, int stock) {
        context.setBlock(SOURCE, Blocks.CHEST);
        context.setBlock(PROVIDER, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        context.setBlock(REQUESTER, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(DESTINATION, Blocks.CHEST);
        placeChargedPowerJunction(context, PROVIDER.above());
        fillChest(context, SOURCE, Items.DIAMOND, stock);
        PipeBlockEntity provider = (PipeBlockEntity) context.getBlockEntity(PROVIDER);
        new ChassisInventory(provider).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));
    }

    private static OrderRequestResult order(GameTestHelper context, int amount) {
        return orderAt(context, REQUESTER, amount);
    }

    /** The pre-fix reproduction shape: two same-tick 576 item manual orders must not oversell 1,000 stock. */
    public static void testSameTickManualOrdersCannotOversellStock(GameTestHelper context) {
        installSimpleNetwork(context, 1_000);
        context.runAfterDelay(10, () -> {
            OrderRequestResult first = order(context, 576);
            OrderRequestResult second = order(context, 576);
            if (first.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("first order should be accepted, got " + first.status());
                return;
            }
            if (second.status() == OrderRequestResult.Status.ACCEPTED) {
                context.fail("second same-tick order oversold the network: 1152 requested from 1000 stock");
                return;
            }
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(REQUESTER));
            long ordered = network == null ? -1 : network.getOrderedAmountFor(
                    context.absolutePos(REQUESTER), new ItemStack(Items.DIAMOND));
            if (ordered != 576) {
                context.fail("exactly one 576 item order should be outstanding, got " + ordered);
                return;
            }
            context.succeed();
        });
    }

    /** One full chest is manually ordered and physically delivered with exact source/destination conservation. */
    public static void testManualBulkOrder1728DeliveredAndConserved(GameTestHelper context) {
        installSimpleNetwork(context, 1_728);
        context.runAfterDelay(10, () -> {
            OrderRequestResult result = order(context, 1_728);
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("1728 item order was not accepted: " + result.status());
            }
        });
        context.succeedWhen(() -> {
            int delivered = count(context, DESTINATION, Items.DIAMOND);
            int source = count(context, SOURCE, Items.DIAMOND);
            if (delivered < 1_728) {
                throw new GameTestAssertException("waiting for bulk delivery: delivered=" + delivered + ", source=" + source);
            }
            if (delivered != 1_728 || source != 0) {
                context.fail("bulk conservation mismatch: delivered=" + delivered + ", source=" + source);
                return;
            }
            assertNoOutstandingAccounting(context, REQUESTER, Items.DIAMOND, PROVIDER);
        });
    }

    /** Two full chests are delivered through one provider without splitting items into oversized stacks. */
    public static void testManualBulkOrder3456DeliveredAndConserved(GameTestHelper context) {
        installSimpleNetwork(context, 1_728);
        BlockPos secondSource = PROVIDER.north();
        context.setBlock(secondSource, Blocks.CHEST);
        fillChest(context, secondSource, Items.DIAMOND, 1_728);
        awaitBulkDelivery(context, 3_456, REQUESTER, DESTINATION,
                () -> count(context, SOURCE, Items.DIAMOND) + count(context, secondSource, Items.DIAMOND),
                () -> travelingAt(context, PROVIDER) + travelingAt(context, REQUESTER));
    }

    /** The 6,400 boundary is delivered across providers rather than only clamp-checked in a unit test. */
    public static void testManualBulkOrder6400AcrossProvidersDeliveredAndConserved(GameTestHelper context) {
        installMultiProviderNetwork(context, 6_400);
        awaitBulkDelivery(context, 6_400, bulkRequester(), bulkDestination(),
                () -> totalMultiProviderStock(context), () -> travelingInBulkLane(context));
    }

    /** Ten thousand items distributed across ten providers are delivered as one manual FULL order. */
    public static void testManualBulkOrder10000AcrossProvidersDeliveredAndConserved(GameTestHelper context) {
        installMultiProviderNetwork(context, 10_000);
        awaitBulkDelivery(context, 10_000, bulkRequester(), bulkDestination(),
                () -> totalMultiProviderStock(context), () -> travelingInBulkLane(context));
    }

    /** The configured manual ceiling is exercised end to end across ten parallel MkII providers. */
    public static void testManualBulkOrder65536AcrossProvidersDeliveredAndConserved(GameTestHelper context) {
        installMultiProviderNetwork(context, 65_536);
        awaitBulkDelivery(context, 65_536, bulkRequester(), bulkDestination(),
                () -> totalMultiProviderStock(context), () -> travelingInBulkLane(context));
    }

    /**
     * The hard configured manual-order ceiling: one million physical items across 149 providers are
     * accepted, ledger-restored, and delivered completely while admission/scan/MSPT/heap are measured.
     */
    public static void testManualBulkOrderMillionDeliveredPersistedAndMeasured(GameTestHelper context) {
        if (!"1".equals(System.getenv("LOGISTICS_RUN_MILLION_ORDER_TEST"))) {
            context.succeed();
            return;
        }
        final int amount = 1_000_000;
        long setupStart = System.nanoTime();
        installMillionProviderNetwork(context, amount);
        double setupMs = (System.nanoTime() - setupStart) / 1_000_000.0;

        int[] delivered = {0};
        long[] acceptedAt = {-1};
        long[] lastNano = {System.nanoTime()};
        long[] admissionMicros = {-1};
        long[] scanMicros = {-1};
        long[] ledgerSyncMicros = {-1};
        long[] ledgerRestoreMicros = {-1};
        long[] maxProviderQueue = {0};
        long[] maxReserved = {0};
        long[] maxHeap = {0};
        boolean[] ordered = {false};
        java.util.List<Double> tickMillis = new java.util.ArrayList<>();

        context.onEachTick(() -> {
            long now = System.nanoTime();
            tickMillis.add((now - lastNano[0]) / 1_000_000.0);
            lastNano[0] = now;
            collectDestination(context, millionDestination(), delivered);
            collectDestination(context, millionDestination().east(), delivered);
            if (context.getLevel().getGameTime() % 100 == 0) {
                BlockPos min = context.absolutePos(new BlockPos(0, 6, 5));
                BlockPos max = context.absolutePos(new BlockPos(224, 10, 9));
                AABB bounds = new AABB(min.getX(), min.getY(), min.getZ(),
                        max.getX() + 1.0, max.getY() + 1.0, max.getZ() + 1.0).inflate(2.0);
                java.util.List<ItemEntity> drops = context.getLevel().getEntitiesOfClass(ItemEntity.class, bounds,
                        entity -> entity.getItem().is(Items.DIAMOND));
                if (!drops.isEmpty()) {
                    LogisticsPipe.LOGGER.info("[MillionOrderTest] tick {} droppedEntities {} droppedItems {} first {}",
                            context.getLevel().getGameTime(), drops.size(),
                            drops.stream().mapToLong(entity -> entity.getItem().getCount()).sum(),
                            drops.stream().limit(5).map(entity -> entity.blockPosition().toShortString()).toList());
                }
            }
            if (context.getLevel().getGameTime() % 5 == 0) {
                maxProviderQueue[0] = Math.max(maxProviderQueue[0], pendingMillionProviderQueue(context));
                PipeNetwork network = NetworkRegistry.getNetwork(
                        context.getLevel(), context.absolutePos(millionRequester()));
                if (network != null) {
                    maxReserved[0] = Math.max(maxReserved[0], network.activeReservedAmount(
                            ItemStorageLookup.of(new ItemStack(Items.DIAMOND))));
                }
                Runtime runtime = Runtime.getRuntime();
                maxHeap[0] = Math.max(maxHeap[0], runtime.totalMemory() - runtime.freeMemory());
            }
        });

        context.runAfterDelay(20, () -> {
            long exposed = 0;
            int doubleChestTypes = 0;
            for (int i = 0; i < millionProviderCount(); i++) {
                BlockPos provider = millionProvider(i);
                for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.DOWN, Direction.UP}) {
                    BlockPos primary = provider.relative(direction);
                    if (context.getBlockState(primary).getValue(net.minecraft.world.level.block.ChestBlock.TYPE)
                            != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                        doubleChestTypes++;
                    }
                    var storage = ItemStorageLookup.find(context.getLevel(), context.absolutePos(primary), direction.getOpposite());
                    if (storage != null) {
                        for (var view : storage.contents()) {
                            if (view.resource().toStack(1).is(Items.DIAMOND)) exposed += view.amount();
                        }
                    }
                }
            }
            LogisticsPipe.LOGGER.info("[MillionOrderTest] exposed stock {} across {} non-single primary chest states", exposed, doubleChestTypes);
            long scanStart = System.nanoTime();
            refreshMillionProviderSupply(context);
            scanMicros[0] = (System.nanoTime() - scanStart) / 1_000L;
        });

        context.runAfterDelay(30, () -> {
            Config config = ConfigRegistry.config(LogisticsPipe.CONFIG.REQUESTER_MANUAL_ORDER_MAX.configId());
            config.set(LogisticsPipe.CONFIG.REQUESTER_MANUAL_ORDER_MAX, 1_000_000);
            OrderRequestResult result;
            long started = System.nanoTime();
            try {
                result = orderAt(context, millionRequester(), amount);
                admissionMicros[0] = (System.nanoTime() - started) / 1_000L;
            } finally {
                config.set(LogisticsPipe.CONFIG.REQUESTER_MANUAL_ORDER_MAX, 65_536);
            }
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("1,000,000 item order was not accepted at the hard ceiling: " + result.status());
                return;
            }
            long[] ledger = measureMillionLedgerPersistence(context);
            ledgerSyncMicros[0] = ledger[0];
            ledgerRestoreMicros[0] = ledger[1];
            if (ledger[2] != amount) {
                context.fail("1,000,000 item active-order ledger restored " + ledger[2] + " items");
                return;
            }
            ordered[0] = true;
            acceptedAt[0] = context.getLevel().getGameTime();
        });

        context.succeedWhen(() -> {
            if (!ordered[0] || delivered[0] < amount) {
                throw new GameTestAssertException("waiting for million-item requester delivery: delivered="
                        + delivered[0] + ", maxProviderQueue=" + maxProviderQueue[0]);
            }
            int source = totalMillionProviderStock(context);
            int traveling = travelingInMillionLane(context);
            BlockPos min = context.absolutePos(new BlockPos(0, 6, 5));
            BlockPos max = context.absolutePos(new BlockPos(224, 10, 9));
            AABB bounds = new AABB(min.getX(), min.getY(), min.getZ(),
                    max.getX() + 1.0, max.getY() + 1.0, max.getZ() + 1.0).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, bounds,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            if (source != 0 || traveling != 0 || dropped != 0) {
                context.fail("million-item delivery residue: source=" + source
                        + ", traveling=" + traveling + ", dropped=" + dropped);
                return;
            }
            assertNoOutstandingAccounting(context, millionRequester(), Items.DIAMOND,
                    java.util.stream.IntStream.range(0, millionProviderCount())
                            .mapToObj(RequesterBulkOrderGameTestBody::millionProvider).toArray(BlockPos[]::new));
            double avgMspt = tickMillis.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double maxMspt = tickMillis.stream().mapToDouble(Double::doubleValue).max().orElse(0);
            LogisticsPipe.LOGGER.info(
                    "[MillionOrderTest] delivered {} items in {} ticks; setup {} ms; providerScan {} us; admission {} us; ledgerSync {} us; ledgerRestore {} us; avgTick {} ms; maxTick {} ms; maxProviderQueue {}; maxReserved {}; maxHeapMiB {}",
                    amount, context.getLevel().getGameTime() - acceptedAt[0],
                    String.format(java.util.Locale.ROOT, "%.3f", setupMs),
                    scanMicros[0], admissionMicros[0], ledgerSyncMicros[0], ledgerRestoreMicros[0],
                    String.format(java.util.Locale.ROOT, "%.3f", avgMspt),
                    String.format(java.util.Locale.ROOT, "%.3f", maxMspt),
                    maxProviderQueue[0], maxReserved[0], maxHeap[0] / (1024 * 1024));
        });
    }

    private static int millionProviderCount() {
        return 73;
    }

    private static int millionLaneSpacing() {
        return 3;
    }

    private static BlockPos millionProvider(int index) {
        return new BlockPos(1 + index * millionLaneSpacing(), 8, 7);
    }

    private static BlockPos millionRequester() {
        return new BlockPos(1 + millionProviderCount() * millionLaneSpacing(), 8, 7);
    }

    private static BlockPos millionDestination() {
        return millionRequester().east();
    }

    private static boolean millionMkiiProvider(int index) {
        return index % 15 == 0;
    }

    /** All physical chest halves. Each provider face uses one vanilla double chest (3,456 items). */
    private static java.util.List<BlockPos> millionChests(BlockPos provider) {
        java.util.List<BlockPos> chests = new java.util.ArrayList<>();
        for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.DOWN, Direction.UP}) {
            BlockPos primary = provider.relative(direction);
            chests.add(primary);
            chests.add(primary.east());
        }
        return chests;
    }

    private static void placeHorizontalDoubleChest(GameTestHelper context, BlockPos west, BlockPos east) {
        context.setBlock(west, Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.LEFT));
        context.setBlock(east, Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
    }

    private static void placeMillionDoubleChests(GameTestHelper context, BlockPos provider) {
        for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.DOWN, Direction.UP}) {
            BlockPos primary = provider.relative(direction);
            placeHorizontalDoubleChest(context, primary, primary.east());
        }
    }

    private static void installMillionProviderNetwork(GameTestHelper context, int amount) {
        java.util.Set<Long> forcedChunks = new java.util.HashSet<>();
        for (int x = 0; x <= millionDestination().east().getX(); x++) {
            BlockPos absolute = context.absolutePos(new BlockPos(x, 8, 7));
            long chunk = net.minecraft.world.level.ChunkPos.asLong(absolute.getX() >> 4, absolute.getZ() >> 4);
            if (forcedChunks.add(chunk)) {
                context.getLevel().setChunkForced(absolute.getX() >> 4, absolute.getZ() >> 4, true);
            }
        }

        // Empty chassis connectors keep the whole lane network-routed at logistics speed while
        // leaving one horizontal gap between neighboring double-chest pairs.
        for (int x = 1; x < millionRequester().getX(); x++) {
            if ((x - 1) % millionLaneSpacing() != 0) {
                context.setBlock(new BlockPos(x, 8, 7), LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK1);
            }
        }

        for (int i = 0; i < millionProviderCount(); i++) {
            BlockPos provider = millionProvider(i);
            context.setBlock(provider, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(provider);
            boolean mkii = millionMkiiProvider(i);
            new ChassisInventory(entity).setItem(0, new ItemStack(
                    mkii ? LogisticsPipe.ITEM.PROVIDER_MODULE_MKII : LogisticsPipe.ITEM.PROVIDER_MODULE));
            ProviderModule providerModule = module(context, provider, ProviderModule.class);
            int scanOffset = mkii ? (i / 15) % 6 : i % 6;
            providerContext(entity, providerModule).saveInt(providerModule, "ticks_since_scan", scanOffset);
            placeMillionDoubleChests(context, provider);
            if (i % 10 == 9) {
                // Beside the second connector after this provider; never on top of a chest half.
                placeChargedPowerJunction(context, provider.offset(2, 0, -1));
            }
        }
        context.setBlock(millionRequester(), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        // A double chest absorbs delivery bursts that exceed one chest's 1,728-item capacity.
        placeHorizontalDoubleChest(context, millionDestination(), millionDestination().east());

        int remaining = amount;
        for (int i = 0; i < millionProviderCount() && remaining > 0; i++) {
            for (BlockPos chest : millionChests(millionProvider(i))) {
                int count = Math.min(1_728, remaining);
                fillChestPart(context, chest, Items.DIAMOND, count);
                remaining -= count;
            }
        }
        if (remaining != 0) throw new IllegalStateException("million-order stock does not fit the provider lanes");
    }

    private static void refreshMillionProviderSupply(GameTestHelper context) {
        for (int i = 0; i < millionProviderCount(); i++) {
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(millionProvider(i));
            ProviderModule provider = module(context, millionProvider(i), ProviderModule.class);
            provider.refreshSupply(providerContext(entity, provider));
        }
    }

    private static int totalMillionProviderStock(GameTestHelper context) {
        int total = 0;
        for (int i = 0; i < millionProviderCount(); i++) {
            for (BlockPos chest : millionChests(millionProvider(i))) {
                total += count(context, chest, Items.DIAMOND);
            }
        }
        return total;
    }

    private static int travelingInMillionLane(GameTestHelper context) {
        int total = travelingAt(context, millionRequester());
        for (int x = 1; x < millionRequester().getX(); x++) {
            total += travelingAt(context, new BlockPos(x, 8, 7));
        }
        return total;
    }

    private static long pendingMillionProviderQueue(GameTestHelper context) {
        long total = 0;
        for (int i = 0; i < millionProviderCount(); i++) {
            ProviderModule provider = module(context, millionProvider(i), ProviderModule.class);
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(millionProvider(i));
            total += provider.pendingDispatchAmount(providerContext(entity, provider));
        }
        return total;
    }

    private static long[] measureMillionLedgerPersistence(GameTestHelper context) {
        try {
            BlockPos absoluteRequester = context.absolutePos(millionRequester());
            PipeNetwork live = NetworkRegistry.getNetwork(context.getLevel(), absoluteRequester);
            if (live == null) throw new IllegalStateException("million-order network missing");
            Method sync = PipeNetwork.class.getDeclaredMethod("syncActiveOrderLedger");
            sync.setAccessible(true);
            long start = System.nanoTime();
            sync.invoke(live);
            long syncMicros = (System.nanoTime() - start) / 1_000L;

            PipeNetwork reconstruction = new PipeNetwork(
                    UUID.randomUUID(), new NetworkGraph(), new MinecraftWorldView(context.getLevel()));
            Method restore = PipeNetwork.class.getDeclaredMethod("restorePersistedOrdersFor", BlockPos.class);
            restore.setAccessible(true);
            start = System.nanoTime();
            restore.invoke(reconstruction, absoluteRequester);
            long restoreMicros = (System.nanoTime() - start) / 1_000L;
            long restored = reconstruction.getOrderedAmountFor(absoluteRequester, new ItemStack(Items.DIAMOND));
            return new long[] {syncMicros, restoreMicros, restored};
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("million-order ledger measurement failed", e);
        }
    }

    /**
     * Cancelling after the first physical delivery must release order bookkeeping without losing
     * cargo that was already committed to the asynchronous provider queue or travelling pipe.
     * Cancellation is not a recall mechanism for committed cargo; the conservation invariant is
     * that every sourced item is still accounted for and settles exactly once.
     */
    public static void testManualBulkOrderCancellationConservesCommittedCargo(GameTestHelper context) {
        installSimpleNetwork(context, 1_728);
        int[] delivered = {0};
        boolean[] cancelled = {false};
        context.onEachTick(() -> {
            collectDestination(context, DESTINATION, delivered);
            if (cancelled[0] || delivered[0] <= 0) return;
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(REQUESTER));
            if (network == null) return;
            var active = network.snapshotOrders(8, false).stream()
                    .filter(order -> order.queued() > 0 || order.inTransit() > 0)
                    .findFirst();
            if (active.isEmpty()) return;
            network.cancelOrder(active.get().orderId());
            cancelled[0] = true;
            long reserved = network.activeReservedAmount(ItemStorageLookup.of(new ItemStack(Items.DIAMOND)));
            if (reserved != 0) {
                context.fail("cancellation left diamond reservations active: " + reserved);
            }
        });
        context.runAfterDelay(10, () -> {
            OrderRequestResult result = order(context, 1_728);
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("1728 item cancellation-test order was not accepted: " + result.status());
            }
        });
        context.succeedWhen(() -> {
            if (!cancelled[0]) {
                throw new GameTestAssertException("waiting for first delivered item before cancellation");
            }
            long providerQueue = pendingProviderQueue(context, PROVIDER);
            int traveling = travelingAt(context, PROVIDER) + travelingAt(context, REQUESTER);
            if (providerQueue > 0 || traveling > 0) {
                throw new GameTestAssertException("waiting for committed cargo to settle after cancellation: queue="
                        + providerQueue + ", traveling=" + traveling);
            }
            int source = count(context, SOURCE, Items.DIAMOND);
            if (delivered[0] + source != 1_728) {
                context.fail("cancelled bulk order conservation mismatch: delivered=" + delivered[0]
                        + ", source=" + source + ", traveling=" + traveling + ", providerQueue=" + providerQueue);
                return;
            }
            assertNoOutstandingAccounting(context, REQUESTER, Items.DIAMOND, PROVIDER);
        });
    }

    /** Repeat real-packet 65,536-item order/cancel cycles and leave no unbounded bookkeeping growth. */
    public static void testManualBulkOrder65536CancellationCyclesAreBounded(GameTestHelper context) {
        final int cycles = 5;
        final int amount = 65_536;
        installMultiProviderNetwork(context, amount);

        net.minecraft.server.level.ServerPlayer player =
                GameTestPlayers.connectedPlayer(context, GameType.CREATIVE);
        BlockPos absoluteRequester = context.absolutePos(bulkRequester());
        player.setPos(absoluteRequester.getX() + 0.5, absoluteRequester.getY() + 1.0,
                absoluteRequester.getZ() + 0.5);

        final com.logistics.pipe.ui.RequesterScreenHandler[] menu = {null};
        final int[] phase = {0};
        final int[] cycle = {0};
        final int[] delivered = {0};
        final long[] nextOrderTick = {12};
        final long[] maxProviderQueue = {0};
        final long[] maxReserved = {0};
        final long[] maxHeap = {0};

        context.runAfterDelay(1, () -> {
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(bulkRequester());
            module(context, bulkRequester(), RequesterModule.class).onWrench(entity.createContext(), player);
            if (!(player.containerMenu instanceof com.logistics.pipe.ui.RequesterScreenHandler requesterMenu)
                    || !absoluteRequester.equals(requesterMenu.getPipePos())) {
                context.fail("bulk cancellation player could not open the real requester menu");
                return;
            }
            menu[0] = requesterMenu;
            nextOrderTick[0] = context.getLevel().getGameTime() + 11;
        });

        context.onEachTick(() -> {
            if (menu[0] == null) return;
            collectDestination(context, bulkDestination(), delivered);
            long providerQueue = pendingProviderQueue(context,
                    java.util.stream.IntStream.range(0, bulkProviderCount())
                            .mapToObj(RequesterBulkOrderGameTestBody::bulkProvider).toArray(BlockPos[]::new));
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), absoluteRequester);
            long reserved = network == null ? 0 : network.activeReservedAmount(ItemStorageLookup.of(new ItemStack(Items.DIAMOND)));
            long heap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            maxProviderQueue[0] = Math.max(maxProviderQueue[0], providerQueue);
            maxReserved[0] = Math.max(maxReserved[0], reserved);
            maxHeap[0] = Math.max(maxHeap[0], heap);
            long nowTick = context.getLevel().getGameTime();

            if (phase[0] == 0) {
                if (nowTick < nextOrderTick[0]) return;
                long nonce = 880_000L + cycle[0];
                if (cycle[0] > 0) {
                    try {
                        // Admission cooldown is wall-clock based while GameTest ticks are unthrottled.
                        Thread.sleep(550);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        context.fail("interrupted while crossing the real admission cooldown");
                        return;
                    }
                }
                RequesterOrderResultPacket response = sendSingleOrderPacket(player, absoluteRequester,
                        amount, menu[0].containerId, nonce);
                if (response == null || response.results().isEmpty()
                        || !"ACCEPTED".equals(response.results().get(0).status())) {
                    context.fail("65,536 item real-packet order was not accepted in cycle " + cycle[0]
                            + ": " + (response == null || response.results().isEmpty()
                            ? "no response" : response.results().get(0).status()));
                    return;
                }
                phase[0] = 1;
                return;
            }

            if (phase[0] == 1) {
                if (delivered[0] <= 0 || network == null) return;
                var active = network.snapshotOrders(8, false).stream()
                        .filter(order -> order.queued() > 0 || order.inTransit() > 0)
                        .findFirst();
                if (active.isEmpty()) return;
                network.cancelOrder(active.get().orderId());
                phase[0] = 2;
                return;
            }

            boolean activeOrders = network != null && network.snapshotOrders(16, false).stream()
                    .anyMatch(order -> order.queued() > 0 || order.inTransit() > 0);
            int traveling = travelingInBulkLane(context);
            if (providerQueue > 0 || traveling > 0 || reserved > 0 || activeOrders) return;

            int source = totalMultiProviderStock(context);
            if (delivered[0] + source != amount) {
                context.fail("65,536 cancellation cycle conservation mismatch: cycle=" + cycle[0]
                        + ", delivered=" + delivered[0] + ", source=" + source
                        + ", traveling=" + traveling + ", providerQueue=" + providerQueue);
                return;
            }
            int receipts = LogisticsWorldData.activeOrderReceiptCount(
                    context.getLevel(), absoluteRequester, player.getUUID());
            if (receipts != cycle[0] + 1) {
                context.fail("receipt count did not grow exactly once for cycle " + cycle[0]
                        + ": " + receipts);
                return;
            }
            LogisticsPipe.LOGGER.info(
                    "[BulkCancelDurability] cycle={} delivered={} returnedToSource={} maxProviderQueue={} maxReserved={} receipts={} heapMiB={}",
                    cycle[0], delivered[0], source, maxProviderQueue[0], maxReserved[0], receipts,
                    maxHeap[0] / (1024 * 1024));

            cycle[0]++;
            maxProviderQueue[0] = 0;
            maxReserved[0] = 0;
            maxHeap[0] = 0;
            if (cycle[0] >= cycles) {
                GameTestPlayers.disconnect(player);
                context.succeed();
                return;
            }
            stockMultiProviderChests(context, amount);
            refreshMultiProviderSupply(context);
            clearContainer(context, bulkDestination());
            delivered[0] = 0;
            nextOrderTick[0] = nowTick + 12;
            phase[0] = 0;
        });
    }

    private static RequesterOrderResultPacket sendSingleOrderPacket(net.minecraft.server.level.ServerPlayer player,
            BlockPos pipePos, int amount, int containerId, long nonce) {
        final RequesterOrderResultPacket[] captured = {null};
        Object previous = swapServerSender((target, packet) -> {
            if (target == player && packet instanceof RequesterOrderResultPacket result) {
                captured[0] = result;
            }
        });
        try {
            new RequestItemPacket(pipePos, new ItemStack(Items.DIAMOND), amount, containerId, nonce).handle(player);
        } finally {
            swapServerSender(previousSender(previous));
        }
        return captured[0];
    }

    private static ServerNetworking.Sender previousSender(Object previous) {
        return (ServerNetworking.Sender) previous;
    }

    private static Object swapServerSender(ServerNetworking.Sender replacement) {
        try {
            var field = ServerNetworking.class.getDeclaredField("sender");
            field.setAccessible(true);
            Object previous = field.get(null);
            field.set(null, replacement);
            return previous;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A manual order larger than one inventory stack is crafted from real ingredients and delivered completely. */
    public static void testManualCraftedBulkOrder1024DeliveredAndConserved(GameTestHelper context) {
        BlockPos sourcePos = new BlockPos(0, 1, 1);
        BlockPos providerPos = new BlockPos(1, 1, 1);
        BlockPos craftingPos = new BlockPos(2, 1, 1);
        BlockPos crafterPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 1);
        BlockPos destPos = new BlockPos(4, 1, 1);

        context.setBlock(sourcePos, Blocks.CHEST);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        context.setBlock(crafterPos, Blocks.CRAFTER);
        context.setBlock(craftingPos, LogisticsPipe.BLOCK.CRAFTING_LOGISTICS_PIPE);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(destPos, Blocks.CHEST);
        placeChargedPowerJunction(context, providerPos.above());
        fillChest(context, sourcePos, Items.OAK_LOG, 256);
        PipeBlockEntity provider = (PipeBlockEntity) context.getBlockEntity(providerPos);
        new ChassisInventory(provider).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));

        CraftingModuleAccess.configure(context, craftingPos, Items.OAK_LOG, Items.OAK_PLANKS, 4);

        int[] delivered = {0};
        long[] acceptedAt = {-1};
        context.onEachTick(() -> collectDestinationItem(context, destPos, Items.OAK_PLANKS, delivered));
        context.runAfterDelay(45, () -> {
            OrderRequestResult result = module(context, requesterPos, RequesterModule.class).requestItem(
                    ((PipeBlockEntity) context.getBlockEntity(requesterPos)).createContext(),
                    new ItemStack(Items.OAK_PLANKS), 1024);
            if (result.status() != OrderRequestResult.Status.ACCEPTED) {
                context.fail("1024 item craft order was not accepted: " + result.status());
                return;
            }
            acceptedAt[0] = context.getLevel().getGameTime();
        });
        context.succeedWhen(() -> {
            int source = count(context, sourcePos, Items.OAK_LOG);
            int traveling = travelingItemAt(context, providerPos, Items.OAK_LOG)
                    + travelingItemAt(context, craftingPos, Items.OAK_LOG)
                    + travelingItemAt(context, craftingPos, Items.OAK_PLANKS)
                    + travelingItemAt(context, requesterPos, Items.OAK_PLANKS);
            if (delivered[0] < 1024) {
                throw new GameTestAssertException("waiting for crafted bulk delivery: delivered=" + delivered[0]
                        + ", source=" + source + ", traveling=" + traveling);
            }
            int crafterLogs = count(context, crafterPos, Items.OAK_LOG);
            int crafterPlanks = count(context, crafterPos, Items.OAK_PLANKS);
            if (delivered[0] != 1024 || source != 0 || traveling != 0 || crafterLogs != 0 || crafterPlanks != 0) {
                context.fail("crafted bulk conservation mismatch: delivered=" + delivered[0]
                        + ", source=" + source + ", traveling=" + traveling
                        + ", crafterLogs=" + crafterLogs + ", crafterPlanks=" + crafterPlanks);
                return;
            }
            assertNoOutstandingAccounting(context, requesterPos, Items.OAK_PLANKS, providerPos);
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(requesterPos));
            long reservedLogs = network == null ? -1 : network.activeReservedAmount(ItemStorageLookup.of(new ItemStack(Items.OAK_LOG)));
            if (reservedLogs != 0) {
                throw new GameTestAssertException("ingredient reservation not settled: logs=" + reservedLogs);
            }
            LogisticsPipe.LOGGER.info("[BulkOrderTest] consumed 256 logs, generated and delivered 1024 planks in {} ticks; residual source/crafter/traveling=0",
                    context.getLevel().getGameTime() - acceptedAt[0]);
        });
    }

    private static final class CraftingModuleAccess {
        private static void configure(GameTestHelper context, BlockPos pos, Item ingredient, Item result, int resultCount) {
            com.logistics.pipe.modules.CraftingModule crafting = module(context, pos, com.logistics.pipe.modules.CraftingModule.class);
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(pos);
            var pipeCtx = entity.createContext();
            crafting.setIngredient(pipeCtx, 0, BuiltInRegistries.ITEM.getKey(ingredient).toString(), 1);
            crafting.setResult(pipeCtx, BuiltInRegistries.ITEM.getKey(result).toString(), resultCount);
        }
    }
}

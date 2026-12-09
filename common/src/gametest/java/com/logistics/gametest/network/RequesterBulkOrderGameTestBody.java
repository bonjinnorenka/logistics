package com.logistics.gametest.network;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.pipe.Module;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.pipe.modules.ProviderModule;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.core.lib.storage.ItemStorageLookup;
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
import net.minecraft.world.level.block.entity.ChestBlockEntity;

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
        int providers = bulkProviderCount();
        int base = totalStock / providers;
        int extra = totalStock % providers;
        for (int i = 0; i < providers; i++) {
            BlockPos provider = bulkProvider(i);
            context.setBlock(provider, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
            PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(provider);
            new ChassisInventory(entity).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));
            int providerStock = base + (i < extra ? 1 : 0);
            for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.UP, Direction.DOWN}) {
                BlockPos chestPos = provider.relative(direction);
                context.setBlock(chestPos, Blocks.CHEST);
                int chestStock = Math.min(1_728, providerStock);
                fillChestPart(context, chestPos, Items.DIAMOND, chestStock);
                providerStock -= chestStock;
            }
            if (providerStock != 0) throw new IllegalStateException("provider stock does not fit its four chests");
        }
        context.setBlock(bulkRequester(), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(bulkDestination(), Blocks.CHEST);
        placeChargedPowerJunction(context, bulkRequester().above());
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
            total += provider.pendingDispatchAmount(((PipeBlockEntity) context.getBlockEntity(providerPos)).createContext());
        }
        return total;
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

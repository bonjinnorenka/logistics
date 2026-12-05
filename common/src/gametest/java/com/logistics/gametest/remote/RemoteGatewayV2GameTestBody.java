package com.logistics.gametest.remote;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.core.lib.pipe.Module;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.pipe.modules.CraftingModule;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.modules.SinkModule;
import com.logistics.pipe.modules.SupplierModule;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity;
import com.logistics.pipe.remote.entity.HubGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * End-to-end tests for transparent Remote Gateway v2 access.
 *
 * <p>These tests deliberately start at ordinary Requester, Supplier and Extractor pipes. They do
 * not complete by calling the gateway's legacy order methods: the gateway is only the remote access
 * point whose behaviour the ordinary network must discover through supply and sink registration.
 */
public final class RemoteGatewayV2GameTestBody {
    private static final int Y = 1;
    private static final BlockPos CENTRAL_CHEST = new BlockPos(0, Y, 0);
    private static final BlockPos CENTRAL_PROVIDER = new BlockPos(1, Y, 0);
    private static final BlockPos CENTRAL_REQUESTER = new BlockPos(2, Y, 0);
    private static final BlockPos HUB = new BlockPos(3, Y, 0);
    private static final BlockPos EDGE = new BlockPos(6, Y, 0);
    private static final BlockPos EDGE_PIPE = new BlockPos(7, Y, 0);
    private static final BlockPos EDGE_CONSUMER_PIPE = new BlockPos(8, Y, 0);
    private static final BlockPos EDGE_CONSUMER_CHEST = new BlockPos(9, Y, 0);

    private RemoteGatewayV2GameTestBody() {}

    private static String pairId(GameTestHelper context) {
        BlockPos origin = context.absolutePos(BlockPos.ZERO);
        return "v2-" + origin.getX() + "_" + origin.getZ();
    }

    private static void poll(GameTestHelper context, int[] attempts, java.util.function.BooleanSupplier ready,
            Runnable then, java.util.function.Supplier<String> failure) {
        if (ready.getAsBoolean()) {
            then.run();
            return;
        }
        if (++attempts[0] > 600) {
            context.fail(failure.get());
            return;
        }
        context.runAfterDelay(1, () -> poll(context, attempts, ready, then, failure));
    }

    private static void placePower(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.POWER_JUNCTION);
        PowerJunctionBlockEntity junction = (PowerJunctionBlockEntity) context.getBlockEntity(pos);
        IEnergyStorage energy = junction.energyStorage(null);
        long remaining = PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = energy.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
    }

    private static ChestBlockEntity chest(GameTestHelper context, BlockPos pos) {
        return (ChestBlockEntity) context.getBlockEntity(pos);
    }


    private static void fillChest(GameTestHelper context, BlockPos pos, Item item, int amount) {
        ChestBlockEntity chest = chest(context, pos);
        int remaining = amount;
        for (int slot = 0; slot < chest.getContainerSize() && remaining > 0; slot++) {
            int count = Math.min(remaining, item.getDefaultMaxStackSize());
            chest.setItem(slot, new ItemStack(item, count));
            remaining -= count;
        }
        if (remaining > 0) throw new IllegalStateException("chest too small for test stock");
    }

    private static int count(GameTestHelper context, BlockPos pos, Item item) {
        Container container = (Container) context.getBlockEntity(pos);
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    private static <T extends Module> T module(GameTestHelper context, BlockPos pos, Class<T> type) {
        PipeBlockEntity entity = (PipeBlockEntity) context.getBlockEntity(pos);
        PipeBlock block = (PipeBlock) entity.getBlockState().getBlock();
        T module = block.getPipe().getModule(type, entity);
        if (module == null) throw new IllegalStateException("missing module at " + pos);
        return module;
    }

    private static PipeContext pipeContext(GameTestHelper context, BlockPos pos) {
        return ((PipeBlockEntity) context.getBlockEntity(pos)).createContext();
    }

    @Nullable
    private static PipeNetwork networkAt(GameTestHelper context, BlockPos pos) {
        return NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos));
    }

    private static void placeCorePair(GameTestHelper context) {
        context.setBlock(CENTRAL_CHEST, Blocks.CHEST);
        context.setBlock(CENTRAL_PROVIDER, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(CENTRAL_REQUESTER, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(HUB, LogisticsPipe.BLOCK.HUB_GATEWAY);
        context.setBlock(EDGE, LogisticsPipe.BLOCK.EDGE_GATEWAY);
        context.setBlock(EDGE_PIPE, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placePower(context, CENTRAL_PROVIDER.above());
        placePower(context, EDGE_PIPE.above());
    }

    private static void placeConsumerChain(GameTestHelper context, boolean supplier) {
        context.setBlock(EDGE_CONSUMER_CHEST, Blocks.CHEST);
        context.setBlock(EDGE_CONSUMER_PIPE, supplier
                ? LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE
                : LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
    }

    private static void linkAndStock(GameTestHelper context, Item item, int amount, Runnable then) {
        fillChest(context, CENTRAL_CHEST, item, amount);
        HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
        EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
        hub.setPairId(pairId(context));
        edge.setPairId(pairId(context));

        poll(context, new int[]{0}, () -> {
            PipeNetwork central = networkAt(context, CENTRAL_PROVIDER);
            PipeNetwork branch = networkAt(context, EDGE_PIPE);
            return central != null && branch != null && central != branch
                    && hub.counterpart() != null && edge.counterpart() != null
                    && central.getAvailableAmount(new ItemStack(item)) >= amount
                    && branch.getAvailableAmount(new ItemStack(item)) >= amount;
        }, then, () -> "central stock was never proxied into the branch network");
    }

    private static String componentContents(com.logistics.core.lib.items.ItemInventoryComponent component) {
        StringBuilder out = new StringBuilder("[");
        for (int slot = 0; slot < component.getContainerSize(); slot++) {
            ItemStack stack = component.getItem(slot);
            if (!stack.isEmpty()) {
                if (out.length() > 1) out.append(',');
                out.append(stack.getItem()).append('x').append(stack.getCount());
            }
        }
        return out.append(']').toString();
    }

    private static String remoteOrderSummary(HubGatewayBlockEntity hub) {
        StringBuilder out = new StringBuilder("[");
        for (var order : hub.orderBook().all()) {
            if (out.length() > 1) out.append(',');
            out.append(order.state()).append(':').append(order.receivedAtHub()).append('/')
                    .append(order.deliveredToEdge()).append('/').append(order.requested())
                    .append("c").append(order.committedAtCentral());
        }
        return out.append(']').toString();
    }

    private static void finish(GameTestHelper context) {
        for (BlockPos pos : new BlockPos[]{HUB, EDGE}) {
            if (context.getBlockEntity(pos) instanceof AbstractGatewayBlockEntity gateway) {
                GatewayPairRegistry.get().remove(gateway.where());
            }
        }
        context.succeed();
    }

    /** A01/A02: the branch sees central stock and a normal Requester receives exactly 64. */
    public static void testRequesterSeesCentralStockAndReceives64(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);
        context.runAfterDelay(3, () -> module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                .setRequestConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:diamond", 64));

        context.runAfterDelay(4, () -> linkAndStock(context, Items.DIAMOND, 64, () ->
                poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 64, () -> {
                    if (count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) != 64) {
                        context.fail("requester received a duplicate/short delivery: "
                                + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND));
                        return;
                    }
                    finish(context);
                }, () -> "64 centrally stored diamonds never reached the ordinary requester chest")));
    }

    /** A03/A04: a normal Supplier keeps 64, and consumption is topped up without over-ordering. */
    public static void testSupplierMaintains64AndTopsUpConsumption(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, true);
        context.runAfterDelay(3, () -> module(context, EDGE_CONSUMER_PIPE, SupplierModule.class)
                .setSupplyConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:diamond", 64));

        context.runAfterDelay(4, () -> linkAndStock(context, Items.DIAMOND, 128, () ->
                poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 64, () -> {
                    chest(context, EDGE_CONSUMER_CHEST).removeItem(0, 16);
                    poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 64, () -> {
                        int centralLeft = count(context, CENTRAL_CHEST, Items.DIAMOND);
                        if (centralLeft != 48) {
                            context.fail("supplier over/under-ordered: 128 central - 80 delivered should leave 48, found "
                                    + centralLeft);
                            return;
                        }
                        finish(context);
                    }, () -> "supplier never topped the inventory back to 64; branch has "
                            + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) + ", central has "
                            + count(context, CENTRAL_CHEST, Items.DIAMOND));
                }, () -> "supplier never received its initial 64 diamonds; branch has "
                        + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) + ", central has "
                        + count(context, CENTRAL_CHEST, Items.DIAMOND))));
    }

    private static void addLocalProvider(GameTestHelper context, Item item, int amount) {
        BlockPos provider = new BlockPos(7, Y, 1);
        BlockPos source = new BlockPos(7, Y, 2);
        context.setBlock(provider, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(source, Blocks.CHEST);
        fillChest(context, source, item, amount);
    }


    /** Put a one-ingredient crafting pipe onto the central network branch north of its hub pipe. */
    private static void addCentralCrafter(GameTestHelper context) {
        BlockPos craftingPipe = new BlockPos(2, Y, 1);
        BlockPos crafter = new BlockPos(2, Y, 2);
        context.setBlock(crafter, Blocks.CRAFTER);
        context.setBlock(craftingPipe, LogisticsPipe.BLOCK.CRAFTING_LOGISTICS_PIPE);
        context.runAfterDelay(3, () -> {
            CraftingModule module = module(context, craftingPipe, CraftingModule.class);
            PipeContext ctx = pipeContext(context, craftingPipe);
            module.setIngredient(ctx, 0, BuiltInRegistries.ITEM.getKey(Items.OAK_LOG).toString(), 1);
            module.setResult(ctx, BuiltInRegistries.ITEM.getKey(Items.OAK_PLANKS).toString(), 4);
        });
    }

    /** A05: a normal branch Requester can order an item that only the central Crafter can produce. */
    public static void testRequesterReceivesCentrallyCraftedItem(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);
        addCentralCrafter(context);
        context.runAfterDelay(3, () -> module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                .setRequestConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:oak_planks", 8));

        context.runAfterDelay(4, () -> {
            fillChest(context, CENTRAL_CHEST, Items.OAK_LOG, 8);
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.getMissingIngredients(
                        com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(Items.OAK_PLANKS)), 8).isEmpty();
            }, () -> poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.OAK_PLANKS) >= 8,
                    () -> finish(context),
                    () -> "centrally crafted planks never reached the ordinary branch requester"),
                    () -> "central crafting capability was never proxied into the branch network");
        });
    }

    /** P1-B reproduction: two centrally stocked unstackable items must both reach the branch requester. */
    public static void testExactCentralStockOfTwoUnstackablesCompletesWithoutRestocking(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);
        context.runAfterDelay(4, () -> {
            // Match the player's physical setup exactly: two individual unstackable items in separate
            // inventory slots, not one stack of two. Exact-stock extraction must cross slot boundaries.
            chest(context, CENTRAL_CHEST).setItem(0, new ItemStack(Items.WHITE_SHULKER_BOX, 1));
            chest(context, CENTRAL_CHEST).setItem(1, new ItemStack(Items.WHITE_SHULKER_BOX, 1));
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.getAvailableAmount(new ItemStack(Items.WHITE_SHULKER_BOX)) >= 2;
            }, () -> {
            var orderResult = module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                    .requestItem(pipeContext(context, EDGE_CONSUMER_PIPE), new ItemStack(Items.WHITE_SHULKER_BOX), 2);
            context.assertTrue(orderResult.status() == com.logistics.pipe.requester.OrderRequestResult.Status.ACCEPTED,
                    "direct request should be accepted, got " + orderResult.status());
            int[] stable = {0};
            poll(context, new int[]{0}, () -> {
                if (count(context, EDGE_CONSUMER_CHEST, Items.WHITE_SHULKER_BOX) == 2
                        && count(context, CENTRAL_CHEST, Items.WHITE_SHULKER_BOX) == 0) stable[0]++;
                else stable[0] = 0;
                return stable[0] >= 40;
            }, () -> finish(context), () -> "exact central stock did not complete without restocking: delivered="
                    + count(context, EDGE_CONSUMER_CHEST, Items.WHITE_SHULKER_BOX)
                    + ", central=" + count(context, CENTRAL_CHEST, Items.WHITE_SHULKER_BOX));
            }, () -> "separate-slot central stock was never proxied into the branch network");
        });
    }

    /** P1-B reproduction: two centrally stocked chest items must both reach the branch requester. */
    public static void testExactCentralStockOfTwoChestsCompletesWithoutRestocking(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);
        context.runAfterDelay(4, () -> {
            // Match the player's physical setup exactly: two individual chest items in separate
            // inventory slots, not one stack of two. Exact-stock extraction must cross slot boundaries.
            chest(context, CENTRAL_CHEST).setItem(0, new ItemStack(Items.CHEST, 1));
            chest(context, CENTRAL_CHEST).setItem(1, new ItemStack(Items.CHEST, 1));
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.getAvailableAmount(new ItemStack(Items.CHEST)) >= 2;
            }, () -> {
            module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                    .requestItem(pipeContext(context, EDGE_CONSUMER_PIPE), new ItemStack(Items.CHEST), 2);
            int[] stable = {0};
            poll(context, new int[]{0}, () -> {
                if (count(context, EDGE_CONSUMER_CHEST, Items.CHEST) == 2
                        && count(context, CENTRAL_CHEST, Items.CHEST) == 0) stable[0]++;
                else stable[0] = 0;
                return stable[0] >= 40;
            }, () -> finish(context), () -> "exact central stock did not complete without restocking: delivered="
                    + count(context, EDGE_CONSUMER_CHEST, Items.CHEST)
                    + ", central=" + count(context, CENTRAL_CHEST, Items.CHEST));
            }, () -> "separate-slot central stock was never proxied into the branch network");
        });
    }

    /** P1-B matrix case: exact stock split across two independent central Providers. */
    public static void testExactCentralStockSplitAcrossProvidersCompletesWithoutRestocking(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);

        BlockPos providerB = new BlockPos(1, Y, 1);
        BlockPos chestB = new BlockPos(1, Y, 2);
        context.setBlock(providerB, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(chestB, Blocks.CHEST);

        context.runAfterDelay(4, () -> {
            chest(context, CENTRAL_CHEST).setItem(0, new ItemStack(Items.CHEST, 1));
            chest(context, chestB).setItem(0, new ItemStack(Items.CHEST, 1));
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.getAvailableAmount(new ItemStack(Items.CHEST)) >= 2;
            }, () -> {
                var orderResult = module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                        .requestItem(pipeContext(context, EDGE_CONSUMER_PIPE), new ItemStack(Items.CHEST), 2);
                context.assertTrue(orderResult.status() == com.logistics.pipe.requester.OrderRequestResult.Status.ACCEPTED,
                        "direct request should be accepted, got " + orderResult.status());
                int[] stable = {0};
                poll(context, new int[]{0}, () -> {
                    if (count(context, EDGE_CONSUMER_CHEST, Items.CHEST) == 2
                            && count(context, CENTRAL_CHEST, Items.CHEST) == 0
                            && count(context, chestB, Items.CHEST) == 0) stable[0]++;
                    else stable[0] = 0;
                    return stable[0] >= 40;
                }, () -> finish(context), () -> "split exact central stock did not complete: delivered="
                        + count(context, EDGE_CONSUMER_CHEST, Items.CHEST)
                        + ", centralA=" + count(context, CENTRAL_CHEST, Items.CHEST)
                        + ", centralB=" + count(context, chestB, Items.CHEST));
            }, () -> "split central stock was never proxied into the branch network");
        });
    }

    /** P1-B layout case: the pipe through which the hub orders is itself the Provider holding the stock. */
    public static void testExactStockCompletesWhenHubOrdersThroughProviderPipe(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);

        // Real central networks do not reserve a special delivery pipe beside the hub. Replace the
        // hub's neighbour with the very Provider pipe that exposes the stock, as in a normal compact
        // Home installation; the adjacent chest holds two individual chest items.
        context.setBlock(CENTRAL_REQUESTER, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        BlockPos stockChest = new BlockPos(2, Y, 1);
        context.setBlock(stockChest, Blocks.CHEST);

        context.runAfterDelay(4, () -> {
            chest(context, stockChest).setItem(0, new ItemStack(Items.CHEST, 1));
            chest(context, stockChest).setItem(1, new ItemStack(Items.CHEST, 1));
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.getAvailableAmount(new ItemStack(Items.CHEST)) >= 2;
            }, () -> {
                var orderResult = module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                        .requestItem(pipeContext(context, EDGE_CONSUMER_PIPE), new ItemStack(Items.CHEST), 2);
                context.assertTrue(orderResult.status() == com.logistics.pipe.requester.OrderRequestResult.Status.ACCEPTED,
                        "direct request should be accepted, got " + orderResult.status());
                context.runAfterDelay(180, () -> {
                    if (count(context, EDGE_CONSUMER_CHEST, Items.CHEST) >= 2) return;
                    PipeNetwork central = networkAt(context, CENTRAL_REQUESTER);
                    PipeNetwork branch = networkAt(context, EDGE_PIPE);
                    String detail = "delivered=" + count(context, EDGE_CONSUMER_CHEST, Items.CHEST)
                            + ", centralChest=" + count(context, stockChest, Items.CHEST)
                            + ", hubOrderSlots=" + componentContents(hub.orderSlots())
                            + ", hubDepositSlots=" + componentContents(hub.depositSlots())
                            + ", hubOrders=" + remoteOrderSummary(hub)
                            + ", centralQueued=" + (central == null ? -1 : central.getUndispatchedOrderAmount(new ItemStack(Items.CHEST)))
                            + ", branchQueued=" + (branch == null ? -1 : branch.getUndispatchedOrderAmount(new ItemStack(Items.CHEST)))
                            + ", centralAvail=" + (central == null ? -1 : central.getAvailableAmount(new ItemStack(Items.CHEST)))
                            + ", branchAvail=" + (branch == null ? -1 : branch.getAvailableAmount(new ItemStack(Items.CHEST)));
                    context.fail("provider-neighbour exact order stalled: " + detail);
                });
                int[] stable = {0};
                poll(context, new int[]{0}, () -> {
                    if (count(context, EDGE_CONSUMER_CHEST, Items.CHEST) == 2
                            && count(context, stockChest, Items.CHEST) == 0) stable[0]++;
                    else stable[0] = 0;
                    return stable[0] >= 40;
                }, () -> finish(context), () -> "exact stock through the hub's provider neighbour did not complete: delivered="
                        + count(context, EDGE_CONSUMER_CHEST, Items.CHEST)
                        + ", central=" + count(context, stockChest, Items.CHEST));
            }, () -> "provider-neighbour central stock was never proxied into the branch network");
        });
    }

    /** P1-A reproduction: one real crafting table plus central crafting must satisfy an order for two. */
    public static void testMixedCentralStockAndCraftingCompletesOrderForTwo(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);

        BlockPos craftingPipe = new BlockPos(2, Y, 1);
        BlockPos crafter = new BlockPos(2, Y, 2);
        context.setBlock(crafter, Blocks.CRAFTER);
        context.setBlock(craftingPipe, LogisticsPipe.BLOCK.CRAFTING_LOGISTICS_PIPE);
        context.runAfterDelay(2, () -> {
            CraftingModule crafting = module(context, craftingPipe, CraftingModule.class);
            PipeContext ctx = pipeContext(context, craftingPipe);
            for (int slot : new int[]{0, 1, 3, 4}) {
                crafting.setIngredient(ctx, slot, "minecraft:oak_planks", 1);
            }
            crafting.setResult(ctx, "minecraft:crafting_table", 1);
        });
        context.runAfterDelay(4, () -> {
            fillChest(context, CENTRAL_CHEST, Items.CRAFTING_TABLE, 1);
            chest(context, CENTRAL_CHEST).setItem(1, new ItemStack(Items.OAK_PLANKS, 4));
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));

            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.getAvailableAmount(new ItemStack(Items.CRAFTING_TABLE)) == Long.MAX_VALUE;
            }, () -> {
                var orderResult = module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                        .requestItem(pipeContext(context, EDGE_CONSUMER_PIPE), new ItemStack(Items.CRAFTING_TABLE), 2);
                context.assertTrue(orderResult.status() == com.logistics.pipe.requester.OrderRequestResult.Status.ACCEPTED,
                        "direct request should be accepted, got " + orderResult.status());
                poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.CRAFTING_TABLE) >= 2,
                    () -> finish(context), () -> {
                        PipeNetwork central = networkAt(context, CENTRAL_PROVIDER);
                        PipeNetwork branch = networkAt(context, EDGE_PIPE);
                        return "mixed stock/craft order did not complete: delivered="
                                + count(context, EDGE_CONSUMER_CHEST, Items.CRAFTING_TABLE)
                                + ", centralTables=" + count(context, CENTRAL_CHEST, Items.CRAFTING_TABLE)
                                + ", centralPlanks=" + count(context, CENTRAL_CHEST, Items.OAK_PLANKS)
                                + ", crafterPlanks=" + count(context, crafter, Items.OAK_PLANKS)
                                + ", crafterTables=" + count(context, crafter, Items.CRAFTING_TABLE)
                                + ", hubOrderSlots=" + componentContents(hub.orderSlots())
                                + ", hubOrders=" + remoteOrderSummary(hub)
                                + ", centralQueuedTables=" + (central == null ? -1 : central.getUndispatchedOrderAmount(new ItemStack(Items.CRAFTING_TABLE)))
                                + ", branchQueuedTables=" + (branch == null ? -1 : branch.getUndispatchedOrderAmount(new ItemStack(Items.CRAFTING_TABLE)))
                                + ", centralAvailTables=" + (central == null ? -1 : central.getAvailableAmount(new ItemStack(Items.CRAFTING_TABLE)))
                                + ", branchAvailTables=" + (branch == null ? -1 : branch.getAvailableAmount(new ItemStack(Items.CRAFTING_TABLE)))
                                + ", centralCaps=" + (central == null ? Map.of() : central.getSupplyCapabilities());
                    });
            }, () -> "central mixed supply was never proxied into the branch network");
        });
    }

    /** Order Monitor: right-clicking a pipe is read-only and exposes the live remote order facts. */
    public static void testOrderMonitorOpensAndSnapshotsRemoteOrder(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);

        context.runAfterDelay(2, () -> {
            var player = com.logistics.gametest.GameTestPlayers.connectedPlayer(
                    context, net.minecraft.world.level.GameType.SURVIVAL);
            try {
                ItemStack monitorStack = new ItemStack(LogisticsPipe.ITEM.ORDER_MONITOR);
                player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, monitorStack);
                BlockPos absolutePipe = context.absolutePos(EDGE_CONSUMER_PIPE);
                player.setPos(absolutePipe.getX() + 0.5, absolutePipe.getY() + 1.0, absolutePipe.getZ() + 2.5);
                var hit = new net.minecraft.world.phys.BlockHitResult(
                        net.minecraft.world.phys.Vec3.atCenterOf(absolutePipe),
                        net.minecraft.core.Direction.UP,
                        absolutePipe,
                        false);
                player.gameMode.useItemOn(player, context.getLevel(), monitorStack,
                        net.minecraft.world.InteractionHand.MAIN_HAND, hit);
                context.assertTrue(player.containerMenu instanceof com.logistics.pipe.ui.OrderMonitorScreenHandler,
                        "order monitor should open its read-only menu even on a module pipe");
            } finally {
                com.logistics.gametest.GameTestPlayers.disconnect(player);
            }
        });

        context.runAfterDelay(4, () -> linkAndStock(context, Items.DIAMOND, 16, () -> {
            module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                    .requestItem(pipeContext(context, EDGE_CONSUMER_PIPE), new ItemStack(Items.DIAMOND), 16);
            context.runAfterDelay(2, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                context.assertTrue(branch != null, "branch network should exist");
                var snapshots = branch.snapshotOrders(8);
                context.assertFalse(snapshots.isEmpty(), "order monitor snapshot should contain the active remote order");
                var snapshot = snapshots.get(0);
                context.assertTrue(snapshot.ordered() == 16,
                        "snapshot should preserve the full ordered amount, got " + snapshot.ordered());
                context.assertTrue(snapshot.undelivered() > 0,
                        "snapshot should expose the undelivered amount");
                EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
                context.assertTrue(edge.forwardEntry(snapshot.orderId()) != null,
                        "edge forwarding state should correlate with the branch order id");
            });
            poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 16,
                    () -> finish(context), () -> "remote order did not complete while monitor snapshot was visible");
        }));
    }

    /** A06: real local stock is used before the lower-priority remote proxy supply. */
    public static void testLocalProviderIsPreferredOverCentralStock(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);
        addLocalProvider(context, Items.DIAMOND, 4);
        context.runAfterDelay(3, () -> module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                .setRequestConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:diamond", 4));

        context.runAfterDelay(4, () -> linkAndStock(context, Items.DIAMOND, 64, () ->
                poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 4, () -> {
                    if (count(context, CENTRAL_CHEST, Items.DIAMOND) != 64) {
                        context.fail("remote stock was used although the local provider had enough");
                        return;
                    }
                    if (count(context, new BlockPos(7, Y, 2), Items.DIAMOND) != 0) {
                        context.fail("local provider stock was not consumed first");
                        return;
                    }
                    finish(context);
                }, () -> "the requester never received the four locally provided diamonds")));
    }

    private static void addCentralSink(GameTestHelper context) {
        BlockPos sink = new BlockPos(2, Y, 1);
        BlockPos chest = new BlockPos(2, Y, 2);
        context.setBlock(chest, Blocks.CHEST);
        context.setBlock(sink, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.runAfterDelay(3, () -> module(context, sink, SinkModule.class)
                .setDefaultRoute(pipeContext(context, sink), true));
    }

    private static void addEdgeExtractor(GameTestHelper context, Item item, int amount) {
        BlockPos extractor = new BlockPos(8, Y, 0);
        BlockPos source = new BlockPos(9, Y, 0);
        context.setBlock(extractor, LogisticsPipe.BLOCK.ITEM_EXTRACTOR_PIPE);
        context.setBlock(source, Blocks.CHEST);
        fillChest(context, source, item, amount);
        // The standalone extractor pipe has its own small input buffer. Charging it is test setup,
        // equivalent to the power connection a player would provide; the routing path under test is unchanged.
        ((PipeBlockEntity) context.getBlockEntity(extractor)).getEnergy().setAmount(2560L);
    }

    /** A07: ordinary extractor output with no local sink is exported into central storage. */
    public static void testExtractorOverflowReachesCentralSink(GameTestHelper context) {
        placeCorePair(context);
        addCentralSink(context);
        addEdgeExtractor(context, Items.IRON_INGOT, 8);
        context.runAfterDelay(4, () -> {
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> count(context, new BlockPos(2, Y, 2), Items.IRON_INGOT) >= 8,
                    () -> finish(context), () -> "extractor output never reached the central sink chest");
        });
    }

    /** A08: even a catch-all local sink wins over the remote fallback sink. */
    public static void testLocalSinkIsPreferredOverCentralExport(GameTestHelper context) {
        placeCorePair(context);
        addCentralSink(context);
        addEdgeExtractor(context, Items.IRON_INGOT, 8);
        BlockPos localSink = new BlockPos(7, Y, 1);
        BlockPos localChest = new BlockPos(7, Y, 2);
        context.setBlock(localChest, Blocks.CHEST);
        context.setBlock(localSink, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.runAfterDelay(3, () -> module(context, localSink, SinkModule.class)
                .setDefaultRoute(pipeContext(context, localSink), true));
        context.runAfterDelay(4, () -> {
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
            poll(context, new int[]{0}, () -> count(context, localChest, Items.IRON_INGOT) >= 8, () -> {
                if (count(context, new BlockPos(2, Y, 2), Items.IRON_INGOT) != 0) {
                    context.fail("cargo was exported to the centre although a local sink accepted it");
                    return;
                }
                finish(context);
            }, () -> "local sink never received extractor output");
        });
    }
    /**
     * A12: two independent branches may order concurrently, but 64 central items must never become
     * 128 promised items. One branch wins the stock; the other's ordinary requester may keep waiting.
     */
    public static void testConcurrentEdgesDoNotDuplicateCentralStock(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);

        BlockPos connector = new BlockPos(2, Y, 1);
        BlockPos hubB = new BlockPos(2, Y, 2);
        BlockPos edgeB = new BlockPos(6, Y, 2);
        BlockPos pipeB = new BlockPos(7, Y, 2);
        BlockPos requesterB = new BlockPos(8, Y, 2);
        BlockPos chestB = new BlockPos(9, Y, 2);
        context.setBlock(connector, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(hubB, LogisticsPipe.BLOCK.HUB_GATEWAY);
        context.setBlock(edgeB, LogisticsPipe.BLOCK.EDGE_GATEWAY);
        context.setBlock(pipeB, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(requesterB, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(chestB, Blocks.CHEST);
        placePower(context, pipeB.above());

        context.runAfterDelay(3, () -> {
            module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                    .setRequestConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:diamond", 64);
            module(context, requesterB, RequesterModule.class)
                    .setRequestConfig(pipeContext(context, requesterB), 0, "minecraft:diamond", 64);
        });

        context.runAfterDelay(4, () -> {
            fillChest(context, CENTRAL_CHEST, Items.DIAMOND, 64);
            HubGatewayBlockEntity hubA = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edgeA = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            HubGatewayBlockEntity secondHub = (HubGatewayBlockEntity) context.getBlockEntity(hubB);
            EdgeGatewayBlockEntity secondEdge = (EdgeGatewayBlockEntity) context.getBlockEntity(edgeB);
            hubA.setPairId(pairId(context) + "-a");
            edgeA.setPairId(pairId(context) + "-a");
            secondHub.setPairId(pairId(context) + "-b");
            secondEdge.setPairId(pairId(context) + "-b");

            poll(context, new int[]{0}, () -> {
                PipeNetwork branchA = networkAt(context, EDGE_PIPE);
                PipeNetwork branchB = networkAt(context, pipeB);
                return branchA != null && branchB != null && branchA != branchB
                        && branchA.getAvailableAmount(new ItemStack(Items.DIAMOND)) >= 64
                        && branchB.getAvailableAmount(new ItemStack(Items.DIAMOND)) >= 64;
            }, () -> {
                int[] stable = {0};
                poll(context, new int[]{0}, () -> {
                    int delivered = count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND)
                            + count(context, chestB, Items.DIAMOND);
                    if (delivered > 64) return true; // fail below: duplication is already visible
                    if (delivered == 64 && count(context, CENTRAL_CHEST, Items.DIAMOND) == 0) stable[0]++;
                    else stable[0] = 0;
                    return stable[0] >= 40;
                }, () -> {
                    int delivered = count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND)
                            + count(context, chestB, Items.DIAMOND);
                    if (delivered != 64) {
                        context.fail("two concurrent 64-item requests duplicated or lost stock: delivered "
                                + delivered + " (A=" + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND)
                                + ", B=" + count(context, chestB, Items.DIAMOND) + ")");
                        return;
                    }
                    GatewayPairRegistry.get().remove(secondHub.where());
                    GatewayPairRegistry.get().remove(secondEdge.where());
                    finish(context);
                }, () -> "concurrent edge requests never settled; delivered A="
                        + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) + ", B="
                        + count(context, chestB, Items.DIAMOND) + ", central="
                        + count(context, CENTRAL_CHEST, Items.DIAMOND));
            }, () -> "both branch networks never saw the central stock");
        });
    }

    /**
     * A09/A10: remote cargo refused by a full requester inventory is held for a safe retry rather
     * than echoed to the centre, dropped as a loose entity, or duplicated through a replacement order.
     */
    public static void testRemoteCargoRefusedByFullDestinationIsRetriedWithoutLoss(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, false);
        context.runAfterDelay(2, () -> {
            ChestBlockEntity target = chest(context, EDGE_CONSUMER_CHEST);
            for (int slot = 0; slot < target.getContainerSize(); slot++) {
                target.setItem(slot, new ItemStack(Items.STONE, Items.STONE.getDefaultMaxStackSize()));
            }
        });
        context.runAfterDelay(3, () -> module(context, EDGE_CONSUMER_PIPE, RequesterModule.class)
                .setRequestConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:diamond", 64));

        context.runAfterDelay(4, () -> linkAndStock(context, Items.DIAMOND, 64, () ->
                poll(context, new int[]{0}, () -> count(context, CENTRAL_CHEST, Items.DIAMOND) == 0, () ->
                        context.runAfterDelay(80, () -> {
                            // The first attempt must have failed against the still-full chest by now.
                            // Open room only after that failure path has genuinely been exercised.
                            ChestBlockEntity target = chest(context, EDGE_CONSUMER_CHEST);
                            target.clearContent();
                            poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 64, () -> {
                                int[] stable = {0};
                                poll(context, new int[]{0}, () -> {
                                    int delivered = count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND);
                                    if (delivered == 64 && count(context, CENTRAL_CHEST, Items.DIAMOND) == 0) stable[0]++;
                                    else stable[0] = 0;
                                    return stable[0] >= 40;
                                }, () -> {
                                    int delivered = count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND);
                                    if (delivered != 64) {
                                        context.fail("full-destination retry duplicated or lost remote cargo: delivered "
                                                + delivered + ", central=" + count(context, CENTRAL_CHEST, Items.DIAMOND));
                                        return;
                                    }
                                    try {
                                        context.assertItemEntityNotPresent(Items.DIAMOND);
                                    } catch (AssertionError e) {
                                        context.fail("refused remote cargo was dropped as a loose entity: " + e.getMessage());
                                        return;
                                    }
                                    finish(context);
                                }, () -> "delivered remote cargo did not remain exactly conserved; delivered="
                                        + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND)
                                        + ", central=" + count(context, CENTRAL_CHEST, Items.DIAMOND));
                            }, () -> {
                                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                                EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
                                var branchOrders = branch == null
                                        ? java.util.List.<com.logistics.core.lib.network.OrderSnapshot>of()
                                        : branch.snapshotOrders(8);
                                String orderFacts = branchOrders.isEmpty()
                                        ? "no active branch order"
                                        : branchOrders.stream().map(Object::toString).collect(java.util.stream.Collectors.joining(" | "));
                                String forwardFacts = branchOrders.isEmpty()
                                        ? "no forward order"
                                        : branchOrders.stream()
                                                .map(row -> row.orderId() + "=" + edge.forwardEntry(row.orderId())
                                                        + "/inflight" + edge.inflightForwardAmount(row.orderId()))
                                                .collect(java.util.stream.Collectors.joining(" | "));
                                long inflight = branchOrders.stream().mapToLong(row -> edge.inflightForwardAmount(row.orderId())).sum();
                                boolean loose = false;
                                try {
                                    context.assertItemEntityNotPresent(Items.DIAMOND);
                                } catch (AssertionError e) {
                                    loose = true;
                                }
                                return "remote cargo refused by the full destination was never retried into the requester: delivered="
                                        + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND)
                                        + ", forwardStock=" + edge.forwardStock(new ItemStack(Items.DIAMOND))
                                        + ", receivedSlots=" + componentContents(edge.receivedInventory())
                                        + ", inflight=" + inflight
                                        + ", looseItem=" + loose
                                        + ", forwardEntry=" + forwardFacts
                                        + ", branchOrder=" + orderFacts;
                            });
                        }), () -> "central provider never dispatched the requested diamonds")));
    }


    /**
     * Regression: cargo already inside the edge pipe network must survive a routing-power outage.
     * Power loss is backpressure, not permission to spill in-flight cargo onto the ground.
     */
    public static void testUnroutedCargoSurvivesPowerLossInTransit(GameTestHelper context) {
        placeCorePair(context);
        addCentralSink(context);
        addEdgeExtractor(context, Items.IRON_INGOT, 0);
        BlockPos centralSinkChest = new BlockPos(2, Y, 2);
        BlockPos edgePower = EDGE_PIPE.above();

        context.runAfterDelay(4, () -> {
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));

            poll(context, new int[]{0}, () -> {
                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                return branch != null && branch.hasFallbackSinks()
                        && hub.counterpart() != null && edge.counterpart() != null;
            }, () -> {
                IEnergyStorage energy = ((PowerJunctionBlockEntity) context.getBlockEntity(edgePower))
                        .networkEnergyStorage();
                energy.extract(PowerJunctionBlockEntity.CAPACITY, false);

                PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(EDGE_PIPE);
                TravelingItem cargo = new TravelingItem(
                        new ItemStack(Items.IRON_INGOT, 8), Direction.EAST, 0.1f);
                if (!pipe.forceAddItem(cargo, Direction.WEST)) {
                    context.fail("the edge pipe rejected the in-flight regression cargo");
                    return;
                }

                context.runAfterDelay(45, () -> {
                    if (count(context, centralSinkChest, Items.IRON_INGOT) != 0) {
                        context.fail("cargo reached the centre before routing power was restored");
                        return;
                    }
                    try {
                        context.assertItemEntityNotPresent(Items.IRON_INGOT);
                    } catch (AssertionError e) {
                        context.fail("in-flight cargo was dropped during the power outage: " + e.getMessage());
                        return;
                    }

                    energy.insert(PowerJunctionBlockEntity.CAPACITY, false);
                    context.runAfterDelay(80, () -> {
                        PipeBlockEntity edgePipe = (PipeBlockEntity) context.getBlockEntity(EDGE_PIPE);
                        PipeBlockEntity extractorPipe = (PipeBlockEntity) context.getBlockEntity(new BlockPos(8, Y, 0));
                        EdgeGatewayBlockEntity edgeNow = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
                        long edgePipeItems = edgePipe.getTravelingItems().stream().mapToLong(i -> i.getStack().getCount()).sum();
                        long extractorPipeItems = extractorPipe.getTravelingItems().stream().mapToLong(i -> i.getStack().getCount()).sum();
                        long accounted = edgePipeItems + extractorPipeItems + edgeNow.getSendQueue().totalItems()
                                + count(context, new BlockPos(9, Y, 0), Items.IRON_INGOT)
                                + count(context, centralSinkChest, Items.IRON_INGOT);
                        try {
                            context.assertItemEntityNotPresent(Items.IRON_INGOT);
                        } catch (AssertionError e) {
                            context.fail("in-flight cargo became a loose item during power loss/recovery: " + e.getMessage());
                            return;
                        }
                        if (accounted != 8) {
                            context.fail("power recovery duplicated or lost in-flight cargo: accounted=" + accounted
                                    + ", edgePipe=" + edgePipeItems + ", extractorPipe=" + extractorPipeItems
                                    + ", edgeSend=" + edgeNow.getSendQueue().totalItems()
                                    + ", sourceChest=" + count(context, new BlockPos(9, Y, 0), Items.IRON_INGOT)
                                    + ", centralSink=" + count(context, centralSinkChest, Items.IRON_INGOT));
                            return;
                        }
                        finish(context);
                    });
                });
            }, () -> "the linked edge network never registered its gateway fallback sink");
        });
    }

    /**
     * A11: ordinary extractor overflow is held in gateway buffers while the centre has no room,
     * remains held when room appears but power is unavailable, and is retried safely afterwards.
     */
    public static void testExtractorOverflowWaitsForCentralRoomAndPower(GameTestHelper context) {
        placeCorePair(context);
        addCentralSink(context);
        addEdgeExtractor(context, Items.IRON_INGOT, 8);
        BlockPos centralSinkChest = new BlockPos(2, Y, 2);
        BlockPos centralPower = CENTRAL_PROVIDER.above();

        context.runAfterDelay(2, () -> {
            ChestBlockEntity chest = chest(context, centralSinkChest);
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                chest.setItem(slot, new ItemStack(Items.STONE, Items.STONE.getDefaultMaxStackSize()));
            }
        });
        context.runAfterDelay(4, () -> {
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
            hub.setPairId(pairId(context));
            edge.setPairId(pairId(context));
        });

        // With power available but no room at the only central sink, nothing may enter or drop.
        context.runAfterDelay(70, () -> {
            if (count(context, centralSinkChest, Items.IRON_INGOT) != 0) {
                context.fail("cargo entered the centre although its only sink was full");
                return;
            }
            try {
                context.assertItemEntityNotPresent(Items.IRON_INGOT);
            } catch (AssertionError e) {
                context.fail("backpressured central export was dropped while the sink was full: " + e.getMessage());
                return;
            }

            // Make room but remove routing power. The hub must continue to hold rather than inject
            // cargo that the unpowered router would drop.
            chest(context, centralSinkChest).clearContent();
            IEnergyStorage energy = ((PowerJunctionBlockEntity) context.getBlockEntity(centralPower)).networkEnergyStorage();
            energy.extract(PowerJunctionBlockEntity.CAPACITY, false);
        });
        context.runAfterDelay(120, () -> {
            if (count(context, centralSinkChest, Items.IRON_INGOT) != 0) {
                context.fail("cargo entered the centre although the network had no routing power");
                return;
            }
            try {
                context.assertItemEntityNotPresent(Items.IRON_INGOT);
            } catch (AssertionError e) {
                context.fail("backpressured central export was dropped while power was unavailable: " + e.getMessage());
                return;
            }
            IEnergyStorage energy = ((PowerJunctionBlockEntity) context.getBlockEntity(centralPower)).networkEnergyStorage();
            energy.insert(PowerJunctionBlockEntity.CAPACITY, false);

            poll(context, new int[]{0}, () -> count(context, centralSinkChest, Items.IRON_INGOT) >= 8, () -> {
                if (count(context, centralSinkChest, Items.IRON_INGOT) != 8) {
                    context.fail("central retry duplicated extractor output: "
                            + count(context, centralSinkChest, Items.IRON_INGOT));
                    return;
                }
                finish(context);
            }, () -> "gateway-buffered extractor output never reached the central sink after room and power returned");
        });
    }


    /** Count an item in a chest that lives outside the GameTest structure dimension. */
    private static int count(net.minecraft.server.level.ServerLevel level, BlockPos pos, Item item) {
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return 0;
        int total = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    private static void placePower(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        level.setBlockAndUpdate(pos, LogisticsPipe.BLOCK.POWER_JUNCTION.defaultBlockState());
        PowerJunctionBlockEntity junction = (PowerJunctionBlockEntity) level.getBlockEntity(pos);
        IEnergyStorage energy = junction.energyStorage(null);
        long remaining = PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = energy.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
    }

    /**
     * A15: an ordinary Requester in another dimension uses the transparent proxy path. The remote
     * chunk is force-loaded only for the duration of the test so its network can tick; the gateway
     * itself never force-loads anything.
     */
    public static void testCrossDimensionRequesterReceivesCentralStock(GameTestHelper context) {
        placeCorePair(context);
        var nether = context.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        if (nether == null) {
            context.fail("the test server has no nether level");
            return;
        }

        BlockPos edgePos = new BlockPos(0, 70, 0);
        BlockPos pipePos = new BlockPos(1, 70, 0);
        BlockPos requesterPos = new BlockPos(2, 70, 0);
        BlockPos chestPos = new BlockPos(3, 70, 0);
        nether.setChunkForced(0, 0, true);
        nether.getChunk(0, 0);
        nether.setBlockAndUpdate(edgePos, LogisticsPipe.BLOCK.EDGE_GATEWAY.defaultBlockState());
        nether.setBlockAndUpdate(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE.defaultBlockState());
        nether.setBlockAndUpdate(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE.defaultBlockState());
        nether.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
        placePower(nether, pipePos.above());

        context.runAfterDelay(3, () -> {
            PipeBlockEntity requesterEntity = (PipeBlockEntity) nether.getBlockEntity(requesterPos);
            PipeBlock block = (PipeBlock) requesterEntity.getBlockState().getBlock();
            RequesterModule requester = block.getPipe().getModule(RequesterModule.class, requesterEntity);
            if (requester == null) {
                context.fail("missing requester module in the nether branch");
                return;
            }
            PipeContext ctx = new PipeContext(nether, requesterPos,
                    nether.getBlockState(requesterPos), requesterEntity);
            requester.setRequestConfig(ctx, 0, "minecraft:diamond", 16);
        });

        context.runAfterDelay(4, () -> {
            fillChest(context, CENTRAL_CHEST, Items.DIAMOND, 16);
            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) nether.getBlockEntity(edgePos);
            hub.setPairId(pairId(context) + "-nether");
            edge.setPairId(pairId(context) + "-nether");

            poll(context, new int[]{0}, () -> {
                PipeNetwork central = networkAt(context, CENTRAL_PROVIDER);
                PipeNetwork branch = NetworkRegistry.getNetwork(nether, pipePos);
                return central != null && branch != null && hub.counterpart() != null && edge.counterpart() != null
                        && branch.getAvailableAmount(new ItemStack(Items.DIAMOND)) >= 16;
            }, () -> poll(context, new int[]{0}, () -> count(nether, chestPos, Items.DIAMOND) >= 16, () -> {
                if (count(nether, chestPos, Items.DIAMOND) != 16) {
                    context.fail("cross-dimension requester received duplicated/short cargo: "
                            + count(nether, chestPos, Items.DIAMOND));
                    return;
                }
                for (BlockPos pos : new BlockPos[]{chestPos, requesterPos, pipePos.above(), pipePos, edgePos}) {
                    nether.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                }
                nether.setChunkForced(0, 0, false);
                GatewayPairRegistry.get().remove(edge.where());
                finish(context);
            }, () -> "central diamonds never reached the ordinary requester chest in the nether"),
                    () -> "central stock was never proxied into the nether branch network");
        });
    }


    /**
     * A13/A14: simulate a server restart by discarding every in-memory network and letting the same
     * loaded pipes form fresh ones. Persisted cargo, delivery ids, edge forwarding debt and requester
     * accounting must reconnect without sourcing a second copy from the centre.
     */
    public static void testRemoteOrderSurvivesSimulatedServerRestart(GameTestHelper context) {
        placeCorePair(context);
        placeConsumerChain(context, true);
        context.runAfterDelay(3, () -> module(context, EDGE_CONSUMER_PIPE, SupplierModule.class)
                .setSupplyConfig(pipeContext(context, EDGE_CONSUMER_PIPE), 0, "minecraft:diamond", 16));

        context.runAfterDelay(4, () -> linkAndStock(context, Items.DIAMOND, 32, () ->
                poll(context, new int[]{0}, () -> count(context, CENTRAL_CHEST, Items.DIAMOND) <= 16, () ->
                        context.runAfterDelay(1, () -> {
                            // This is the closest in-process model of a full restart: gateway state
                            // makes an NBT round trip, then every network order book and reservation
                            // disappears while pipes and their serialized cargo remain in the world.
                            EdgeGatewayBlockEntity edge = (EdgeGatewayBlockEntity) context.getBlockEntity(EDGE);
                            CompoundTag edgeSaved = edge.saveCustomOnly(context.getLevel().registryAccess());
                            edge.loadCustomOnly(edgeSaved, context.getLevel().registryAccess());
                            HubGatewayBlockEntity hub = (HubGatewayBlockEntity) context.getBlockEntity(HUB);
                            boolean committed = hub.orderBook().all().stream()
                                    .anyMatch(order -> order.committedAtCentral() >= 16);
                            if (!committed) {
                                context.fail("central dispatch was never recorded in the hub's persisted order book");
                                return;
                            }
                            long centralOutstanding = hub.orderBook().all().stream()
                                    .mapToLong(order -> Math.max(0, order.requested() - order.receivedAtHub()))
                                    .sum();
                            if (centralOutstanding < 16) {
                                context.fail("restart did not happen while central cargo was still outstanding; outstanding="
                                        + centralOutstanding);
                                return;
                            }
                            CompoundTag hubSaved = hub.saveCustomOnly(context.getLevel().registryAccess());
                            hub.loadCustomOnly(hubSaved, context.getLevel().registryAccess());
                            NetworkRegistry.clear();
                            poll(context, new int[]{0}, () -> {
                                PipeNetwork central = networkAt(context, CENTRAL_REQUESTER);
                                return central != null && central.getOrderedAmountFor(
                                        context.absolutePos(CENTRAL_REQUESTER), new ItemStack(Items.DIAMOND)) >= 16;
                            }, () -> poll(context, new int[]{0}, () -> {
                                PipeNetwork branch = networkAt(context, EDGE_PIPE);
                                return branch != null && branch.getOrderedAmountFor(
                                        context.absolutePos(EDGE_CONSUMER_PIPE), new ItemStack(Items.DIAMOND)) >= 16;
                            }, () -> poll(context, new int[]{0}, () -> count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND) >= 16, () -> {
                                int[] stable = {0};
                                poll(context, new int[]{0}, () -> {
                                    int delivered = count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND);
                                    int central = count(context, CENTRAL_CHEST, Items.DIAMOND);
                                    if (delivered == 16 && central == 16) stable[0]++;
                                    else stable[0] = 0;
                                    return stable[0] >= 40;
                                }, () -> {
                                    int delivered = count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND);
                                    int central = count(context, CENTRAL_CHEST, Items.DIAMOND);
                                    if (delivered != 16 || central != 16) {
                                        context.fail("restart recovery duplicated or lost cargo: delivered="
                                                + delivered + ", central=" + central
                                                + " (expected exactly 16 in each place)");
                                        return;
                                    }
                                    finish(context);
                                }, () -> "post-restart state did not remain conserved; delivered="
                                        + count(context, EDGE_CONSUMER_CHEST, Items.DIAMOND)
                                        + ", central=" + count(context, CENTRAL_CHEST, Items.DIAMOND));
                            }, () -> "the original remote delivery never completed after the simulated restart"),
                                    () -> "the edge never restored the original in-flight requester accounting after restart"),
                                    () -> "the hub never restored the original central order accounting after restart");
                        }), () -> "the first 16 central diamonds were never dispatched before the restart")));
    }


}

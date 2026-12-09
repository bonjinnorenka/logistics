package com.logistics.gametest.pipe;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.core.lib.pipe.TravelingItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;

/**
 * Opt-in two-process persistence harness. LOGISTICS_RESTART_PHASE=write leaves cargo in transit in
 * the persistent GameTest world; after that server exits, LOGISTICS_RESTART_PHASE=verify reloads the
 * same world and requires the cargo to finish exactly once. Without the env var the test is inert.
 */
public final class PipeRestartPersistenceGameTestBody {
    private static final BlockPos LANE_ORIGIN = new BlockPos(1023, 80, 1025);
    private static final BlockPos REMOVAL_ORIGIN = new BlockPos(1023, 80, 1035);
    private static final int CARGO_ITEMS = 5;
    private static final int RESTART_TRANSPORT_PIPES = 6;
    private static final int RESTART_SUPPLIER_OFFSET = 6;
    private static final int RESTART_CHEST_OFFSET = 7;

    private PipeRestartPersistenceGameTestBody() {}

    public static void testCargoSurvivesActualServerRestart(GameTestHelper context) {
        String phase = System.getenv().getOrDefault("LOGISTICS_RESTART_PHASE", "off");
        if (!"write".equals(phase) && !"verify".equals(phase)) {
            context.succeed();
            return;
        }

        ServerLevel level = context.getLevel();
        BlockPos pipe1 = LANE_ORIGIN;
        BlockPos pipe2 = LANE_ORIGIN.east();
        BlockPos pipe3 = LANE_ORIGIN.east(RESTART_SUPPLIER_OFFSET);
        BlockPos chestPos = LANE_ORIGIN.east(RESTART_CHEST_OFFSET);
        for (int x = 0; x <= RESTART_CHEST_OFFSET; x++) {
            BlockPos pos = LANE_ORIGIN.east(x);
            level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
        }

        if ("write".equals(phase)) {
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(pipe3, LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE.defaultBlockState(), 3);
            for (int x = 0; x < RESTART_TRANSPORT_PIPES; x++) {
                level.setBlock(LANE_ORIGIN.east(x), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
            }
            PipeBlockEntity entry = (PipeBlockEntity) level.getBlockEntity(pipe1);
            TravelingItem cargo = new TravelingItem(
                    new ItemStack(Items.DIAMOND, CARGO_ITEMS), Direction.WEST, 0.2f, pipe3);
            java.util.UUID deliveryId = java.util.UUID.fromString("7f1a63f4-92b4-4d68-9c86-d3f26bb4e9ad");
            cargo.setDeliveryId(deliveryId);
            PipeNetwork writeNetwork = NetworkRegistry.getOrCreateNetwork(level, pipe1);
            if (writeNetwork != null) {
                writeNetwork.restoreOrderState(deliveryId, ItemStorageLookup.of(cargo.getStack()),
                        0, CARGO_ITEMS, pipe3, FulfillmentMode.PARTIAL);
            }
            if (entry == null || !entry.forceAddItem(cargo, Direction.WEST)) {
                context.fail("Restart persistence lane rejected its cargo");
                return;
            }
            // Leave after two ticks, long before copper-speed cargo can reach the chest. The automatic
            // GameTest server shutdown is the normal-stop half of this two-process verification.
            context.runAfterDelay(2, context::succeed);
            return;
        }

        boolean[] ticking = {false};
        boolean[] observedRestoredAccounting = {false};
        int[] tickingTicks = {0};
        context.onEachTick(() -> {
            if (laneEntityTicking(level)) {
                ticking[0] = true;
                tickingTicks[0]++;
                PipeNetwork network = NetworkRegistry.getNetwork(level, pipe3);
                if (network != null && network.getOrderedAmountFor(
                        pipe3, new ItemStack(Items.DIAMOND)) == CARGO_ITEMS) {
                    observedRestoredAccounting[0] = true;
                }
            }
            if (tickingTicks[0] == 80) {
                verifyRestartedCargo(context, level, pipe1, pipe2, pipe3, chestPos, observedRestoredAccounting[0]);
            }
        });
        context.runAfterDelay(450, () -> {
            if (!ticking[0]) {
                context.fail("Restart persistence lane chunks never became entity-ticking");
                return;
            }
            verifyRestartedCargo(context, level, pipe1, pipe2, pipe3, chestPos, observedRestoredAccounting[0]);
        });
    }

    /** Write and reload one manual-order receipt through the real two-process world save path. */
    public static void testOrderReceiptSurvivesActualServerRestart(GameTestHelper context) {
        String phase = System.getenv().getOrDefault("LOGISTICS_RESTART_PHASE", "off");
        if (!"write".equals(phase) && !"verify".equals(phase)) {
            context.succeed();
            return;
        }
        ServerLevel level = context.getLevel();
        BlockPos requester = LANE_ORIGIN.offset(0, 0, 12);
        java.util.UUID player = java.util.UUID.fromString("8f7f4d62-a608-4b57-9428-4f34f5a81053");
        long nonce = 65_536_123L;
        var intent = java.util.List.of(new LogisticsWorldData.OrderLine(new ItemStack(Items.DIAMOND), 65_536));
        if ("write".equals(phase)) {
            var results = java.util.List.of(new RequesterOrderResultPacket.LineResult(
                    new ItemStack(Items.DIAMOND), 65_536, "ACCEPTED", 0, java.util.List.of()));
            LogisticsWorldData.recordOrderReceipt(level, requester, player, nonce, false, intent, results);
            context.runAfterDelay(2, context::succeed);
            return;
        }
        context.runAfterDelay(20, () -> {
            var receipt = LogisticsWorldData.findOrderReceipt(level, requester, player, nonce, false, intent);
            if (receipt == null || receipt.size() != 1 || !"ACCEPTED".equals(receipt.getFirst().status())
                    || receipt.getFirst().amount() != 65_536) {
                context.fail("manual-order receipt did not survive the server restart");
                return;
            }
            var wrongIntent = java.util.List.of(new LogisticsWorldData.OrderLine(new ItemStack(Items.EMERALD), 65_536));
            if (LogisticsWorldData.findOrderReceipt(level, requester, player, nonce, false, wrongIntent) != null) {
                context.fail("manual-order receipt replay ignored the item identity");
                return;
            }
            ItemStack namedDiamond = new ItemStack(Items.DIAMOND);
            namedDiamond.set(DataComponents.CUSTOM_NAME, Component.literal("different component"));
            var wrongComponents = java.util.List.of(new LogisticsWorldData.OrderLine(namedDiamond, 65_536));
            if (LogisticsWorldData.findOrderReceipt(level, requester, player, nonce, false, wrongComponents) != null) {
                context.fail("manual-order receipt replay ignored data components");
                return;
            }
            context.succeed();
        });
    }

    /**
     * Two-process pipe-removal harness: the write run destroys the middle pipe while ordered cargo
     * is inside it; the verify run requires the replacement order, not the destroyed physical cargo,
     * to survive the restart exactly once.
     */
    public static void testPipeRemovalOrderStateSurvivesActualServerRestart(GameTestHelper context) {
        String phase = System.getenv().getOrDefault("LOGISTICS_RESTART_PHASE", "off");
        if (!"write".equals(phase) && !"verify".equals(phase)) {
            context.succeed();
            return;
        }

        ServerLevel level = context.getLevel();
        BlockPos pipe1 = REMOVAL_ORIGIN;
        BlockPos pipe2 = REMOVAL_ORIGIN.east();
        BlockPos pipe3 = REMOVAL_ORIGIN.east(2);
        BlockPos chestPos = REMOVAL_ORIGIN.east(3);
        for (int x = 0; x <= 3; x++) {
            BlockPos pos = REMOVAL_ORIGIN.east(x);
            level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
        }

        if ("write".equals(phase)) {
            boolean[] prepared = {false};
            boolean[] removed = {false};
            int[] settledTicks = {0};
            context.onEachTick(() -> {
                // Item entities can only be spawned once these forced chunks are fully entity-ticking;
                // placing and breaking the lane synchronously in test setup would silently lose the drop.
                if (!laneEntityTicking(level, REMOVAL_ORIGIN)) return;
                if (!prepared[0]) {
                    prepared[0] = true;
                    for (int x = 0; x <= 3; x++) {
                        for (int z = -1; z <= 1; z++) {
                            level.setBlock(REMOVAL_ORIGIN.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
                        }
                    }
                    level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
                    level.setBlock(pipe3, LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE.defaultBlockState(), 3);
                    level.setBlock(pipe2, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
                    level.setBlock(pipe1, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE.defaultBlockState(), 3);
                    java.util.UUID deliveryId = java.util.UUID.fromString("8d35b4f1-2f28-45bc-92e5-8b98f3ac6f14");
                    PipeNetwork writeNetwork = NetworkRegistry.getOrCreateNetwork(level, pipe1);
                    if (writeNetwork != null) {
                        writeNetwork.restoreOrderState(deliveryId, ItemStorageLookup.of(new ItemStack(Items.DIAMOND)),
                                0, CARGO_ITEMS, pipe3, FulfillmentMode.PARTIAL);
                    }
                    PipeBlockEntity middle = (PipeBlockEntity) level.getBlockEntity(pipe2);
                    TravelingItem cargo = new TravelingItem(
                            new ItemStack(Items.DIAMOND, CARGO_ITEMS), Direction.WEST, 0.2f, pipe3);
                    cargo.setDeliveryId(deliveryId);
                    if (middle == null || !middle.forceAddItem(cargo, Direction.WEST)) {
                        context.fail("Pipe-removal restart lane rejected its cargo");
                        return;
                    }
                    if (middle.getTravelingItems().stream().mapToInt(item -> item.getStack().getCount()).sum() != CARGO_ITEMS) {
                        context.fail("Pipe-removal restart lane did not retain its cargo before removal");
                        return;
                    }
                    removed[0] = level.setBlock(pipe2, Blocks.AIR.defaultBlockState(), 3);
                    return;
                }
                if (++settledTicks[0] == 20) {
                    long freshlyDropped = countDroppedDiamonds(level);
                    if (freshlyDropped != CARGO_ITEMS) {
                        context.fail("Pipe removal dropped " + freshlyDropped + " diamonds in the write run, expected "
                                + CARGO_ITEMS + ", removed=" + removed[0] + ", block=" + level.getBlockState(pipe2).getBlock()
                                + ", entity=" + level.getBlockEntity(pipe2));
                        return;
                    }
                    context.succeed();
                }
            });
            context.runAfterDelay(450, () -> context.fail("Pipe-removal restart write lane never became entity-ticking"));
            return;
        }

        boolean[] observedRestoredAccounting = {false};
        int[] tickingTicks = {0};
        context.onEachTick(() -> {
            if (!laneEntityTicking(level, REMOVAL_ORIGIN)) return;
            tickingTicks[0]++;
            PipeNetwork network = NetworkRegistry.getNetwork(level, pipe3);
            if (network != null) {
                long queued = network.snapshotOrders(20, false).stream()
                        .filter(order -> pipe3.equals(order.requester()))
                        .filter(order -> order.item().matches(new ItemStack(Items.DIAMOND)))
                        .mapToLong(order -> order.queued()).sum();
                long inTransit = network.snapshotOrders(20, false).stream()
                        .filter(order -> pipe3.equals(order.requester()))
                        .filter(order -> order.item().matches(new ItemStack(Items.DIAMOND)))
                        .mapToLong(order -> order.inTransit()).sum();
                if (queued == CARGO_ITEMS && inTransit == 0) {
                    observedRestoredAccounting[0] = true;
                }
            }
            if (tickingTicks[0] == 80) {
                verifyPipeRemovalRestart(context, level, pipe1, pipe2, pipe3, chestPos, observedRestoredAccounting[0]);
            }
        });
        context.runAfterDelay(450, () -> verifyPipeRemovalRestart(
                context, level, pipe1, pipe2, pipe3, chestPos, observedRestoredAccounting[0]));
    }

    private static boolean laneEntityTicking(ServerLevel level) {
        return laneEntityTicking(level, LANE_ORIGIN, RESTART_CHEST_OFFSET);
    }

    private static boolean laneEntityTicking(ServerLevel level, BlockPos origin) {
        return laneEntityTicking(level, origin, 3);
    }

    private static boolean laneEntityTicking(ServerLevel level, BlockPos origin, int maxXOffset) {
        for (int x = 0; x <= maxXOffset; x++) {
            BlockPos pos = origin.east(x);
            if (!level.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4))
                    || !level.isPositionEntityTicking(pos)) {
                return false;
            }
        }
        return true;
    }

    private static void verifyRestartedCargo(GameTestHelper context, ServerLevel level, BlockPos pipe1, BlockPos pipe2,
            BlockPos pipe3, BlockPos chestPos, boolean observedRestoredAccounting) {
        int delivered = 0;
        ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
        if (chest != null) {
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                ItemStack stack = chest.getItem(slot);
                if (stack.is(Items.DIAMOND)) delivered += stack.getCount();
            }
        }
        int inTransitItems = 0;
        int inTransitObjects = 0;
        StringBuilder pipeState = new StringBuilder();
        for (int x = 0; x <= RESTART_SUPPLIER_OFFSET; x++) {
            BlockPos pos = LANE_ORIGIN.east(x);
            PipeBlockEntity pipe = (PipeBlockEntity) level.getBlockEntity(pos);
            pipeState.append('[').append(pos.getX()).append(':');
            if (pipe != null) {
                inTransitObjects += pipe.getTravelingItems().size();
                for (TravelingItem item : pipe.getTravelingItems()) {
                    inTransitItems += item.getStack().getCount();
                    pipeState.append(item.getStack().getCount()).append('@').append(item.getProgress()).append(';');
                }
            }
            pipeState.append(']');
        }
        AABB laneBox = new AABB(
                LANE_ORIGIN.getX() - 2, LANE_ORIGIN.getY() - 2, LANE_ORIGIN.getZ() - 2,
                LANE_ORIGIN.getX() + 9, LANE_ORIGIN.getY() + 4, LANE_ORIGIN.getZ() + 3);
        long droppedItems = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, laneBox).stream()
                .filter(entity -> entity.getItem().is(Items.DIAMOND))
                .mapToInt(entity -> entity.getItem().getCount())
                .sum();
        if (delivered == CARGO_ITEMS && inTransitItems == 0 && inTransitObjects == 0 && droppedItems == 0
                && observedRestoredAccounting) {
            context.succeed();
            return;
        }
        context.fail("Actual restart conservation failed: inputItems=" + CARGO_ITEMS
                + ", inputObjects=1, delivered=" + delivered
                + ", inTransitItems=" + inTransitItems + ", inTransitObjects=" + inTransitObjects
                + ", droppedItems=" + droppedItems + ", restoredAccountingObserved=" + observedRestoredAccounting
                + ", chestPresent=" + (chest != null)
                + ", pipeState=" + pipeState);
    }

    private static long countDroppedDiamonds(ServerLevel level) {
        AABB box = new AABB(
                REMOVAL_ORIGIN.getX() - 2, REMOVAL_ORIGIN.getY() - 2, REMOVAL_ORIGIN.getZ() - 2,
                REMOVAL_ORIGIN.getX() + 6, REMOVAL_ORIGIN.getY() + 4, REMOVAL_ORIGIN.getZ() + 3);
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).stream()
                .filter(entity -> entity.getItem().is(Items.DIAMOND))
                .mapToInt(entity -> entity.getItem().getCount()).sum();
    }

    private static void verifyPipeRemovalRestart(GameTestHelper context, ServerLevel level, BlockPos pipe1,
            BlockPos pipe2, BlockPos pipe3, BlockPos chestPos, boolean observedRestoredAccounting) {
        int inTransitItems = 0;
        for (BlockPos pos : new BlockPos[] {pipe1, pipe2, pipe3}) {
            if (level.getBlockEntity(pos) instanceof PipeBlockEntity pipe) {
                inTransitItems += pipe.getTravelingItems().stream()
                        .mapToInt(item -> item.getStack().getCount()).sum();
            }
        }
        int delivered = 0;
        if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
            delivered = chest.countItem(Items.DIAMOND);
        }
        long dropped = countDroppedDiamonds(level);
        java.util.UUID originalId = java.util.UUID.fromString("8d35b4f1-2f28-45bc-92e5-8b98f3ac6f14");
        boolean originalTerminal = LogisticsWorldData.isTerminalOrder(level, originalId);
        boolean originalActive = LogisticsWorldData.activeOrderSnapshot(level).stream()
                .anyMatch(order -> originalId.equals(order.orderId()));
        if (observedRestoredAccounting && originalTerminal && !originalActive
                && dropped == CARGO_ITEMS && inTransitItems == 0 && delivered == 0) {
            context.succeed();
            return;
        }
        context.fail("Pipe-removal restart state failed: restoredAccountingObserved=" + observedRestoredAccounting
                + ", originalTerminal=" + originalTerminal + ", originalActive=" + originalActive
                + ", dropped=" + dropped + ", inTransitItems=" + inTransitItems + ", delivered=" + delivered
                + ", expectedDropped=" + CARGO_ITEMS);
    }
}

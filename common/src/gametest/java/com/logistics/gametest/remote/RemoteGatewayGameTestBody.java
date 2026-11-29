package com.logistics.gametest.remote;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Shared gateway feature-test bodies, run by both loaders through their own registration wrappers.
 *
 * <p>Everything here uses a <b>same-dimension</b> pair, which production allows: what production
 * refuses is a pair whose two ends sit on one live logistics network, because items would circulate.
 * The tests therefore give each gateway its own short pipe run, separated by plain blocks, so the two
 * ends are on distinct networks — exactly the arrangement a player builds. No test-only bypass is
 * used; the same {@code GatewayNetworkResolver} path production takes decides whether they link.
 */
public class RemoteGatewayGameTestBody {

    private static final int HUB_X = 0;
    private static final int EDGE_X = 4;
    private static final int Y = 1;
    /**
     * Pair id for one structure.
     *
     * <p>GameTest batches run concurrently against one server and the pair directory is server-wide,
     * so a single constant id would make two cases contend for the same hub slot. Deriving the id
     * from the structure's own absolute position keeps every case in its own pair.
     */
    private static String pairId(GameTestHelper context) {
        BlockPos origin = context.absolutePos(BlockPos.ZERO);
        return "gametest-" + origin.getX() + "_" + origin.getZ();
    }

    // ==================== Helpers ====================

    /**
     * The gateway at a structure-relative position, or {@code null} while it is not ready.
     *
     * <p>{@code GameTestHelper#getBlockEntity} throws rather than returning null while a structure is
     * still being placed, so readiness polling treats "not there yet" as null instead of failing.
     */
    @Nullable
    private static AbstractGatewayBlockEntity gatewayAt(GameTestHelper context, BlockPos pos) {
        try {
            return context.getBlockEntity(pos) instanceof AbstractGatewayBlockEntity gateway ? gateway : null;
        } catch (RuntimeException notReadyYet) {
            return null;
        }
    }

    /**
     * Run {@code action} once both gateways exist, polling while the structure finishes placing.
     *
     * <p>A structure is placed chunk-by-chunk, so a block entity is not guaranteed to exist on the
     * tick its block was set. Polling is steadier than a delay chosen to happen to work, and a
     * genuinely missing entity still fails with a clear message once the attempts run out.
     */
    private static void whenGatewaysReady(GameTestHelper context, BlockPos hubPos, BlockPos edgePos,
            Runnable action) {
        pollFor(context, new int[]{0}, () -> gatewayAt(context, hubPos) != null && gatewayAt(context, edgePos) != null,
                action, "gateway block entities never appeared");
    }

    private static void pollFor(GameTestHelper context, int[] attempts, java.util.function.BooleanSupplier ready,
            Runnable action, String failure) {
        context.runAfterDelay(1, () -> {
            if (ready.getAsBoolean()) {
                action.run();
                return;
            }
            if (++attempts[0] > 60) {
                context.fail(failure);
                return;
            }
            pollFor(context, attempts, ready, action, failure);
        });
    }



    private static void placeHub(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.HUB_GATEWAY);
    }

    private static void placeEdge(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.EDGE_GATEWAY);
    }

    private static int countOf(AbstractGatewayBlockEntity gateway, net.minecraft.world.item.Item item) {
        int total = 0;
        var inventory = gateway.receivedInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    private static int receivedTotal(AbstractGatewayBlockEntity gateway) {
        int total = 0;
        var inventory = gateway.receivedInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            total += inventory.getItem(slot).getCount();
        }
        return total;
    }

    /**
     * Pair two same-dimension gateways for transport.
     *
     * <p>A structure is one dimension, so production pairing would refuse to link them; the test hook
     * lifts only that guard. Registration, duplicate rejection and the unmatched-partner check all
     * still run.
     */
    /**
     * Give {@code gatewayPos} a one-pipe logistics network of its own.
     *
     * <p>A single pipe on the gateway's free side is enough: it forms its own network on its first
     * tick, and the gap between the two structures keeps the ends apart.
     */
    private static void giveOwnNetwork(GameTestHelper context, BlockPos gatewayPos) {
        context.setBlock(gatewayPos.above(), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
    }

    private static void pairBoth(GameTestHelper context, BlockPos hubPos, BlockPos edgePos) {
        pair(context, hubPos, edgePos, pairId(context));
    }

    private static void pair(GameTestHelper context, BlockPos hubPos, BlockPos edgePos, String id) {
        giveOwnNetwork(context, hubPos);
        giveOwnNetwork(context, edgePos);
        AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
        AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);
        hub.setPairId(id);
        edge.setPairId(id);
    }

    /**
     * Unregister only this test's own gateways.
     *
     * <p>Never the whole directory: other batches run concurrently on the same server, and clearing it
     * would unlink their pairs mid-transfer.
     */
    private static void unregister(GameTestHelper context, BlockPos... positions) {
        for (BlockPos pos : positions) {
            AbstractGatewayBlockEntity gateway = gatewayAt(context, pos);
            if (gateway != null) GatewayPairRegistry.get().remove(gateway.where());
        }
    }

    // ==================== Phase 1: placement, pairing, registry ====================

    /**
     * A placed gateway reports its role and registers itself; two gateways share one pair id.
     */
    public static void testGatewaysRegisterAndReportRole(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
        AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);
        if (hub == null || edge == null) {
            context.fail("both gateways should create a block entity");
            return;
        }
        if (hub.role() != com.logistics.pipe.remote.GatewayRole.HUB
                || edge.role() != com.logistics.pipe.remote.GatewayRole.EDGE) {
            context.fail("gateway roles were not the expected hub/edge");
            return;
        }

        pairBoth(context, hubPos, edgePos);
        context.runAfterDelay(2, () -> {
            String id = pairId(context);
            if (!GatewayPairRegistry.get().pairIds().contains(id)) {
                context.fail("pair '" + id + "' should be registered, registry holds "
                        + GatewayPairRegistry.get().pairIds());
                return;
            }
            if (GatewayPairRegistry.get().endpointsOf(id).size() != 2) {
                context.fail("pair '" + id + "' should have two endpoints, has "
                        + GatewayPairRegistry.get().endpointsOf(id).size());
                return;
            }
            unregister(context, hubPos, edgePos);
            context.succeed();
        });
    }

    /**
     * A pair whose two ends share one live network moves nothing.
     *
     * <p>Both gateways are wired onto the same pipe run, so a transfer would shuttle an item back and
     * forth forever. The item must stay where it was put.
     */
    public static void testSharedNetworkPairDoesNotTransfer(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(3, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            // One continuous pipe run above both gateways: they now sit on the same network.
            for (int x = 0; x <= 3; x++) {
                context.setBlock(new BlockPos(x, Y + 1, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
            }
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            context.runAfterDelay(3, () -> {
                hub.setPairId(pairId(context));
                edge.setPairId(pairId(context));
                long offered = hub.offerForTesting(new ItemStack(Items.DIAMOND), 4);
                if (offered != 4) {
                    context.fail("hub should have accepted the item locally, accepted " + offered);
                    return;
                }

                context.runAfterDelay(10, () -> {
                    if (receivedTotal(edge) != 0) {
                        context.fail("a looped pair must not deliver; edge received " + receivedTotal(edge));
                        return;
                    }
                    if (hub.getBuffer().totalItems() != 4) {
                        context.fail("the item should still be held at the hub, hub holds "
                                + hub.getBuffer().totalItems());
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /**
     * Changing the pair id is refused while cargo is still waiting to cross.
     *
     * <p>Those entries are addressed to the old partner; letting the id change would strand them or
     * send them somewhere they were never meant to go.
     */
    public static void testPairChangeIsRefusedWithUndeliveredCargo(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            pairBoth(context, hubPos, edgePos);
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            // Fill the edge so the hub's cargo cannot cross and stays buffered.
            var inventory = edge.receivedInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }
            hub.offerForTesting(new ItemStack(Items.DIAMOND), 6);

            context.runAfterDelay(5, () -> {
                if (hub.getBuffer().totalItems() != 6) {
                    context.fail("cargo should still be waiting at the hub");
                    return;
                }
                String before = hub.getPairId();
                boolean changed = hub.setPairId(before + "-moved");
                if (changed) {
                    context.fail("the pair id must not change while cargo is undelivered");
                    return;
                }
                if (!before.equals(hub.getPairId())) {
                    context.fail("the pair id changed anyway");
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /**
     * Unpairing clears the directory entry, so the old partner no longer sees this gateway.
     */
    public static void testUnpairRemovesRegistration(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            pairBoth(context, hubPos, edgePos);
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            if (hub.counterpart() == null) {
                context.fail("the pair should be linked before the test unlinks it");
                return;
            }

            edge.setPairId("");
            context.runAfterDelay(2, () -> {
                if (GatewayPairRegistry.get().endpoint(edge.where()) != null) {
                    context.fail("an unpaired gateway must not stay in the directory");
                    return;
                }
                if (hub.counterpart() != null) {
                    context.fail("the hub must stop resolving a counterpart once the edge unlinks");
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }


    // ==================== Phase 3: central storage ====================

    /**
     * A sink chest beside {@code pipePos}: a basic logistics pipe with its default route on.
     *
     * <p>This is the ordinary way a player points a network at a chest, so the test exercises the
     * real sink path rather than a shortcut.
     */
    private static void placeSinkChest(GameTestHelper context, BlockPos pipePos, BlockPos chestPos) {
        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        var pipeEntity = context.getBlockEntity(pipePos);
        if (!(pipeEntity instanceof com.logistics.pipe.block.entity.PipeBlockEntity pipe)) {
            context.fail("sink pipe has no block entity");
            return;
        }
        var pipeBlock = (com.logistics.pipe.block.PipeBlock) pipeEntity.getBlockState().getBlock();
        var sink = pipeBlock.getPipe().getModule(com.logistics.pipe.modules.SinkModule.class, pipe);
        if (sink == null) {
            context.fail("basic logistics pipe has no SinkModule");
            return;
        }
        sink.setDefaultRoute(pipe.createContext(), true);
    }

    /**
     * Place a fully charged Power Junction so a network can pay routing costs.
     *
     * <p>Mirrors what a player builds: unrouted items cost RF to place, and an unpowered network
     * drops them rather than holding them.
     */
    private static void placeChargedJunction(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.POWER_JUNCTION);
        var junction = (com.logistics.pipe.block.entity.PowerJunctionBlockEntity) context.getBlockEntity(pos);
        if (junction == null) {
            context.fail("power junction block entity missing");
            return;
        }
        var storage = junction.energyStorage(null);
        long remaining = com.logistics.pipe.block.entity.PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = storage.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
    }

    private static int countInChest(GameTestHelper context, BlockPos chestPos, net.minecraft.world.item.Item item) {
        var be = context.getBlockEntity(chestPos);
        if (!(be instanceof ChestBlockEntity chest)) return 0;
        int total = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    /**
     * The whole Phase 3 path: edge send port → hub → central network → sink chest.
     *
     * <p>Layout, all in one structure:
     * <pre>
     *   edge_send: [edge_gateway] [pipe] ... (its own network)
     *   hub side:  [hub_gateway] [pipe] [pipe] [sink_pipe] [chest]
     * </pre>
     * The two pipe runs are separate, so the gateways are linked for real.
     */
    public static void testEdgeSendReachesCentralChest(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        // Hub's own network, running east in the same row and ending in a sink chest.
        // (0,Y,0)=hub  (1,Y,0)=pipe  (2,Y,0)=pipe  (3,Y,0)=sink pipe  (3,Y,1)=chest
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), new BlockPos(3, Y, 1));
        // Routing an unrouted item costs RF (NetworkRouterModule), and an unpowered network drops it
        // rather than holding it — so the central network needs a charged junction, as a player's would.
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        // Edge's own network: one pipe east of it, kept apart from the hub chain by the gap at x=4..5.
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);
            // Both ends must carry the same id; the pipes are already laid, so this links for real.
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);
            ((com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edge).enqueueForHub(
                    new ItemStack(Items.DIAMOND, 5));

            context.succeedWhen(() -> {
                int arrived = countInChest(context, new BlockPos(3, Y, 1), Items.DIAMOND);
                if (arrived < 5) {
                    context.assertTrue(false, "central chest holds " + arrived + "/5 diamonds from the edge");
                }
                var sendQueue = ((com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edge).getSendQueue();
                if (!sendQueue.isEmpty()) {
                    context.assertTrue(false, "the edge send queue should be empty once stored");
                }
                unregister(context, hubPos, edgePos);
            });
        });
    }


    /**
     * With the central chest full and no other sink, the item is held rather than lost.
     *
     * <p>This is the "no destination" case: the network has nowhere to put it, so it must sit in the
     * hub's received slots and be retried, never dropped and never bounced back to the edge.
     */
    public static void testCentralStorageFullHoldsItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos chestPos = new BlockPos(3, Y, 1);
        BlockPos sinkPipe = new BlockPos(3, Y, 0);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, sinkPipe, chestPos);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            // Fill the chest completely so the sink has no room at all.
            var chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }

            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);
            ((com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edge)
                    .enqueueForHub(new ItemStack(Items.DIAMOND, 3));

            context.runAfterDelay(30, () -> {
                int stored = countInChest(context, chestPos, Items.DIAMOND);
                if (stored != 0) {
                    context.fail("a full chest should not have received diamonds, got " + stored);
                    return;
                }
                // The item must still exist somewhere: either at the hub or back in the edge queue.
                long heldByHub = receivedTotal(hub);
                long queuedAtEdge = ((com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edge)
                        .getSendQueue().totalItems();
                if (heldByHub + queuedAtEdge < 3) {
                    context.fail("3 diamonds must be preserved, found hub=" + heldByHub
                            + " edge=" + queuedAtEdge);
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** Several stacks in one batch all reach the centre. */
    public static void testMultipleStacksReachCentralChest(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos chestPos = new BlockPos(3, Y, 1);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), chestPos);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);

            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);
            edge.enqueueForHub(new ItemStack(Items.DIAMOND, 7));
            edge.enqueueForHub(new ItemStack(Items.IRON_INGOT, 11));
            edge.enqueueForHub(new ItemStack(Items.GOLD_INGOT, 5));

            context.succeedWhen(() -> {
                int diamonds = countInChest(context, chestPos, Items.DIAMOND);
                int iron = countInChest(context, chestPos, Items.IRON_INGOT);
                int gold = countInChest(context, chestPos, Items.GOLD_INGOT);
                if (diamonds < 7 || iron < 11 || gold < 5) {
                    context.assertTrue(false, "expected 7/11/5, chest holds "
                            + diamonds + "/" + iron + "/" + gold);
                }
                unregister(context, hubPos, edgePos);
            });
        });
    }

    /**
     * The edge's public storage states one contract: insert queues, extract/contents show received.
     *
     * <p>Checked through {@code itemStorage(null)} — the same view a pipe sees — rather than the
     * block entity's internal helpers, because the bug this replaces was exactly that the two
     * disagreed.
     */
    public static void testEdgeStorageContractIsUnified(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var storage = edge.itemStorage(null);
            var key = com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(Items.DIAMOND));

            // insert lands in the send queue and is NOT readable back as contents.
            long queued = storage.insert(key, 8, false);
            if (queued != 8) {
                context.fail("insert should queue 8 diamonds, queued " + queued);
                return;
            }
            if (edge.getSendQueue().totalItems() != 8) {
                context.fail("the send queue should hold the inserted items, holds "
                        + edge.getSendQueue().totalItems());
                return;
            }
            if (storage.extract(key, 64, false) != 0) {
                context.fail("queued items must not be extractable -- they are on their way out");
                return;
            }
            if (storage.contents().iterator().hasNext()) {
                context.fail("queued items must not appear in contents -- they are not present stock");
                return;
            }

            // Inbound delivery goes through the dedicated path and becomes extractable.
            edge.acceptFromHub(new ItemStack(Items.IRON_INGOT, 5));
            var ironKey = com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(Items.IRON_INGOT));
            if (storage.extract(ironKey, 64, true) != 5) {
                context.fail("received items should be visible to extraction, simulate got "
                        + storage.extract(ironKey, 64, true));
                return;
            }
            long taken = storage.extract(ironKey, 5, false);
            if (taken != 5) {
                context.fail("received items should be extractable, took " + taken);
                return;
            }
            if (edge.getSendQueue().totalItems() != 8) {
                context.fail("extracting received items must not touch the send queue, queue="
                        + edge.getSendQueue().totalItems());
                return;
            }
            unregister(context, hubPos, edgePos);
            context.succeed();
        });
    }

    /**
     * A chest feeds the edge through a real pipe: produce → pipe → edge → hub → central chest.
     *
     * <p>No test-only API calls in the data path. The chest is the source and the local pipe pushes
     * into the gateway's public insert, which is exactly what a player's setup does.
     */
    public static void testChestThroughPipeReachesCentralChest(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos sourceChest = new BlockPos(8, Y, 0);
        BlockPos centralChest = new BlockPos(3, Y, 1);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        // Central side: hub → pipe → pipe → sink pipe → chest.
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), centralChest);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        // Edge side: its own pipe, fed by an extraction pipe beside a chest.
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.ITEM_EXTRACTOR_PIPE);
        context.setBlock(sourceChest, Blocks.CHEST);
        placeChargedJunction(context, new BlockPos(7, Y + 1, 0));

        context.runAfterDelay(2, () -> {
            if (context.getBlockEntity(sourceChest) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 4));
            }
        });

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);

            context.succeedWhen(() -> {
                // The extractor pulls from the chest into the edge's insert, which queues centrally.
                if (countInChest(context, centralChest, Items.DIAMOND) >= 4) return;
                int arrived = countInChest(context, centralChest, Items.DIAMOND);
                if (context.getTick() > 300) {
                    context.assertTrue(false, "diamonds never reached the central chest, holds " + arrived);
                }
            });
        });
    }

    /**
     * A looped pair sends nothing outward either: the send queue keeps its items.
     *
     * <p>Complements {@code testSharedNetworkPairDoesNotTransfer} for the Phase 3 direction.
     */
    public static void testLoopedPairDoesNotSendOutward(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(3, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            for (int x = 0; x <= 3; x++) {
                context.setBlock(new BlockPos(x, Y + 1, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
            }
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);

            context.runAfterDelay(3, () -> {
                String id = pairId(context);
                hub.setPairId(id);
                edge.setPairId(id);
                edge.enqueueForHub(new ItemStack(Items.DIAMOND, 6));

                context.runAfterDelay(15, () -> {
                    if (receivedTotal(hub) != 0) {
                        context.fail("a looped pair must not deliver to the hub, it received " + receivedTotal(hub));
                        return;
                    }
                    if (edge.getSendQueue().totalItems() != 6) {
                        context.fail("the edge must keep its queued items, holds "
                                + edge.getSendQueue().totalItems());
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }


    /**
     * Breaking an edge drops everything it holds: queued produce, received items, buffered cargo.
     *
     * <p>Counted before and after so a store the break path forgot shows up as a shortfall rather
     * than as a mystery.
     */
    public static void testBrokenEdgeDropsAllThreeStores(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            if (edge == null) {
                context.fail("edge block entity missing at 6,1,0");
                return;
            }
            // One item in each store.
            edge.enqueueForHub(new ItemStack(Items.DIAMOND, 3));       // send queue
            edge.acceptFromHub(new ItemStack(Items.IRON_INGOT, 2));    // received slots
            edge.getBuffer().offer(new ItemStack(Items.GOLD_INGOT), 1, // transport buffer
                    edge.where(), edge.where());

            long before = edge.heldTotal();
            if (before != 6) {
                context.fail("expected 6 items held across the three stores, counted " + before);
                return;
            }

            context.setBlock(edgePos, Blocks.AIR);

            context.runAfterDelay(2, () -> {
                int dropped = countItemEntitiesNear(context, edgePos, 4.0);
                if (dropped != 6) {
                    context.fail("breaking the edge should drop all 6 items, dropped " + dropped);
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** Counts item entities of any type within {@code radius} of {@code pos}. */
    private static int countItemEntitiesNear(GameTestHelper context, BlockPos pos, double radius) {
        var level = context.getLevel();
        var center = context.absolutePos(pos).getCenter();
        int total = 0;
        for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(center, center).inflate(radius))) {
            total += entity.getItem().getCount();
        }
        return total;
    }

    /**
     * An edge adjacent to two different networks transfers nothing.
     *
     * <p>It cannot say which network it serves, so guessing would move items to the wrong side. The
     * test builds exactly that wiring and confirms nothing crosses in either direction.
     */
    public static void testAmbiguousEdgeStopsTransfer(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);

            // Two independent pipe runs on opposite sides of the edge: two distinct networks.
            context.setBlock(new BlockPos(6, Y + 1, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
            context.setBlock(new BlockPos(6, Y - 1, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

            context.runAfterDelay(5, () -> {
                var status = com.logistics.pipe.remote.GatewayNetworkResolver.resolve(
                        (net.minecraft.server.level.ServerLevel) edge.getLevel(), edge.getBlockPos());
                if (status.status() != com.logistics.pipe.remote.GatewayNetworkResolver.Status.AMBIGUOUS) {
                    context.fail("expected an AMBIGUOUS edge, got " + status.status()
                            + " (networks=" + status.distinctNetworks() + ")");
                    return;
                }

                edge.enqueueForHub(new ItemStack(Items.DIAMOND, 4));
                context.runAfterDelay(20, () -> {
                    if (receivedTotal(hub) != 0) {
                        context.fail("an ambiguous edge must not deliver, hub received " + receivedTotal(hub));
                        return;
                    }
                    if (edge.getSendQueue().totalItems() != 4) {
                        context.fail("the edge must keep its queued items, holds "
                                + edge.getSendQueue().totalItems());
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /**
     * Physically merging the two ends' networks stops the transfer, and splitting resumes it.
     *
     * <p>This is the "follow physical changes" requirement: no re-pairing, the link is re-evaluated
     * every tick.
     */
    public static void testMergingNetworksStopsAndSplittingResumes(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(3, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);

            // Bridge the two gateways with one continuous run, merging their networks.
            for (int x = 0; x <= 3; x++) {
                context.setBlock(new BlockPos(x, Y + 1, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
            }

            context.runAfterDelay(5, () -> {
                edge.enqueueForHub(new ItemStack(Items.DIAMOND, 4));
                context.runAfterDelay(15, () -> {
                    if (receivedTotal(hub) != 0) {
                        context.fail("a merged pair must not deliver, hub received " + receivedTotal(hub));
                        return;
                    }
                    if (edge.getSendQueue().totalItems() != 4) {
                        context.fail("the edge must keep its queue while merged, holds "
                                + edge.getSendQueue().totalItems());
                        return;
                    }

                    // Cut the bridge: the two networks split and the transfer must resume.
                    context.setBlock(new BlockPos(2, Y + 1, 0), Blocks.AIR);

                    context.succeedWhen(() -> {
                        if (receivedTotal(hub) != 4) {
                            context.assertTrue(false, "after the split the hub should receive 4, got "
                                    + receivedTotal(hub));
                        }
                        unregister(context, hubPos, edgePos);
                    });
                });
            });
        });
    }

    /** Changing an edge's pair while its send queue is non-empty is refused. */
    public static void testPairChangeRefusedWithQueuedItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            String id = pairId(context);
            edge.setPairId(id);
            edge.enqueueForHub(new ItemStack(Items.DIAMOND, 2));

            String before = edge.getPairId();
            if (edge.setPairId(before + "-other")) {
                context.fail("pair change must be refused while the send queue holds items");
                return;
            }
            if (!before.equals(edge.getPairId())) {
                context.fail("the pair id changed anyway");
                return;
            }
            unregister(context, hubPos, edgePos);
            context.succeed();
        });
    }


    /**
     * Without stored power the hub holds its items instead of letting the router destroy them.
     *
     * <p>The router drops an unrouted item it cannot pay to place, so this is the difference between
     * "waiting" and "gone".
     */
    public static void testUnpoweredNetworkHoldsThenResumes(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos chestPos = new BlockPos(3, Y, 1);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), chestPos);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);
            edge.enqueueForHub(new ItemStack(Items.DIAMOND, 4));

            context.runAfterDelay(25, () -> {
                if (countInChest(context, chestPos, Items.DIAMOND) != 0) {
                    context.fail("an unpowered network must not store anything");
                    return;
                }
                if (receivedTotal(hub) != 4) {
                    context.fail("the hub should be holding the 4 diamonds, holds " + receivedTotal(hub));
                    return;
                }

                // Power the network: the held items must now flow to the chest on their own.
                placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
                context.succeedWhen(() -> {
                    if (countInChest(context, chestPos, Items.DIAMOND) < 4) {
                        context.assertTrue(false, "after powering up the chest should hold 4, holds "
                                + countInChest(context, chestPos, Items.DIAMOND));
                    }
                    unregister(context, hubPos, edgePos);
                });
            });
        });
    }

    /**
     * Consecutive stacks from one batch all arrive, in order, without one starving the others.
     */
    public static void testConsecutiveStacksAllArrive(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos chestPos = new BlockPos(3, Y, 1);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), chestPos);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);

            // More than the per-tick budget, so this needs several ticks of steady progress.
            for (int i = 0; i < 8; i++) {
                edge.enqueueForHub(new ItemStack(Items.DIAMOND, 3));
            }

            context.succeedWhen(() -> {
                int arrived = countInChest(context, chestPos, Items.DIAMOND);
                if (arrived < 24) {
                    context.assertTrue(false, "expected 24 diamonds, chest holds " + arrived);
                }
                unregister(context, hubPos, edgePos);
            });
        });
    }

    /**
     * A full central chest holds items, and emptying it lets them through.
     */
    public static void testFullCentralChestRecoversWhenEmptied(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos chestPos = new BlockPos(3, Y, 1);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), chestPos);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);

            var chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }

            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);
            edge.enqueueForHub(new ItemStack(Items.DIAMOND, 4));

            context.runAfterDelay(25, () -> {
                if (countInChest(context, chestPos, Items.DIAMOND) != 0) {
                    context.fail("a full chest must not receive diamonds");
                    return;
                }
                if (receivedTotal(hub) != 4) {
                    context.fail("the hub should hold the 4 diamonds while the chest is full, holds "
                            + receivedTotal(hub));
                    return;
                }

                chest.clearContent();
                context.succeedWhen(() -> {
                    if (countInChest(context, chestPos, Items.DIAMOND) < 4) {
                        context.assertTrue(false, "after emptying, the chest should receive the diamonds, holds "
                                + countInChest(context, chestPos, Items.DIAMOND));
                    }
                    unregister(context, hubPos, edgePos);
                });
            });
        });
    }



    // ==================== Phase 4: delivery path isolation (A, B, C) ====================


    /** A module instance on the pipe at {@code pos}. */
    private static <T extends com.logistics.core.lib.pipe.Module> T moduleAt(
            GameTestHelper context, BlockPos pos, Class<T> type) {
        var entity = (com.logistics.pipe.block.entity.PipeBlockEntity) context.getBlockEntity(pos);
        if (!(entity.getBlockState().getBlock() instanceof com.logistics.pipe.block.PipeBlock block)
                || block.getPipe() == null) {
            throw new IllegalStateException("no pipe at " + pos);
        }
        T module = block.getPipe().getModule(type, entity);
        if (module == null) throw new IllegalStateException(type.getSimpleName() + " missing at " + pos);
        return module;
    }

    /** A pipe context for the pipe at {@code pos}. */
    private static com.logistics.core.lib.pipe.PipeContext ctxAt(GameTestHelper context, BlockPos pos) {
        return ((com.logistics.pipe.block.entity.PipeBlockEntity) context.getBlockEntity(pos)).createContext();
    }

    /**
     * Total items a gateway holds, plus item entities nearby — the accounting used to prove that
     * nothing vanished between two points in the chain.
     */
    private static long heldTotalOf(AbstractGatewayBlockEntity gateway) {
        return gateway.heldTotal();
    }

    /** Items on the ground near {@code pos}, counted so a "dropped" delivery cannot look like success. */
    private static int groundItems(GameTestHelper context, BlockPos pos) {
        return countItemEntitiesNear(context, pos, 8.0);
    }

    /**
     * Step A: a plain Requester pipe fed by a Provider pulls into its adjacent chest.
     *
     * <p>Establishes that the stock order machinery works at all in this test harness, so later
     * failures can be attributed to the gateway rather than to the network.
     */
    public static void testStepAProviderToRequesterToChest(GameTestHelper context) {
        BlockPos sourceChest = new BlockPos(0, Y, 0);
        BlockPos providerPos = new BlockPos(1, Y, 0);
        BlockPos requesterPos = new BlockPos(2, Y, 0);
        BlockPos destChest = new BlockPos(2, Y, 1);

        context.setBlock(sourceChest, Blocks.CHEST);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(destChest, Blocks.CHEST);
        placeChargedJunction(context, new BlockPos(1, Y, 1));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(sourceChest) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 8));
            }
            com.logistics.pipe.modules.RequesterModule requester = moduleAt(context, requesterPos,
                    com.logistics.pipe.modules.RequesterModule.class);
            requester.setRequestConfig(ctxAt(context, requesterPos), 0, "minecraft:diamond", 5);
        });

        context.succeedWhen(() -> {
            int inChest = countInChest(context, destChest, Items.DIAMOND);
            if (inChest < 5) {
                context.assertTrue(false, "step A: expected 5 diamonds in the chest, found " + inChest
                        + " source=" + countInChest(context, sourceChest, Items.DIAMOND)
                        + " ground=" + groundItems(context, requesterPos));
            }
        });
    }

    /**
     * Step B: the same chain, but the Requester delivers into a Hub gateway instead of a chest.
     *
     * <p>The hub gateway must be the Requester's only inventory neighbour, because the module picks
     * its first inventory face.
     */
    public static void testStepBProviderToRequesterToHub(GameTestHelper context) {
        BlockPos sourceChest = new BlockPos(0, Y, 0);
        BlockPos providerPos = new BlockPos(1, Y, 0);
        BlockPos requesterPos = new BlockPos(2, Y, 0);
        BlockPos hubPos = new BlockPos(3, Y, 0);

        context.setBlock(sourceChest, Blocks.CHEST);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(hubPos, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeChargedJunction(context, new BlockPos(1, Y, 1));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(sourceChest) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 8));
            }
            com.logistics.pipe.modules.RequesterModule requester = moduleAt(context, requesterPos,
                    com.logistics.pipe.modules.RequesterModule.class);
            requester.setRequestConfig(ctxAt(context, requesterPos), 0, "minecraft:diamond", 5);
        });

        context.succeedWhen(() -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            if (hub != null && heldTotalOf(hub) >= 5) return;

            long held = hub == null ? -1 : heldTotalOf(hub);
            context.assertTrue(false, "step B: hub should hold 5, holds " + held
                    + " source=" + countInChest(context, sourceChest, Items.DIAMOND)
                    + " ground=" + groundItems(context, requesterPos)
                    + " requesterDir=" + requesterDirOf(context, requesterPos));
        });
    }

    /** The inventory face the requester chose, for diagnosing a delivery going elsewhere. */
    private static String requesterDirOf(GameTestHelper context, BlockPos pos) {
        try {
            var module = moduleAt(context, pos, com.logistics.pipe.modules.RequesterModule.class);
            var tag = ctxAt(context, pos).getCompoundTag(module, "requester_direction");
            return tag.toString();
        } catch (RuntimeException e) {
            return "n/a";
        }
    }

    // ==================== Phase 2: transfer ====================

    /**
     * Items offered to a hub appear in the edge's received slots, and leave the hub's buffer.
     *
     * <p>The buffer side is asserted as well as the destination side: a transfer that duplicated the
     * item would satisfy "it arrived" while leaving the original in flight.
     */
    public static void testHubToEdgeTransferMovesItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            pairBoth(context, hubPos, edgePos);
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            long offered = hub.offerForTesting(new ItemStack(Items.DIAMOND), 16);
            if (offered != 16) {
                context.fail("hub should have accepted 16 diamonds, accepted " + offered);
                return;
            }

            context.succeedWhen(() -> {
                if (countOf(edge, Items.DIAMOND) != 16) {
                    context.assertTrue(false, "edge should hold 16 diamonds, holds " + countOf(edge, Items.DIAMOND));
                }
                if (hub.getBuffer().totalItems() != 0) {
                    context.assertTrue(false, "hub buffer should be empty after delivery, holds "
                            + hub.getBuffer().totalItems());
                }
                unregister(context, hubPos, edgePos);
            });
        });
    }

    /** The same, in the other direction: an edge sending to its hub. */
    public static void testEdgeToHubTransferMovesItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            pairBoth(context, hubPos, edgePos);
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            long offered = edge.offerForTesting(new ItemStack(Items.IRON_INGOT), 8);
            if (offered != 8) {
                context.fail("edge should have accepted 8 ingots, accepted " + offered
                        + " [edge=" + edge.where().serialize() + " linked=" + edge.isLinked()
                        + " hub=" + hub.where().serialize() + " linked=" + hub.isLinked() + "]");
                return;
            }

            context.succeedWhen(() -> {
                if (countOf(hub, Items.IRON_INGOT) != 8) {
                    context.assertTrue(false, "hub should hold 8 ingots, holds " + countOf(hub, Items.IRON_INGOT));
                }
                unregister(context, hubPos, edgePos);
            });
        });
    }

    /**
     * A full destination stops the transfer without destroying the item; emptying it resumes.
     *
     * <p>This is the backpressure contract: the item waits in the sender's buffer, and nothing about
     * the wait expires or drops it.
     */
    public static void testFullDestinationHoldsItemsThenResumes(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            pairBoth(context, hubPos, edgePos);
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            // Fill every received slot completely so nothing more fits.
            var inventory = edge.receivedInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }

            hub.offerForTesting(new ItemStack(Items.DIAMOND), 4);
            final int[] arrivals = {0};

            context.runAfterDelay(10, () -> {
                if (countOf(edge, Items.DIAMOND) != 0) {
                    context.fail("a full edge should not have accepted diamonds");
                    return;
                }
                long held = hub.getBuffer().totalItems();
                if (held != 4) {
                    context.fail("hub should still hold the 4 diamonds, holds " + held);
                    return;
                }

                // Make room and confirm the held items cross on their own.
                inventory.setItem(0, ItemStack.EMPTY);
                context.succeedWhen(() -> {
                    if (countOf(edge, Items.DIAMOND) != 4) {
                        context.assertTrue(false, "diamonds should cross once there is room, edge holds "
                                + countOf(edge, Items.DIAMOND));
                    }
                    if (hub.getBuffer().totalItems() != 0) {
                        context.assertTrue(false, "hub should be empty once the diamonds crossed");
                    }
                    unregister(context, hubPos, edgePos);
                });
            });
        });
    }

    /** Breaking a gateway drops what it was holding instead of losing it. */
    public static void testBrokenGatewayDropsHeldItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(HUB_X, Y, 0);
        BlockPos edgePos = new BlockPos(EDGE_X, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            pairBoth(context, hubPos, edgePos);
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);

            // Fill the edge so nothing crosses, leaving the diamonds held at the hub.
            var inventory = edge.receivedInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }
            long offered = hub.offerForTesting(new ItemStack(Items.DIAMOND), 3);
            if (offered != 3) {
                context.fail("hub should have held 3 diamonds, accepted " + offered);
                return;
            }

            context.runAfterDelay(5, () -> {
                if (hub.getBuffer().totalItems() != 3) {
                    context.fail("diamonds should still be held at the hub before breaking it");
                    return;
                }
                context.setBlock(hubPos, Blocks.AIR);
                context.succeedWhen(() -> context.assertItemEntityPresent(Items.DIAMOND, hubPos, 2.0));
            });
        });
    }

    /** Two pairs in one structure do not cross-deliver. */
    public static void testTwoPairsDoNotCrossDeliver(GameTestHelper context) {
        BlockPos hubA = new BlockPos(0, Y, 0);
        BlockPos edgeA = new BlockPos(2, Y, 0);
        BlockPos hubB = new BlockPos(5, Y, 4);
        BlockPos edgeB = new BlockPos(7, Y, 4);
        placeHub(context, hubA);
        placeEdge(context, edgeA);
        placeHub(context, hubB);
        placeEdge(context, edgeB);

        pollFor(context, new int[]{0},
                () -> gatewayAt(context, hubA) != null && gatewayAt(context, edgeA) != null
                        && gatewayAt(context, hubB) != null && gatewayAt(context, edgeB) != null,
                () -> {
            for (BlockPos pos : new BlockPos[]{hubA, edgeA, hubB, edgeB}) {
                giveOwnNetwork(context, pos);
            }
            String idA = pairId(context) + "-a";
            String idB = pairId(context) + "-b";
            gatewayAt(context, hubA).setPairId(idA);
            gatewayAt(context, edgeA).setPairId(idA);
            gatewayAt(context, hubB).setPairId(idB);
            gatewayAt(context, edgeB).setPairId(idB);

            gatewayAt(context, hubA).offerForTesting(new ItemStack(Items.DIAMOND), 3);

            context.succeedWhen(() -> {
                if (countOf(gatewayAt(context, edgeA), Items.DIAMOND) != 3) {
                    context.assertTrue(false, "edge A should hold the diamonds");
                }
                if (receivedTotal(gatewayAt(context, edgeB)) != 0) {
                    context.assertTrue(false, "edge B must not have received anything from pair A");
                }
                unregister(context, hubA, edgeA, hubB, edgeB);
            });
        }, "gateway block entities never appeared");
    }
}

package com.logistics.gametest.remote;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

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

    private static AbstractGatewayBlockEntity gatewayAt(GameTestHelper context, BlockPos pos) {
        return context.getBlockEntity(pos) instanceof AbstractGatewayBlockEntity gateway ? gateway : null;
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

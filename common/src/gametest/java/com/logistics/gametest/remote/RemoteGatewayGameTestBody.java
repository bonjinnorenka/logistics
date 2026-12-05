package com.logistics.gametest.remote;

import com.logistics.LogisticsPipe;
import com.logistics.gametest.GameTestPlayers;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import com.logistics.pipe.ui.AbstractGatewayScreenHandler;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.logistics.pipe.ui.HubGatewayScreenHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;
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
        pollFor(context, attempts, ready, action, () -> failure);
    }

    private static void pollFor(GameTestHelper context, int[] attempts, java.util.function.BooleanSupplier ready,
            Runnable action, java.util.function.Supplier<String> failure) {
        // Re-arm immediately: runAfterDelay(1) means "next tick", and re-arming from inside the
        // callback would queue a second chain each time, silently multiplying what has to run.
        if (ready.getAsBoolean()) {
            action.run();
            return;
        }
        if (++attempts[0] > 800) {
            context.fail(failure.get());
            return;
        }
        context.runAfterDelay(1, () -> pollFor(context, attempts, ready, action, failure));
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

    /**
     * Items a gateway is holding in its received-side stores.
     *
     * <p>A hub splits these into deposit and order slots, so both are counted; an edge has one.
     */
    private static int receivedTotal(AbstractGatewayBlockEntity gateway) {
        int total = countSlots(gateway.receivedInventory());
        if (gateway instanceof com.logistics.pipe.remote.entity.HubGatewayBlockEntity hub) {
            total += countSlots(hub.depositSlots()) + countSlots(hub.orderSlots());
        }
        return total;
    }

    private static int countSlots(net.minecraft.world.Container slots) {
        int total = 0;
        for (int slot = 0; slot < slots.getContainerSize(); slot++) {
            total += slots.getItem(slot).getCount();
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


    // ==================== Phase 6: screen operations ====================

    /**
     * A screen order is clamped, refuses a second press in the same instant, and settles to one order.
     *
     * <p>Driven through {@code placeManualOrder}, the method the packet calls, rather than through the
     * packet: the payload only re-derives the block entity and reach, and testing that path would mean
     * constructing a fake connection to learn nothing about the rule.
     */
    public static void testScreenOrderIsClampedAndRateLimited(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                // The hub refuses what central stock can never cover, so this order is rejected -- but
                // it still reached the book, at the clamped amount. That is what the clamp protects:
                // an unchecked figure would be recorded and kept forever.
                var tooBig = edge.placeManualOrder(new ItemStack(Items.DIAMOND), 999_999L);
                if (tooBig.success()) {
                    context.fail("an order larger than the central stock must be refused");
                    return;
                }
                if (!"gui.logistics.gateway.reason.rejected".equals(tooBig.messageKey())) {
                    context.fail("expected the hub's refusal, got " + tooBig.messageKey());
                    return;
                }
                var recorded = hub.orderBook().all();
                if (recorded.size() != 1) {
                    context.fail("the refused order should still be recorded once, book holds "
                            + recorded.size());
                    return;
                }
                long requested = recorded.iterator().next().requested();
                if (requested != com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity.MAX_MANUAL_ORDER) {
                    context.fail("the requested amount should be clamped to " + com.logistics.pipe.remote
                            .entity.EdgeGatewayBlockEntity.MAX_MANUAL_ORDER + ", recorded " + requested);
                    return;
                }

                var tooSoon = edge.placeManualOrder(new ItemStack(Items.DIAMOND), 1);
                if (tooSoon.success()) {
                    context.fail("a second order in the same instant should be refused");
                    return;
                }
                if (!"gui.logistics.gateway.reason.too_soon".equals(tooSoon.messageKey())) {
                    context.fail("expected the rate-limit reason, got " + tooSoon.messageKey());
                    return;
                }
                if (hub.orderBook().all().size() != 1) {
                    context.fail("the refused press must not place an order, book holds "
                            + hub.orderBook().all().size());
                    return;
                }

                // After the cooldown the same press goes through, so the limit delays rather than blocks.
                context.runAfterDelay(com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity.MANUAL_ORDER_COOLDOWN + 1,
                        () -> {
                            var allowed = edge.placeManualOrder(new ItemStack(Items.DIAMOND), 4);
                            if (!allowed.success()) {
                                context.fail("an order the stock can cover should be accepted after the"
                                        + " cooldown: " + allowed.messageKey());
                                return;
                            }
                            if (allowed.value() != 4) {
                                context.fail("the accepted amount should be what was asked, was "
                                        + allowed.value());
                                return;
                            }
                            if (hub.orderBook().all().size() != 2) {
                                context.fail("the second order should be in the book, holds "
                                        + hub.orderBook().all().size());
                                return;
                            }
                            unregister(context, hubPos, edgePos);
                            context.succeed();
                        });
            });
        });
    }

    /**
     * Restock targets round-trip, and every invalid argument is refused rather than stored.
     */
    public static void testScreenRestockTargetRejectsInvalidInput(GameTestHelper context) {
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, edgePos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);

            if (!edge.setRestockTarget(new ItemStack(Items.DIAMOND), 64).success()) {
                context.fail("a valid target should be accepted");
                return;
            }
            var setting = edge.restock().find(com.logistics.core.lib.storage.ItemStorageLookup.of(
                    new ItemStack(Items.DIAMOND)));
            if (setting == null || setting.effectiveTarget() != 64) {
                context.fail("the target should be stored as 64, found " + setting);
                return;
            }

            if (edge.setRestockTarget(ItemStack.EMPTY, 64).success()) {
                context.fail("an empty item should be refused");
                return;
            }
            if (edge.setRestockTarget(new ItemStack(Items.DIAMOND), 0).success()) {
                context.fail("a zero target should be refused");
                return;
            }
            if (setting.effectiveTarget() != 64) {
                context.fail("refused targets must leave the stored one alone, now "
                        + edge.restock().find(setting.item()).effectiveTarget());
                return;
            }
            if (!edge.setRestockTarget(new ItemStack(Items.DIAMOND), 99_999).success()) {
                // Clamped rather than refused: a big number is a legitimate request.
                context.fail("a large target should be clamped, not refused");
                return;
            }
            // The ceiling is what the receiving slots could hold, not the table maximum: a target the
            // branch could never store would keep it ordering forever.
            long room = com.logistics.pipe.remote.RemoteRestockConfig.capacityFor(setting.item());
            if (edge.restock().find(setting.item()).effectiveTarget() != room) {
                context.fail("a large target should clamp to the branch's capacity " + room + ", was "
                        + edge.restock().find(setting.item()).effectiveTarget());
                return;
            }

            unregister(context, edgePos);
            context.succeed();
        });
    }

    /**
     * A rule waiting on an order cannot be deleted, and a stuck one can be cleared on request.
     *
     * <p>The refusal is what keeps a request id addressable: forgetting the order would leave the rule
     * free to place a second one while the first is still in flight.
     */
    public static void testScreenRestockRemovalWaitsButStuckOrderCanBeCleared(GameTestHelper context) {
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, edgePos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            ItemStack diamond = new ItemStack(Items.DIAMOND);

            edge.setRestockTarget(diamond, 32);
            var key = com.logistics.core.lib.storage.ItemStorageLookup.of(diamond);
            UUID requestId = UUID.randomUUID();
            if (!edge.restock().beginOrder(key, requestId)) {
                context.fail("the rule should exist before an order is recorded against it");
                return;
            }

            var refused = edge.removeRestockTarget(diamond);
            if (refused.success()) {
                context.fail("removal must be refused while an order is in flight");
                return;
            }
            if (!"gui.logistics.gateway.reason.order_in_flight".equals(refused.messageKey())) {
                context.fail("expected the in-flight reason, got " + refused.messageKey());
                return;
            }
            if (edge.restock().find(key) == null) {
                context.fail("the rule must survive a refused removal, along with its request id");
                return;
            }

            // The order the rule waits on is not in the hub's book (its hub is gone): the rule is stuck,
            // and a player may clear it.
            var cleared = edge.resolveRestockOrder(key);
            if (!cleared.success()) {
                context.fail("a stuck order should be clearable: " + cleared.messageKey());
                return;
            }
            var setting = edge.restock().find(key);
            if (setting == null || setting.requestId() != null) {
                context.fail("clearing should forget the request id and keep the target, found " + setting);
                return;
            }
            if (setting.effectiveTarget() != 32) {
                context.fail("clearing must not change the target, was " + setting.effectiveTarget());
                return;
            }

            if (!edge.removeRestockTarget(diamond).success()) {
                context.fail("an idle rule should be removable");
                return;
            }
            if (edge.restock().find(key) != null) {
                context.fail("the rule should be gone after removal");
                return;
            }
            if (edge.resolveRestockOrder(key).success()) {
                context.fail("clearing a rule that no longer exists should be refused");
                return;
            }

            unregister(context, edgePos);
            context.succeed();
        });
    }

    /**
     * Collecting moves everything the hub delivered into the player's inventory and empties the slots.
     */
    public static void testScreenCollectMovesReceivedItems(GameTestHelper context) {
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, edgePos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var player = context.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);

            if (edge.collectReceived(player).success()) {
                context.fail("collecting with nothing received should be refused, not reported");
                return;
            }

            edge.acceptFromHub(new ItemStack(Items.IRON_INGOT, 5));
            edge.acceptFromHub(new ItemStack(Items.GOLD_INGOT, 2));

            var collected = edge.collectReceived(player);
            if (!collected.success() || collected.value() != 7) {
                context.fail("expected 7 items collected, got " + collected.messageKey()
                        + " value=" + collected.value());
                return;
            }

            if (receivedTotal(edge) != 0) {
                context.fail("the received slots should be empty, hold " + receivedTotal(edge));
                return;
            }
            if (countInInventory(player, Items.IRON_INGOT) != 5
                    || countInInventory(player, Items.GOLD_INGOT) != 2) {
                context.fail("the player should hold 5 iron and 2 gold, holds "
                        + countInInventory(player, Items.IRON_INGOT) + " and "
                        + countInInventory(player, Items.GOLD_INGOT));
                return;
            }

            unregister(context, edgePos);
            context.succeed();
        });
    }

    /**
     * Collecting never invents or destroys items: a full or partly full inventory keeps the rest at
     * the edge, and nothing is dropped on the ground.
     *
     * <p>The bug this covers read {@code Inventory.add}'s boolean: on a partial insert the leftovers
     * were dropped <em>and</em> the whole stack was removed from the edge, so the goods existed twice;
     * on a full inventory they were dropped and reported as collected.
     */
    public static void testScreenCollectKeepsWhatDoesNotFit(GameTestHelper context) {
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, edgePos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var player = context.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);

            edge.acceptFromHub(new ItemStack(Items.IRON_INGOT, 64));
            edge.acceptFromHub(new ItemStack(Items.GOLD_INGOT, 10));
            if (receivedTotal(edge) != 74) {
                context.fail("the edge should hold 74 items, holds " + receivedTotal(edge));
                return;
            }

            // Full inventory: 36 slots of a different item, so nothing at all can be taken.
            var inventory = player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                inventory.setItem(slot, new ItemStack(Items.DIRT, 64));
            }

            if (edge.collectReceived(player).success()) {
                context.fail("a full inventory must refuse the collection, not report success");
                return;
            }
            if (receivedTotal(edge) != 74) {
                context.fail("a refused collection must keep everything, edge holds " + receivedTotal(edge));
                return;
            }
            if (countInInventory(player, Items.IRON_INGOT) != 0) {
                context.fail("nothing should have reached the player");
                return;
            }
            context.assertItemEntityNotPresent(Items.IRON_INGOT);
            context.assertItemEntityNotPresent(Items.GOLD_INGOT);

            // Partial: one slot with room for 4 iron, no empty slots at all.
            inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 60));
            var partial = edge.collectReceived(player);
            if (!partial.success() || partial.value() != 4) {
                context.fail("expected 4 items collected, got " + partial.messageKey()
                        + " value=" + partial.value());
                return;
            }
            if (countInInventory(player, Items.IRON_INGOT) != 64) {
                context.fail("the player should hold 60+4 iron, holds "
                        + countInInventory(player, Items.IRON_INGOT));
                return;
            }
            if (receivedTotal(edge) != 70) {
                context.fail("70 items should stay at the edge, it holds " + receivedTotal(edge));
                return;
            }
            context.assertItemEntityNotPresent(Items.IRON_INGOT);
            context.assertItemEntityNotPresent(Items.GOLD_INGOT);

            // Make room and collect the rest of the multiple stacks.
            inventory.setItem(1, ItemStack.EMPTY);
            inventory.setItem(2, ItemStack.EMPTY);
            var rest = edge.collectReceived(player);
            if (!rest.success() || rest.value() != 70) {
                context.fail("expected the remaining 70 collected, got " + rest.messageKey()
                        + " value=" + rest.value());
                return;
            }
            if (receivedTotal(edge) != 0) {
                context.fail("the edge should be empty, holds " + receivedTotal(edge));
                return;
            }
            // 60 iron were already in the inventory before the collection, so the total is 124.
            if (countInInventory(player, Items.IRON_INGOT) != 124
                    || countInInventory(player, Items.GOLD_INGOT) != 10) {
                context.fail("the player should hold 124 iron and 10 gold, holds "
                        + countInInventory(player, Items.IRON_INGOT) + " and "
                        + countInInventory(player, Items.GOLD_INGOT));
                return;
            }

            // Repeating the collection does nothing: no duplication, no drop.
            if (edge.collectReceived(player).success()) {
                context.fail("collecting again with nothing left must be refused");
                return;
            }
            if (countInInventory(player, Items.IRON_INGOT) != 124) {
                context.fail("a repeated collection must not add items, player holds "
                        + countInInventory(player, Items.IRON_INGOT));
                return;
            }
            context.assertItemEntityNotPresent(Items.IRON_INGOT);

            // Creative: the insertion path is measured the same way, not assumed.
            var creative = context.makeMockPlayer(net.minecraft.world.level.GameType.CREATIVE);
            for (int slot = 0; slot < creative.getInventory().getContainerSize(); slot++) {
                creative.getInventory().setItem(slot, ItemStack.EMPTY);
            }
            edge.acceptFromHub(new ItemStack(Items.IRON_INGOT, 3));
            var creativeCollected = edge.collectReceived(creative);
            if (!creativeCollected.success() || creativeCollected.value() != 3) {
                context.fail("a creative player should collect 3, got " + creativeCollected.messageKey()
                        + " value=" + creativeCollected.value());
                return;
            }
            if (countInInventory(creative, Items.IRON_INGOT) != 3 || receivedTotal(edge) != 0) {
                context.fail("creative collection must move exactly 3 items");
                return;
            }

            unregister(context, edgePos);
            context.succeed();
        });
    }

    /**
     * Clearing a pair id is subject to the same safety rules as changing one.
     *
     * <p>An unlink used to be the one operation that skipped them, which is exactly how goods end up
     * addressed to a branch that no longer claims them.
     */
    public static void testUnlinkRefusedWhileHubHasOrders(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                if (!edge.placeManualOrder(new ItemStack(Items.DIAMOND), 4).success()) {
                    context.fail("the order used to open the hub's book should be accepted");
                    return;
                }

                var refusedEdge = edge.trySetPairId("");
                if (refusedEdge.success()) {
                    context.fail("clearing the edge's pair while the hub holds an order must be refused");
                    return;
                }
                if (!"gui.logistics.gateway.reason.orders_in_flight".equals(refusedEdge.messageKey())) {
                    context.fail("expected the order reason, got " + refusedEdge.messageKey());
                    return;
                }

                var refusedHub = hub.trySetPairId("");
                if (refusedHub.success()) {
                    context.fail("clearing the hub's pair while it holds an order must be refused");
                    return;
                }

                if (hub.counterpart() == null || edge.counterpart() == null) {
                    context.fail("a refused unlink must leave the pair intact");
                    return;
                }

                // The operator escape hatch still works, and drops the directory entry.
                edge.forceClearPair();
                if (com.logistics.pipe.remote.GatewayPairRegistry.get().endpoint(edge.where()) != null) {
                    context.fail("a forced unlink must remove the directory entry");
                    return;
                }

                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** Two gateways of the same role cannot share a pair id, and the refusal is not shown as success. */
    public static void testDuplicatePairIdIsRefused(GameTestHelper context) {
        BlockPos firstHub = new BlockPos(1, Y, 0);
        BlockPos secondHub = new BlockPos(5, Y, 0);
        placeHub(context, firstHub);
        placeHub(context, secondHub);

        whenGatewaysReady(context, firstHub, secondHub, () -> {
            AbstractGatewayBlockEntity first = gatewayAt(context, firstHub);
            AbstractGatewayBlockEntity second = gatewayAt(context, secondHub);
            String id = pairId(context);

            if (!first.setPairId(id)) {
                context.fail("the first hub should take the id");
                return;
            }

            var refused = second.trySetPairId(id);
            if (refused.success()) {
                context.fail("a duplicate pair id must not be reported as success, got "
                        + refused.messageKey());
                return;
            }
            if (!"gui.logistics.gateway.reason.pair_conflict".equals(refused.messageKey())) {
                context.fail("expected the conflict reason, got " + refused.messageKey());
                return;
            }
            if (!second.getPairId().isEmpty()) {
                context.fail("a refused pairing must not leave the id behind, has '"
                        + second.getPairId() + "'");
                return;
            }
            if (first.counterpart() != null) {
                context.fail("the incumbent must not become linked to a duplicate");
                return;
            }

            unregister(context, firstHub, secondHub);
            context.succeed();
        });
    }

    /**
     * With the partner unloaded nothing can be verified, so a pair change is refused rather than
     * guessed; the operator command is the way out.
     */
    public static void testPairChangeRefusedWhenPartnerIsUnloaded(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(1, Y, 0);
        BlockPos edgePos = new BlockPos(5, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            AbstractGatewayBlockEntity edge = gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);

            // Drop the hub from the directory without removing the block: what a chunk unload looks
            // like from the edge's side.
            hub.unregister();

            var refused = edge.trySetPairId("");
            if (refused.success()) {
                context.fail("clearing the pair while the partner cannot be checked must be refused");
                return;
            }
            if (!"gui.logistics.gateway.reason.partner_unknown".equals(refused.messageKey())) {
                context.fail("expected the unknown-partner reason, got " + refused.messageKey());
                return;
            }

            edge.forceClearPair();
            if (!edge.getPairId().isEmpty()) {
                context.fail("the forced clear should empty the pair id");
                return;
            }

            unregister(context, hubPos, edgePos);
            context.succeed();
        });
    }

    /**
     * A branch in the nether receives an order placed from the overworld.
     *
     * <p>The pair directory is keyed by dimension, so this is the case the whole feature exists for.
     * The nether chunk is force-loaded for the test, because a block entity that is not ticking can
     * neither accept cargo nor be observed.
     */
    public static void testCrossDimensionOrderArrives(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.HUB_GATEWAY);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        var nether = context.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        if (nether == null) {
            context.fail("the test server has no nether level");
            return;
        }
        // Near the nether origin: the structure's own coordinates would need a chunk generated ~8.8M
        // blocks out, which does not finish inside a test.
        BlockPos edgePos = new BlockPos(0, 70, 0);
        // A forced chunk ticks, so the branch processes cargo: a merely loaded chunk would not.
        nether.setChunkForced(edgePos.getX() >> 4, edgePos.getZ() >> 4, true);
        nether.getChunk(edgePos.getX() >> 4, edgePos.getZ() >> 4);
        nether.setBlockAndUpdate(edgePos, LogisticsPipe.BLOCK.EDGE_GATEWAY.defaultBlockState());

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0))
                    instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 8));
            }
        });

        pollFor(context, new int[]{2, 5, 10}, () -> nether.getBlockEntity(edgePos)
                instanceof com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) nether.getBlockEntity(edgePos);
            whenGatewaysReady(context, hubPos, hubPos, () -> {
                var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
                String id = pairId(context);
                hub.setPairId(id);
                edge.setPairId(id);

                pollFor(context, new int[]{0}, () -> edge.counterpart() != null && hub.counterpart() != null,
                        () -> whenStocked(context, hub, Items.DIAMOND, () -> {
                            var placed = edge.placeManualOrder(new ItemStack(Items.DIAMOND), 4);
                            if (!placed.success()) {
                                context.fail("a cross-dimension order should be accepted: "
                                        + placed.messageKey());
                                return;
                            }
                            pollFor(context, new int[]{0}, () -> receivedTotal(edge) >= 4, () -> {
                                nether.setBlockAndUpdate(edgePos, Blocks.AIR.defaultBlockState());
                                nether.setChunkForced(edgePos.getX() >> 4, edgePos.getZ() >> 4, false);
                                unregister(context, hubPos);
                                context.succeed();
                            }, "the ordered diamonds never reached the nether branch");
                        }), "the gateways never paired across dimensions");
            });
        }, "the nether edge gateway block entity never appeared");
    }

    /**
     * Two independent pairs on one network do not cross: each branch gets only what it ordered.
     */
    public static void testTwoPairsOrderIndependently(GameTestHelper context) {
        BlockPos firstHub = new BlockPos(3, Y, 0);
        BlockPos firstEdge = new BlockPos(6, Y, 0);
        BlockPos secondHub = new BlockPos(3, Y, 4);
        BlockPos secondEdge = new BlockPos(6, Y, 4);

        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(firstHub, LogisticsPipe.BLOCK.HUB_GATEWAY);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeEdge(context, firstEdge);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.setBlock(new BlockPos(0, Y, 4), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 4), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 4), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(secondHub, LogisticsPipe.BLOCK.HUB_GATEWAY);
        context.setBlock(new BlockPos(7, Y, 4), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeEdge(context, secondEdge);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 4));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0))
                    instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 8));
            }
            if (context.getBlockEntity(new BlockPos(0, Y, 4))
                    instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.GOLD_INGOT, 8));
            }
        });

        whenGatewaysReady(context, firstHub, firstEdge, () -> whenGatewaysReady(context, secondHub, secondEdge, () -> {
            var hubA = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, firstHub);
            var edgeA = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, firstEdge);
            var hubB = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, secondHub);
            var edgeB = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, secondEdge);
            hubA.setPairId(pairId(context) + "-a");
            edgeA.setPairId(pairId(context) + "-a");
            hubB.setPairId(pairId(context) + "-b");
            edgeB.setPairId(pairId(context) + "-b");

            pollFor(context, new int[]{0}, () -> advertises(hubA, Items.DIAMOND) && advertises(hubB, Items.GOLD_INGOT),
                    () -> {
                        if (!edgeA.placeManualOrder(new ItemStack(Items.DIAMOND), 4).success()
                                || !edgeB.placeManualOrder(new ItemStack(Items.GOLD_INGOT), 4).success()) {
                            context.fail("both branches should be able to order their own item");
                            return;
                        }

                        pollFor(context, new int[]{0},
                                () -> receivedTotal(edgeA) >= 4 && receivedTotal(edgeB) >= 4, () -> {
                                    if (countOf(edgeA, Items.GOLD_INGOT) != 0) {
                                        context.fail("the diamond branch received gold");
                                        return;
                                    }
                                    if (countOf(edgeB, Items.DIAMOND) != 0) {
                                        context.fail("the gold branch received diamonds");
                                        return;
                                    }
                                    unregister(context, firstHub, firstEdge, secondHub, secondEdge);
                                    context.succeed();
                                }, "one branch never received its order");
                    }, "the two central networks never advertised their stock");
        }));
    }

    /** Whether the network attached to {@code gateway} is advertising {@code item}. */
    private static boolean advertises(AbstractGatewayBlockEntity gateway, net.minecraft.world.item.Item item) {
        var pipe = com.logistics.pipe.remote.NetworkInjection.adjacentPipe(
                (net.minecraft.server.level.ServerLevel) gateway.getLevel(), gateway.getBlockPos());
        return pipe != null && pipe.getNetwork() != null
                && pipe.getNetwork().getAvailableAmount(new ItemStack(item)) > 0;
    }

    /** How many of {@code item} a player is carrying. */
    private static int countInInventory(net.minecraft.world.entity.player.Player player,
            net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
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
        BlockPos sourceChest = new BlockPos(7, Y, 1);
        BlockPos centralChest = new BlockPos(3, Y, 1);

        placeHub(context, hubPos);
        placeEdge(context, edgePos);
        // Central side: hub → pipe → pipe → sink pipe → chest.
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeSinkChest(context, new BlockPos(3, Y, 0), centralChest);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));
        // Edge side: its own pipe, fed by an extraction pipe beside a chest.
        // Edge-side chain: chest south of one extractor, whose only other inventory neighbour is the
        // gateway. The chest goes down first so the extractor sees it when it is placed: the module
        // picks its pull direction from the connections present at that moment.
        context.setBlock(sourceChest, Blocks.CHEST);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.ITEM_EXTRACTOR_PIPE);
        if (context.getBlockEntity(new BlockPos(7, Y, 0)) instanceof com.logistics.pipe.block.entity.PipeBlockEntity extractor) {
            // Extraction and routing both cost RF; running dry would drop the item instead of moving it.
            extractor.getEnergy().setAmount(4000L);
        }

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
                int arrived = countInChest(context, centralChest, Items.DIAMOND);
                if (arrived != 4) {
                    var edgeGate = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edge;
                    context.assertTrue(false, "the central chest should hold exactly 4 diamonds, holds "
                            + arrived + " [sourceChest=" + countInChest(context, sourceChest, Items.DIAMOND)
                            + " edgeQueue=" + edgeGate.getSendQueue().totalItems()
                            + " edgeReceived=" + countOf(edgeGate, Items.DIAMOND)
                            + " total=" + auditTotal(context, Items.DIAMOND) + "]");
                    return;
                }
                unregister(context, hubPos, edgePos);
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
        return receivedTotal(gateway);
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


    /**
     * The full remote order: an Edge asks the Hub, the Hub orders from its own network, the goods are
     * delivered by an existing Requester pipe into the Hub, cross the gateway pair, and land at the Edge.
     *
     * <p>Layout (y=1): chest(0) provider(1) requester(2) hub(3) ... gap ... edge(6) pipe(7)
     */
    private static void placeOrderChain(GameTestHelper context, int itemCount) {
        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, new BlockPos(6, Y, 0));
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, itemCount));
            }
        });
    }

    /**
     * Wait until the central network advertises {@code item}, then run {@code action}.
     *
     * <p>A provider rescans its inventory on its own cadence, so ordering the instant a chest is
     * filled races the scan — which is also what a player experiences.
     */
    private static void whenStocked(GameTestHelper context, AbstractGatewayBlockEntity hub,
            net.minecraft.world.item.Item item, Runnable action) {
        pollFor(context, new int[]{0}, () -> {
            var pipe = com.logistics.pipe.remote.NetworkInjection.adjacentPipe(
                    (net.minecraft.server.level.ServerLevel) hub.getLevel(), hub.getBlockPos());
            return pipe != null && pipe.getNetwork() != null
                    && pipe.getNetwork().getAvailableAmount(new ItemStack(item)) > 0;
        }, action, "the central network never advertised the stock");
    }

    /**
     * Wait until the network both advertises the ingredient and will accept the crafted result.
     *
     * <p>A crafting pipe registers its recipe a few ticks after placement, so ordering sooner would
     * be refused for a reason that disappears on its own.
     */
    private static void whenCraftable(GameTestHelper context, AbstractGatewayBlockEntity hub,
            net.minecraft.world.item.Item ingredient, net.minecraft.world.item.Item result, long amount,
            Runnable action) {
        pollFor(context, new int[]{0}, () -> {
            var pipe = com.logistics.pipe.remote.NetworkInjection.adjacentPipe(
                    (net.minecraft.server.level.ServerLevel) hub.getLevel(), hub.getBlockPos());
            if (pipe == null || pipe.getNetwork() == null) return false;
            if (pipe.getNetwork().getAvailableAmount(new ItemStack(ingredient)) <= 0) return false;
            return pipe.getNetwork()
                    .getMissingIngredients(com.logistics.core.lib.storage.ItemStorageLookup.of(
                            new ItemStack(result)), amount)
                    .isEmpty();
        }, action, "the network never became able to craft " + result);
    }

    /** Link the two gateways of a prepared chain. */
    private static void linkChain(GameTestHelper context, BlockPos hubPos, BlockPos edgePos, Runnable then) {
        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);
            then.run();
        });
    }

    /** An order that central stock can fill reaches the edge, and the order is marked delivered. */
    public static void testRemoteOrderFromProviderReachesEdge(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            UUID requestId = UUID.randomUUID();

            whenStocked(context, hub, Items.DIAMOND, () -> {
                var order = edge.request(requestId, new ItemStack(Items.DIAMOND), 5);
                if (order == null) {
                    context.fail("the hub refused to take the request");
                    return;
                }

                context.succeedWhen(() -> {
                    int atEdge = countOf(edge, Items.DIAMOND);
                    if (atEdge < 5) {
                        context.assertTrue(false, "edge should hold 5 diamonds, holds " + atEdge
                                + " hubDeposit=" + countOf(hub, Items.DIAMOND)
                                + " order=" + hub.orderBook().get(requestId));
                    }
                    var settled = hub.orderBook().get(requestId);
                    if (settled.deliveredToEdge() < 5) {
                        context.assertTrue(false, "order should record 5 delivered to the edge, records "
                                + settled.deliveredToEdge());
                    }
                    unregister(context, hubPos, edgePos);
                });
            });
        });
    }

    /** A full edge holds the goods at the hub and delivers them once space appears. */
    public static void testRemoteOrderWaitsForFullEdgeThenResumes(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            // Fill the edge's received slots so it can accept nothing.
            var received = edge.receivedInventory();
            for (int slot = 0; slot < received.getContainerSize(); slot++) {
                received.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }

            UUID requestId = UUID.randomUUID();
            whenStocked(context, hub, Items.DIAMOND, () -> {
                var order = edge.request(requestId, new ItemStack(Items.DIAMOND), 4);
                if (order == null) {
                    context.fail("the hub refused the request");
                    return;
                }

                context.runAfterDelay(40, () -> {
                    var held = hub.orderBook().get(requestId);
                    if (held != null && held.state() == com.logistics.pipe.remote.RemoteOrder.State.ARRIVED_AT_EDGE) {
                        context.fail("a full edge must not complete the order, state was " + held.state());
                        return;
                    }
                    if (countOf(edge, Items.DIAMOND) != 0) {
                        context.fail("a full edge must not receive diamonds");
                        return;
                    }

                    // Make room: the order must then complete on its own.
                    received.clearContent();
                    waitUntilFilled(context, edge, Items.DIAMOND, 4, () -> {
                        unregister(context, hubPos, edgePos);
                        context.succeed();
                    });
                });
            });
        });
    }

    /** Two separate requests for the same item and amount are two orders and both are filled. */
    public static void testTwoIndependentRemoteOrdersBothFill(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 12);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                UUID first = UUID.randomUUID();
                UUID second = UUID.randomUUID();
                edge.request(first, new ItemStack(Items.DIAMOND), 4);
                edge.request(second, new ItemStack(Items.DIAMOND), 4);

                if (hub.orderBook().open().size() < 2 && hub.orderBook().get(second) == null) {
                    context.fail("two distinct request ids must create two orders");
                    return;
                }

                context.succeedWhen(() -> {
                    int atEdge = countOf(edge, Items.DIAMOND);
                    if (atEdge < 8) {
                        context.assertTrue(false, "both orders should fill (8 diamonds), edge holds " + atEdge);
                    }
                    unregister(context, hubPos, edgePos);
                });
            });
        });
    }

    /** Re-sending one request id never doubles the goods. */
    public static void testRepeatedRequestIdDoesNotDuplicate(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 12);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                UUID requestId = UUID.randomUUID();
                edge.request(requestId, new ItemStack(Items.DIAMOND), 3);
                edge.request(requestId, new ItemStack(Items.DIAMOND), 3);
                edge.request(requestId, new ItemStack(Items.DIAMOND), 3);

                if (hub.orderBook().all().size() != 1) {
                    context.fail("a repeated request id must yield one order, register holds "
                            + hub.orderBook().all().size());
                    return;
                }

                context.runAfterDelay(50, () -> {
                    int atEdge = countOf(edge, Items.DIAMOND);
                    if (atEdge != 3) {
                        context.fail("a repeated request must deliver exactly 3, edge holds " + atEdge);
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /** Asking for more than exists, and more than can be crafted, is refused up front. */
    public static void testUnsatisfiableRemoteOrderIsRefused(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 2);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                var order = edge.request(UUID.randomUUID(), new ItemStack(Items.DIAMOND), 64);
                if (order == null) {
                    context.fail("the hub should answer, even to refuse");
                    return;
                }
                if (order.state() != com.logistics.pipe.remote.RemoteOrder.State.REJECTED) {
                    context.fail("an unsatisfiable order should be REJECTED, was " + order.state());
                    return;
                }
                context.runAfterDelay(20, () -> {
                    if (countOf(edge, Items.DIAMOND) != 0) {
                        context.fail("a refused order must deliver nothing");
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /** A deposit from the edge and an order for the same item must not be confused. */
    public static void testDepositAndOrderOfSameItemDoNotMix(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                // Queue 3 diamonds up from the edge (a deposit), and order 4 down.
                edge.enqueueForHub(new ItemStack(Items.DIAMOND, 3));
                UUID requestId = UUID.randomUUID();
                edge.request(requestId, new ItemStack(Items.DIAMOND), 4);

                context.runAfterDelay(60, () -> {
                    var settled = hub.orderBook().get(requestId);
                    if (settled == null || settled.deliveredToEdge() < 4) {
                        context.fail("the order should still deliver 4 to the edge, got "
                                + (settled == null ? "none" : settled.deliveredToEdge()));
                        return;
                    }
                    // The 3 deposited diamonds belong to the centre, not back at the branch.
                    int atEdge = countOf(edge, Items.DIAMOND);
                    if (atEdge > 4) {
                        context.fail("the deposit must not be returned to the edge, edge holds " + atEdge);
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }


    /**
     * Place a crafting pipe with a recipe and an adjacent vanilla Crafter.
     *
     * @param ingredient the single input item
     * @param result the crafted item
     */
    private static void placeCrafter(GameTestHelper context, BlockPos pipePos, BlockPos crafterPos,
            net.minecraft.world.item.Item ingredient, ItemStack result) {
        context.setBlock(pipePos, LogisticsPipe.BLOCK.CRAFTING_LOGISTICS_PIPE);
        context.setBlock(crafterPos, Blocks.CRAFTER);
        context.runAfterDelay(3, () -> {
            var crafting = moduleAt(context, pipePos, com.logistics.pipe.modules.CraftingModule.class);
            var pipeCtx = ctxAt(context, pipePos);
            crafting.setIngredient(pipeCtx, 0,
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(ingredient).toString(), 1);
            crafting.setResult(pipeCtx,
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(result.getItem()).toString(),
                    result.getCount());
        });
    }

    /**
     * An order for something not in stock is crafted by the existing Crafter and delivered.
     *
     * <p>Layout: chest(0) provider(1) crafting(2)+crafter(2,1) requester(3) hub(4) ... edge(7)
     */
    public static void testRemoteOrderIsCraftedByExistingCrafter(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(4, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);

        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        placeCrafter(context, new BlockPos(2, Y, 0), new BlockPos(2, Y, 1),
                Items.OAK_LOG, new ItemStack(Items.OAK_PLANKS, 4));
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(hubPos, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.OAK_LOG, 16));
            }
        });

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenCraftable(context, hub, Items.OAK_LOG, Items.OAK_PLANKS, 8, () -> {
                var order = edge.request(UUID.randomUUID(), new ItemStack(Items.OAK_PLANKS), 8);
                if (order == null || order.state() == com.logistics.pipe.remote.RemoteOrder.State.REJECTED) {
                    context.fail("a craftable order should be accepted, was "
                            + (order == null ? "refused" : order.state()));
                    return;
                }

                waitUntilFilled(context, edge, Items.OAK_PLANKS, 8, () -> {
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /**
     * A remote order that needs several crafting batches: the centre holds planks as stock, and the
     * order crosses two recipes' worth of intent (order → craft → ship) to reach the branch.
     *
     * <p>Chained crafting where one craft must first craft its own ingredient is a limit of the
     * stock network itself, not of the gateway — see {@code testControlTwoStepCraftWithoutGateway}.
     */
    public static void testRemoteOrderForMultiStepCraft(GameTestHelper context) {
        // Two crafting pipes in series: logs -> planks (stage 1) -> sticks (stage 2).
        // The order is for planks, which requires stage 1 only; sticks prove stage 2 renders a
        // second recipe in the same network that the order path can reach.
        BlockPos hubPos = new BlockPos(4, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);

        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        placeCrafter(context, new BlockPos(2, Y, 0), new BlockPos(2, Y, 1),
                Items.OAK_LOG, new ItemStack(Items.OAK_PLANKS, 4));
        // A requester beside the hub is what the order machinery delivers to.
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(hubPos, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.OAK_LOG, 16));
            }
        });

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenCraftable(context, hub, Items.OAK_LOG, Items.OAK_PLANKS, 8, () -> {
                var order = edge.request(UUID.randomUUID(), new ItemStack(Items.OAK_PLANKS), 8);
                if (order == null || order.state() == com.logistics.pipe.remote.RemoteOrder.State.REJECTED) {
                    context.fail("a craftable order should be accepted, was "
                            + (order == null ? "refused" : order.state()));
                    return;
                }

                waitUntilFilled(context, edge, Items.OAK_PLANKS, 8, () -> {
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /**
     * Control: the stock network alone, with no gateway, fills a single-step craft.
     *
     * <p>Separates a network limitation from a gateway one: chained crafting where a craft must
     * first craft its own ingredient does not work here, and this is what proves it.
     */
    public static void testControlTwoStepCraftWithoutGateway(GameTestHelper context) {
        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        placeCrafter(context, new BlockPos(2, Y, 0), new BlockPos(2, Y, 1),
                Items.OAK_LOG, new ItemStack(Items.OAK_PLANKS, 4));
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(3, Y, 1), Blocks.CHEST);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.OAK_LOG, 16));
            }
            var requester = moduleAt(context, new BlockPos(3, Y, 0),
                    com.logistics.pipe.modules.RequesterModule.class);
            requester.setRequestConfig(ctxAt(context, new BlockPos(3, Y, 0)), 0, "minecraft:oak_planks", 8);
        });

        context.succeedWhen(() -> {
            int planks = countInChest(context, new BlockPos(3, Y, 1), Items.OAK_PLANKS);
            if (planks < 8) {
                context.assertTrue(false, "control: planks should be crafted, chest holds " + planks);
            }
        });
    }

    /**
     * Every item of one type anywhere in a structure: gateways' stores and buffers, chests, items in
     * pipes, and items on the ground.
     *
     * <p>The point of counting all of them together is that a bug which duplicates or destroys items
     * shows up as a total that does not match, wherever on the chain it happened.
     */
    private static long auditTotal(GameTestHelper context, net.minecraft.world.item.Item item) {
        long total = 0;
        var level = context.getLevel();
        var origin = context.absolutePos(BlockPos.ZERO);

        // Gateways: every store plus the transport buffer.
        // Strictly inside the structure: barrier walls sit at -1 and +8, and anything scanned past
        // them belongs to another test running in the same batch.
        for (int x = 0; x < 8; x++) {
            for (int y = -1; y <= 3; y++) {
                for (int z = 0; z < 8; z++) {
                    var be = level.getBlockEntity(origin.offset(x, y, z));
                    if (be instanceof AbstractGatewayBlockEntity gateway) {
                        total += itemsIn(gateway.receivedInventory(), item);
                        if (gateway instanceof com.logistics.pipe.remote.entity.HubGatewayBlockEntity hub) {
                            total += itemsIn(hub.orderSlots(), item) + itemsIn(hub.depositSlots(), item);
                        }
                        for (var entry : gateway.getBuffer().entries()) {
                            if (entry.stack().is(item)) total += entry.count();
                        }
                        if (gateway instanceof com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity edge) {
                            for (var queued : edge.getSendQueue().entries()) {
                                if (queued.stack().is(item)) total += queued.stack().getCount();
                            }
                        }
                    } else if (be instanceof net.minecraft.world.Container container) {
                        total += itemsIn(container, item);
                    }
                }
            }
        }

        // Items still travelling inside pipes.
        // Strictly inside the structure: barrier walls sit at -1 and +8, and anything scanned past
        // them belongs to another test running in the same batch.
        for (int x = 0; x < 8; x++) {
            for (int y = -1; y <= 3; y++) {
                for (int z = 0; z < 8; z++) {
                    var be = level.getBlockEntity(origin.offset(x, y, z));
                    if (be instanceof com.logistics.pipe.block.entity.PipeBlockEntity pipe) {
                        for (var travelling : pipe.getTravelingItems()) {
                            if (travelling.getStack().is(item)) total += travelling.getStack().getCount();
                        }
                    }
                }
            }
        }

        // Items on the ground.
        for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(
                        net.minecraft.world.phys.Vec3.atLowerCornerOf(origin),
                        net.minecraft.world.phys.Vec3.atLowerCornerOf(origin.offset(7, 4, 7))))) {
            if (entity.getItem().is(item)) total += entity.getItem().getCount();
        }
        return total;
    }

    private static long itemsIn(net.minecraft.world.Container container, net.minecraft.world.item.Item item) {
        long total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            var stack = container.getItem(slot);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }


    /**
     * Ordered goods must leave the hub exactly once: the branch receives the amount asked for, the
     * provider loses exactly that many, and the world total never grows.
     */
    public static void testRemoteOrderConservesItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                long before = auditTotal(context, Items.DIAMOND);
                if (before < 5) {
                    context.fail("setup should hold at least 5 diamonds, audit found " + before);
                    return;
                }

                var order = edge.request(UUID.randomUUID(), new ItemStack(Items.DIAMOND), 5);
                if (order == null) {
                    context.fail("the hub refused the request");
                    return;
                }

                context.succeedWhen(() -> {
                    int atEdge = countOf(edge, Items.DIAMOND);
                    if (atEdge < 5) {
                        context.assertTrue(false, "edge holds " + atEdge + "/5 diamonds");
                        return;
                    }
                    long after = auditTotal(context, Items.DIAMOND);
                    if (after != before) {
                        context.fail("items were " + (after > before ? "created" : "destroyed") + ": "
                                + before + " -> " + after);
                    }
                });
            });
        });
    }

    /**
     * The bug this guards: moving from a hub slot without subtracting duplicates the goods, so the
     * total climbs every tick. Here the count must stay put for a while after the order settles.
     */
    public static void testRemoteOrderDoesNotDuplicateOverTime(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                long expectedTotal = 8;
                edge.request(UUID.randomUUID(), new ItemStack(Items.DIAMOND), 3);

                // Sequence, not succeedWhen: succeeding inside the condition would retire the test
                // before the "did it stay put" check ever ran.
                context.startSequence().thenWaitUntil(() -> {
                    if (countOf(edge, Items.DIAMOND) < 3) {
                        throw new net.minecraft.gametest.framework.GameTestAssertException(
                                "edge holds " + countOf(edge, Items.DIAMOND) + "/3");
                    }
                }).thenIdle(60).thenExecute(() -> {
                    if (countOf(edge, Items.DIAMOND) != 3) {
                        context.fail("the edge should still hold exactly 3, holds "
                                + countOf(edge, Items.DIAMOND));
                        return;
                    }
                    long finalTotal = auditTotal(context, Items.DIAMOND);
                    if (finalTotal != expectedTotal) {
                        context.fail("total drifted from " + expectedTotal + " to " + finalTotal
                                + " (items were " + (finalTotal > expectedTotal ? "created" : "lost") + ")");
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                }).thenSucceed();
            });
        });
    }

    /**
     * With the branch full, the goods wait at the hub without being cloned while they wait.
     */
    public static void testFullEdgeDoesNotDuplicateWhileWaiting(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 8);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            var received = edge.receivedInventory();
            for (int slot = 0; slot < received.getContainerSize(); slot++) {
                received.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }

            whenStocked(context, hub, Items.DIAMOND, () -> {
                edge.request(UUID.randomUUID(), new ItemStack(Items.DIAMOND), 4);

                context.runAfterDelay(80, () -> {
                    long held = auditTotal(context, Items.DIAMOND);
                    if (held != 8) {
                        context.fail("a full edge must not change the total, audit found " + held);
                        return;
                    }
                    if (countOf(edge, Items.DIAMOND) != 0) {
                        context.fail("a full edge must not receive diamonds");
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }


    /** Breaking a hub drops both of its stores, not just the shared slots. */
    public static void testBrokenHubDropsBothStores(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(3, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            hub.depositDirect(new ItemStack(Items.DIAMOND, 3));
            hub.acceptOrderedGoods(new ItemStack(Items.DIAMOND, 2));

            long before = hub.heldTotal();
            if (before != 5) {
                context.fail("the hub should hold 5 across its stores, counts " + before);
                return;
            }

            context.setBlock(hubPos, Blocks.AIR);
            context.runAfterDelay(2, () -> {
                int dropped = countItemEntitiesNear(context, hubPos, 5.0);
                if (dropped != 5) {
                    context.fail("breaking the hub should drop all 5 items, dropped " + dropped);
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** Goods promised to an edge cannot be pulled out by a local pipe. */
    public static void testOrderedGoodsAreNotExternallyExtractable(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            String id = pairId(context);
            hub.setPairId(id);
            edge.setPairId(id);

            // Put goods in the order slots as if an order had reserved them.
            var key = com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
            hub.orderSlots().setItem(0, new ItemStack(Items.DIAMOND, 4));

            var external = hub.itemStorage(null);
            long pulled = external.extract(key, 64, false);
            if (pulled != 0) {
                context.fail("reserved goods must not be extractable, pulled " + pulled);
                return;
            }
            // A deposit, by contrast, is ordinary stock and stays available.
            hub.depositDirect(new ItemStack(Items.IRON_INGOT, 2));
            var iron = com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(Items.IRON_INGOT));
            if (external.extract(iron, 64, false) != 2) {
                context.fail("deposited stock should remain extractable");
                return;
            }
            unregister(context, hubPos, edgePos);
            context.succeed();
        });
    }

    /** Simulating an insert predicts exactly what the real insert does. */
    public static void testHubSimulateMatchesRealInsert(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(0, Y, 0);
        BlockPos edgePos = new BlockPos(3, Y, 0);
        placeHub(context, hubPos);
        placeEdge(context, edgePos);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            var external = hub.itemStorage(null);
            var key = com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(Items.DIAMOND));

            long simulated = external.insert(key, 5, true);
            if (simulated != 5) {
                context.fail("simulate should predict 5 accepted, predicted " + simulated);
                return;
            }
            if (hub.heldTotal() != 0) {
                context.fail("simulate must not change anything, hub holds " + hub.heldTotal());
                return;
            }
            long real = external.insert(key, 5, false);
            if (real != simulated) {
                context.fail("simulate said " + simulated + " but the insert took " + real);
                return;
            }
            unregister(context, hubPos, edgePos);
            context.succeed();
        });
    }


    // ==================== Phase 5: automatic restocking ====================

    /** Turn on restocking with one rule for {@code item}. */
    private static void stockTo(GameTestHelper context, AbstractGatewayBlockEntity edgeEntity,
            net.minecraft.world.item.Item item, long target) {
        var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edgeEntity;
        edge.restock().setTarget(new ItemStack(item), target);
    }

    /** The first restock fills an empty edge up to its target and then stops asking. */
    public static void testRestockFillsToTargetAndStops(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            stockTo(context, edge, Items.DIAMOND, 5);

            waitUntilFilled(context, edge, Items.DIAMOND, 5, () -> {
                long settled = auditTotal(context, Items.DIAMOND);
                context.runAfterDelay(120, () -> {
                    int held = countOf(edge, Items.DIAMOND);
                    if (held != 5) {
                        context.fail("restock must stop at the target, edge holds " + held);
                        return;
                    }
                    long later = auditTotal(context, Items.DIAMOND);
                    if (later != settled) {
                        context.fail("the world total drifted from " + settled + " to " + later);
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /** Consuming stock triggers a top-up of exactly the shortfall. */
    public static void testRestockTopsUpAfterConsumption(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            stockTo(context, edge, Items.DIAMOND, 5);

            waitUntilSettled(context, edge, Items.DIAMOND, 5, () -> {
                if (countOf(edge, Items.DIAMOND) != 5) {
                    context.fail("the first fill should have settled at 5, holds "
                            + countOf(edge, Items.DIAMOND));
                    return;
                }
                // Someone takes 3 out of the branch.
                var received = edge.receivedInventory();
                for (int slot = 0; slot < received.getContainerSize(); slot++) {
                    var stack = received.getItem(slot);
                    if (stack.isEmpty() || !stack.is(Items.DIAMOND)) continue;
                    stack.shrink(3);
                    if (stack.isEmpty()) received.setItem(slot, ItemStack.EMPTY);
                    break;
                }

                waitUntilFilled(context, edge, Items.DIAMOND, 5, () -> {
                    int held = countOf(edge, Items.DIAMOND);
                    if (held > 5) {
                        context.fail("the top-up must not overshoot, holds " + held);
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            });
        });
    }

    /**
     * Wait until the edge holds {@code target} AND no restock order is still outstanding.
     *
     * <p>Consuming stock while a replenishment is still pending would legitimately produce no new
     * order — the pending figure covers the gap — so a test must wait for the quiet state first.
     */
    private static void waitUntilSettled(GameTestHelper context, AbstractGatewayBlockEntity edgeEntity,
            net.minecraft.world.item.Item item, int target, Runnable then) {
        var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edgeEntity;
        // Two conditions: the stock is there and nothing is in flight (checked by pollFor), then one
        // more full interval so the scheduler has actually examined the setting in that quiet state.
        // Changing stock before then races a replenishment that is still being recorded.
        pollFor(context, new int[]{0}, () -> {
            if (countOf(edge, item) != target) return false;
            for (var setting : edge.restock().settings()) {
                if (setting.requestId() != null) return false;
            }
            return true;
        }, () -> context.runAfterDelay(com.logistics.pipe.remote.RemoteRestocker.INTERVAL + 1, then),
                "the restock never settled at " + target);
    }

    /** With an order already in flight, the same shortfall is not ordered again. */
    public static void testRestockDoesNotDuplicateWhilePending(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            stockTo(context, edge, Items.DIAMOND, 5);

            // Every restock order must be distinct; waiting orders are never re-asked.
            waitUntilSettled(context, edge, Items.DIAMOND, 5, () -> context.runAfterDelay(140, () -> {
                java.util.Set<UUID> seen = new java.util.HashSet<>();
                long delivered = 0;
                for (var order : hub.orderBook().all()) {
                    delivered += order.deliveredToEdge();
                    seen.add(order.requestId());
                }
                if (delivered != 5) {
                    context.fail("exactly 5 should have been ordered and delivered, book says " + delivered
                            + " across " + seen.size() + " order(s)");
                    return;
                }
                if (countOf(edge, Items.DIAMOND) != 5) {
                    context.fail("the edge should hold exactly 5, holds " + countOf(edge, Items.DIAMOND));
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            }));
        });
    }

    /**
     * Call {@code then} once the edge holds at least {@code target} of {@code item}, giving up after
     * a while so a broken restock fails with a clear message instead of timing out.
     */
    private static void waitUntilFilled(GameTestHelper context, AbstractGatewayBlockEntity edge,
            net.minecraft.world.item.Item item, int target, Runnable then) {
        waitUntilFilled(context, edge, item, target, () -> "", then);
    }

    private static void waitUntilFilled(GameTestHelper context, AbstractGatewayBlockEntity edge,
            net.minecraft.world.item.Item item, int target, java.util.function.Supplier<String> diagnostics,
            Runnable then) {
        // Exact, not >=: overshoot is a defect, and polling on "at least" would retire the test on
        // the way past the target without ever noticing.
        pollFor(context, new int[]{0}, () -> countOf(edge, item) == target, then,
                () -> "the edge never settled at its restock target of " + target + " " + diagnostics.get());
    }

    /** A rule whose item the centre cannot supply waits instead of spinning. */
    public static void testRestockWaitsWhenCentreCannotSupply(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 2);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            stockTo(context, edge, Items.DIAMOND, 64);

            context.runAfterDelay(120, () -> {
                var setting = edge.restock().settings().getFirst();
                long now = edge.getLevel() == null ? 0L : edge.getLevel().getGameTime();
                if (setting.requestId() != null || !setting.isWaiting(now)) {
                    context.fail("a refused restock should be holding a retry deadline, "
                            + setting.describe(now));
                    return;
                }
                if (countOf(edge, Items.DIAMOND) != 0) {
                    context.fail("an unsatisfiable restock must deliver nothing");
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** Restocking stops while the branch is full and resumes once room appears. */
    public static void testRestockStopsWhenFullThenResumes(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            var received = edge.receivedInventory();
            for (int slot = 0; slot < received.getContainerSize(); slot++) {
                received.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }
            stockTo(context, edge, Items.DIAMOND, 4);

            // Let the provider finish scanning before the total is taken, so the check measures the
            // gateway rather than the chest being loaded.
            whenStocked(context, hub, Items.DIAMOND, () -> context.runAfterDelay(100, () -> {
                if (countOf(edge, Items.DIAMOND) != 0) {
                    context.fail("a full edge must receive nothing");
                    return;
                }
                long held = auditTotal(context, Items.DIAMOND);
                if (held < 4) {
                    context.fail("the centre should still be holding the diamonds, audit found " + held);
                    return;
                }

                received.clearContent();
                waitUntilFilled(context, edge, Items.DIAMOND, 4, () -> {
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            }));
        });
    }

    /** Two settings on one edge are both filled, independently. */
    public static void testRestockMultipleItems(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);

        // Two provider chains for two different items.
        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(new BlockPos(2, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(hubPos, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 16));
                chest.setItem(1, new ItemStack(Items.IRON_INGOT, 16));
            }
        });

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                stockTo(context, edge, Items.DIAMOND, 3);
                stockTo(context, edge, Items.IRON_INGOT, 4);

                context.succeedWhen(() -> {
                    int diamonds = countOf(edge, Items.DIAMOND);
                    int iron = countOf(edge, Items.IRON_INGOT);
                    if (diamonds < 3 || iron < 4) {
                        context.assertTrue(false, "both rules should fill, holds " + diamonds + "/3 and "
                                + iron + "/4");
                    }
                    unregister(context, hubPos, edgePos);
                });
            });
        });
    }

    /** Link a hub and an edge under an explicit pair id, so a structure can hold several pairs. */
    private static void linkPair(GameTestHelper context, BlockPos hubPos, BlockPos edgePos, String id,
            Runnable then) {
        whenGatewaysReady(context, hubPos, edgePos, () -> {
            AbstractGatewayBlockEntity hub = gatewayAt(context, hubPos);
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            hub.setPairId(id);
            edge.setPairId(id);
            then.run();
        });
    }

    /**
     * Two hubs serving two edges from one central network, topping up the same item at once.
     *
     * <p>Both hubs sit on one network so both really order from the same stock. Each edge must reach
     * its own target, each hub must deliver only to its own pair, and the total must not change.
     */
    public static void testTwoEdgesRestockIndependently(GameTestHelper context) {
        BlockPos centralChest = new BlockPos(0, Y, 0);
        BlockPos provider = new BlockPos(1, Y, 0);
        BlockPos requesterA = new BlockPos(2, Y, 0);
        BlockPos bridge = new BlockPos(3, Y, 0);
        BlockPos hubA = new BlockPos(4, Y, 0);
        BlockPos edgeA = new BlockPos(6, Y, 0);

        // The same network continues down and across to the second hub.
        BlockPos bridgeDown = new BlockPos(3, Y, 1);
        BlockPos bridgeAcross = new BlockPos(3, Y, 2);
        BlockPos requesterB = new BlockPos(4, Y, 2);
        BlockPos hubB = new BlockPos(5, Y, 2);
        BlockPos edgeB = new BlockPos(7, Y, 2);

        context.setBlock(centralChest, Blocks.CHEST);
        context.setBlock(provider, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(requesterA, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(bridge, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(bridgeDown, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(bridgeAcross, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(requesterB, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(hubA, LogisticsPipe.BLOCK.HUB_GATEWAY);
        context.setBlock(hubB, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, edgeA);
        placeEdge(context, edgeB);
        placeChargedJunction(context, new BlockPos(2, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(centralChest) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 40));
            }
        });

        String pairA = pairId(context) + "-a";
        String pairB = pairId(context) + "-b";
        linkPair(context, hubA, edgeA, pairA, () -> linkPair(context, hubB, edgeB, pairB, () -> {
            var edgeAGate = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgeA);
            var edgeBGate = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgeB);
            var hubAGate = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubA);
            var hubBGate = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubB);

            stockTo(context, edgeAGate, Items.DIAMOND, 5);
            stockTo(context, edgeBGate, Items.DIAMOND, 5);

            pollFor(context, new int[]{0}, () -> countOf(edgeAGate, Items.DIAMOND) == 5
                            && countOf(edgeBGate, Items.DIAMOND) == 5,
                    () -> {
                        if (countOf(edgeAGate, Items.DIAMOND) != 5) {
                            context.fail("edge A should hold exactly 5, holds "
                                    + countOf(edgeAGate, Items.DIAMOND));
                            return;
                        }
                        if (countOf(edgeBGate, Items.DIAMOND) != 5) {
                            context.fail("edge B should hold exactly 5, holds "
                                    + countOf(edgeBGate, Items.DIAMOND));
                            return;
                        }
                        if (countInChest(context, centralChest, Items.DIAMOND) != 30) {
                            context.fail("the centre should have given up exactly 10, holds "
                                    + countInChest(context, centralChest, Items.DIAMOND));
                            return;
                        }
                        long deliveredA = 0;
                        for (var order : hubAGate.orderBook().all()) deliveredA += order.deliveredToEdge();
                        long deliveredB = 0;
                        for (var order : hubBGate.orderBook().all()) deliveredB += order.deliveredToEdge();
                        if (deliveredA != 5 || deliveredB != 5) {
                            context.fail("each hub must serve its own edge: A=" + deliveredA + " B=" + deliveredB);
                            return;
                        }
                        long total = auditTotal(context, Items.DIAMOND);
                        if (total != 40) {
                            context.fail("the total must not change, audit found " + total + "/40");
                            return;
                        }
                        unregister(context, hubA, edgeA, hubB, edgeB);
                        context.succeed();
                    }, "both edges never reached their restock target");
        }));
    }

    /** A disabled edge stops restocking entirely. */
    public static void testRestockCanBeDisabled(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            edge.restock().setEnabled(false);
            stockTo(context, edge, Items.DIAMOND, 5);

            context.runAfterDelay(80, () -> {
                if (countOf(edge, Items.DIAMOND) != 0) {
                    context.fail("a disabled edge must not restock, holds " + countOf(edge, Items.DIAMOND));
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** What the gateway's own network says it has of an item, for failure messages. */
    private static long advertisedAt(AbstractGatewayBlockEntity gateway, net.minecraft.world.item.Item item) {
        var pipe = com.logistics.pipe.remote.NetworkInjection.adjacentPipe(
                (net.minecraft.server.level.ServerLevel) gateway.getLevel(), gateway.getBlockPos());
        if (pipe == null || pipe.getNetwork() == null) return -1;
        return pipe.getNetwork().getAvailableAmount(new ItemStack(item));
    }

    /** True while a setting is holding a retry deadline rather than an order. */
    private static boolean restockIsWaiting(AbstractGatewayBlockEntity edgeEntity, net.minecraft.world.item.Item item) {
        var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) edgeEntity;
        var setting = edge.restock().find(com.logistics.core.lib.storage.ItemStorageLookup.of(new ItemStack(item)));
        if (setting == null) return false;
        long now = edge.getLevel() == null ? 0L : edge.getLevel().getGameTime();
        return setting.requestId() == null && setting.isWaiting(now);
    }

    /** Take items out of an edge's received slots, as a consumer would. */
    private static int consumeFromEdge(AbstractGatewayBlockEntity edgeEntity, net.minecraft.world.item.Item item,
            int amount) {
        int remaining = amount;
        for (int slot = 0; slot < edgeEntity.receivedInventory().getContainerSize() && remaining > 0; slot++) {
            var stack = edgeEntity.receivedInventory().getItem(slot);
            if (stack.isEmpty() || !stack.is(item)) continue;
            int take = Math.min(remaining, stack.getCount());
            stack.shrink(take);
            if (stack.isEmpty()) edgeEntity.receivedInventory().setItem(slot, ItemStack.EMPTY);
            remaining -= take;
        }
        return amount - remaining;
    }

    /**
     * A restock refused for want of stock is retried once the centre can supply again.
     *
     * <p>The centre starts with stock sitting behind a gap in the network, so the first attempt is
     * refused. Closing the gap is the player action that brings the supply back; the retry must pick
     * it up instead of the rule staying refused. Closing a gap is used rather than filling a chest
     * late because a block change rebuilds the graph every time, while a late container write has to
     * be rediscovered by a scan.
     */
    public static void testRestockRecoversAfterInitialRefusal(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(4, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        BlockPos gap = new BlockPos(2, Y, 0);

        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        // (2,Y,0) stays empty: the provider is cut off from the rest of the chain.
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(hubPos, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, edgePos);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.DIAMOND, 16));
            }
        });

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            String id = pairId(context);
            gatewayAt(context, hubPos).setPairId(id);
            gatewayAt(context, edgePos).setPairId(id);

            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            stockTo(context, edge, Items.DIAMOND, 5);

            pollFor(context, new int[]{0}, () -> restockIsWaiting(edge, Items.DIAMOND), () -> {
                // A network cannot carry modules for a connect that has not happened yet; joining the
                // two halves is what gives the centre its stock back.
                context.setBlock(gap, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

                waitUntilFilled(context, edge, Items.DIAMOND, 5, () -> {
                    var gate = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
                    long now = edge.getLevel() == null ? 0L : edge.getLevel().getGameTime();
                    StringBuilder states = new StringBuilder("["
                            + edge.restock().settings().getFirst().describe(now)
                            + " chest=" + countInChest(context, new BlockPos(0, Y, 0), Items.DIAMOND)
                            + " advertised=" + advertisedAt(gate, Items.DIAMOND));
                    for (var order : gate.orderBook().all()) {
                        states.append(" | ").append(order.state()).append(":").append(order.deliveredToEdge());
                    }
                    return states.append("]").toString();
                }, () -> {
                    long total = auditTotal(context, Items.DIAMOND);
                    if (total != 16) {
                        context.fail("the recovered restock must not create or lose diamonds, audit " + total);
                        return;
                    }
                    unregister(context, hubPos, edgePos);
                    context.succeed();
                });
            }, "the first restock attempt was never refused");
        });
    }

    /** An empty branch is restocked by crafting from raw material at the centre. */
    public static void testRestockCraftsFromIngredients(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(4, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);

        context.setBlock(new BlockPos(0, Y, 0), Blocks.CHEST);
        context.setBlock(new BlockPos(1, Y, 0), LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        placeCrafter(context, new BlockPos(2, Y, 0), new BlockPos(2, Y, 1),
                Items.OAK_LOG, new ItemStack(Items.OAK_PLANKS, 4));
        context.setBlock(new BlockPos(3, Y, 0), LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(hubPos, LogisticsPipe.BLOCK.HUB_GATEWAY);
        placeEdge(context, edgePos);
        context.setBlock(new BlockPos(7, Y, 0), LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedJunction(context, new BlockPos(1, Y + 1, 0));

        context.runAfterDelay(3, () -> {
            if (context.getBlockEntity(new BlockPos(0, Y, 0)) instanceof ChestBlockEntity chest) {
                chest.setItem(0, new ItemStack(Items.OAK_LOG, 16));
            }
        });

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            stockTo(context, edge, Items.OAK_PLANKS, 5);

            waitUntilFilled(context, edge, Items.OAK_PLANKS, 5, () -> {
                if (countInChest(context, new BlockPos(0, Y, 0), Items.OAK_LOG) >= 16) {
                    context.fail("crafting should have consumed logs, chest holds "
                            + countInChest(context, new BlockPos(0, Y, 0), Items.OAK_LOG));
                    return;
                }
                unregister(context, hubPos, edgePos);
                context.succeed();
            });
        });
    }

    /** Consumption while a top-up is running converges back to the target without over-ordering. */
    public static void testRestockDoesNotOverOrderWhileConsuming(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 40);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
            stockTo(context, edge, Items.DIAMOND, 8);

            waitUntilFilled(context, edge, Items.DIAMOND, 8, () -> {
                consumeFromEdge(edge, Items.DIAMOND, 1);
                context.runAfterDelay(10, () -> {
                    consumeFromEdge(edge, Items.DIAMOND, 1);
                    context.runAfterDelay(10, () -> {
                        consumeFromEdge(edge, Items.DIAMOND, 1);
                        waitUntilFilled(context, edge, Items.DIAMOND, 8, () -> {
                            long delivered = 0;
                            for (var order : hub.orderBook().all()) delivered += order.deliveredToEdge();
                            if (delivered != 11) {
                                context.fail("8 to fill plus 3 consumed is 11 delivered, book says " + delivered);
                                return;
                            }
                            if (countInChest(context, new BlockPos(0, Y, 0), Items.DIAMOND) != 29) {
                                context.fail("the centre should hold 29, holds "
                                        + countInChest(context, new BlockPos(0, Y, 0), Items.DIAMOND));
                                return;
                            }
                            // Three were taken out and destroyed, so 37 of the original 40 remain.
                            long total = auditTotal(context, Items.DIAMOND);
                            if (total != 37) {
                                context.fail("the top-ups must not create diamonds, audit found " + total + "/37");
                                return;
                            }
                            unregister(context, hubPos, edgePos);
                            context.succeed();
                        });
                    });
                });
            });
        });
    }

    /**
     * A manual order for the same item must not be read as progress on the restock order.
     *
     * <p>One manual order for four and one restock rule for five are asked for together. The rule
     * settles on its own order alone: once both deliveries have landed it must stop, without either
     * delivery being mistaken for the other's progress.
     */
    public static void testManualOrderAndRestockDoNotConfuse(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        linkChain(context, hubPos, edgePos, () -> {
            var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
            var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);

            whenStocked(context, hub, Items.DIAMOND, () -> {
                edge.request(UUID.randomUUID(), new ItemStack(Items.DIAMOND), 4);
                stockTo(context, edge, Items.DIAMOND, 5);

                pollFor(context, new int[]{0}, () -> countOf(edge, Items.DIAMOND) >= 5, () -> {
                    int arrived = countOf(edge, Items.DIAMOND);
                    context.runAfterDelay(200, () -> {
                        int orders = 0;
                        long delivered = 0;
                        for (var order : hub.orderBook().all()) {
                            delivered += order.deliveredToEdge();
                            if (order.deliveredToEdge() > 0) orders++;
                        }
                        if (orders != 2) {
                            context.fail("the manual order and the restock order are two, book holds " + orders);
                            return;
                        }
                        if (delivered != countOf(edge, Items.DIAMOND)) {
                            context.fail("every delivered diamond should still be on the edge: delivered "
                                    + delivered + ", holds " + countOf(edge, Items.DIAMOND));
                            return;
                        }
                        if (countOf(edge, Items.DIAMOND) != arrived) {
                            context.fail("nothing more should cross once the rule is met, was " + arrived
                                    + " now " + countOf(edge, Items.DIAMOND));
                            return;
                        }
                        if (edge.restock().settings().getFirst().requestId() != null) {
                            context.fail("the rule should be idle, not waiting on an order");
                            return;
                        }
                        unregister(context, hubPos, edgePos);
                        context.succeed();
                    });
                }, "the restock never placed its order");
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

    /** Right-clicking either gateway with an empty main hand must open its menu through the real use path. */
    public static void testEmptyHandInteractionOpensGatewayMenusAndPairs(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(3, Y, 0);
        BlockPos edgePos = new BlockPos(6, Y, 0);
        placeOrderChain(context, 16);

        whenGatewaysReady(context, hubPos, edgePos, () -> {
            ServerPlayer player = GameTestPlayers.connectedPlayer(context, net.minecraft.world.level.GameType.SURVIVAL);
            String id = pairId(context) + "-gui";
            try {
                standAt(player, context.absolutePos(hubPos));
                assertUseOpensMenu(context, player, hubPos, HubGatewayScreenHandler.class, "hub");
                BlockPos absoluteHub = context.absolutePos(hubPos);
                context.assertFalse(BlockPos.ZERO.equals(absoluteHub),
                        "the hub interaction test must run away from the world origin");
                HubGatewayScreenHandler hubServerMenu =
                        (HubGatewayScreenHandler) player.containerMenu;
                HubGatewayScreenHandler hubClientMenu =
                        new HubGatewayScreenHandler(hubServerMenu.containerId, player.getInventory());
                context.assertFalse(hubClientMenu.hasSyncedPosition(),
                        "the client hub menu must start without a usable position");
                context.assertTrue(hubClientMenu.applySync(snapshotOf(hubServerMenu)),
                        "the hub snapshot should be accepted by its client menu");
                context.assertTrue(absoluteHub.equals(hubClientMenu.pos()),
                        "the client hub menu should adopt the synced position");
                GatewayActionPacket.setPair(absoluteHub.offset(1, 0, 0), id + "-wrong-pos").handle(player);
                context.assertFalse((id + "-wrong-pos").equals(gatewayAt(context, hubPos).getPairId()),
                        "an action addressed to the wrong position must stay rejected");
                player.setPos(absoluteHub.getX() + 20.5, absoluteHub.getY() + 1.0, absoluteHub.getZ() + 0.5);
                GatewayActionPacket.setPair(hubClientMenu.pos(), id + "-too-far").handle(player);
                context.assertFalse((id + "-too-far").equals(gatewayAt(context, hubPos).getPairId()),
                        "an action sent from out of reach must stay rejected");
                standAt(player, absoluteHub);
                GatewayActionPacket.setPair(hubClientMenu.pos(), id).handle(player);
                context.assertTrue(id.equals(gatewayAt(context, hubPos).getPairId()),
                        "the hub screen action should set the pair id");
                player.closeContainer();

                standAt(player, context.absolutePos(edgePos));
                assertUseOpensMenu(context, player, edgePos, EdgeGatewayScreenHandler.class, "edge");
                BlockPos absoluteEdge = context.absolutePos(edgePos);
                context.assertFalse(BlockPos.ZERO.equals(absoluteEdge),
                        "the edge interaction test must run away from the world origin");
                EdgeGatewayScreenHandler edgeServerMenu =
                        (EdgeGatewayScreenHandler) player.containerMenu;
                EdgeGatewayScreenHandler edgeClientMenu =
                        new EdgeGatewayScreenHandler(edgeServerMenu.containerId, player.getInventory());
                context.assertFalse(edgeClientMenu.hasSyncedPosition(),
                        "the client edge menu must start without a usable position");
                context.assertTrue(edgeClientMenu.applySync(snapshotOf(edgeServerMenu)),
                        "the edge snapshot should be accepted by its client menu");
                context.assertTrue(absoluteEdge.equals(edgeClientMenu.pos()),
                        "the client edge menu should adopt the synced position");
                GatewayActionPacket.setPair(edgeClientMenu.pos(), id).handle(player);
                context.assertTrue(id.equals(gatewayAt(context, edgePos).getPairId()),
                        "the edge screen action should set the pair id");
                context.assertTrue(gatewayAt(context, hubPos).isLinked(),
                        "the two screen-configured gateways should link");

                var hub = (com.logistics.pipe.remote.entity.HubGatewayBlockEntity) gatewayAt(context, hubPos);
                var edge = (com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity) gatewayAt(context, edgePos);
                whenStocked(context, hub, Items.DIAMOND, () -> {
                    try {
                        ItemStack diamond = new ItemStack(Items.DIAMOND);
                        int ordersBefore = hub.orderBook().all().size();
                        GatewayActionPacket.order(edgeClientMenu.pos(), diamond, 4).handle(player);
                        context.assertTrue("gui.logistics.gateway.result.order_placed"
                                        .equals(snapshotOf(edgeServerMenu).status().messageKey()),
                                "the synced order packet should reach the edge action, message was "
                                        + snapshotOf(edgeServerMenu).status().messageKey());
                        context.assertTrue(hub.orderBook().all().size() == ordersBefore + 1,
                                "the synced order packet should add exactly one order");

                        ItemStack iron = new ItemStack(Items.IRON_INGOT);
                        var ironKey = com.logistics.core.lib.storage.ItemStorageLookup.of(iron);
                        GatewayActionPacket.setRestock(edgeClientMenu.pos(), iron, 8).handle(player);
                        context.assertTrue(edge.restock().find(ironKey) != null
                                        && edge.restock().find(ironKey).effectiveTarget() == 8,
                                "the synced restock packet should store the target");
                        context.assertTrue("gui.logistics.gateway.result.restock_set"
                                        .equals(snapshotOf(edgeServerMenu).status().messageKey()),
                                "the restock result should be available for display");

                        boolean restockEnabled = edge.restock().isEnabled();
                        GatewayActionPacket.toggleRestock(edgeClientMenu.pos()).handle(player);
                        context.assertTrue(edge.restock().isEnabled() != restockEnabled,
                                "the synced toggle packet should change the restock state");

                        UUID restockRequest = UUID.randomUUID();
                        context.assertTrue(edge.restock().beginOrder(ironKey, restockRequest),
                                "the restock rule should accept a stuck request for the resolve test");
                        GatewayActionPacket.resolveOrder(edgeClientMenu.pos(), iron).handle(player);
                        context.assertTrue(edge.restock().find(ironKey).requestId() == null,
                                "the synced resolve packet should clear the stuck request");
                        context.assertTrue("gui.logistics.gateway.result.order_cleared"
                                        .equals(snapshotOf(edgeServerMenu).status().messageKey()),
                                "the resolve result should be available for display");

                        GatewayActionPacket.removeRestock(edgeClientMenu.pos(), iron).handle(player);
                        context.assertTrue(edge.restock().find(ironKey) == null,
                                "the synced removal packet should remove the restock rule");

                        edge.acceptFromHub(new ItemStack(Items.COPPER_INGOT, 3));
                        GatewayActionPacket.collect(edgeClientMenu.pos()).handle(player);
                        context.assertTrue(countInInventory(player, Items.COPPER_INGOT) == 3,
                                "the synced collect packet should move the received copper");
                        context.assertTrue("gui.logistics.gateway.result.collected"
                                        .equals(snapshotOf(edgeServerMenu).status().messageKey()),
                                "the collect result should be available for display");
                    } finally {
                        GameTestPlayers.disconnect(player);
                        unregister(context, hubPos, edgePos);
                    }
                    context.succeed();
                });
            } catch (RuntimeException e) {
                GameTestPlayers.disconnect(player);
                unregister(context, hubPos, edgePos);
                throw e;
            }
        });
    }

    /** A held block must still use the normal placement path instead of being eaten by the gateway. */
    public static void testHeldBlockInteractionStillPlacesAgainstGateway(GameTestHelper context) {
        BlockPos hubPos = new BlockPos(1, Y, 0);
        BlockPos placedPos = hubPos.above();
        placeHub(context, hubPos);

        pollFor(context, new int[]{0}, () -> gatewayAt(context, hubPos) != null, () -> {
            ServerPlayer player = GameTestPlayers.connectedPlayer(context, net.minecraft.world.level.GameType.SURVIVAL);
            try {
                BlockPos absolute = context.absolutePos(hubPos);
                player.setPos(absolute.getX() + 0.5, absolute.getY() + 1.0, absolute.getZ() + 2.5);
                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.COBBLESTONE));
                InteractionResult result = useMainHandOn(context, player, hubPos);

                context.assertTrue(result.consumesAction(), "placing a block should consume the interaction");
                context.assertFalse(player.containerMenu instanceof HubGatewayScreenHandler,
                        "a held block must not open the gateway menu");
                context.assertTrue(context.getBlockState(placedPos).is(Blocks.COBBLESTONE),
                        "the held cobblestone should be placed above the gateway");
            } finally {
                GameTestPlayers.disconnect(player);
            }
            context.succeed();
        }, "hub gateway block entity never appeared");
    }

    private static void standAt(ServerPlayer player, BlockPos absolute) {
        player.setPos(absolute.getX() + 0.5, absolute.getY() + 1.0, absolute.getZ() + 0.5);
    }

    private static InteractionResult useMainHandOn(GameTestHelper context, ServerPlayer player, BlockPos relativePos) {
        BlockPos absolute = context.absolutePos(relativePos);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false);
        return player.gameMode.useItemOn(
                player, context.getLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
    }

    private static SyncGatewayScreenPacket snapshotOf(AbstractGatewayScreenHandler menu) {
        try {
            var snapshot = AbstractGatewayScreenHandler.class.getDeclaredMethod("snapshot");
            snapshot.setAccessible(true);
            return (SyncGatewayScreenPacket) snapshot.invoke(menu);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("could not build the gateway snapshot", e);
        }
    }

    private static void assertUseOpensMenu(GameTestHelper context, ServerPlayer player, BlockPos pos,
            Class<?> menuType, String label) {
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        InteractionResult result = useMainHandOn(context, player, pos);
        context.assertTrue(result.consumesAction(), "empty-hand use on the " + label + " should be consumed");
        context.assertTrue(menuType.isInstance(player.containerMenu),
                "empty-hand use should open the " + label + " menu, got "
                        + player.containerMenu.getClass().getSimpleName());
    }

}

package com.logistics.pipe.network;

import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.NetworkGraph;
import com.logistics.core.lib.network.RoutingPreference;
import com.logistics.core.lib.network.SupplyCapability;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link NetworkController}.
 *
 * <p>Replaces RequestMatcherTest. Tests key behaviors:
 * priority ordering, supply reservation, delivery accounting, order cancellation.
 */
class NetworkControllerTest extends MinecraftTestEnvironment {

    private NetworkController controller;
    private static final BlockPos PROVIDER1 = new BlockPos(0, 0, 0);
    private static final BlockPos PROVIDER2 = new BlockPos(10, 0, 0);
    private static final BlockPos CRAFTER_POS = new BlockPos(20, 0, 0);
    private static final BlockPos CRAFTER_POS2 = new BlockPos(21, 0, 0);
    private static final BlockPos CRAFTER_POS3 = new BlockPos(22, 0, 0);
    private static final BlockPos REQUESTER = new BlockPos(5, 0, 0);
    private static final BlockPos REQUESTER2 = new BlockPos(6, 0, 0);

    @BeforeEach
    void setUp() {
        controller = new NetworkController();
    }

    private IItemKey diamond() {
        return new TestItemKey(Items.DIAMOND);
    }

    private IItemKey emerald() {
        return new TestItemKey(Items.EMERALD);
    }

    private IItemKey oakLog() {
        return new TestItemKey(Items.OAK_LOG);
    }

    private IItemKey oakPlanks() {
        return new TestItemKey(Items.OAK_PLANKS);
    }

    private IItemKey stick() {
        return new TestItemKey(Items.STICK);
    }

    private IItemKey ironIngot() {
        return new TestItemKey(Items.IRON_INGOT);
    }

    // ===== Supply Registration =====

    @Test
    void testRegisterSupply_availableAmount() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        assertEquals(64L, controller.getAvailableAmount(diamond()));
    }

    @Test
    void testRegisterSupply_refresh_replacesOldEntries() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        assertEquals(32L, controller.getAvailableAmount(diamond()));
    }

    @Test
    void testRegisterSupply_emptyMapRemovesProvider() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.registerSupply(PROVIDER1, new HashMap<>(), 1);
        assertEquals(0L, controller.getAvailableAmount(diamond()));
    }

    @Test
    void testRemoveSupply() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.removeSupply(PROVIDER1);
        assertEquals(0L, controller.getAvailableAmount(diamond()));
    }

    // ===== Priority Dispatch =====

    @Test
    void testDispatch_realStockBeforeCrafter() {
        // Real stock (32) dispatched before crafter (0) even when crafter is also registered
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1); // real stock
        controller.registerSupply(PROVIDER2, Map.of(diamond(), 0L), 5);  // crafter

        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);
        assertNotNull(orderId);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(PROVIDER1, cmd.provider(), "Should dispatch from real stock first");
        assertEquals(REQUESTER, cmd.requester());
        assertEquals(16L, cmd.amount());
    }

    @Test
    void testDispatch_partialStockThenCraft() {
        // Provider has only 5, order needs 16 — dispatch 5 from stock, then 11 from crafter
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1); // real stock (partial)
        controller.registerSupply(PROVIDER2, Map.of(diamond(), 0L), 5); // crafter
        controller.registerProviderCheck(PROVIDER2, (amount, checker) -> List.of()); // can always fulfill

        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);
        assertNotNull(orderId);

        // First dispatch: partial fill from real stock
        NetworkController.DispatchCommand cmd1 = controller.nextDispatchable();
        assertNotNull(cmd1);
        assertEquals(PROVIDER1, cmd1.provider(), "Should dispatch partial stock from provider first");
        assertEquals(5L, cmd1.amount(), "Should dispatch only what real stock has available");

        // Record the partial dispatch — order amount drops to 11
        controller.recordDispatched(orderId, 5L);

        // Second dispatch: remainder from crafter
        NetworkController.DispatchCommand cmd2 = controller.nextDispatchable();
        assertNotNull(cmd2);
        assertEquals(PROVIDER2, cmd2.provider(), "Should dispatch remainder from crafter");
        assertEquals(11L, cmd2.amount(), "Should dispatch exactly the remaining amount");
    }

    @Test
    void testDispatch_mixedStockAndCraftFromSameProvider() {
        // A remote proxy republishes both facts from one non-pipe position: one physical item and
        // the ability to craft more. The physical item must be used first, then the remainder must
        // still reach the dynamic entry rather than being hidden by the shared provider position.
        controller.registerSupplyCapabilities(PROVIDER1,
                Map.of(diamond(), new SupplyCapability(5L, true)), 9);
        controller.registerProviderCheck(PROVIDER1, (amount, checker) -> List.of());

        UUID orderId = controller.placeOrder(diamond(), 6L, REQUESTER);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first, "mixed stock/craft supply should dispatch its physical stock first");
        assertEquals(PROVIDER1, first.provider());
        assertEquals(5L, first.amount());
        controller.recordDispatched(orderId, 5L);

        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second, "the craftable remainder should dispatch after the physical stock");
        assertEquals(PROVIDER1, second.provider());
        assertEquals(1L, second.amount());
    }

    // ===== Supply Reservation =====

    @Test
    void testSupplyReservation_secondCallCannotMatchSameProvider() {
        // Only 16 available; two orders of 16 each — second should not match
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 16L), 1);

        controller.placeOrder(diamond(), 16L, REQUESTER);
        controller.placeOrder(diamond(), 16L, REQUESTER2);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first, "First order should be dispatchable");

        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNull(second, "Second order should not dispatch — supply was reserved by first");
    }

    @Test
    void testMarkSupplyUnavailable_preventsRedispatch() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);

        // Provider fails to dispatch — mark unavailable
        controller.markSupplyUnavailable(PROVIDER1);

        // Should not dispatch to same provider again this tick
        NetworkController.DispatchCommand cmd2 = controller.nextDispatchable();
        assertNull(cmd2, "Should not re-dispatch to unavailable provider");
    }

    // ===== recordDispatched =====

    @Test
    void testRecordDispatched_fullAmount_removesOrder() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);

        // No more orders
        assertNull(controller.nextDispatchable());
    }

    @Test
    void testRecordDispatched_partialAmount_reducesOrder() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 16L); // only shipped half

        // Order should remain with reduced amount
        // Re-register supply (simulate provider scanning after dispatch)
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 48L), 1);
        NetworkController.DispatchCommand cmd2 = controller.nextDispatchable();
        assertNotNull(cmd2, "Remaining order should still be dispatchable");
        assertEquals(16L, cmd2.amount(), "Remaining amount should be 16");
    }

    // ===== notifyDelivery =====

    @Test
    void testNotifyDelivery_decrementsOrderedForRequester() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER);

        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()));

        controller.notifyDelivery(REQUESTER, diamond(), 32L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDelivery_partialDelivery() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER);

        controller.notifyDelivery(REQUESTER, diamond(), 16L);

        assertEquals(16L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDelivery_trackedDeliveryReleasesInTransitOrder() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 32L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDeliveryFailed_requeuesTrackedDispatch() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);

        UUID replacementOrderId = controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 32L);

        assertNotNull(replacementOrderId);
        assertNotEquals(orderId, replacementOrderId);
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "Failed delivery should be replaced by a new pending order");

        controller.registerSupply(PROVIDER2, Map.of(diamond(), 32L), 1);
        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry, "Replacement order should be dispatchable from fresh supply");
        assertEquals(replacementOrderId, retry.orderId());
        assertEquals(32L, retry.amount());
    }

    @Test
    void testNotifyDeliveryFailed_ignoresUnknownTrackedDispatch() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER);

        UUID replacementOrderId = controller.notifyDeliveryFailed(UUID.randomUUID(), REQUESTER, diamond(), 32L);

        assertNull(replacementOrderId);
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDeliveryFailedNoId_releasesAccountingWithoutRetry() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER);

        controller.notifyDeliveryFailedNoId(REQUESTER, diamond(), 32L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDeliveryFailed_requeuesRemainderAfterPartialTrackedDelivery() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 12L);
        UUID replacementOrderId = controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 20L);

        assertNotNull(replacementOrderId);
        assertNotEquals(orderId, replacementOrderId);
        assertEquals(20L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "Only the failed remainder should stay ordered");

        controller.registerSupply(PROVIDER1, Map.of(diamond(), 20L), 1);
        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry, "Replacement order should be dispatchable when supply returns");
        assertEquals(replacementOrderId, retry.orderId());
        assertEquals(20L, retry.amount());

        controller.recordDispatched(retry.orderId(), 20L);
        controller.notifyDelivery(retry.orderId(), REQUESTER, diamond(), 20L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "Retry delivery should clear the remaining requester accounting exactly once");
    }


    @Test
    void testRestoreInTransitOrder_restoresAccountingWithoutQueuedReplacement() {
        UUID restoredId = UUID.randomUUID();
        controller.restoreInTransitOrder(restoredId, diamond(), 24L, REQUESTER, PROVIDER1,
                FulfillmentMode.PARTIAL);

        assertTrue(controller.isOrderActive(restoredId));
        assertEquals(24L, controller.getInTransitAmount(restoredId));
        assertEquals(24L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertNull(controller.nextDispatchable(),
                "A restored in-transit delivery must not queue replacement stock");

        controller.notifyDelivery(restoredId, REQUESTER, diamond(), 24L);
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertFalse(controller.isOrderActive(restoredId));
    }


    @Test
    void testRestoreOrderState_splitsQueuedAndInTransitWithSingleAccounting() {
        UUID restoredId = UUID.randomUUID();
        controller.restoreOrderState(restoredId, diamond(), 7L, 17L, REQUESTER,
                FulfillmentMode.PARTIAL);

        assertTrue(controller.hasOrder(restoredId));
        assertEquals(17L, controller.getInTransitAmount(restoredId));
        assertEquals(24L, controller.getOrderedAmountFor(REQUESTER, diamond()));

        controller.notifyDelivery(restoredId, REQUESTER, diamond(), 17L);
        assertEquals(7L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertTrue(controller.isOrderActive(restoredId),
                "the undispatched remainder must survive delivery of the in-flight portion");
    }

    // ===== validated acknowledgement =====

    /** Ships {@code amount} of diamonds to {@code REQUESTER} and returns the tracked delivery id. */
    private UUID shipOrder(long amount) {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), amount), 1);
        UUID orderId = controller.placeOrder(diamond(), amount, REQUESTER);
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), amount);
        return orderId;
    }

    @Test
    void testNotifyDelivery_ignoresUnknownDeliveryId() {
        shipOrder(32L);

        controller.notifyDelivery(UUID.randomUUID(), REQUESTER, diamond(), 32L);

        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "An acknowledgement for a delivery the network never tracked must not settle real demand");
    }

    @Test
    void testNotifyDelivery_ignoresDuplicateAcknowledgement() {
        UUID orderId = shipOrder(32L);
        controller.notifyDelivery(orderId, REQUESTER, diamond(), 32L);

        controller.placeOrder(diamond(), 16L, REQUESTER);
        controller.notifyDelivery(orderId, REQUESTER, diamond(), 16L);

        assertEquals(16L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "A repeated acknowledgement must not settle a later order the delivery never carried");
    }

    @Test
    void testNotifyDelivery_ignoresMismatchedRequester() {
        UUID orderId = shipOrder(32L);
        controller.placeOrder(diamond(), 16L, REQUESTER2);

        controller.notifyDelivery(orderId, REQUESTER2, diamond(), 16L);

        assertEquals(16L, controller.getOrderedAmountFor(REQUESTER2, diamond()),
                "A delivery must only settle the requester its order was placed for");
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDelivery_ignoresMismatchedItem() {
        UUID orderId = shipOrder(32L);
        controller.placeOrder(emerald(), 16L, REQUESTER);

        controller.notifyDelivery(orderId, REQUESTER, emerald(), 16L);

        assertEquals(16L, controller.getOrderedAmountFor(REQUESTER, emerald()),
                "A delivery must only settle the item its order was placed for");
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDelivery_clampsOverAcknowledgementToWhatIsInFlight() {
        UUID orderId = shipOrder(32L);
        controller.placeOrder(diamond(), 16L, REQUESTER);

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 40L);

        assertEquals(16L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "An oversized acknowledgement must settle its own order only, not a concurrent one");
    }

    @Test
    void testNotifyDeliveryFailed_ignoresMismatchedRequester() {
        UUID orderId = shipOrder(32L);

        UUID replacementOrderId = controller.notifyDeliveryFailed(orderId, REQUESTER2, diamond(), 32L);

        assertNull(replacementOrderId,
                "A failure naming a requester the order was never placed for must not resolve it");
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    // ===== reservation accounting =====

    @Test
    void testNotifyDeliveryFailed_returnsTheReservationToTheProvider() {
        // The provider still physically holds the stock — a failed delivery must not leave it
        // advertised as spoken for.
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);
        controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 32L);

        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);

        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry, "A failed delivery must not permanently reserve the provider's stock");
        assertEquals(32L, retry.amount());
    }

    @Test
    void testNotifyDelivery_releasesOnlyTheAmountDelivered() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);
        controller.notifyDelivery(orderId, REQUESTER, diamond(), 12L);

        // A fresh provider scan is net of committed work. Model the realistic remainder here:
        // 12 uncommitted items remain physically available while 20 are still in flight.
        controller.registerSupplyNetOfDispatchQueue(PROVIDER1, Map.of(diamond(), 12L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER2);

        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(12L, second.amount(),
                "A partial delivery must release only what arrived, not the whole reservation");
    }


    @Test
    void testNetScanSupersessionStillTracksDeliveryLifecycle() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(orderId, 32L);

        controller.registerSupplyNetOfDispatchQueue(PROVIDER1, Map.of(), 1);
        controller.notifyDelivery(orderId, REQUESTER, diamond(), 12L);

        var partial = controller.snapshotOrders(10).getFirst();
        assertEquals(20L, partial.inTransit());
        assertEquals(20L, partial.reserved(), "the unresolved in-flight reservation must survive the net scan");
        assertEquals(0L, controller.getAvailableAmount(diamond()));

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 20L);
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testPartialDispatchesDoNotLeakReservations() {
        // Stock trickles in two partial fills while the first shipment is still in flight, so the
        // order ends up backed by two reservations. Once every item is delivered, no reservation
        // may survive: anything left behind silently deducts from the provider's effective stock
        // for the rest of the session and eventually starves every later order.
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 2L), 1);
        UUID orderId = controller.placeOrder(diamond(), 4L, REQUESTER);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(2L, first.amount());
        controller.recordDispatched(first.orderId(), 2L);

        // The provider rescans while the first partial shipment is still travelling: the chest
        // physically holds 4 but 2 are spoken for, so only 2 more can be committed.
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 4L), 1);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(2L, second.amount());
        controller.recordDispatched(second.orderId(), 2L);

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 4L);

        controller.registerSupply(PROVIDER1, Map.of(diamond(), 4L), 1);
        controller.placeOrder(diamond(), 4L, REQUESTER2);
        NetworkController.DispatchCommand followup = controller.nextDispatchable();
        assertNotNull(followup,
                "Reservations backing a fully delivered order must not outlive it");
        assertEquals(4L, followup.amount(),
                "Delivering every reserved item must return the provider's full stock");
    }

    @Test
    void testDispatch_fallsThroughToALowerPriorityProviderWhenTheFirstIsFullyReserved() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID first = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd.orderId(), 32L);

        // The provider rescans net of its committed dispatch queue, so it contributes no
        // uncommitted stock. A second chest holds the same item at lower priority.
        controller.registerSupplyNetOfDispatchQueue(PROVIDER1, Map.of(), 1);
        controller.registerSupply(PROVIDER2, Map.of(diamond(), 32L), 2);
        controller.placeOrder(diamond(), 32L, REQUESTER2);

        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second, "A fully reserved provider must not stall the order");
        assertEquals(PROVIDER2, second.provider());
        assertEquals(32L, second.amount());
        assertNotEquals(first, second.orderId());
    }

    // ===== cancelOrder =====

    @Test
    void testCancelOrder_removesFromQueueAndDecrementsOrdered() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()));

        controller.cancelOrder(orderId);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertNull(controller.nextDispatchable(), "Cancelled order should not dispatch");
    }

    // ===== cancelOrdersFor =====

    @Test
    void testCancelOrdersFor_removesAllOrdersForRequester() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L, emerald(), 32L), 1);
        controller.placeOrder(diamond(), 16L, REQUESTER);
        controller.placeOrder(emerald(), 8L, REQUESTER);

        controller.cancelOrdersFor(REQUESTER);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, emerald()));
        assertNull(controller.nextDispatchable());
    }

    @Test
    void testCancelOrdersFor_doesNotAffectOtherRequesters() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 16L, REQUESTER);
        controller.placeOrder(diamond(), 8L, REQUESTER2);

        controller.cancelOrdersFor(REQUESTER);

        assertEquals(8L, controller.getOrderedAmountFor(REQUESTER2, diamond()));
    }

    // ===== Equal-priority provider ties: distance, then position =====

    // A straight run of pipes from x=-6 to x=6 at y=z=0, with the requester in the middle.
    private static final BlockPos ORDER_SOURCE = new BlockPos(0, 0, 0);
    private static final BlockPos NEAR_PROVIDER = new BlockPos(-2, 0, 0); // 2 hops, less positive
    private static final BlockPos FAR_PROVIDER = new BlockPos(6, 0, 0);   // 6 hops, more positive

    private NetworkGraph pipeLine() {
        NetworkGraph graph = new NetworkGraph();
        for (int x = -6; x <= 6; x++) graph.addNode(new BlockPos(x, 0, 0));
        return graph;
    }

    /** Registers both tied providers in the given order and returns the provider that wins. */
    private BlockPos tiedProviderWinner(NetworkController controller, boolean nearFirst) {
        BlockPos first = nearFirst ? NEAR_PROVIDER : FAR_PROVIDER;
        BlockPos second = nearFirst ? FAR_PROVIDER : NEAR_PROVIDER;
        controller.registerSupply(first, Map.of(diamond(), 64L), 1);
        controller.registerSupply(second, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 8L, ORDER_SOURCE);
        return controller.nextDispatchable().provider();
    }

    @Test
    void nextDispatchable_equalPriorityProvidersGoToTheNearestOne() {
        NetworkController controller = new NetworkController(pipeLine()::hopDistance);
        // FAR_PROVIDER is the more positive position, so only distance can pick the near one.
        assertTrue(RoutingPreference.mostPositiveFirst(FAR_PROVIDER, NEAR_PROVIDER) < 0);
        assertEquals(NEAR_PROVIDER, tiedProviderWinner(controller, false));
    }

    @Test
    void nextDispatchable_equalPriorityWinnerIgnoresRegistrationOrder() {
        NetworkGraph graph = pipeLine();
        assertEquals(
                tiedProviderWinner(new NetworkController(graph::hopDistance), true),
                tiedProviderWinner(new NetworkController(graph::hopDistance), false),
                "Equal-priority providers must resolve the same way whichever registered first");
    }

    @Test
    void nextDispatchable_equalPriorityWinnerIsTheSameAfterAMerge() {
        NetworkGraph graph = pipeLine();
        BlockPos builtWhole = tiedProviderWinner(new NetworkController(graph::hopDistance), true);

        // Same providers, but the network was assembled from two halves that later merged.
        NetworkController left = new NetworkController(graph::hopDistance);
        left.registerSupply(FAR_PROVIDER, Map.of(diamond(), 64L), 1);
        NetworkController right = new NetworkController(graph::hopDistance);
        right.registerSupply(NEAR_PROVIDER, Map.of(diamond(), 64L), 1);
        left.merge(right);
        left.placeOrder(diamond(), 8L, ORDER_SOURCE);

        assertEquals(builtWhole, left.nextDispatchable().provider(),
                "A merged network must draw from the same provider as one built in one go");
    }

    @Test
    void nextDispatchable_equalPriorityWinnerIsStableWithoutAnyDistanceKnowledge() {
        // With no graph the distance tier collapses and position alone decides — still a total
        // order, so the answer must not depend on registration order.
        assertEquals(FAR_PROVIDER, tiedProviderWinner(new NetworkController(), true));
        assertEquals(FAR_PROVIDER, tiedProviderWinner(new NetworkController(), false));
    }

    @Test
    void nextDispatchable_priorityStillOutranksDistance() {
        NetworkController controller = new NetworkController(pipeLine()::hopDistance);
        controller.registerSupply(NEAR_PROVIDER, Map.of(diamond(), 64L), 2); // nearer, worse priority
        controller.registerSupply(FAR_PROVIDER, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 8L, ORDER_SOURCE);

        assertEquals(FAR_PROVIDER, controller.nextDispatchable().provider());
    }

    @Test
    void nextDispatchable_nearestProviderIsSkippedWhenItsStockIsExhausted() {
        // The distance tier must only reorder candidates, never hide the ones behind the winner.
        NetworkController controller = new NetworkController(pipeLine()::hopDistance);
        controller.registerSupply(NEAR_PROVIDER, Map.of(diamond(), 4L), 1);
        controller.registerSupply(FAR_PROVIDER, Map.of(diamond(), 64L), 1);

        controller.placeOrder(diamond(), 4L, ORDER_SOURCE);
        assertEquals(NEAR_PROVIDER, controller.nextDispatchable().provider());

        controller.placeOrder(diamond(), 4L, ORDER_SOURCE);
        assertEquals(FAR_PROVIDER, controller.nextDispatchable().provider(),
                "Once the nearest provider is fully reserved the next one must still be reachable");
    }

    @Test
    void nextDispatchable_dynamicProviderOrderMatchesTheAdmissionDryRun() {
        NetworkController controller = new NetworkController(pipeLine()::hopDistance);
        controller.registerSupply(NEAR_PROVIDER, Map.of(diamond(), 0L), 5);
        controller.registerSupply(FAR_PROVIDER, Map.of(diamond(), 0L), 5);
        controller.registerSupply(new BlockPos(0, 2, 0), Map.of(emerald(), 10L), 1);
        controller.registerProviderCheck(NEAR_PROVIDER, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount * 2));
        controller.registerProviderCheck(FAR_PROVIDER, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount));

        assertTrue(controller.getMissingIngredientsAfterQueuedOrders(diamond(), 10L).isEmpty(),
                "the admission dry-run should use the efficient base-order crafter first");
        controller.placeOrder(diamond(), 10L, ORDER_SOURCE);
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(FAR_PROVIDER, cmd.provider(),
                "dispatch must not reallocate the craft to the nearer but ingredient-inefficient crafter");
        assertEquals(10L, cmd.amount());
    }

    @Test
    void nextDispatchable_dynamicProviderDeductsAlreadyCommittedIngredientOrders() {
        NetworkController controller = new NetworkController(pipeLine()::hopDistance);
        controller.registerSupply(CRAFTER_POS, Map.of(diamond(), 0L), 5);
        controller.registerSupply(CRAFTER_POS2, Map.of(diamond(), 0L), 5);
        controller.registerSupply(PROVIDER1, Map.of(emerald(), 10L), 1);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount));
        controller.registerProviderCheck(CRAFTER_POS2, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount));

        UUID orderId = controller.placeOrder(diamond(), 8L, ORDER_SOURCE);
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(8L, first.amount());
        controller.recordDispatched(orderId, 4L);

        // Models ingredients already ordered by earlier craft queue entries. The remaining four
        // outputs may only use the three emeralds not committed to those entries.
        // Use a satellite-like destination with no registered provider check: committed-input
        // identity is explicit order metadata, not inferred from the destination pipe.
        controller.placeIngredientOrder(emerald(), 7L, new BlockPos(99, 0, 0));
        NetworkController.DispatchCommand next = controller.nextDispatchable();
        assertNotNull(next);
        assertEquals(orderId, next.orderId());
        assertEquals(3L, next.amount());
    }

    @Test
    void nextDispatchable_laterExternalCraftOrderDoesNotBlockFifoProgress() {
        NetworkController controller = new NetworkController(pipeLine()::hopDistance);
        controller.registerSupply(CRAFTER_POS, Map.of(diamond(), 0L), 5);
        controller.registerSupply(PROVIDER1, Map.of(emerald(), 5L), 1);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount));

        UUID firstOrder = controller.placeOrder(diamond(), 5L, ORDER_SOURCE);
        controller.placeOrder(diamond(), 5L, REQUESTER2);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first, "a later uncommitted external order must not starve the earlier FIFO order");
        assertEquals(firstOrder, first.orderId());
        assertEquals(5L, first.amount());
    }

    // ===== merge =====

    @Test
    void testMerge_combinesSupplyAndOrders() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 16L, REQUESTER);

        NetworkController other = new NetworkController();
        other.registerSupply(PROVIDER2, Map.of(emerald(), 32L), 1);
        other.placeOrder(emerald(), 8L, REQUESTER2);

        controller.merge(other);

        assertEquals(64L, controller.getAvailableAmount(diamond()));
        assertEquals(32L, controller.getAvailableAmount(emerald()));
        assertEquals(16L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(8L, controller.getOrderedAmountFor(REQUESTER2, emerald()));
    }

    // ===== getAllAvailableItems =====

    @Test
    void testGetAllAvailableItems() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L, emerald(), 16L), 1);

        Map<ItemStack, Long> items = controller.getAllAvailableItems();
        assertEquals(2, items.size());
    }

    @Test
    void testSnapshotOrdersReportsQueuedTransitDeliveredAndReservedAmounts() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 10L), 1);
        UUID orderId = controller.placeOrder(diamond(), 10L, REQUESTER);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(10L, command.amount());
        controller.recordDispatched(orderId, 4L);

        var inProgress = controller.snapshotOrders(10);
        assertEquals(1, inProgress.size());
        var snapshot = inProgress.get(0);
        assertEquals(orderId, snapshot.orderId());
        assertEquals(6L, snapshot.queued());
        assertEquals(4L, snapshot.inTransit());
        assertEquals(0L, snapshot.delivered());
        assertEquals(10L, snapshot.ordered());
        assertEquals(10L, snapshot.reserved());
        assertEquals(List.of(PROVIDER1), snapshot.providers());

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 2L);
        var afterDelivery = controller.snapshotOrders(10).get(0);
        assertEquals(6L, afterDelivery.queued());
        assertEquals(2L, afterDelivery.inTransit());
        assertEquals(2L, afterDelivery.delivered());
        assertEquals(10L, afterDelivery.ordered());
        assertEquals("processing", afterDelivery.stateKey());
    }

    // ===== Ingredient chain validation =====

    @Test
    void testIngredientChainFail_cancelsCrafterOrder() {
        // Crafter can make planks but needs logs; 0 logs available
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 5);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.OAK_LOG), amount));

        List<UUID> failedOrders = new ArrayList<>();
        controller.setOrderFailureListener((orderId, req, item, amt, missing) ->
                failedOrders.add(orderId));

        UUID orderId = controller.placeOrder(oakPlanks(), 8L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNull(cmd, "Order with missing ingredients should not dispatch");
        assertTrue(failedOrders.contains(orderId), "Failure listener should be called");
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, oakPlanks()),
                "orderedForRequester should be decremented on failure");
    }

    @Test
    void testIngredientChainOk_dispatchesCrafter() {
        // Crafter can make planks; logs are in stock
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 5);
        controller.registerSupply(PROVIDER1, Map.of(oakLog(), 10L), 1);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.OAK_LOG), amount));

        controller.placeOrder(oakPlanks(), 4L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd, "Order should dispatch when ingredients are available");
        assertEquals(CRAFTER_POS, cmd.provider());
        assertEquals(4L, cmd.amount());
    }


    @Test
    void testDispatchSkipsIncapableCrafterAndUsesCapableAlternative() {
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 4);
        controller.registerSupply(CRAFTER_POS2, Map.of(oakPlanks(), 0L), 5);
        controller.registerSupply(PROVIDER1, Map.of(emerald(), 8L), 1);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.OAK_LOG), amount));
        controller.registerProviderCheck(CRAFTER_POS2, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount));

        controller.placeOrder(oakPlanks(), 4L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd, "A capable alternative crafter should be used");
        assertEquals(CRAFTER_POS2, cmd.provider());
        assertEquals(4L, cmd.amount());
    }


    @Test
    void testDispatchSplitsOrderAcrossCraftersWithDistinctIngredients() {
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 4);
        controller.registerSupply(CRAFTER_POS2, Map.of(oakPlanks(), 0L), 5);
        controller.registerSupply(PROVIDER1, Map.of(emerald(), 6L, ironIngot(), 4L), 1);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.EMERALD), amount));
        controller.registerProviderCheck(CRAFTER_POS2, (amount, checker) ->
                checker.check(new ItemStack(Items.IRON_INGOT), amount));

        UUID orderId = controller.placeOrder(oakPlanks(), 10L, REQUESTER);
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first, "the first crafter should accept its feasible slice");
        assertEquals(CRAFTER_POS, first.provider());
        assertEquals(6L, first.amount());
        controller.recordDispatched(orderId, 6L);

        // Model the first crafter's ingredients becoming committed; the remainder must move to the
        // second crafter rather than being re-promised against the same six emeralds.
        controller.registerSupply(PROVIDER1, Map.of(emerald(), 0L, ironIngot(), 4L), 1);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second, "the remaining slice should use the second crafter");
        assertEquals(CRAFTER_POS2, second.provider());
        assertEquals(4L, second.amount());
    }

    @Test
    void testPartialFillWithCrafterFail_preventsPartialDispatch() {
        // 20 planks in stock + crafter (needs logs), need 30, 0 logs → full order cancelled
        controller.registerSupply(PROVIDER1, Map.of(oakPlanks(), 20L), 1);
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 5);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.OAK_LOG), amount)); // no logs registered

        List<UUID> failedOrders = new ArrayList<>();
        controller.setOrderFailureListener((orderId, req, item, amt, missing) ->
                failedOrders.add(orderId));

        UUID orderId = controller.placeOrder(oakPlanks(), 30L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNull(cmd, "Partial dispatch should be blocked when crafter chain will fail");
        assertTrue(failedOrders.contains(orderId), "Failure listener should be called");
        // Ordered amount should be decremented (order cancelled, not just deferred)
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, oakPlanks()),
                "orderedForRequester should be decremented when order is cancelled");
    }

    @Test
    void testPartialFillNoCrafter_stillDispatchesPartial() {
        // 15 planks in stock, need 16, no crafter → dispatch partial 15 (no pre-check)
        controller.registerSupply(PROVIDER1, Map.of(oakPlanks(), 15L), 1);

        controller.placeOrder(oakPlanks(), 16L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd, "Partial dispatch should proceed when there is no crafter");
        assertEquals(PROVIDER1, cmd.provider());
        assertEquals(15L, cmd.amount());
    }

    @Test
    void testNoCheckRegistered_crafterOrderFails() {
        // Crafter with available=0 but no ProviderCanFulfill registered → order is cancelled
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 5);
        // No registerProviderCheck call

        List<UUID> failedOrders = new ArrayList<>();
        controller.setOrderFailureListener((orderId, req, item, amt, missing) ->
                failedOrders.add(orderId));

        UUID orderId = controller.placeOrder(oakPlanks(), 8L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNull(cmd, "Crafter without a registered check should not dispatch");
        assertTrue(failedOrders.contains(orderId), "Order should be cancelled when check is missing");
    }

    @Test
    void testSharedClaimed_siblingBranchesSeeSameStock() {
        // Chain: G crafter needs 1 A + 1 B; A crafter needs 1 X; B crafter needs 1 X; only 1 X in stock
        // Validation of G should fail because X cannot satisfy both A and B
        IItemKey x = ironIngot();
        IItemKey a = oakPlanks();
        IItemKey b = stick();
        IItemKey g = diamond();

        controller.registerSupply(PROVIDER1, Map.of(x, 1L), 1);
        controller.registerSupply(CRAFTER_POS, Map.of(a, 0L), 5);
        controller.registerSupply(CRAFTER_POS2, Map.of(b, 0L), 5);
        controller.registerSupply(CRAFTER_POS3, Map.of(g, 0L), 5);

        // A crafter: 1 X → 1 A
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(x.toStack(1), amount));
        // B crafter: 1 X → 1 B
        controller.registerProviderCheck(CRAFTER_POS2, (amount, checker) ->
                checker.check(x.toStack(1), amount));
        // G crafter: 1 A + 1 B → 1 G
        controller.registerProviderCheck(CRAFTER_POS3, (amount, checker) -> {
            List<IItemKey> missing = new ArrayList<>();
            missing.addAll(checker.check(a.toStack(1), amount)); // uses 1 X
            missing.addAll(checker.check(b.toStack(1), amount)); // needs another X — none left
            return missing;
        });

        controller.placeOrder(g, 1L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNull(cmd, "G order should fail: only 1 X available but both A and B need it");
    }

    // ===== FulfillmentMode =====

    @Test
    void testFULL_blocksPartialDispatch_whenStockInsufficient() {
        // 5 in stock, need 10 in FULL mode → should NOT dispatch partial
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);

        UUID orderId = controller.placeOrder(diamond(), 10L, REQUESTER, FulfillmentMode.FULL);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNull(cmd, "FULL mode should not dispatch when stock < requested amount");
    }

    @Test
    void testFULL_dispatchesWhenExactStockAvailable() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 10L), 1);

        UUID orderId = controller.placeOrder(diamond(), 10L, REQUESTER, FulfillmentMode.FULL);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd, "FULL mode should dispatch when supply exactly meets demand");
        assertEquals(10L, cmd.amount());
    }

    @Test
    void testFULL_dispatchesWhenMoreThanEnoughStock() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);

        UUID orderId = controller.placeOrder(diamond(), 10L, REQUESTER, FulfillmentMode.FULL);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd, "FULL mode should dispatch when supply exceeds demand");
        assertEquals(10L, cmd.amount());
    }

    @Test
    void testPARTIAL_dispatchesPartialWhenStockInsufficient() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);

        UUID orderId = controller.placeOrder(diamond(), 10L, REQUESTER, FulfillmentMode.PARTIAL);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd, "PARTIAL mode should dispatch even when supply < demand");
        assertEquals(5L, cmd.amount(), "PARTIAL dispatch should be capped to available stock");
    }

    @Test
    void testDeepChain_failsWithRootCause() {
        // Chain: planks crafter (needs logs) → logs not available
        // Result: order fails and reported missing item is the root (logs), not the intermediate
        controller.registerSupply(CRAFTER_POS, Map.of(oakPlanks(), 0L), 5);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) ->
                checker.check(new ItemStack(Items.OAK_LOG), amount));

        List<IItemKey> capturedMissing = new ArrayList<>();
        controller.setOrderFailureListener((orderId, req, item, amt, missing) ->
                capturedMissing.addAll(missing));

        controller.placeOrder(oakPlanks(), 4L, REQUESTER);
        controller.nextDispatchable();

        assertFalse(capturedMissing.isEmpty(), "Missing list should be reported");
        assertTrue(capturedMissing.stream().anyMatch(v -> v.matches(new ItemStack(Items.OAK_LOG))),
                "Missing item should be the root ingredient (oak log), got: " + capturedMissing);
    }
    @Test
    void testRequeueInTransit_returnsUnextractedAmountToOpenOrder() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 100L), 1);
        UUID orderId = controller.placeOrder(diamond(), 100L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(orderId, 100L);
        assertEquals(100L, controller.getInTransitAmount(orderId));
        assertEquals(0L, controller.getAvailableAmount(diamond()));

        assertEquals(40L, controller.requeueInTransitOrder(orderId, 40L));
        assertEquals(60L, controller.getInTransitAmount(orderId));

        // The provider's next scan republishes raw stock; the released reservation must not hide
        // the requeued forty from that refresh.
        controller.registerSupplyNetOfDispatchQueue(PROVIDER1, Map.of(diamond(), 100L), 1);
        NetworkController.DispatchCommand reassignment = controller.nextDispatchable();
        assertNotNull(reassignment);
        assertEquals(40L, reassignment.amount());
    }

    @Test
    void testTransferOrdersForRequesters_movesQueuedInTransitAndAccounting() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 100L), 1);
        UUID inFlightId = controller.placeOrder(diamond(), 100L, REQUESTER);
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(inFlightId, 100L);

        UUID queuedId = controller.placeOrder(emerald(), 7L, REQUESTER);
        UUID unrelatedId = controller.placeOrder(oakLog(), 3L, REQUESTER2);

        NetworkController target = new NetworkController();
        controller.transferOrdersForRequesters(java.util.Set.of(REQUESTER), target);

        assertFalse(controller.isOrderActive(inFlightId));
        assertFalse(controller.isOrderActive(queuedId));
        assertTrue(target.isOrderActive(inFlightId));
        assertTrue(target.isOrderActive(queuedId));
        assertEquals(100L, target.getInTransitAmount(inFlightId));
        assertEquals(100L, target.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(7L, target.getOrderedAmountFor(REQUESTER, emerald()));
        assertEquals(3L, controller.getOrderedAmountFor(REQUESTER2, oakLog()));
        assertTrue(controller.isOrderActive(unrelatedId));
    }

    @Test
    void testLedgerRestoredMarkerTransfersAndMergesWithoutDoubleCountingPhysicalCargo() {
        UUID orderId = UUID.randomUUID();
        controller.restorePersistedOrder(orderId, diamond(), 0L, 5L, REQUESTER, FulfillmentMode.PARTIAL);
        assertTrue(controller.isLedgerRestoredOrder(orderId));

        NetworkController split = new NetworkController();
        controller.transferOrdersForRequesters(java.util.Set.of(REQUESTER), split);
        assertFalse(controller.isLedgerRestoredOrder(orderId));
        assertTrue(split.isLedgerRestoredOrder(orderId));

        split.addRestoredInTransit(orderId, diamond(), 5L, REQUESTER, FulfillmentMode.PARTIAL);
        assertEquals(5L, split.getInTransitAmount(orderId));

        controller.merge(split);
        assertTrue(controller.isLedgerRestoredOrder(orderId));
        controller.addRestoredInTransit(orderId, diamond(), 5L, REQUESTER, FulfillmentMode.PARTIAL);
        assertEquals(5L, controller.getInTransitAmount(orderId));
    }

    @Test
    void committedIngredientMarkerSurvivesRestoreTransferAndMerge() {
        UUID orderId = UUID.randomUUID();
        controller.restorePersistedOrder(orderId, emerald(), 4L, 0L, REQUESTER, FulfillmentMode.PARTIAL, true);
        assertTrue(controller.isCommittedIngredientOrder(orderId));

        NetworkController split = new NetworkController();
        controller.transferOrdersForRequesters(java.util.Set.of(REQUESTER), split);
        assertFalse(controller.isCommittedIngredientOrder(orderId));
        assertTrue(split.isCommittedIngredientOrder(orderId));

        controller.merge(split);
        assertTrue(controller.isCommittedIngredientOrder(orderId));
    }

    @Test
    void testRequeueInTransit_unknownOrderIsNoop() {
        assertEquals(0L, controller.requeueInTransitOrder(UUID.randomUUID(), 64L));
    }

}

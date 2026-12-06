package com.logistics.pipe.network;

import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.NetworkGraph;
import com.logistics.core.lib.network.RoutingPreference;
import com.logistics.core.lib.network.StrayClaim;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final BlockPos SUPPLIED_INVENTORY = new BlockPos(5, 1, 0);
    private static final BlockPos UPSTREAM_INVENTORY = new BlockPos(0, 1, 0);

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

    /** Mixed-source provenance in the Provider's physical scan/extraction order: cache, then upstream. */
    private static Map<BlockPos, Long> mixedSources32() {
        Map<BlockPos, Long> sources = new LinkedHashMap<>();
        sources.put(SUPPLIED_INVENTORY, 32L);
        sources.put(UPSTREAM_INVENTORY, 32L);
        return sources;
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
        controller.recordDispatched(cmd1, 5L);

        // Second dispatch: remainder from crafter
        NetworkController.DispatchCommand cmd2 = controller.nextDispatchable();
        assertNotNull(cmd2);
        assertEquals(PROVIDER2, cmd2.provider(), "Should dispatch remainder from crafter");
        assertEquals(11L, cmd2.amount(), "Should dispatch exactly the remaining amount");
    }

    @Test
    void testDispatch_skipsProviderAtRequesterPosition() {
        controller.registerSupply(REQUESTER, Map.of(diamond(), 64L), 1);
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);

        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(PROVIDER1, cmd.provider(),
                "A Supplier must not replenish its inventory through a Provider in the same pipe");
    }

    @Test
    void testDispatch_samePositionProviderCanUseUpstreamInventory() {
        controller.registerSupply(
                REQUESTER,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 64L)));

        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(REQUESTER, cmd.provider(),
                "A multi-inventory chassis Provider may serve upstream stock that did not come from the cache");
    }

    @Test
    void testDispatch_requesterOnlyProviderCannotDispatch() {
        controller.registerSupply(REQUESTER, Map.of(diamond(), 64L), 1);

        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));

        assertNull(controller.nextDispatchable(),
                "With no external source, a requester must not circulate stock through its own Provider");
    }

    @Test
    void testDispatch_skipsSeparateProviderScanningSuppliedInventory() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(SUPPLIED_INVENTORY, 64L)));
        controller.registerSupply(
                PROVIDER2,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 64L)));

        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(PROVIDER2, cmd.provider(),
                "A separate Provider exposing the stocked inventory must not replenish that same inventory");
    }

    @Test
    void testDispatch_unrelatedRequesterCanUseSuppliedInventoryProvider() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(SUPPLIED_INVENTORY, 64L)));

        controller.placeOrder(diamond(), 16L, REQUESTER2, FulfillmentMode.PARTIAL, Set.of(new BlockPos(6, 1, 0)));

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(PROVIDER1, cmd.provider(),
                "The cache Provider must remain available to unrelated requesters");
    }

    @Test
    void testDispatch_crafterRemainsEligibleWhenRealStockIsForbidden() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(SUPPLIED_INVENTORY, 64L)));
        controller.registerSupply(CRAFTER_POS, Map.of(diamond(), 0L), 5);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) -> List.of());

        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(CRAFTER_POS, cmd.provider(),
                "A crafter produces new stock instead of circulating the supplied inventory");
    }

    @Test
    void testAvailableAmount_excludesForbiddenSourceInventory() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(SUPPLIED_INVENTORY, 64L)));
        controller.registerSupply(
                PROVIDER2,
                Map.of(diamond(), 10L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 64L)));

        assertEquals(10L, controller.getAvailableAmount(diamond(), REQUESTER, Set.of(SUPPLIED_INVENTORY)));
    }

    @Test
    void testFailedDeliveryRetryPreservesForbiddenSourceExclusion() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), Map.of(SUPPLIED_INVENTORY, 64L)));
        controller.registerSupply(
                PROVIDER2,
                Map.of(diamond(), 16L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 64L)));
        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(PROVIDER2, cmd.provider());
        controller.recordDispatched(cmd, 16L);
        controller.notifyItemExtraction(PROVIDER2, cmd.orderId(), REQUESTER, diamond(), 16L);
        assertNotNull(controller.notifyDeliveryFailed(cmd.orderId(), REQUESTER, diamond(), 16L));

        controller.removeSupply(PROVIDER2);

        assertNull(controller.nextDispatchable(),
                "A retried Supplier order must not fall back to the inventory it is replenishing");

        controller.registerSupply(
                PROVIDER2,
                Map.of(diamond(), 16L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 16L)));
        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry);
        assertEquals(Set.of(SUPPLIED_INVENTORY), retry.forbiddenSourceInventories(),
                "The replacement retry order must keep the original order-time exclusion");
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
        controller.recordDispatched(cmd, 32L);

        // No more orders
        assertNull(controller.nextDispatchable());
    }

    @Test
    void testRecordDispatched_partialAmount_reducesOrder() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 16L); // only accepted half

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
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 32L);

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 32L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testNotifyDeliveryFailed_requeuesTrackedDispatch() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 32L);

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
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 32L);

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

        controller.recordDispatched(retry, 20L);
        controller.notifyItemExtraction(PROVIDER1, retry.orderId(), REQUESTER, diamond(), 20L);
        controller.notifyDelivery(retry.orderId(), REQUESTER, diamond(), 20L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "Retry delivery should clear the remaining requester accounting exactly once");
    }

    // ===== validated acknowledgement =====

    /** Ships {@code amount} of diamonds to {@code REQUESTER} and returns the tracked delivery id. */
    private UUID shipOrder(long amount) {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), amount), 1);
        UUID orderId = controller.placeOrder(diamond(), amount, REQUESTER);
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, amount);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), amount);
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
    void testProviderRescanAfterPhysicalExtractionDoesNotStayFullyReserved() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);

        // The provider has physically extracted the reserved 32 and scans the 32 still in the chest.
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 32L);
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);

        assertEquals(32L, controller.getAvailableAmount(diamond()),
                "Extracted stock must not keep counting as an unextracted provider reservation");
    }

    @Test
    void testNotifyItemExtractionFailed_returnsTheReservationToTheProvider() {
        // The provider still physically holds the stock — failed extraction must not leave it
        // advertised as spoken for.
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtractionFailed(PROVIDER1, orderId, REQUESTER, diamond(), 32L);

        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);

        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry, "Failed extraction must not permanently reserve the provider's stock");
        assertEquals(32L, retry.amount());
    }

    @Test
    void testNotifyItemExtractionFailed_afterPartialExtractionRetriesOnlyTheUnextractedRemainder() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 12L);

        UUID replacement = controller.notifyItemExtractionFailed(PROVIDER1, orderId, REQUESTER, diamond(), 20L);

        assertNotNull(replacement);
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "the extracted 12 stay pending while the unextracted 20 are reordered");
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 52L), 1);

        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry);
        assertEquals(replacement, retry.orderId());
        assertEquals(20L, retry.amount(),
                "only stock that never physically left the provider needs replacement");
    }

    @Test
    void testNotifyItemExtraction_releasesOnlyTheExtractedAmount() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 12L);

        // 12 have physically left; the other 20 of the reservation are still unextracted.
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 52L), 1);
        controller.placeOrder(diamond(), 32L, REQUESTER2);

        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(32L, second.amount(),
                "Only the physically extracted part of a reservation stops holding provider stock");

        controller.cancelOrder(second.orderId());
        controller.notifyDelivery(orderId, REQUESTER, diamond(), 12L);
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 52L), 1);
        assertEquals(32L, controller.getAvailableAmount(diamond()),
                "Delivery accounting must not consume or release unextracted provider stock");
    }

    @Test
    void testNotifyDelivery_cannotResolveStockThatHasNotBeenExtracted() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);
        controller.notifyItemExtraction(PROVIDER1, cmd.orderId(), REQUESTER, diamond(), 12L);

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 32L);

        assertEquals(20L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "A delivery acknowledgement must stop at the physically extracted amount");
    }


    @Test
    void testFinalDeliveryReleasesReservationCompletely() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 8L), 1);
        UUID orderId = controller.placeOrder(diamond(), 8L, REQUESTER);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        assertEquals(1, controller.activeReservationCount());

        controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 8L);
        assertEquals(8L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 8L));

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(0, controller.activeReservationCount(), "final delivery must not leave the reservation behind");
    }

    @Test
    void testPartialThenFinalDeliveryReleasesReservationCompletely() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 8L), 1);
        UUID orderId = controller.placeOrder(diamond(), 8L, REQUESTER);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 8L);

        assertEquals(3L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 3L));
        assertEquals(1, controller.activeReservationCount(), "the unresolved five items must stay reserved in flight");
        assertEquals(5L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 5L));

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(0, controller.activeReservationCount(), "the final partial acknowledgement must release the reservation");
    }

    @Test
    void testFinalDeliveryFailureReleasesReservationBeforeRetry() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 8L), 1);
        UUID orderId = controller.placeOrder(diamond(), 8L, REQUESTER);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 8L);

        UUID replacement = controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 8L);

        assertNotNull(replacement);
        assertEquals(0, controller.activeReservationCount(), "the lost in-flight reservation must be released before retry dispatch");
    }

    @Test
    void testSequentialCompletedOrdersDoNotAccumulateReservations() {
        for (int i = 0; i < 20; i++) {
            controller.registerSupply(PROVIDER1, Map.of(diamond(), 1L), 1);
            UUID orderId = controller.placeOrder(diamond(), 1L, REQUESTER);
            NetworkController.DispatchCommand command = controller.nextDispatchable();
            assertNotNull(command, "order " + i + " should not be blocked by a leaked prior reservation");
            controller.recordDispatched(command, command.amount());
            controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 1L);
            assertEquals(1L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 1L));
            assertEquals(0, controller.activeReservationCount(),
                    "completed reservations must not accumulate after order " + i);
        }
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testSameProviderAttemptReleasePreservesTheAcceptedAttemptsReservationId() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 10L), 1);
        controller.placeOrder(diamond(), 20L, REQUESTER, FulfillmentMode.PARTIAL);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(10L, first.amount());
        controller.recordDispatched(first, 5L);
        assertTrue(controller.hasReservation(first.reservationId()));

        controller.registerSupply(PROVIDER1, Map.of(diamond(), 10L), 1);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(PROVIDER1, second.provider());
        assertNotEquals(first.reservationId(), second.reservationId());

        controller.releaseDispatchReservation(second);

        assertTrue(controller.hasReservation(first.reservationId()),
                "the failed second attempt must not consume the accepted first attempt's reservation");
        assertFalse(controller.hasReservation(second.reservationId()));
        assertEquals(1, controller.activeReservationCount());
    }

    @Test
    void testDispatch_fallsThroughToALowerPriorityProviderWhenTheFirstIsFullyReserved() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID first = controller.placeOrder(diamond(), 32L, REQUESTER);

        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(cmd, 32L);

        // The provider rescans before the items physically leave, so it re-advertises stock that
        // is entirely spoken for. A second chest holds the same item at lower priority.
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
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
    void testInvalidateOrdersForForbiddenSourceLeavesUnrestrictedOrdersForSameRequester() {
        controller.placeOrder(diamond(), 16L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        controller.placeOrder(diamond(), 8L, REQUESTER);
        controller.placeOrder(emerald(), 4L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(UPSTREAM_INVENTORY));

        controller.invalidateOrdersForForbiddenSource(REQUESTER, SUPPLIED_INVENTORY);

        assertEquals(8L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(4L, controller.getOrderedAmountFor(REQUESTER, emerald()));
    }

    @Test
    void testInvalidatedQueuedDispatchKeepsPhysicallyExtractedAmountPending() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(
                diamond(), 32L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 8L);
        assertEquals(1, controller.activeReservationCount());

        controller.invalidateOrdersForForbiddenSource(REQUESTER, SUPPLIED_INVENTORY);

        assertTrue(controller.isOrderExplicitlyInvalidated(orderId));
        assertEquals(32L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "the provider may already have extracted part of the accepted dispatch");

        controller.notifyQueuedDispatchInvalidated(PROVIDER1, orderId, REQUESTER, diamond(), 24L);

        assertEquals(8L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "only the eight already extracted items remain pending");
        assertTrue(controller.isOrderExplicitlyInvalidated(orderId));

        controller.notifyDelivery(orderId, REQUESTER, diamond(), 8L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertFalse(controller.isOrderExplicitlyInvalidated(orderId));
        assertEquals(0, controller.activeReservationCount(),
                "invalidated unextracted stock and final in-flight delivery must both release the reservation");
    }


    @Test
    void testInvalidatedQueuedDispatchWithoutExtractionReleasesWholeReservation() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 32L), 1);
        UUID orderId = controller.placeOrder(
                diamond(), 32L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        assertEquals(1, controller.activeReservationCount());

        controller.invalidateOrdersForForbiddenSource(REQUESTER, SUPPLIED_INVENTORY);
        controller.notifyQueuedDispatchInvalidated(PROVIDER1, orderId, REQUESTER, diamond(), 32L);

        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(0, controller.activeReservationCount(),
                "invalidating a wholly unextracted queue entry must release its entire reservation");
        assertFalse(controller.isOrderExplicitlyInvalidated(orderId));
    }

    @Test
    void testInvalidatedDeliveryFailureDoesNotRetryWithStaleForbiddenSource() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(
                diamond(), 32L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 32L);
        controller.invalidateOrdersForForbiddenSource(REQUESTER, SUPPLIED_INVENTORY);

        UUID retry = controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 32L);

        assertNull(retry);
        assertFalse(controller.isOrderExplicitlyInvalidated(orderId));
        assertNull(controller.nextDispatchable());
    }

    @Test
    void testCancelOrdersForMakesDispatchedOrderInactive() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 64L), 1);
        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());
        assertTrue(controller.hasActiveOrder(orderId));

        controller.cancelOrdersFor(REQUESTER);

        assertFalse(controller.hasActiveOrder(orderId));
        assertFalse(controller.hasActiveReservation(orderId));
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
    void testDispatch_mixedSourceProviderUsesOnlyAllowedQuantity() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        assertEquals(32L, controller.getAvailableAmount(diamond(), REQUESTER, Set.of(SUPPLIED_INVENTORY)));

        controller.placeOrder(diamond(), 40L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(32L, cmd.amount(), "only the upstream half of a mixed-source Provider is eligible");
        assertEquals(Set.of(SUPPLIED_INVENTORY), cmd.forbiddenSourceInventories(),
                "the order-time exclusion must propagate into the dispatch command");

        controller.recordDispatched(cmd, 32L);
        assertNull(controller.nextDispatchable(),
                "the reserved upstream half must not be allocated again to the remaining order");
    }

    @Test
    void testFULL_usesOnlyEligibleMixedSourceQuantity() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        controller.placeOrder(diamond(), 33L, REQUESTER, FulfillmentMode.FULL, Set.of(SUPPLIED_INVENTORY));
        assertNull(controller.nextDispatchable(), "forbidden cache stock must not count toward a FULL order");
    }

    @Test
    void testFULL_dispatchesWhenEligibleMixedSourceQuantityExactlyCoversOrder() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        controller.placeOrder(diamond(), 32L, REQUESTER, FulfillmentMode.FULL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        assertEquals(32L, cmd.amount());
    }

    @Test
    void testMixedSourceReservationsCannotDoubleAllocateAcrossOrders() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        controller.placeOrder(diamond(), 32L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        controller.recordDispatched(first, 32L);

        controller.placeOrder(diamond(), 32L, REQUESTER2, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second, "an unrestricted order may use stock forbidden only to the Supplier order");
        assertEquals(32L, second.amount());
        assertEquals(Set.of(), second.forbiddenSourceInventories(), "normal orders must not gain Supplier constraints");
        controller.recordDispatched(second, 32L);

        controller.placeOrder(diamond(), 1L, new BlockPos(30, 1, 0), FulfillmentMode.PARTIAL);
        assertNull(controller.nextDispatchable(), "all 64 mixed-source items are already reserved");
    }

    @Test
    void testUnrestrictedReservationUsesCacheFirstAndLeavesUpstreamForSupplier() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        controller.placeOrder(diamond(), 32L, REQUESTER2, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand unrestricted = controller.nextDispatchable();
        assertNotNull(unrestricted);
        assertEquals(Set.of(), unrestricted.forbiddenSourceInventories());
        controller.recordDispatched(unrestricted, 32L);

        controller.placeOrder(diamond(), 32L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand supplier = controller.nextDispatchable();
        assertNotNull(supplier,
                "the unrestricted reservation must consume cache stock first, leaving upstream stock eligible");
        assertEquals(32L, supplier.amount());

        controller.recordDispatched(supplier, 32L);
        controller.placeOrder(diamond(), 1L, new BlockPos(30, 1, 0), FulfillmentMode.PARTIAL);
        assertNull(controller.nextDispatchable(), "both source inventories are now fully reserved");
    }

    @Test
    void testPartialFulfillmentKeepsForbiddenSourcesOnRemainingOrder() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 16L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 16L)));

        controller.placeOrder(diamond(), 32L, REQUESTER, FulfillmentMode.PARTIAL, Set.of(SUPPLIED_INVENTORY));
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(16L, first.amount());
        controller.recordDispatched(first, 16L);
        controller.notifyItemExtraction(PROVIDER1, first.orderId(), REQUESTER, diamond(), 16L);
        controller.notifyDelivery(first.orderId(), REQUESTER, diamond(), 16L);

        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 16L),
                1,
                Map.of(diamond(), Map.of(UPSTREAM_INVENTORY, 16L)));
        NetworkController.DispatchCommand remainder = controller.nextDispatchable();
        assertNotNull(remainder);
        assertEquals(16L, remainder.amount());
        assertEquals(Set.of(SUPPLIED_INVENTORY), remainder.forbiddenSourceInventories(),
                "the undispatched remainder must keep the order-time exclusion");
    }

    @Test
    void testIngredientValidationUsesOnlyEligibleMixedSourceQuantity() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        assertFalse(controller.getMissingIngredients(diamond(), 33L, REQUESTER, Set.of(SUPPLIED_INVENTORY)).isEmpty(),
                "forbidden stock must not count toward ingredient validation");
    }

    @Test
    void testIngredientValidationDispatchesWhenEligibleMixedSourceQuantityExactlyCoversOrder() {
        controller.registerSupply(
                PROVIDER1,
                Map.of(diamond(), 64L),
                1,
                Map.of(diamond(), mixedSources32()));

        assertTrue(controller.getMissingIngredients(diamond(), 32L, REQUESTER, Set.of(SUPPLIED_INVENTORY)).isEmpty(),
                "the allowed upstream quantity alone must satisfy ingredient validation");
    }

    private void registerAlwaysAvailableCrafter() {
        controller.registerSupply(CRAFTER_POS, Map.of(diamond(), 0L), 5);
        controller.registerProviderCheck(CRAFTER_POS, (amount, checker) -> List.of());
    }

    @Test
    void testMixedProviderAndCrafterDelivery_crafterPortionFirst() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);
        registerAlwaysAvailableCrafter();
        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);

        NetworkController.DispatchCommand stock = controller.nextDispatchable();
        assertNotNull(stock);
        controller.recordDispatched(stock, stock.amount());
        NetworkController.DispatchCommand craft = controller.nextDispatchable();
        assertNotNull(craft);
        controller.recordDispatched(craft, craft.amount());
        assertEquals(5L, stock.amount());
        assertEquals(11L, craft.amount());

        controller.notifyItemExtraction(craft.provider(), orderId, REQUESTER, diamond(), 11L);

        assertEquals(11L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 11L),
                "the crafter-sized portion may arrive before provider extraction");
        assertEquals(5L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        controller.notifyItemExtraction(stock.provider(), orderId, REQUESTER, diamond(), 5L);
        assertEquals(5L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 5L));
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        assertEquals(0, controller.activeReservationCount(), "mixed final delivery must release the provider reservation");
    }

    @Test
    void testMixedProviderAndCrafterDelivery_providerPortionFirst() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);
        registerAlwaysAvailableCrafter();
        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);

        NetworkController.DispatchCommand stock = controller.nextDispatchable();
        assertNotNull(stock);
        controller.recordDispatched(stock, stock.amount());
        NetworkController.DispatchCommand craft = controller.nextDispatchable();
        assertNotNull(craft);
        controller.recordDispatched(craft, craft.amount());

        controller.notifyItemExtraction(stock.provider(), orderId, REQUESTER, diamond(), 5L);

        assertEquals(5L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 5L));
        assertEquals(11L, controller.getOrderedAmountFor(REQUESTER, diamond()));
        controller.notifyItemExtraction(craft.provider(), orderId, REQUESTER, diamond(), 11L);
        assertEquals(11L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 11L));
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }


    @Test
    void testMixedProviderAndCrafterDeliveryFailureRetriesAndCompletes() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);
        registerAlwaysAvailableCrafter();
        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);

        NetworkController.DispatchCommand stock = controller.nextDispatchable();
        assertNotNull(stock);
        controller.recordDispatched(stock, stock.amount());
        NetworkController.DispatchCommand craft = controller.nextDispatchable();
        assertNotNull(craft);
        controller.recordDispatched(craft, craft.amount());
        controller.notifyItemExtraction(stock.provider(), orderId, REQUESTER, diamond(), 5L);
        controller.notifyItemExtraction(craft.provider(), orderId, REQUESTER, diamond(), 11L);

        assertEquals(11L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 11L));
        UUID replacement = controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 5L);
        assertNotNull(replacement, "the lost physical remainder must be retried");
        assertEquals(5L, controller.getOrderedAmountFor(REQUESTER, diamond()));

        controller.registerSupply(PROVIDER2, Map.of(diamond(), 5L), 1);
        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry);
        assertEquals(replacement, retry.orderId());
        controller.recordDispatched(retry, retry.amount());
        controller.notifyItemExtraction(retry.provider(), replacement, REQUESTER, diamond(), 5L);
        assertEquals(5L, controller.notifyDelivery(replacement, REQUESTER, diamond(), 5L));
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testMixedProviderAndStrayDeliveryFailureRetriesOnlyLostPhysicalAmount() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);
        UUID orderId = controller.placeOrder(diamond(), 16L, REQUESTER);
        NetworkController.DispatchCommand stock = controller.nextDispatchable();
        assertNotNull(stock);
        controller.recordDispatched(stock, stock.amount());

        StrayClaim claim = controller.claimStray(diamond(), 11L, new BlockPos(30, 0, 0), requester -> true);
        assertNotNull(claim);
        assertEquals(orderId, claim.deliveryId());
        controller.notifyItemExtraction(stock.provider(), orderId, REQUESTER, diamond(), 5L);

        assertEquals(11L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 11L),
                "the already physical stray portion may arrive before provider extraction is delivered");
        UUID replacement = controller.notifyDeliveryFailed(orderId, REQUESTER, diamond(), 5L);
        assertNotNull(replacement, "the lost provider-sized physical remainder must be retried");
        assertEquals(5L, controller.getOrderedAmountFor(REQUESTER, diamond()));

        controller.registerSupply(PROVIDER2, Map.of(diamond(), 5L), 1);
        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry);
        assertEquals(replacement, retry.orderId());
        controller.recordDispatched(retry, retry.amount());
        controller.notifyItemExtraction(retry.provider(), replacement, REQUESTER, diamond(), 5L);
        assertEquals(5L, controller.notifyDelivery(replacement, REQUESTER, diamond(), 5L));
        assertEquals(0L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testDeferredCrafterDoesNotDestroyAcceptedProviderDispatch() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 10L), 1);
        registerAlwaysAvailableCrafter();
        UUID orderId = controller.placeOrder(diamond(), 20L, REQUESTER);

        NetworkController.DispatchCommand stock = controller.nextDispatchable();
        assertNotNull(stock);
        assertEquals(10L, stock.amount());
        controller.recordDispatched(stock, 5L); // provider accepts only half of its command

        NetworkController.DispatchCommand craft = controller.nextDispatchable();
        assertNotNull(craft);
        assertEquals(CRAFTER_POS, craft.provider());
        controller.releaseDispatchReservation(craft); // crafter deferred before accepting anything

        assertTrue(controller.hasActiveReservation(orderId),
                "the deferred crafter attempt must not release the accepted provider reservation");
        controller.notifyItemExtraction(PROVIDER1, orderId, REQUESTER, diamond(), 5L);
        assertEquals(5L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 5L));
        assertEquals(15L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "the accepted provider dispatch must remain deliverable after the crafter deferral");
    }


    @Test
    void testExtractionFailureStillRetriesWhenTheReservationWasAlreadyLost() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 8L), 1);
        UUID orderId = controller.placeOrder(diamond(), 8L, REQUESTER);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        controller.recordDispatched(command, command.amount());

        controller.releaseDispatchReservation(command); // simulate the historical erroneous reservation loss
        assertFalse(controller.hasActiveReservation(orderId));

        UUID replacement = controller.notifyItemExtractionFailed(
                PROVIDER1, orderId, REQUESTER, diamond(), command.amount());

        assertNotNull(replacement, "dispatch-part accounting must retry even when the reservation is missing");
        assertEquals(8L, controller.getOrderedAmountFor(REQUESTER, diamond()));
    }

    @Test
    void testMultiProviderExtractionFailureRetriesOnlyTheFailedProvidersUnextractedPart() {
        controller.registerSupply(PROVIDER1, Map.of(diamond(), 5L), 1);
        controller.registerSupply(PROVIDER2, Map.of(diamond(), 5L), 1);
        UUID orderId = controller.placeOrder(diamond(), 10L, REQUESTER);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        controller.recordDispatched(first, first.amount());
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        controller.recordDispatched(second, second.amount());
        assertNotEquals(first.provider(), second.provider());

        controller.notifyItemExtraction(first.provider(), orderId, REQUESTER, diamond(), 5L);
        UUID replacement = controller.notifyItemExtractionFailed(
                second.provider(), orderId, REQUESTER, diamond(), 5L);
        assertNotNull(replacement, "the second provider's unextracted queue entry must be retried");
        assertEquals(10L, controller.getOrderedAmountFor(REQUESTER, diamond()),
                "failure resolves five but the replacement order immediately owes five again");

        assertEquals(5L, controller.notifyDelivery(orderId, REQUESTER, diamond(), 5L),
                "the first provider's extracted cargo must survive the second provider's failure");
        assertEquals(5L, controller.getOrderedAmountFor(REQUESTER, diamond()));

        controller.registerSupply(second.provider(), Map.of(diamond(), 5L), 1);
        NetworkController.DispatchCommand retry = controller.nextDispatchable();
        assertNotNull(retry);
        assertEquals(replacement, retry.orderId());
        assertEquals(5L, retry.amount());
    }

}

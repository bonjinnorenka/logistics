package com.logistics.pipe.network;

import com.logistics.core.lib.network.CrafterBufferState;
import com.logistics.core.lib.network.CrafterSnapshot;
import com.logistics.core.lib.network.DestinationCapacity;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.HopDistance;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Destination-capacity progress rules for ordinary committed orders. */
class NetworkControllerOrdinaryDestinationCapacityTest extends MinecraftTestEnvironment {
    private static final BlockPos PROVIDER = new BlockPos(0, 0, 0);
    private static final BlockPos REQUESTER_A = new BlockPos(0, 1, 0);
    private static final BlockPos REQUESTER_B = new BlockPos(10, 1, 0);
    private static final BlockPos INVENTORY_A = new BlockPos(0, 1, 1);
    private static final BlockPos INVENTORY_B = new BlockPos(10, 1, 1);
    private static final BlockPos SHARED_INVENTORY = new BlockPos(5, 1, 1);

    private IItemKey iron() {
        return new TestItemKey(Items.IRON_INGOT);
    }

    private IItemKey copper() {
        return new TestItemKey(Items.COPPER_INGOT);
    }

    private IItemKey egg() {
        return new TestItemKey(Items.EGG);
    }

    private NetworkController controller(AtomicLong capacity) {
        return new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> new DestinationCapacity(inventory, capacity.get()));
    }

    private NetworkController sharedInventoryController(AtomicLong capacity) {
        return new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> new DestinationCapacity(SHARED_INVENTORY, capacity.get()));
    }

    private void stock(NetworkController controller) {
        stock(controller, 512);
    }

    private void stock(NetworkController controller, long amount) {
        controller.registerSupply(PROVIDER, Map.of(iron(), amount), 1);
    }

    @Test
    void failedOrdinaryDeliveryDoesNotReshipWhileFullAndResumesAfterCapacityReturns() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = controller(capacity);
        stock(controller);
        UUID order = controller.placeOrder(iron(), 64, REQUESTER_A, FulfillmentMode.PARTIAL);

        NetworkController.DispatchCommand initial = controller.nextDispatchable();
        assertNotNull(initial);
        controller.recordDispatched(order, initial.amount(), initial.destinationKey());
        UUID replacement = controller.notifyDeliveryFailed(order, REQUESTER_A, iron(), 4);
        assertNotNull(replacement);

        capacity.set(0);
        for (int tick = 0; tick < 12_000; tick++) {
            assertNull(controller.nextDispatchable(),
                    "full ordinary destination dispatched at static tick " + tick);
        }
        assertTrue(controller.isOrderActive(replacement), "logical demand must survive capacity deferral");

        capacity.set(64);
        NetworkController.DispatchCommand resumed = controller.nextDispatchable();
        assertNotNull(resumed, "delivery must resume without a player reordering or rebuilding pipes");
        assertEquals(replacement, resumed.orderId());
        assertEquals(4, resumed.amount(),
                "the original sixty in-flight items still consume the reopened inventory capacity");
    }

    @Test
    void ordinaryInFlightDemandReservesDestinationCapacity() {
        AtomicLong capacity = new AtomicLong(10);
        NetworkController controller = controller(capacity);
        stock(controller);
        UUID firstOrder = controller.placeOrder(iron(), 8, REQUESTER_A, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(8, first.amount());
        controller.recordDispatched(firstOrder, first.amount(), first.destinationKey());

        controller.placeOrder(iron(), 8, REQUESTER_A, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(2, second.amount(), "eight already committed items leave only two more slots");
    }

    @Test
    void ordinaryFullOrderLargerThanDestinationShipsInCapacitySizedSlices() {
        AtomicLong capacity = new AtomicLong(4);
        NetworkController controller = controller(capacity);
        stock(controller);
        controller.placeOrder(iron(), 8, REQUESTER_A, FulfillmentMode.FULL);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command,
                "FULL limits supply commitment, not the physical size of one inventory insertion");
        assertEquals(4, command.amount());
    }

    @Test
    void ordinaryFullOrderDoesNotShipOneCapacitySliceWhenTotalSupplyIsInsufficient() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = controller(capacity);
        stock(controller, 64);
        controller.placeOrder(iron(), 100, REQUESTER_A, FulfillmentMode.FULL);

        assertNull(controller.nextDispatchable(),
                "one destination-sized slice of stock must not partially ship an unfulfillable FULL order");

        stock(controller, 100);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command, "the order may start once the whole logical supply is available");
        assertEquals(64, command.amount(), "physical delivery is still sliced by destination capacity");
    }

    @Test
    void independentRequesterPipesSharingOneInventoryShareItsCapacityBudget() {
        AtomicLong capacity = new AtomicLong(10);
        NetworkController controller = sharedInventoryController(capacity);
        stock(controller);
        UUID firstOrder = controller.placeOrder(iron(), 8, REQUESTER_A, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        controller.recordDispatched(firstOrder, first.amount(), first.destinationKey());

        controller.placeOrder(iron(), 8, REQUESTER_B, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(2, second.amount(),
                "the physical inventory identity, not the requester pipe identity, owns free capacity");
    }

    @Test
    void deliverableOrderToAnotherDestinationIsNotBlockedByAFullDestination() {
        NetworkController controller = new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> REQUESTER_A.equals(requester)
                        ? new DestinationCapacity(INVENTORY_A, 0)
                        : new DestinationCapacity(INVENTORY_B, 4));
        stock(controller);
        controller.placeOrder(iron(), 4, REQUESTER_A, FulfillmentMode.PARTIAL);
        UUID openOrder = controller.placeOrder(iron(), 4, REQUESTER_B, FulfillmentMode.PARTIAL);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command, "a full destination must not block unrelated deliverable demand");
        assertEquals(openOrder, command.orderId());
        assertEquals(4, command.amount());
    }

    @Test
    void strayCargoDoesNotBypassCapacityControl() {
        AtomicLong capacity = new AtomicLong(0);
        NetworkController controller = controller(capacity);
        stock(controller);
        controller.placeOrder(iron(), 4, REQUESTER_A, FulfillmentMode.PARTIAL);

        assertNull(controller.claimStray(iron(), 4, PROVIDER, requester -> true),
                "a full destination must not attract already loose cargo into the same loop");

        capacity.set(4);
        assertNotNull(controller.claimStray(iron(), 4, PROVIDER, requester -> true),
                "stray cargo may satisfy the order once the destination can accept it");
    }

    @Test
    void restoredOrdinaryInTransitDemandReservesPhysicalDestinationCapacity() {
        AtomicLong capacity = new AtomicLong(60);
        NetworkController controller = sharedInventoryController(capacity);
        stock(controller);
        UUID restored = UUID.randomUUID();
        controller.restorePersistedOrder(restored, iron(), 0, 60, REQUESTER_A, FulfillmentMode.PARTIAL);
        UUID replacement = controller.placeOrder(iron(), 4, REQUESTER_B, FulfillmentMode.PARTIAL);

        assertNull(controller.nextDispatchable(),
                "restored in-flight cargo must still consume shared physical capacity after restart");
        assertTrue(controller.isOrderActive(replacement));

        capacity.set(64);
        NetworkController.DispatchCommand resumed = controller.nextDispatchable();
        assertNotNull(resumed);
        assertEquals(replacement, resumed.orderId());
        assertEquals(4, resumed.amount());
    }

    @Test
    void differentItemsShareTheSamePhysicalInventoryCapacityBudget() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> new DestinationCapacity(SHARED_INVENTORY, capacity.get()));
        controller.registerSupply(PROVIDER, Map.of(iron(), 64L, copper(), 64L), 1);
        UUID ironOrder = controller.placeOrder(iron(), 1, REQUESTER_A, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand ironDispatch = controller.nextDispatchable();
        assertNotNull(ironDispatch);
        controller.recordDispatched(ironOrder, ironDispatch.amount(), ironDispatch.destinationKey());

        controller.placeOrder(copper(), 4, REQUESTER_B, FulfillmentMode.PARTIAL);
        assertNull(controller.nextDispatchable(),
                "one in-flight iron still consumes a whole physical slot that copper cannot share");

        controller.notifyDelivery(ironOrder, REQUESTER_A, iron(), 1);
        NetworkController.DispatchCommand copperDispatch = controller.nextDispatchable();
        assertNotNull(copperDispatch, "delivery settles the foreign item's slot reservation");
        assertEquals(4, copperDispatch.amount());
    }

    @Test
    void lowDestinationSlotLimitsIncreaseForeignInboundSlotConsumption() {
        AtomicLong capacity = new AtomicLong(24);
        NetworkController controller = new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> new DestinationCapacity(SHARED_INVENTORY, capacity.get(), 8));
        controller.registerSupply(PROVIDER, Map.of(iron(), 64L, egg(), 64L), 1);
        UUID ironOrder = controller.placeOrder(iron(), 17, REQUESTER_A, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand ironDispatch = controller.nextDispatchable();
        assertNotNull(ironDispatch);
        controller.recordDispatched(ironOrder, ironDispatch.amount(), ironDispatch.destinationKey());

        controller.placeOrder(egg(), 4, REQUESTER_B, FulfillmentMode.PARTIAL);
        assertNull(controller.nextDispatchable(),
                "seventeen iron occupy three slots in an eight-per-slot destination, leaving no egg slot");

        controller.notifyDelivery(ironOrder, REQUESTER_A, iron(), 17);
        NetworkController.DispatchCommand eggDispatch = controller.nextDispatchable();
        assertNotNull(eggDispatch, "delivery settles the foreign item's slot reservations");
        assertEquals(4, eggDispatch.amount());
    }

    @Test
    void blockedDestinationProbesAreSharedWithinATickAndRateLimitedAcrossTicks() {
        AtomicLong capacity = new AtomicLong(0);
        AtomicInteger probes = new AtomicInteger();
        NetworkController controller = new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> {
                    probes.incrementAndGet();
                    return new DestinationCapacity(inventory, capacity.get());
                });
        stock(controller);
        for (int i = 0; i < 128; i++) {
            controller.placeOrder(iron(), 4, REQUESTER_A, FulfillmentMode.PARTIAL);
        }

        controller.beginDispatchDrain(100);
        for (int i = 0; i < 128; i++) {
            assertNull(controller.nextDispatchable());
        }
        controller.endDispatchDrain();
        assertEquals(1, probes.get(), "128 identical blocked destinations must share one drain probe");

        controller.beginDispatchDrain(101);
        assertNull(controller.nextDispatchable());
        controller.endDispatchDrain();
        assertEquals(1, probes.get(), "a still-full destination must not be re-probed every tick");

        controller.beginDispatchDrain(110);
        assertNull(controller.nextDispatchable());
        controller.endDispatchDrain();
        assertEquals(2, probes.get(), "empty capacity is re-polled periodically for automatic recovery");
    }


    @Test
    void partialAcceptanceThenFailureSettlesOnlyTheRefusedRemainder() {
        AtomicLong capacity = new AtomicLong(4);
        NetworkController controller = controller(capacity);
        stock(controller);
        UUID order = controller.placeOrder(iron(), 4, REQUESTER_A, FulfillmentMode.PARTIAL);
        NetworkController.DispatchCommand initial = controller.nextDispatchable();
        assertNotNull(initial);
        controller.recordDispatched(order, initial.amount(), initial.destinationKey());

        controller.notifyDelivery(order, REQUESTER_A, iron(), 2);
        capacity.set(0);
        UUID replacement = controller.notifyDeliveryFailed(order, REQUESTER_A, iron(), 2);
        assertNotNull(replacement, "the refused remainder must become precise logical demand");
        assertNull(controller.nextDispatchable(), "no replacement may ship while the destination is full");

        capacity.set(2);
        NetworkController.DispatchCommand resumed = controller.nextDispatchable();
        assertNotNull(resumed);
        assertEquals(replacement, resumed.orderId());
        assertEquals(2, resumed.amount(), "the two accepted items remain settled and are not reordered");
    }


    @Test
    void craftingCapacitySlicesAreRoundedDownToWholeRecipeBatches() {
        AtomicLong capacity = new AtomicLong(6);
        NetworkController controller = controller(capacity);
        controller.registerSupply(PROVIDER, Map.of(iron(), 0L), 1);
        controller.registerProviderCheck(PROVIDER, (amount, checker) -> List.of());
        controller.registerCrafterSnapshot(PROVIDER, new CrafterSnapshot(
                PROVIDER, iron(), 4, List.of(), CrafterBufferState.UNLIMITED));
        controller.placeOrder(iron(), 8, REQUESTER_A, FulfillmentMode.PARTIAL);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(4, command.amount(),
                "six items of room must not consume two four-output batches for an eight-item order");
    }

    @Test
    void craftingWaitsForOneBatchOfDestinationRoomInsteadOfWastingSplitBatchOutput() {
        AtomicLong capacity = new AtomicLong(2);
        NetworkController controller = controller(capacity);
        controller.registerSupply(PROVIDER, Map.of(iron(), 0L), 1);
        controller.registerProviderCheck(PROVIDER, (amount, checker) -> List.of());
        controller.registerCrafterSnapshot(PROVIDER, new CrafterSnapshot(
                PROVIDER, iron(), 4, List.of(), CrafterBufferState.UNLIMITED));
        controller.placeOrder(iron(), 8, REQUESTER_A, FulfillmentMode.PARTIAL);

        assertNull(controller.nextDispatchable(),
                "a two-item capacity slice must not consume a four-output recipe batch");

        capacity.set(4);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command, "production starts once one full batch fits the destination");
        assertEquals(4, command.amount());
    }

    @Test
    void ordinaryFullDynamicProviderIsValidatedForWholeOrderBeforeCapacitySizedSlice() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = controller(capacity);
        AtomicLong probedAmount = new AtomicLong();
        controller.registerSupply(PROVIDER, Map.of(iron(), 0L), 1);
        controller.registerProviderCheck(PROVIDER, (amount, checker) -> {
            probedAmount.set(amount);
            return amount <= 64 ? List.of() : List.of(iron());
        });

        UUID order = controller.placeOrder(iron(), 100, REQUESTER_A, FulfillmentMode.FULL);
        assertNull(controller.nextDispatchable(),
                "a FULL order must not start a capacity-sized slice its crafter cannot complete");
        assertEquals(100, probedAmount.get());
        assertFalse(controller.isOrderActive(order), "the unfulfillable FULL order keeps existing cancellation semantics");
    }

}

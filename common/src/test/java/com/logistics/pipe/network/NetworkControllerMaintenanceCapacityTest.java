package com.logistics.pipe.network;

import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.HopDistance;
import com.logistics.core.lib.network.OrderPurpose;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Destination-capacity progress rules for provider-backed stock maintenance. */
class NetworkControllerMaintenanceCapacityTest extends MinecraftTestEnvironment {
    private static final BlockPos PROVIDER_A = new BlockPos(0, 0, 0);
    private static final BlockPos PROVIDER_B = new BlockPos(10, 0, 0);
    private static final BlockPos SUPPLIER_A = new BlockPos(0, 1, 0);
    private static final BlockPos SUPPLIER_B = new BlockPos(10, 1, 0);
    private static final BlockPos INVENTORY_A = new BlockPos(0, 1, 1);
    private static final BlockPos INVENTORY_B = new BlockPos(10, 1, 1);

    private IItemKey iron() {
        return new TestItemKey(Items.IRON_INGOT);
    }

    private IItemKey copper() {
        return new TestItemKey(Items.COPPER_INGOT);
    }

    private NetworkController controller(AtomicLong capacity) {
        return new NetworkController(HopDistance.UNKNOWN,
                (requester, inventory, item) -> new com.logistics.core.lib.network.DestinationCapacity(
                        inventory, capacity.get()));
    }

    private void maintenanceWarehouses(NetworkController controller) {
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 64L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 132L), 1, Map.of(iron(), Map.of(INVENTORY_B, 132L)));
    }

    private UUID supplierOrder(NetworkController controller, long amount) {
        return controller.placeOrder(iron(), amount, SUPPLIER_A, FulfillmentMode.PARTIAL,
                OrderPurpose.SUPPLIER, INVENTORY_A);
    }

    @Test
    void failedMaintenanceReplenishmentStopsWhileDestinationHasNoCapacityAndResumesWhenItOpens() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        UUID order = supplierOrder(controller, 64);

        NetworkController.DispatchCommand initial = controller.nextDispatchable();
        assertNotNull(initial);
        assertEquals(64, initial.amount());
        controller.recordDispatched(order, 64);

        UUID replacement = controller.notifyDeliveryFailed(order, SUPPLIER_A, iron(), 4);
        assertNotNull(replacement);
        capacity.set(0);
        assertNull(controller.nextDispatchable(),
                "a full maintenance destination must defer replacement dispatch instead of re-shipping returned surplus");
        assertTrue(controller.isOrderActive(replacement), "capacity deferral must not cancel the replacement demand");

        capacity.set(64);
        NetworkController.DispatchCommand resumed = controller.nextDispatchable();
        assertNotNull(resumed, "the replacement must resume automatically when destination room returns");
        assertEquals(replacement, resumed.orderId());
        assertEquals(4, resumed.amount(),
                "the original 60 in-flight items consume the other 60 slots of the reopened destination");
    }

    @Test
    void restoredInTransitMaintenanceDemandReservesDestinationCapacityAfterRestart() {
        AtomicLong capacity = new AtomicLong(60);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        UUID restored = UUID.randomUUID();
        controller.restorePersistedOrder(restored, iron(), 0, 60, SUPPLIER_A,
                FulfillmentMode.PARTIAL, false, OrderPurpose.SUPPLIER, INVENTORY_A);
        UUID replacement = supplierOrder(controller, 4);

        assertNull(controller.nextDispatchable(),
                "a restored in-flight maintenance delivery must still consume destination capacity after restart");
        assertTrue(controller.isOrderActive(replacement));

        capacity.set(64);
        NetworkController.DispatchCommand resumed = controller.nextDispatchable();
        assertNotNull(resumed);
        assertEquals(replacement, resumed.orderId());
        assertEquals(4, resumed.amount());
    }

    @Test
    void fullDestinationCanRemainBlockedForTwelveThousandTicksAndStillResume() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        UUID order = supplierOrder(controller, 64);
        NetworkController.DispatchCommand initial = controller.nextDispatchable();
        assertNotNull(initial);
        controller.recordDispatched(order, initial.amount());
        UUID replacement = controller.notifyDeliveryFailed(order, SUPPLIER_A, iron(), 4);
        assertNotNull(replacement);

        capacity.set(0);
        for (int tick = 0; tick < 12_000; tick++) {
            assertNull(controller.nextDispatchable(), "capacity-blocked demand dispatched at static tick " + tick);
        }
        assertTrue(controller.isOrderActive(replacement));

        capacity.set(64);
        NetworkController.DispatchCommand resumed = controller.nextDispatchable();
        assertNotNull(resumed);
        assertEquals(replacement, resumed.orderId());
        assertEquals(4, resumed.amount());
    }

    @Test
    void partialDestinationCapacityCapsPartialMaintenanceDispatch() {
        AtomicLong capacity = new AtomicLong(4);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        supplierOrder(controller, 64);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(4, command.amount());
    }

    @Test
    void fullModeMaintenanceWaitsForTheWholeDestinationCapacity() {
        AtomicLong capacity = new AtomicLong(4);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        controller.placeOrder(iron(), 8, SUPPLIER_A, FulfillmentMode.FULL,
                OrderPurpose.SUPPLIER, INVENTORY_A);

        assertNull(controller.nextDispatchable());
        capacity.set(8);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(8, command.amount());
    }

    @Test
    void concurrentInFlightOrdersCannotSpendTheSameDestinationCapacityTwice() {
        AtomicLong capacity = new AtomicLong(10);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        UUID firstOrder = supplierOrder(controller, 8);
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(8, first.amount());
        controller.recordDispatched(firstOrder, 8);

        supplierOrder(controller, 8);
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(2, second.amount(), "eight already committed items leave only two more slots");
    }

    @Test
    void inFlightOtherItemsConservativelyConsumeSharedInventoryCapacity() {
        AtomicLong capacity = new AtomicLong(10);
        NetworkController controller = controller(capacity);
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L, copper(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 64L, copper(), 64L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 132L, copper(), 132L), 1,
                Map.of(iron(), Map.of(INVENTORY_B, 132L), copper(), Map.of(INVENTORY_B, 132L)));

        UUID ironOrder = supplierOrder(controller, 8);
        NetworkController.DispatchCommand ironDispatch = controller.nextDispatchable();
        assertNotNull(ironDispatch);
        controller.recordDispatched(ironOrder, ironDispatch.amount());

        controller.placeOrder(copper(), 8, SUPPLIER_A, FulfillmentMode.PARTIAL,
                OrderPurpose.SUPPLIER, INVENTORY_A);
        assertNull(controller.nextDispatchable(),
                "a partial foreign stack still reserves a whole physical slot copper cannot share");

        controller.notifyDelivery(ironOrder, SUPPLIER_A, iron(), 8);
        NetworkController.DispatchCommand copperDispatch = controller.nextDispatchable();
        assertNotNull(copperDispatch, "delivery settles the foreign item's slot reservation");
        assertEquals(8, copperDispatch.amount());
    }

    @Test
    void maintenanceReplenishmentCanStopAndResumeRepeatedly() {
        AtomicLong capacity = new AtomicLong(64);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);

        for (int cycle = 0; cycle < 3; cycle++) {
            capacity.set(64);
            UUID order = supplierOrder(controller, 4);
            NetworkController.DispatchCommand initial = controller.nextDispatchable();
            assertNotNull(initial, "cycle " + cycle + " initial dispatch");
            controller.recordDispatched(order, initial.amount());

            capacity.set(0);
            UUID replacement = controller.notifyDeliveryFailed(order, SUPPLIER_A, iron(), 4);
            assertNotNull(replacement);
            for (int tick = 0; tick < 100; tick++) {
                assertNull(controller.nextDispatchable(),
                        "cycle " + cycle + " dispatched while the destination was full at tick " + tick);
            }
            assertTrue(controller.isOrderActive(replacement));

            capacity.set(64);
            NetworkController.DispatchCommand resumed = controller.nextDispatchable();
            assertNotNull(resumed, "cycle " + cycle + " did not resume when capacity returned");
            assertEquals(replacement, resumed.orderId());
            assertEquals(4, resumed.amount());
            controller.recordDispatched(replacement, resumed.amount());
            controller.notifyDelivery(replacement, SUPPLIER_A, iron(), resumed.amount());
        }
    }

    @Test
    void ordinaryRequesterDispatchStopsWhileDestinationHasNoCapacityAndResumesWhenItOpens() {
        AtomicLong capacity = new AtomicLong(0);
        NetworkController controller = controller(capacity);
        maintenanceWarehouses(controller);
        UUID order = controller.placeOrder(iron(), 4, SUPPLIER_A, FulfillmentMode.PARTIAL);

        assertNull(controller.nextDispatchable(),
                "a full ordinary-order destination must defer dispatch instead of re-shipping returned stock");
        assertTrue(controller.isOrderActive(order), "capacity deferral must not cancel the logical demand");

        capacity.set(4);
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command, "the order must resume automatically when destination room returns");
        assertEquals(4, command.amount());
    }
}

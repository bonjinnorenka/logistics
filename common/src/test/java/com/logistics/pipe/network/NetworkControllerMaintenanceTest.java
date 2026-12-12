package com.logistics.pipe.network;

import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.OrderPurpose;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Stock-maintenance cycle prevention rules for provider/supplier warehouses. */
class NetworkControllerMaintenanceTest extends MinecraftTestEnvironment {
    private static final BlockPos PROVIDER_A = new BlockPos(0, 0, 0);
    private static final BlockPos PROVIDER_B = new BlockPos(10, 0, 0);
    private static final BlockPos NORMAL_PROVIDER = new BlockPos(20, 0, 0);
    private static final BlockPos CRAFTER = new BlockPos(30, 0, 0);
    private static final BlockPos MIXED_PROVIDER = new BlockPos(60, 0, 0);
    private static final BlockPos PROVIDER_B2 = new BlockPos(70, 0, 0);
    private static final BlockPos BLOCK_CRAFTER = new BlockPos(80, 0, 0);
    private static final BlockPos SUPPLIER_A = new BlockPos(0, 1, 0);
    private static final BlockPos SUPPLIER_B = new BlockPos(10, 1, 0);
    private static final BlockPos SUPPLIER_C = new BlockPos(50, 1, 0);
    private static final BlockPos INVENTORY_A = new BlockPos(0, 2, 0);
    private static final BlockPos INVENTORY_B = new BlockPos(10, 2, 0);
    private static final BlockPos INVENTORY_C = new BlockPos(50, 2, 0);
    private static final BlockPos MACHINE_INVENTORY = new BlockPos(40, 2, 0);

    private NetworkController controller;

    @BeforeEach
    void setUp() {
        controller = new NetworkController();
    }

    private IItemKey iron() {
        return new TestItemKey(Items.IRON_INGOT);
    }

    private IItemKey copper() {
        return new TestItemKey(Items.COPPER_INGOT);
    }

    private IItemKey ironBlock() {
        return new TestItemKey(Items.IRON_BLOCK);
    }

    private void maintenanceWarehouse(
            BlockPos provider, BlockPos supplier, BlockPos inventory, long target, long stock) {
        controller.registerProviderInventoryCoverage(provider, Set.of(inventory));
        controller.registerSupplierMaintenance(supplier, inventory, Map.of(iron(), target));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                provider, Map.of(iron(), stock), 1, Map.of(iron(), Map.of(inventory, stock)));
    }

    private UUID supplierOrder(BlockPos supplier, BlockPos inventory, long amount) {
        return controller.placeOrder(iron(), amount, supplier, FulfillmentMode.PARTIAL,
                OrderPurpose.SUPPLIER, inventory);
    }

    @Test
    void maintenanceOrderCannotDrawFloorStockFromAnotherMaintenanceWarehouse() {
        maintenanceWarehouse(PROVIDER_A, SUPPLIER_A, INVENTORY_A, 4096, 4096);
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4096);

        supplierOrder(SUPPLIER_A, INVENTORY_A, 128);

        assertNull(controller.nextDispatchable(),
                "maintenance replenishment must not move target-floor stock between warehouses");
    }

    @Test
    void maintenanceOrderCanDrawOnlySurplusFromAnotherMaintenanceWarehouse() {
        maintenanceWarehouse(PROVIDER_A, SUPPLIER_A, INVENTORY_A, 4096, 4096);
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);

        UUID order = supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(PROVIDER_B, command.provider());
        assertEquals(104, command.amount(), "only stock above the source maintenance target is eligible");
        controller.recordDispatched(order, 104);
    }

    @Test
    void competingMaintenanceOrdersShareOneSurplus() {
        maintenanceWarehouse(PROVIDER_A, SUPPLIER_A, INVENTORY_A, 4096, 4096);
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);

        supplierOrder(SUPPLIER_A, INVENTORY_A, 100);
        supplierOrder(SUPPLIER_A, INVENTORY_A, 100);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(100, first.amount());
        controller.recordDispatched(first.orderId(), first.amount());

        NetworkController.DispatchCommand second = controller.nextDispatchable();
        assertNotNull(second);
        assertEquals(4, second.amount(), "the first reservation must consume the shared surplus");
    }

    @Test
    void duplicateSuppliersForOneInventoryDoNotAddTheirTargets() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 4200L), 1, Map.of(iron(), Map.of(INVENTORY_B, 4200L)));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(104, command.amount(), "two suppliers maintaining the same inventory share one 4096 floor");
    }

    @Test
    void coInstalledSuppliersOnOnePipeDoNotReplaceEachOthersTargets() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, "supplier-a", INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplierMaintenance(SUPPLIER_B, "supplier-b", INVENTORY_B, Map.of(iron(), 2048L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 4200L), 1, Map.of(iron(), Map.of(INVENTORY_B, 4200L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(104, command.amount(),
                "co-installed supplier modules merge by maximum target instead of overwriting each other");
    }

    @Test
    void surplusIsCalculatedPerInventoryBehindASharedProvider() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B, INVENTORY_C));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplierMaintenance(SUPPLIER_C, INVENTORY_C, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B,
                Map.of(iron(), 8400L),
                1,
                Map.of(iron(), Map.of(INVENTORY_B, 4200L, INVENTORY_C, 4200L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(208, command.amount(),
                "two inventories with 104 surplus each must not be collapsed into one shared floor subtraction");
    }

    @Test
    void duplicateProvidersForOneInventoryExposeOnePhysicalSurplus() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerProviderInventoryCoverage(PROVIDER_B2, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 4200L), 1, Map.of(iron(), Map.of(INVENTORY_B, 4200L)));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B2, Map.of(iron(), 4200L), 1, Map.of(iron(), Map.of(INVENTORY_B, 4200L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        controller.recordDispatched(first.orderId(), first.amount());
        NetworkController.DispatchCommand second = controller.nextDispatchable();
        long dispatched = first.amount() + (second == null ? 0 : second.amount());
        assertEquals(104, dispatched,
                "two provider pipes scanning the same inventory must not duplicate its physical surplus");
    }

    @Test
    void fullyQueueNettedCanonicalProviderDoesNotLetDuplicateResellTheSameSurplus() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerProviderInventoryCoverage(PROVIDER_B2, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(), 1, Map.of(iron(), Map.of(INVENTORY_B, 4200L)));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B2, Map.of(iron(), 4200L), 1, Map.of(iron(), Map.of(INVENTORY_B, 4200L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        assertNull(controller.nextDispatchable(),
                "a fully queue-netted canonical scan still owns the shared inventory's committed surplus");
    }

    @Test
    void queueNettedStockIsSubtractedFromSurplusOnlyOnce() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B,
                Map.of(iron(), 4100L),
                1,
                Map.of(iron(), Map.of(INVENTORY_B, 4200L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(4, command.amount(),
                "100 queue-netted items consume part of the 104 physical surplus without a second deduction");
    }

    @Test
    void normalRequesterMayStillDrawThroughMaintenanceFloor() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);

        controller.placeOrder(iron(), 500, SUPPLIER_A, FulfillmentMode.PARTIAL);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(500, command.amount(), "ordinary requests keep the existing unrestricted stock semantics");
    }

    @Test
    void consumptionSupplierMayStillDrawThroughMaintenanceFloor() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);

        supplierOrder(SUPPLIER_A, MACHINE_INVENTORY, 500);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(500, command.amount(), "machine supply is consumption, not warehouse stock maintenance");
    }


    @Test
    void consumptionSupplierCannotComeFromItsOwnInventory() {
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_A, Map.of(iron(), 64L), 1, Map.of(iron(), Map.of(MACHINE_INVENTORY, 64L)));

        supplierOrder(SUPPLIER_A, MACHINE_INVENTORY, 64);

        assertNull(controller.nextDispatchable(),
                "machine replenishment may draw through other floors but never out of its own input inventory");
    }

    @Test
    void consumptionSupplierCanUseOtherInventoryBehindSameProvider() {
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_A,
                Map.of(iron(), 128L),
                1,
                Map.of(iron(), Map.of(MACHINE_INVENTORY, 64L, INVENTORY_C, 64L)));

        supplierOrder(SUPPLIER_A, MACHINE_INVENTORY, 64);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(64, command.amount(),
                "the destination inventory is excluded without blocking unrelated stock behind the same provider");
    }

    @Test
    void maintenanceSupplierCanUseOtherInventoryBehindSameProvider() {
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A, INVENTORY_C));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_A,
                Map.of(iron(), 5064L),
                1,
                Map.of(iron(), Map.of(INVENTORY_A, 5000L, INVENTORY_C, 64L)));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 64);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(64, command.amount(),
                "self-replenishment prevention must not hide unrelated stock behind the same provider");
    }

    @Test
    void normalProviderIsPreferredToMaintenanceSurplusAndCraftingRemainsLast() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);
        controller.registerSupply(NORMAL_PROVIDER, Map.of(iron(), 64L), 1);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5);
        controller.registerProviderCheck(CRAFTER, (amount, checker) -> List.of());
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 64);

        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(NORMAL_PROVIDER, first.provider(), "unmanaged stock precedes managed surplus");
    }

    @Test
    void mixedProviderIsRankedByItsUnmanagedStock() {
        controller.registerProviderInventoryCoverage(MIXED_PROVIDER, Set.of(INVENTORY_B, INVENTORY_C));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                MIXED_PROVIDER,
                Map.of(iron(), 4232L),
                1,
                Map.of(iron(), Map.of(INVENTORY_B, 4200L, INVENTORY_C, 32L)));
        controller.registerSupply(NORMAL_PROVIDER, Map.of(iron(), 64L), 1);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 32);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(MIXED_PROVIDER, command.provider(),
                "unmanaged stock behind a mixed provider keeps normal-provider priority");
    }

    @Test
    void maintenanceOrderFallsBackToCraftingWhenManagedStockHasNoSurplus() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4096);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5);
        controller.registerProviderCheck(CRAFTER, (amount, checker) -> List.of());
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 64);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(CRAFTER, command.provider(), "floor stock must not masquerade as satisfiable supply");
    }


    @Test
    void productionIngredientsMayDrawThroughMaintenanceFloor() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4096);
        controller.registerSupply(CRAFTER, Map.of(copper(), 0L), 5);
        controller.registerProviderCheck(CRAFTER,
                (amount, checker) -> checker.check(new net.minecraft.world.item.ItemStack(Items.IRON_INGOT), amount));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(copper(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        controller.placeOrder(copper(), 64, SUPPLIER_A, FulfillmentMode.PARTIAL,
                OrderPurpose.SUPPLIER, INVENTORY_A);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(CRAFTER, command.provider(),
                "production consumption is not maintenance-to-maintenance stock movement");
    }

    @Test
    void supplierOrderCannotComeFromItsOwnInventoryEvenWhenItHasSurplus() {
        maintenanceWarehouse(PROVIDER_A, SUPPLIER_A, INVENTORY_A, 4096, 5000);
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4096);

        supplierOrder(SUPPLIER_A, INVENTORY_A, 64);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNull(command, "self-replenishment remains forbidden even above the maintenance target");
    }

    @Test
    void changedMaintenanceTargetImmediatelyChangesEligibleSurplus() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4199L));

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(1, command.amount(), "target updates are dynamic rather than pinned at order time");
    }

    @Test
    void clearingMaintenanceTargetImmediatelyRestoresUnrestrictedAvailability() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of());

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(500, command.amount(), "clearing a supplier config must not leave a stale floor");
    }

    @Test
    void removingDestinationProviderCoverageReclassifiesOrderAsConsumptionSupply() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4200);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of());

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(500, command.amount(), "a detached provider must not leave stale warehouse classification");
    }

    @Test
    void fullMaintenanceOrderUsesOnlyVisibleSurplusForAllOrNothing() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4160);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        controller.placeOrder(iron(), 128, SUPPLIER_A, FulfillmentMode.FULL,
                OrderPurpose.SUPPLIER, INVENTORY_A);

        assertNull(controller.nextDispatchable(),
                "FULL must not treat another warehouse's floor stock as available supply");

        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 4224L), 1, Map.of(iron(), Map.of(INVENTORY_B, 4224L)));
        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(128, command.amount(), "FULL dispatches once visible surplus covers the order");
    }

    @Test
    void infiniteModeHasNoTransferableSurplusBetweenMaintenanceWarehouses() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, Long.MAX_VALUE, 4200);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 64);

        assertNull(controller.nextDispatchable(),
                "INFINITE has no quantity-defined surplus, so maintenance stock is not transferable");
    }

    @Test
    void maintenanceMetadataMovesAcrossNetworkSplit() {
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));

        NetworkController split = new NetworkController();
        controller.transferOrdersForRequesters(Set.of(SUPPLIER_B, PROVIDER_B), split);

        split.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L));
        split.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        split.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 68L), 1, Map.of(iron(), Map.of(INVENTORY_B, 68L)));
        split.placeOrder(iron(), 64, SUPPLIER_A, FulfillmentMode.PARTIAL,
                OrderPurpose.SUPPLIER, INVENTORY_A);

        NetworkController.DispatchCommand command = split.nextDispatchable();
        assertNotNull(command);
        assertEquals(4, command.amount(), "split-off controller keeps the source inventory floor");
    }

    @Test
    void maintenanceMetadataSurvivesNetworkMerge() {
        NetworkController isolated = new NetworkController();
        isolated.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 64L));
        isolated.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));

        controller.merge(isolated);
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B, Map.of(iron(), 68L), 1, Map.of(iron(), Map.of(INVENTORY_B, 68L)));
        supplierOrder(SUPPLIER_A, INVENTORY_A, 64);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(4, command.amount(), "merged controller combines isolated maintenance registries");
    }


    @Test
    void restoredOrderKeepsSupplierMaintenanceMetadata() {
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        UUID orderId = UUID.randomUUID();

        controller.restoreOrderState(orderId, iron(), 8, 4, SUPPLIER_A,
                FulfillmentMode.PARTIAL, OrderPurpose.SUPPLIER, INVENTORY_A);

        assertTrue(controller.isSupplierOrder(orderId));
        assertTrue(controller.isStockMaintenanceOrder(orderId));
        assertEquals(INVENTORY_A, controller.getOrderDestinationInventory(orderId));
    }

    @Test
    void maintenanceFloorIsItemSpecific() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B,
                Map.of(iron(), 4096L, copper(), 500L),
                1,
                Map.of(
                        iron(), Map.of(INVENTORY_B, 4096L),
                        copper(), Map.of(INVENTORY_B, 500L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(copper(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        UUID order = controller.placeOrder(copper(), 500, SUPPLIER_A, FulfillmentMode.PARTIAL,
                OrderPurpose.SUPPLIER, INVENTORY_A);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(500, command.amount(), "an item with no maintenance target is not floor-restricted");
        controller.recordDispatched(order, 500);
    }

    @Test
    void extractionRevalidatesThePhysicalFloorAfterManualWithdrawal() {
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 4096L));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        UUID order = supplierOrder(SUPPLIER_A, INVENTORY_A, 500);

        assertEquals(104, controller.getMaintenanceExtractionLimit(
                order, INVENTORY_B, iron(), 500, 4200),
                "the physical source may export only the amount above its floor");
        assertEquals(0, controller.getMaintenanceExtractionLimit(
                order, INVENTORY_B, iron(), 500, 4090),
                "stock removed manually after admission must not let extraction erode the floor");
        assertEquals(0, controller.getMaintenanceExtractionLimit(
                order, INVENTORY_A, iron(), 500, 5000),
                "the supplier's own inventory is never a valid source");
    }

    @Test
    void providerProtectedStockCountsTowardTheMaintenanceFloor() {
        controller.registerProviderInventoryCoverage(PROVIDER_B, Set.of(INVENTORY_B));
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 64L));
        controller.registerSupplyNetOfDispatchQueueWithInventoryAmounts(
                PROVIDER_B,
                Map.of(iron(), 10L),
                1,
                Map.of(iron(), Map.of(INVENTORY_B, 10L)),
                Map.of(iron(), Map.of(INVENTORY_B, 74L)));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 10);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command);
        assertEquals(10, command.amount(),
                "64 mode-protected items already satisfy the floor, so 10 unprotected items are surplus");
    }

    @Test
    void extractionCapUsesPhysicalStockForFloorAndExtractableStockForMovement() {
        controller.registerSupplierMaintenance(SUPPLIER_B, INVENTORY_B, Map.of(iron(), 64L));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 64L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        UUID order = supplierOrder(SUPPLIER_A, INVENTORY_A, 10);

        assertEquals(10, controller.getMaintenanceExtractionLimit(
                order, INVENTORY_B, iron(), 10, 10, 74),
                "protected stock may satisfy the floor while unprotected stock moves");
        assertEquals(4, controller.getMaintenanceExtractionLimit(
                order, INVENTORY_B, iron(), 10, 10, 68),
                "physical surplus caps movement even when more stock is extractable");
        assertEquals(4, controller.getMaintenanceExtractionLimit(
                order, INVENTORY_B, iron(), 10, 4, 74),
                "provider extraction modes still cap how much can physically leave");
    }

    @Test
    void partialMaintenanceOrderShipsSurplusEvenWhenCraftingRemainderIsMissing() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4101);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5);
        controller.registerProviderCheck(CRAFTER,
                (amount, checker) -> checker.check(new net.minecraft.world.item.ItemStack(Items.COPPER_INGOT), amount));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        java.util.List<UUID> failed = new java.util.ArrayList<>();
        controller.setOrderFailureListener((orderId, requester, item, amount, missing) -> failed.add(orderId));

        UUID order = supplierOrder(SUPPLIER_A, INVENTORY_A, 10);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command, "PARTIAL maintenance may use the surplus that exists now");
        assertEquals(5, command.amount());
        assertTrue(failed.isEmpty(), "opportunistic maintenance replenishment must not be cancelled");
        assertTrue(controller.isOrderActive(order), "the order is not cancelled before available surplus ships");
    }

    @Test
    void fullMaintenanceOrderDoesNotShipPartialCraftWhenFloorStockIsOrderInvisible() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4096);
        controller.registerSupply(NORMAL_PROVIDER, Map.of(copper(), 5L), 1);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5);
        controller.registerProviderCheck(CRAFTER,
                (amount, checker) -> checker.check(new net.minecraft.world.item.ItemStack(Items.COPPER_INGOT), amount));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        java.util.List<UUID> failed = new java.util.ArrayList<>();
        controller.setOrderFailureListener((orderId, requester, item, amount, missing) -> failed.add(orderId));

        UUID order = controller.placeOrder(iron(), 10, SUPPLIER_A, FulfillmentMode.FULL,
                OrderPurpose.SUPPLIER, INVENTORY_A);

        assertNull(controller.nextDispatchable(),
                "floor stock invisible to this maintenance order must not make an uncraftable FULL order look satisfiable");
        assertTrue(failed.contains(order), "the unsatisfiable FULL order keeps existing failure semantics");
    }

    @Test
    void partialMaintenanceOrderCraftsTheFeasibleSliceWhenIngredientsAreShort() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4096);
        controller.registerSupply(NORMAL_PROVIDER, Map.of(copper(), 5L), 1);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5);
        controller.registerProviderCheck(CRAFTER,
                (amount, checker) -> checker.check(new net.minecraft.world.item.ItemStack(Items.COPPER_INGOT), amount));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        java.util.List<UUID> failed = new java.util.ArrayList<>();
        controller.setOrderFailureListener((orderId, requester, item, amount, missing) -> failed.add(orderId));

        UUID order = supplierOrder(SUPPLIER_A, INVENTORY_A, 10);

        NetworkController.DispatchCommand command = controller.nextDispatchable();
        assertNotNull(command, "PARTIAL maintenance may craft the slice current ingredients can support");
        assertEquals(CRAFTER, command.provider());
        assertEquals(5, command.amount());
        assertTrue(failed.isEmpty(), "a standing maintenance order must wait for the remaining ingredients");
        assertTrue(controller.isOrderActive(order));
    }

    @Test
    void maintenanceCraftingDoesNotRecycleTheReplenishedItemThroughARecipeCycle() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 9, 9);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5);
        controller.registerProviderCheck(CRAFTER,
                (amount, checker) -> checker.check(new net.minecraft.world.item.ItemStack(Items.IRON_BLOCK), (amount + 8) / 9));
        controller.registerSupply(BLOCK_CRAFTER, Map.of(ironBlock(), 0L), 5);
        controller.registerProviderCheck(BLOCK_CRAFTER,
                (amount, checker) -> checker.check(new net.minecraft.world.item.ItemStack(Items.IRON_INGOT), amount * 9));
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 9L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));

        supplierOrder(SUPPLIER_A, INVENTORY_A, 9);

        assertNull(controller.nextDispatchable(),
                "nine ingots compressed to a block and decompressed back must not count as new production");
    }

    @Test
    void cancellingQueuedMaintenanceRemainderDoesNotTerminalizeInFlightSurplus() {
        maintenanceWarehouse(PROVIDER_B, SUPPLIER_B, INVENTORY_B, 4096, 4101);
        controller.registerSupply(CRAFTER, Map.of(iron(), 0L), 5); // intentionally no provider check
        controller.registerSupplierMaintenance(SUPPLIER_A, INVENTORY_A, Map.of(iron(), 4096L));
        controller.registerProviderInventoryCoverage(PROVIDER_A, Set.of(INVENTORY_A));
        java.util.List<UUID> terminal = new java.util.ArrayList<>();
        controller.setTerminalOrderListener((orderId, state) -> terminal.add(orderId));

        UUID order = supplierOrder(SUPPLIER_A, INVENTORY_A, 10);
        NetworkController.DispatchCommand first = controller.nextDispatchable();
        assertNotNull(first);
        assertEquals(5, first.amount());
        controller.recordDispatched(order, first.amount());

        assertNull(controller.nextDispatchable(),
                "the malformed dynamic provider still fails the queued remainder");
        assertEquals(5, controller.getInTransitAmount(order),
                "the already accepted dispatch remains logically in flight");
        assertEquals(5, controller.activeReservedAmount(iron()),
                "cancellation of the queued remainder must not release the in-flight reservation");
        assertTrue(terminal.isEmpty(),
                "an order with cargo still in flight is not terminal and must stay in the restart ledger");

        controller.notifyDelivery(order, SUPPLIER_A, iron(), 5);
        assertEquals(List.of(order), terminal,
                "once the in-flight cargo is delivered the partially failed order can become terminal");
    }

}

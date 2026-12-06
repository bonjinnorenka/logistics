package com.logistics.pipe.network;

import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.IWorldView;
import com.logistics.core.lib.network.ItemRequest;
import com.logistics.core.lib.network.NetworkGraph;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Network-level consistency between controller acknowledgement clamping and job accounting. */
class PipeNetworkJobAccountingTest extends MinecraftTestEnvironment {

    private static final BlockPos PROVIDER = new BlockPos(0, 0, 0);
    private static final BlockPos DESTINATION = new BlockPos(5, 0, 0);

    private PipeNetwork network;
    private UUID[] dispatchedId;

    @BeforeEach
    void setUp() {
        dispatchedId = new UUID[1];
        network = new PipeNetwork(UUID.randomUUID(), new NetworkGraph(), new IWorldView() {
            @Override public boolean isPipe(BlockPos pos) { return false; }
            @Override public List<BlockPos> getConnectedNeighbors(BlockPos pos) { return List.of(); }
            @Override public boolean matchesSinkFilter(BlockPos pos, ItemStack stack) { return false; }
            @Override public long dispatch(BlockPos provider, BlockPos requester, IItemKey item,
                                           long amount, UUID deliveryId) {
                dispatchedId[0] = deliveryId;
                return amount;
            }
            @Override public boolean isClientSide() { return false; }
            @Override public void broadcastAlert(BlockPos pos, Component message) {}
            @Override public IEnergyStorage energyStorageAt(BlockPos pos) { return null; }
            @Override public long gameTime() { return 0L; }
        });
    }

    private IItemKey diamond() {
        return new TestItemKey(Items.DIAMOND);
    }

    @Test
    void testClampedAndDuplicateDeliveryNotificationsUpdateJobByAcceptedAmountOnly() {
        network.registerSupply(PROVIDER, java.util.Map.of(diamond(), 64L), 1);
        NetworkJob job = network.getJobCoordinator().submit(
                new ItemRequest(diamond(), 16L, DESTINATION, FulfillmentMode.PARTIAL));

        network.tick(1L);
        UUID deliveryId = dispatchedId[0];
        assertNotNull(deliveryId, "the network should have accepted the provider dispatch");
        network.notifyItemExtraction(PROVIDER, deliveryId, DESTINATION, diamond(), 16L);

        network.notifyDelivery(deliveryId, DESTINATION, diamond(), 10L);
        assertEquals(10L, job.deliveredAmount());

        network.notifyDelivery(deliveryId, DESTINATION, diamond(), 20L);
        assertEquals(16L, job.deliveredAmount(),
                "an over-report is clamped to the six physically remaining items before reaching the job");

        network.notifyDelivery(deliveryId, DESTINATION, diamond(), 20L);
        assertEquals(16L, job.deliveredAmount(),
                "a duplicate/over-report after completion must not be counted again");
        assertEquals(0L, network.getOrderedAmountFor(DESTINATION, new ItemStack(Items.DIAMOND)));
        assertEquals(JobState.COMPLETE, job.state());
    }
}

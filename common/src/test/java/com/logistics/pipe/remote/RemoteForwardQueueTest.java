package com.logistics.pipe.remote;

import static org.junit.jupiter.api.Assertions.*;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.test.MinecraftTestEnvironment;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

/** Pure bookkeeping tests for restart-safe edge forwarding promises. */
class RemoteForwardQueueTest extends MinecraftTestEnvironment {
    private static final BlockPos REQUESTER = new BlockPos(10, 64, -20);

    private static IItemKey diamond() {
        return ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
    }

    @Test
    void arrivedGoodsAllocateOldestFirstAndConsumePartially() {
        RemoteForwardQueue queue = new RemoteForwardQueue();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        queue.add(first, diamond(), 10, REQUESTER);
        queue.add(second, diamond(), 8, REQUESTER);

        queue.recordArrived(diamond(), 12);
        assertEquals(10, queue.entries().get(0).arrived());
        assertEquals(2, queue.entries().get(1).arrived());
        assertEquals(12, queue.arrivedFor(diamond()));
        assertEquals(6, queue.unarrivedOutstandingFor(diamond()));

        queue.consume(first, 4);
        assertEquals(6, queue.entries().get(0).remaining());
        assertEquals(6, queue.entries().get(0).arrived());
    }

    @Test
    void consumeRemovesCompletedPromise() {
        RemoteForwardQueue queue = new RemoteForwardQueue();
        UUID id = UUID.randomUUID();
        queue.add(id, diamond(), 5, REQUESTER);
        queue.recordArrived(diamond(), 5);
        queue.consume(id, 5);
        assertTrue(queue.isEmpty());
        assertEquals(0, queue.outstandingFor(diamond()));
    }

    @Test
    void removeDropsStalePromiseWithoutTouchingUnrelatedEntries() {
        RemoteForwardQueue queue = new RemoteForwardQueue();
        UUID stale = UUID.randomUUID();
        UUID live = UUID.randomUUID();
        queue.add(stale, diamond(), 5, REQUESTER);
        queue.add(live, diamond(), 7, REQUESTER);
        queue.remove(stale);
        assertEquals(7, queue.outstandingFor(diamond()));
        assertEquals(live, queue.firstFor(diamond()).orderId());
    }

    @Test
    void saveLoadPreservesOrderAmountsArrivalAllocationAndRequester() {
        RemoteForwardQueue queue = new RemoteForwardQueue();
        UUID id = UUID.randomUUID();
        queue.add(id, diamond(), 12, REQUESTER);
        queue.recordArrived(diamond(), 5);

        CompoundTag tag = new CompoundTag();
        queue.save(tag, registries());
        RemoteForwardQueue restored = new RemoteForwardQueue();
        assertEquals(0, restored.load(tag, registries()));

        RemoteForwardQueue.Entry entry = restored.firstFor(diamond());
        assertNotNull(entry);
        assertEquals(id, entry.orderId());
        assertEquals(12, entry.remaining());
        assertEquals(5, entry.arrived());
        assertEquals(REQUESTER, entry.requester());
    }

    @Test
    void reusedDeliveryIdForDifferentRequesterIsRejected() {
        RemoteForwardQueue queue = new RemoteForwardQueue();
        UUID id = UUID.randomUUID();
        queue.add(id, diamond(), 1, REQUESTER);
        assertThrows(IllegalStateException.class,
                () -> queue.add(id, diamond(), 1, REQUESTER.north()));
    }
}

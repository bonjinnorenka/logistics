package com.logistics.pipe.requester;

import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequesterInventorySyncStateTest extends MinecraftTestEnvironment {
    @Test
    void fullChunkThenDiffAppliesInRevisionOrder() {
        RequesterInventorySyncState state = new RequesterInventorySyncState();
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        ItemStack gold = new ItemStack(Items.GOLD_INGOT);
        assertEquals(RequesterInventorySyncState.Result.APPLIED, state.apply(packet(1, 0, 1, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 10, false)), List.of())));
        assertEquals(10, state.get(RequesterItemIdentity.of(iron)).stock());

        assertEquals(RequesterInventorySyncState.Result.APPLIED, state.apply(packet(2, 0, 1, false,
                List.of(new SyncRequesterInventoryPacket.Entry(gold, 0, true)), List.of(iron))));
        assertNull(state.get(RequesterItemIdentity.of(iron)));
        assertTrue(state.get(RequesterItemIdentity.of(gold)).craftable());
    }

    @Test
    void staleAndGappedRevisionsAreRejected() {
        RequesterInventorySyncState state = new RequesterInventorySyncState();
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        state.apply(packet(1, 0, 1, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 10, false)), List.of()));
        assertEquals(RequesterInventorySyncState.Result.STALE, state.apply(packet(1, 0, 1, false, List.of(), List.of())));
        assertEquals(RequesterInventorySyncState.Result.RESYNC_NEEDED, state.apply(packet(3, 0, 1, false, List.of(), List.of())));
    }

    @Test
    void staleOrInvalidFullSnapshotIsNotCompleted() {
        RequesterInventorySyncState state = new RequesterInventorySyncState();
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        assertEquals(RequesterInventorySyncState.Result.RECEIVING, state.apply(packet(2, 0, 2, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 10, false)), List.of())));
        assertNull(state.get(RequesterItemIdentity.of(iron)));
        assertEquals(RequesterInventorySyncState.Result.APPLIED, state.apply(packet(2, 1, 2, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 10, false)), List.of())));
        assertEquals(10, state.get(RequesterItemIdentity.of(iron)).stock());
        assertEquals(RequesterInventorySyncState.Result.STALE, state.apply(packet(1, 0, 1, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 99, false)), List.of())));
        assertEquals(10, state.get(RequesterItemIdentity.of(iron)).stock());
        assertEquals(RequesterInventorySyncState.Result.RESYNC_NEEDED, state.apply(packet(3, 0, 0, true, List.of(), List.of())));
    }

    @Test
    void inconsistentChunkCountRestartsResync() {
        RequesterInventorySyncState state = new RequesterInventorySyncState();
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        assertEquals(RequesterInventorySyncState.Result.RECEIVING, state.apply(packet(2, 0, 2, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 10, false)), List.of())));
        assertEquals(RequesterInventorySyncState.Result.RESYNC_NEEDED, state.apply(packet(2, 1, 3, true,
                List.of(new SyncRequesterInventoryPacket.Entry(iron, 10, false)), List.of())));
    }

    private SyncRequesterInventoryPacket packet(long revision, int chunk, int chunks, boolean full,
            List<SyncRequesterInventoryPacket.Entry> entries, List<ItemStack> removed) {
        return new SyncRequesterInventoryPacket(1, BlockPos.ZERO, revision, chunk, chunks, full, entries, removed);
    }
}

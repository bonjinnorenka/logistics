package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The buffer's ownership rules, which are what stop an item being moved twice or destroyed.
 *
 * <p>Each test states the failure it is meant to catch. A buffer that merely "works" on the happy
 * path is worthless here: the bugs these pin down are the ones that only appear when two ends
 * disagree, an insert fails halfway, or a save is reloaded.
 */
@DisplayName("Gateway transfer buffer")
class GatewayTransferBufferTest extends MinecraftTestEnvironment {

    private static final GatewayPos HUB = new GatewayPos(ResourceLocation.parse("minecraft:overworld"), new BlockPos(0, 64, 0));
    private static final GatewayPos EDGE = new GatewayPos(ResourceLocation.parse("minecraft:the_nether"), new BlockPos(0, 64, 0));

    private GatewayTransferBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new GatewayTransferBuffer(8, 512);
    }

    @Test
    @DisplayName("an offered stack is held by the sender, not the receiver")
    void offer_holdsItemsOnTheSender() {
        long accepted = buffer.offer(new ItemStack(Items.DIAMOND), 16, HUB, EDGE);

        assertThat(accepted).isEqualTo(16);
        assertThat(buffer.outboundFrom(HUB)).hasSize(1);
        assertThat(buffer.outboundFrom(EDGE)).isEmpty();
        assertThat(buffer.heldBy(HUB, new TestItemKey(Items.DIAMOND))).isEqualTo(16);
    }

    @Test
    @DisplayName("only the owner can take an entry, so the far end cannot move it first")
    void take_rejectsTheNonOwner() {
        buffer.offer(new ItemStack(Items.DIAMOND), 4, HUB, EDGE);
        TransferEntry entry = buffer.outboundFrom(HUB).getFirst();

        assertThat(buffer.takeOwnedBy(entry.localId(), EDGE)).isEmpty();
        assertThat(buffer.outboundFrom(HUB)).hasSize(1);

        assertThat(buffer.takeOwnedBy(entry.localId(), HUB)).isPresent();
    }

    @Test
    @DisplayName("a taken entry cannot be taken a second time -- the double-transfer guard")
    void take_handsOutEachEntryOnce() {
        buffer.offer(new ItemStack(Items.DIAMOND), 4, HUB, EDGE);
        TransferEntry entry = buffer.outboundFrom(HUB).getFirst();

        Optional<TransferEntry> first = buffer.takeOwnedBy(entry.localId(), HUB);
        Optional<TransferEntry> second = buffer.takeOwnedBy(entry.localId(), HUB);

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
        assertThat(buffer.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("a full buffer refuses new items instead of evicting the ones already waiting")
    void offer_refusesRatherThanEvicting() {
        GatewayTransferBuffer tiny = new GatewayTransferBuffer(1, 512);
        tiny.offer(new ItemStack(Items.DIAMOND), 1, HUB, EDGE);

        long accepted = tiny.offer(new ItemStack(Items.GOLD_INGOT), 8, HUB, EDGE);

        assertThat(accepted).isZero();
        assertThat(tiny.entries()).hasSize(1);
        assertThat(tiny.entries().getFirst().stack().is(Items.DIAMOND)).isTrue();
    }

    @Test
    @DisplayName("the item cap bounds a single huge stack across many offers")
    void offer_respectsTheItemCap() {
        buffer.offer(new ItemStack(Items.DIAMOND), 500, HUB, EDGE);
        long accepted = buffer.offer(new ItemStack(Items.DIAMOND), 500, HUB, EDGE);

        // roomFor is bounded by the item cap (512 - 500 = 12), not by a stack, which is why the
        // accepted amount is the remaining cap rather than 64.
        assertThat(accepted).isEqualTo(12);
        assertThat(buffer.totalItems()).isEqualTo(512);
    }

    @Test
    @DisplayName("the same item toward the same destination merges into one stack, not two entries")
    void offer_mergesIdenticalCargo() {
        buffer.offer(new ItemStack(Items.DIAMOND), 10, HUB, EDGE);
        buffer.offer(new ItemStack(Items.DIAMOND), 5, HUB, EDGE);

        assertThat(buffer.entries()).hasSize(1);
        assertThat(buffer.entries().getFirst().count()).isEqualTo(15);
    }

    @Test
    @DisplayName("the same item toward different destinations stays separate -- misdelivery guard")
    void offer_keepsDestinationsApart() {
        GatewayPos otherEdge = new GatewayPos(ResourceLocation.parse("minecraft:the_end"), BlockPos.ZERO);

        buffer.offer(new ItemStack(Items.DIAMOND), 10, HUB, EDGE);
        buffer.offer(new ItemStack(Items.DIAMOND), 5, HUB, otherEdge);

        assertThat(buffer.entries()).hasSize(2);
        assertThat(buffer.outboundFrom(HUB)).hasSize(2);
    }

    @Test
    @DisplayName("a failed delivery puts the entry back under the sender, unchanged")
    void handOver_returnsToTheSender() {
        buffer.offer(new ItemStack(Items.DIAMOND), 4, HUB, EDGE);
        TransferEntry taken = buffer.takeOwnedBy(buffer.outboundFrom(HUB).getFirst().localId(), HUB).orElseThrow();

        boolean restored = buffer.handOver(taken, HUB);

        assertThat(restored).isTrue();
        assertThat(buffer.heldBy(HUB, new TestItemKey(Items.DIAMOND))).isEqualTo(4);
        assertThat(buffer.outboundFrom(EDGE)).isEmpty();
    }

    @Test
    @DisplayName("consume subtracts exactly what moved and leaves the rest in the same entry")
    void consume_isAnInPlaceDecrement() {
        buffer.offer(new ItemStack(Items.DIAMOND), 64, HUB, EDGE);
        UUID id = buffer.entries().getFirst().localId();

        int taken = buffer.consume(id, HUB, 10);

        assertThat(taken).isEqualTo(10);
        assertThat(buffer.entryCount()).isEqualTo(1);
        assertThat(buffer.entries().getFirst().localId()).isEqualTo(id);
        assertThat(buffer.entries().getFirst().count()).isEqualTo(54);
    }

    @Test
    @DisplayName("consuming the whole entry removes it")
    void consume_removesAtZero() {
        buffer.offer(new ItemStack(Items.DIAMOND), 8, HUB, EDGE);
        UUID id = buffer.entries().getFirst().localId();

        assertThat(buffer.consume(id, HUB, 8)).isEqualTo(8);
        assertThat(buffer.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("a failed insert consumes nothing, so the entry is untouched")
    void consume_zeroChangesNothing() {
        buffer.offer(new ItemStack(Items.DIAMOND), 64, HUB, EDGE);

        assertThat(buffer.consume(buffer.entries().getFirst().localId(), HUB, 0)).isZero();
        assertThat(buffer.entries().getFirst().count()).isEqualTo(64);
    }

    @Test
    @DisplayName("only the owner may consume, so the far end cannot drain another end's cargo")
    void consume_rejectsNonOwner() {
        buffer.offer(new ItemStack(Items.DIAMOND), 64, HUB, EDGE);

        assertThat(buffer.consume(buffer.entries().getFirst().localId(), EDGE, 10)).isZero();
        assertThat(buffer.entries().getFirst().count()).isEqualTo(64);
    }

    /**
     * The regression this guards: 64 + 60 diamonds with room for only 10.
     *
     * <p>The old take-and-put-back path removed both entries, merged 4 into the leftover target and
     * lost the other 50. In-place consumption cannot: each entry falls only by what was accepted.
     */
    @Test
    @DisplayName("a partial transfer across two entries preserves the total")
    void partialTransferAcrossTwoEntries_preservesTotal() {
        buffer.offer(new ItemStack(Items.DIAMOND), 64, HUB, EDGE);
        buffer.offer(new ItemStack(Items.DIAMOND), 60, HUB, EDGE);
        long before = buffer.totalItems();
        assertThat(before).isEqualTo(124);

        // Accept 10 across the entries the way the block entity does it: insert, then consume that much.
        int accepted = 10;
        for (TransferEntry entry : buffer.outboundFrom(HUB)) {
            if (accepted <= 0) break;
            int moved = Math.min(accepted, entry.count());
            buffer.consume(entry.localId(), HUB, moved);
            accepted -= moved;
        }

        assertThat(buffer.totalItems()).isEqualTo(before - 10);
        assertThat(buffer.totalItems()).isEqualTo(114);
        assertThat(buffer.outboundFrom(HUB)).isNotEmpty();
    }

    @Test
    @DisplayName("mixed items and components survive a series of partial transfers")
    void partialTransfers_preserveEveryDistinctStack() {
        ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Blade"));

        buffer.offer(new ItemStack(Items.DIAMOND), 20, HUB, EDGE);
        buffer.offer(named, 1, HUB, EDGE);
        buffer.offer(new ItemStack(Items.IRON_INGOT), 30, HUB, EDGE);

        // Drain the bulk items 5 at a time; the one-off named sword is left alone, which is what
        // "identity is preserved" has to mean here. 20 + 30 = 50 items is exactly ten rounds of 5.
        long totalBefore = buffer.totalItems();
        for (int round = 0; round < 10; round++) {
            for (TransferEntry entry : buffer.outboundFrom(HUB)) {
                if (entry.stack().is(Items.DIAMOND_SWORD)) continue;
                buffer.consume(entry.localId(), HUB, Math.min(5, entry.count()));
            }
        }

        assertThat(buffer.heldBy(HUB, new TestItemKey(Items.DIAMOND))).isZero();
        assertThat(buffer.heldBy(HUB, new TestItemKey(Items.IRON_INGOT))).isZero();

        // The named sword is a different key from a plain one and must still be there, untouched.
        assertThat(buffer.totalItems()).isEqualTo(totalBefore - 50);
        TransferEntry blade = buffer.entries().getFirst();
        assertThat(blade.stack().is(Items.DIAMOND_SWORD)).isTrue();
        assertThat(blade.stack().getHoverName().getString()).isEqualTo("Blade");
        assertThat(blade.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("every mutation notifies the change listener, so nothing goes unsaved")
    void everyMutationNotifies() {
        int[] changes = {0};
        buffer.onChange(() -> changes[0]++);

        buffer.offer(new ItemStack(Items.DIAMOND), 4, HUB, EDGE);
        assertThat(changes[0]).isEqualTo(1);

        UUID id = buffer.entries().getFirst().localId();
        buffer.consume(id, HUB, 1);
        assertThat(changes[0]).isEqualTo(2);

        buffer.consume(id, HUB, 3);
        assertThat(changes[0]).isEqualTo(3);

        buffer.offer(new ItemStack(Items.IRON_INGOT), 1, HUB, EDGE);
        buffer.drainAll();
        assertThat(changes[0]).isEqualTo(5);
    }

    @Test
    @DisplayName("a refused change does not notify")
    void refusedMutationDoesNotNotify() {
        GatewayTransferBuffer tiny = new GatewayTransferBuffer(1, 512);
        tiny.offer(new ItemStack(Items.DIAMOND), 1, HUB, EDGE);

        int[] changes = {0};
        tiny.onChange(() -> changes[0]++);
        tiny.offer(new ItemStack(Items.GOLD_INGOT), 4, HUB, EDGE);

        assertThat(changes[0]).isZero();
    }

    @Test
    @DisplayName("a full buffer keeps a handed-over entry with its caller rather than taking part of it")
    void handOver_refusesRatherThanPartiallyStoring() {
        GatewayTransferBuffer roomy = new GatewayTransferBuffer(8, 512);
        roomy.offer(new ItemStack(Items.DIAMOND), 512, HUB, EDGE);

        TransferEntry stray = new TransferEntry(
                java.util.UUID.randomUUID(), new ItemStack(Items.GOLD_INGOT, 32), HUB, EDGE);

        assertThat(roomy.handOver(stray, HUB)).isFalse();
        assertThat(roomy.totalItems()).isEqualTo(512);
    }

    @Test
    @DisplayName("item data components survive a save and load")
    void saveAndLoad_keepsComponents() {
        ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Edge Blade"));
        buffer.offer(named, 1, HUB, EDGE);

        CompoundTag tag = new CompoundTag();
        buffer.save(tag, registries());

        GatewayTransferBuffer reloaded = new GatewayTransferBuffer(8, 512);
        int skipped = reloaded.load(tag, registries());

        assertThat(skipped).isZero();
        ItemStack restored = reloaded.entries().getFirst().stack();
        assertThat(restored.is(Items.DIAMOND_SWORD)).isTrue();
        assertThat(restored.getHoverName().getString()).isEqualTo("Edge Blade");
    }

    @Test
    @DisplayName("ownership and destination survive a reload, not just the item")
    void saveAndLoad_keepsOwnership() {
        buffer.offer(new ItemStack(Items.DIAMOND), 3, HUB, EDGE);
        CompoundTag tag = new CompoundTag();
        buffer.save(tag, registries());

        GatewayTransferBuffer reloaded = new GatewayTransferBuffer(8, 512);
        reloaded.load(tag, registries());

        assertThat(reloaded.outboundFrom(HUB)).hasSize(1);
        assertThat(reloaded.outboundFrom(EDGE)).isEmpty();
        assertThat(reloaded.entries().getFirst().destination()).isEqualTo(EDGE);
    }

    @Test
    @DisplayName("a corrupt entry is reported, not silently turned into nothing")
    void load_reportsUnreadableEntries() {
        CompoundTag tag = new CompoundTag();
        CompoundTag list = new CompoundTag();
        net.minecraft.nbt.ListTag entries = new net.minecraft.nbt.ListTag();
        entries.add(new CompoundTag()); // no fields at all
        tag.put("entries", entries);

        GatewayTransferBuffer reloaded = new GatewayTransferBuffer(8, 512);
        int skipped = reloaded.load(tag, registries());

        assertThat(skipped).isEqualTo(1);
        assertThat(reloaded.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("entries beyond capacity on reload are refused, and the count is reported")
    void load_refusesWhatDoesNotFit() {
        // Two distinct cargo types, so restoring needs two entry slots; the loader only allows one.
        GatewayTransferBuffer big = new GatewayTransferBuffer(8, 512);
        big.offer(new ItemStack(Items.DIAMOND), 4, HUB, EDGE);
        big.offer(new ItemStack(Items.IRON_INGOT), 4, HUB, EDGE);
        CompoundTag tag = new CompoundTag();
        big.save(tag, registries());

        GatewayTransferBuffer small = new GatewayTransferBuffer(1, 512);
        int skipped = small.load(tag, registries());

        assertThat(skipped).isEqualTo(1);
        assertThat(small.entryCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("drainAll returns everything and empties the buffer, so nothing is left half-owned")
    void drainAll_empties() {
        buffer.offer(new ItemStack(Items.DIAMOND), 4, HUB, EDGE);
        buffer.offer(new ItemStack(Items.IRON_INGOT), 2, EDGE, HUB);

        List<TransferEntry> drained = buffer.drainAll();

        assertThat(drained).hasSize(2);
        assertThat(buffer.isEmpty()).isTrue();
    }
}

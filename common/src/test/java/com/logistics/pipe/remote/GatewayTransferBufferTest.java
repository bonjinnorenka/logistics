package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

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
    @DisplayName("handing over to a full buffer keeps what fits and reports the rest as not stored")
    void handOver_keepsThePartItCanHold() {
        GatewayTransferBuffer roomy = new GatewayTransferBuffer(8, 512);
        roomy.offer(new ItemStack(Items.DIAMOND), 512, HUB, EDGE);

        TransferEntry stray = new TransferEntry(
                java.util.UUID.randomUUID(), new ItemStack(Items.GOLD_INGOT, 32), HUB, EDGE);

        boolean restored = roomy.handOver(stray, HUB);

        // A fresh entry cannot start when the item cap is already met, so nothing is taken and the
        // caller keeps all 32 -- which is the point: the buffer refuses rather than discarding.
        assertThat(restored).isFalse();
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

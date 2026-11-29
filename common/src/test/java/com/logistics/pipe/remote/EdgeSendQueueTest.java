package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The edge's outbound queue: bounded, non-destructive, and separate from anything received.
 */
@DisplayName("Edge send queue")
class EdgeSendQueueTest extends MinecraftTestEnvironment {

    private EdgeSendQueue queue;

    @BeforeEach
    void setUp() {
        queue = new EdgeSendQueue(4);
    }

    @Test
    @DisplayName("offered stacks are queued and merge by stack")
    void offer_mergesIntoStacks() {
        assertThat(queue.offer(new ItemStack(Items.DIAMOND), 10)).isEqualTo(10);
        assertThat(queue.offer(new ItemStack(Items.DIAMOND), 5)).isEqualTo(5);

        assertThat(queue.entryCount()).isEqualTo(1);
        assertThat(queue.totalItems()).isEqualTo(15);
    }

    @Test
    @DisplayName("a full queue refuses new items rather than evicting the ones waiting")
    void offer_refusesWhenFull() {
        EdgeSendQueue tiny = new EdgeSendQueue(1);
        tiny.offer(new ItemStack(Items.COBBLESTONE), 64);

        assertThat(tiny.offer(new ItemStack(Items.DIAMOND), 4)).isZero();
        assertThat(tiny.totalItems()).isEqualTo(64);
    }

    @Test
    @DisplayName("a part-full stack is topped up before a new entry is opened")
    void offer_topsUpBeforeOpeningANewEntry() {
        assertThat(queue.offer(new ItemStack(Items.DIAMOND), 60)).isEqualTo(60);
        // 4 fill the existing stack; the other 6 open a second entry for the same item.
        assertThat(queue.offer(new ItemStack(Items.DIAMOND), 10)).isEqualTo(10);
        assertThat(queue.totalItems()).isEqualTo(70);
        assertThat(queue.entryCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("roomFor reports what a merge can still take, then a whole stack for a new entry")
    void roomFor_reflectsTheMergeTarget() {
        queue.offer(new ItemStack(Items.DIAMOND), 60);

        assertThat(queue.roomFor(new ItemStack(Items.DIAMOND))).isEqualTo(4);
        // A different item cannot merge, so it gets a fresh stack's worth.
        assertThat(queue.roomFor(new ItemStack(Items.IRON_INGOT))).isEqualTo(64);
    }

    @Test
    @DisplayName("consuming the head subtracts in place and only removes at zero")
    void consumeHead_isAnInPlaceDecrement() {
        queue.offer(new ItemStack(Items.DIAMOND), 20);

        assertThat(queue.consumeHead(5)).isEqualTo(5);
        assertThat(queue.totalItems()).isEqualTo(15);
        assertThat(queue.entryCount()).isEqualTo(1);

        assertThat(queue.consumeHead(20)).isEqualTo(15);
        assertThat(queue.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("a zero consumption leaves the queue untouched")
    void consumeHead_zeroChangesNothing() {
        queue.offer(new ItemStack(Items.DIAMOND), 20);

        assertThat(queue.consumeHead(0)).isZero();
        assertThat(queue.totalItems()).isEqualTo(20);
    }

    @Test
    @DisplayName("items with different components are separate entries, never merged")
    void offer_keepsComponentsApart() {
        ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Edge Blade"));

        queue.offer(new ItemStack(Items.DIAMOND_SWORD), 1);
        queue.offer(named, 1);

        assertThat(queue.entryCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("every mutation notifies, so a queued item is always reachable from the save")
    void everyMutationNotifies() {
        int[] changes = {0};
        queue.onChange(() -> changes[0]++);

        queue.offer(new ItemStack(Items.DIAMOND), 4);
        assertThat(changes[0]).isEqualTo(1);

        queue.consumeHead(2);
        assertThat(changes[0]).isEqualTo(2);

        queue.drainAll();
        assertThat(changes[0]).isEqualTo(3);
    }

    @Test
    @DisplayName("a refused offer does not notify")
    void refusedOfferDoesNotNotify() {
        EdgeSendQueue tiny = new EdgeSendQueue(1);
        tiny.offer(new ItemStack(Items.COBBLESTONE), 64);

        int[] changes = {0};
        tiny.onChange(() -> changes[0]++);
        tiny.offer(new ItemStack(Items.DIAMOND), 1);

        assertThat(changes[0]).isZero();
    }

    @Test
    @DisplayName("the queue survives a save and load with its components intact")
    void saveAndLoad_preservesEverything() {
        ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Edge Blade"));
        queue.offer(named, 1);
        queue.offer(new ItemStack(Items.IRON_INGOT), 12);

        CompoundTag tag = new CompoundTag();
        queue.save(tag, registries());

        EdgeSendQueue reloaded = new EdgeSendQueue(4);
        int problems = reloaded.load(tag, registries());

        assertThat(problems).isZero();
        assertThat(reloaded.totalItems()).isEqualTo(13);
        assertThat(reloaded.entries().stream()
                .anyMatch(e -> e.stack().getHoverName().getString().equals("Edge Blade"))).isTrue();
    }

    @Test
    @DisplayName("an unreadable entry is kept so the next save does not erase it")
    void load_preservesUnreadableEntries() {
        CompoundTag tag = new CompoundTag();
        CompoundTag broken = new CompoundTag();
        broken.putString("stack", "not a stack");
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        list.add(broken);
        tag.put("entries", list);

        EdgeSendQueue reloaded = new EdgeSendQueue(4);
        int problems = reloaded.load(tag, registries());

        assertThat(problems).isEqualTo(1);
        assertThat(reloaded.unreadableCount()).isEqualTo(1);

        // Re-saving writes the unreadable tag back rather than dropping it.
        CompoundTag resaved = new CompoundTag();
        reloaded.save(resaved, registries());
        assertThat(resaved.getList("unreadable", CompoundTag.TAG_COMPOUND)).hasSize(1);
    }

    @Test
    @DisplayName("key lookup identifies a queued stack by item and components")
    void entriesExposeTheirKey() {
        queue.offer(new ItemStack(Items.DIAMOND), 3);

        assertThat(queue.entries().getFirst().key()).isEqualTo(new TestItemKey(Items.DIAMOND));
    }
}

package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

/**
 * The hub's remote order register: identity, deduplication and delivery accounting.
 */
@DisplayName("Remote order book")
class RemoteOrderBookTest extends MinecraftTestEnvironment {

    private RemoteOrderBook book;
    private IItemKey diamonds;

    @BeforeEach
    void setUp() {
        book = new RemoteOrderBook();
        diamonds = ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
    }

    @Test
    @DisplayName("two requests for the same item and amount are two independent orders")
    void sameItemAndAmount_areNotDuplicates() {
        RemoteOrder first = book.submitOrGet(UUID.randomUUID(), diamonds, 10);
        RemoteOrder second = book.submitOrGet(UUID.randomUUID(), diamonds, 10);

        assertThat(first.requestId()).isNotEqualTo(second.requestId());
        assertThat(book.open()).hasSize(2);
        assertThat(book.outstandingFor(diamonds)).isEqualTo(20);
    }

    @Test
    @DisplayName("a repeated request id returns the existing order instead of placing a second")
    void repeatedRequestId_isTheSameOrder() {
        UUID requestId = UUID.randomUUID();

        RemoteOrder first = book.submitOrGet(requestId, diamonds, 10);
        RemoteOrder second = book.submitOrGet(requestId, diamonds, 10);

        assertThat(second).isSameAs(first);
        assertThat(book.open()).hasSize(1);
        assertThat(book.outstandingFor(diamonds)).isEqualTo(10);
    }

    @Test
    @DisplayName("delivery draws down the oldest open order first")
    void consumeOutstanding_drawsDownOldest() {
        RemoteOrder first = book.submitOrGet(UUID.randomUUID(), diamonds, 4);
        book.submitOrGet(UUID.randomUUID(), diamonds, 6);

        assertThat(book.consumeOutstanding(diamonds, 5)).isEqualTo(5);

        assertThat(book.get(first.requestId()).delivered()).isEqualTo(4);
        assertThat(book.get(first.requestId()).state()).isEqualTo(RemoteOrder.State.ARRIVED_AT_EDGE);
        assertThat(book.outstandingFor(diamonds)).isEqualTo(5);
    }

    @Test
    @DisplayName("delivery never exceeds what was requested")
    void consumeOutstanding_neverOverDelivers() {
        book.submitOrGet(UUID.randomUUID(), diamonds, 3);

        assertThat(book.consumeOutstanding(diamonds, 100)).isEqualTo(3);
        assertThat(book.outstandingFor(diamonds)).isZero();
        assertThat(book.open()).isEmpty();
    }

    @Test
    @DisplayName("cancelled orders stop drawing down")
    void cancelledOrderIsNotOpen() {
        RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 5);
        book.put(order.withState(RemoteOrder.State.CANCELLED));

        assertThat(book.open()).isEmpty();
        assertThat(book.consumeOutstanding(diamonds, 5)).isZero();
    }

    @Test
    @DisplayName("the register survives a save and load")
    void saveAndLoad_roundTripsOpenOrders() {
        UUID requestId = UUID.randomUUID();
        book.submitOrGet(requestId, diamonds, 7);

        CompoundTag tag = new CompoundTag();
        book.save(tag, registries());

        RemoteOrderBook reloaded = new RemoteOrderBook();
        assertThat(reloaded.load(tag, registries())).isZero();

        assertThat(reloaded.open()).hasSize(1);
        assertThat(reloaded.get(requestId).requested()).isEqualTo(7);
    }

    @Test
    @DisplayName("a corrupted saved order is counted, not silently dropped from the whole book")
    void load_countsUnreadableOrders() {
        CompoundTag tag = new CompoundTag();
        CompoundTag broken = new CompoundTag();
        broken.putString("request", "not-a-uuid");
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        list.add(broken);
        tag.put("orders", list);

        RemoteOrderBook reloaded = new RemoteOrderBook();
        assertThat(reloaded.load(tag, registries())).isEqualTo(1);
    }
}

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
    @DisplayName("arrival at the hub is not delivery to the edge")
    void arrivedAtHub_doesNotCompleteTheOrder() {
        RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 5);

        assertThat(book.recordArrivedAtHub(diamonds, 5)).isEqualTo(5);

        RemoteOrder after = book.get(order.requestId());
        assertThat(after.receivedAtHub()).isEqualTo(5);
        assertThat(after.deliveredToEdge()).isZero();
        assertThat(after.state()).isEqualTo(RemoteOrder.State.ARRIVED_AT_HUB);
        assertThat(after.isOpen()).isTrue();
    }

    @Test
    @DisplayName("only the edge's acceptance completes an order")
    void deliveredToEdge_completesTheOrder() {
        RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 4);
        book.recordArrivedAtHub(diamonds, 4);
        book.recordDeliveredToEdge(diamonds, 4);

        RemoteOrder after = book.get(order.requestId());
        assertThat(after.state()).isEqualTo(RemoteOrder.State.ARRIVED_AT_EDGE);
        assertThat(after.isOpen()).isFalse();
    }

    @Test
    @DisplayName("the edge cannot accept more than reached the hub")
    void deliveredToEdge_isBoundedByArrival() {
        RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 10);
        book.recordArrivedAtHub(diamonds, 3);
        book.recordDeliveredToEdge(diamonds, 99);

        assertThat(book.get(order.requestId()).deliveredToEdge()).isEqualTo(3);
        assertThat(book.get(order.requestId()).state()).isNotEqualTo(RemoteOrder.State.ARRIVED_AT_EDGE);
    }

    @Test
    @DisplayName("hub arrival draws down the oldest open order first")
    void recordArrivedAtHub_drawsDownOldest() {
        RemoteOrder first = book.submitOrGet(UUID.randomUUID(), diamonds, 4);
        book.submitOrGet(UUID.randomUUID(), diamonds, 6);

        assertThat(book.recordArrivedAtHub(diamonds, 5)).isEqualTo(5);

        assertThat(book.get(first.requestId()).receivedAtHub()).isEqualTo(4);
        assertThat(book.outstandingAtHubFor(diamonds)).isEqualTo(5);
        assertThat(book.outstandingToEdgeFor(diamonds)).isEqualTo(10);
    }

    @Test
    @DisplayName("arrival never exceeds what was requested")
    void recordArrivedAtHub_neverOverRecords() {
        book.submitOrGet(UUID.randomUUID(), diamonds, 3);

        assertThat(book.recordArrivedAtHub(diamonds, 100)).isEqualTo(3);
        assertThat(book.outstandingAtHubFor(diamonds)).isZero();
        assertThat(book.recordArrivedAtHub(diamonds, 5)).isZero();
    }

    @Test
    @DisplayName("cancelled orders stop drawing down")
    void cancelledOrderIsNotOpen() {
        RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 5);
        book.put(order.withState(RemoteOrder.State.CANCELLED));

        assertThat(book.open()).isEmpty();
        assertThat(book.recordArrivedAtHub(diamonds, 5)).isZero();
        assertThat(book.recordDeliveredToEdge(diamonds, 5)).isZero();
    }

    @Test
    @DisplayName("pending work blocks a pair change, a finished book does not")
    void hasPendingWork_tracksOpenOrders() {
        RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 2);
        assertThat(book.hasPendingWork()).isTrue();

        book.recordArrivedAtHub(diamonds, 2);
        book.recordDeliveredToEdge(diamonds, 2);
        assertThat(book.hasPendingWork()).isFalse();
        assertThat(order.requestId()).isNotNull();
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

    @Test
    @DisplayName("completion history survives a save and load")
    void saveAndLoad_restoresCompletionHistory() {
        book.setClock(() -> 4242L);
        UUID requestId = UUID.randomUUID();
        RemoteOrder order = book.submitOrGet(requestId, diamonds, 3);
        book.put(order.withState(RemoteOrder.State.ARRIVED_AT_EDGE)
                .withDeliveredToEdge(3));

        assertThat(book.completedAt(requestId)).isEqualTo(4242L);
        assertThat(book.historySize()).isEqualTo(1);

        CompoundTag tag = new CompoundTag();
        book.save(tag, registries());

        RemoteOrderBook reloaded = new RemoteOrderBook();
        assertThat(reloaded.load(tag, registries())).isZero();

        assertThat(reloaded.historySize()).isEqualTo(1);
        assertThat(reloaded.completedAt(requestId)).isEqualTo(4242L);
    }

    @Test
    @DisplayName("load drops a history entry for an order that is still open")
    void load_ignoresHistoryForOpenOrders() {
        UUID requestId = UUID.randomUUID();
        book.submitOrGet(requestId, diamonds, 3);
        CompoundTag tag = new CompoundTag();
        book.save(tag, registries());

        RemoteOrderBook reloaded = new RemoteOrderBook();
        reloaded.load(tag, registries());

        assertThat(reloaded.get(requestId).isOpen()).isTrue();
        assertThat(reloaded.completedAt(requestId)).isEqualTo(-1L);
        assertThat(reloaded.historySize()).isZero();
    }

    @Test
    @DisplayName("pruning never drops an id the edge still names")
    void pruneCompleted_sparesReferencedOrders() {
        java.util.List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            RemoteOrder order = book.submitOrGet(id, diamonds, 1);
            book.put(order.withState(RemoteOrder.State.ARRIVED_AT_EDGE).withDeliveredToEdge(1));
        }

        UUID oldest = ids.getFirst();
        book.pruneCompleted(1, id -> id.equals(oldest));

        assertThat(book.get(oldest)).isNotNull();
        assertThat(book.historySize()).isEqualTo(1);
        assertThat(book.get(ids.get(1))).isNull();
    }

    @Test
    @DisplayName("pruning keeps the requested number of finished orders")
    void pruneCompleted_keepsTheBound() {
        for (int i = 0; i < 6; i++) {
            RemoteOrder order = book.submitOrGet(UUID.randomUUID(), diamonds, 1);
            book.put(order.withState(RemoteOrder.State.ARRIVED_AT_EDGE).withDeliveredToEdge(1));
        }

        book.pruneCompleted(2);

        assertThat(book.historySize()).isEqualTo(2);
        assertThat(book.all()).hasSize(2);
    }
}

package com.logistics.pipe.modules;

import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.storage.ContainerItemStorage;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.test.FakePipeAccess;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies per-inventory supply provenance and queued-dispatch accounting in Provider scans. */
@DisplayName("ProviderModule inventory scan accounting")
class ProviderModuleScanTest extends MinecraftTestEnvironment {

    private static final BlockPos PIPE_POS = BlockPos.ZERO;
    private static final BlockPos CHEST_POS = PIPE_POS.relative(Direction.NORTH);
    private static final BlockPos UPSTREAM_POS = PIPE_POS.relative(Direction.SOUTH);
    private static final BlockPos REQUESTER = new BlockPos(10, 1, 0);

    private SimpleContainer chest;
    private SimpleContainer upstream;
    private PipeContext ctx;
    private ProviderModule provider;

    @BeforeEach
    void setUp() {
        chest = new SimpleContainer(27);
        upstream = new SimpleContainer(27);
        chest.setItem(0, new ItemStack(Items.DIAMOND, 32));
        upstream.setItem(0, new ItemStack(Items.DIAMOND, 32));
        ItemStorageLookup.register((world, pos, dir) -> {
            if (CHEST_POS.equals(pos)) return new ContainerItemStorage(chest);
            if (UPSTREAM_POS.equals(pos)) return new ContainerItemStorage(upstream);
            return null;
        });
        FakePipeAccess access = new FakePipeAccess()
                .setConnection(Direction.NORTH, PipeConnection.Type.INVENTORY)
                .setConnection(Direction.SOUTH, PipeConnection.Type.INVENTORY);
        ctx = new PipeContext(null, PIPE_POS, null, access);
        provider = new ProviderModule(64, 4);
    }

    @AfterEach
    void tearDown() {
        ItemStorageLookup.register((world, pos, dir) -> null);
    }

    private ProviderModule.InventoryScan scan() {
        return scan(null);
    }

    private ProviderModule.InventoryScan scan(ILogisticsNetwork network) {
        return provider.aggregateInventoryItems(
                ctx, List.of(Direction.NORTH, Direction.SOUTH), ProviderModule.ProviderMode.SUPPLY, network);
    }

    private IItemKey diamondKey() {
        return ItemStorageLookup.of(new ItemStack(Items.DIAMOND));
    }

    private Map<BlockPos, Long> diamondSources(ProviderModule.InventoryScan scan) {
        return scan.sourceInventories().get(diamondKey());
    }

    @Test
    @DisplayName("mixed inventory scan keeps quantities per source inventory")
    void mixedInventoryScanKeepsQuantitiesPerSourceInventory() {
        ProviderModule.InventoryScan scan = scan();

        assertThat(scan.availableItems().values()).containsExactly(64L);
        assertThat(diamondSources(scan))
                .containsExactlyInAnyOrderEntriesOf(Map.of(CHEST_POS, 32L, UPSTREAM_POS, 32L));
    }

    @Test
    @DisplayName("forbidden queued stock is allocated upstream instead of blocking all supply")
    void forbiddenQueuedStockIsAllocatedUpstream() {
        ProviderDispatchQueue queue = new ProviderDispatchQueue();
        queue.enqueue("minecraft:diamond", null, 16, REQUESTER, UUID.randomUUID(), Set.of(CHEST_POS));
        provider.saveQueue(ctx, queue);

        ProviderModule.InventoryScan scan = scan();

        assertThat(scan.availableItems().values()).containsExactly(48L);
        assertThat(diamondSources(scan))
                .containsExactlyInAnyOrderEntriesOf(Map.of(CHEST_POS, 32L, UPSTREAM_POS, 16L));
    }

    @Test
    @DisplayName("unrestricted queued stock is subtracted in physical extraction order")
    void unrestrictedQueuedStockUsesPhysicalExtractionOrder() {
        ProviderDispatchQueue queue = new ProviderDispatchQueue();
        queue.enqueue("minecraft:diamond", 16, REQUESTER, UUID.randomUUID());
        provider.saveQueue(ctx, queue);

        ProviderModule.InventoryScan scan = scan();

        assertThat(scan.availableItems().values()).containsExactly(48L);
        assertThat(diamondSources(scan))
                .containsExactlyInAnyOrderEntriesOf(Map.of(CHEST_POS, 16L, UPSTREAM_POS, 32L));
    }

    @Test
    @DisplayName("queue serialization preserves forbidden sources and partial remainder")
    void queueSerializationPreservesForbiddenSourcesAndPartialRemainder() {
        ProviderDispatchQueue queue = new ProviderDispatchQueue();
        UUID deliveryId = UUID.randomUUID();
        queue.enqueue("minecraft:diamond", null, 32, REQUESTER, deliveryId, Set.of(CHEST_POS));
        queue.consumeFromHead(8);
        provider.saveQueue(ctx, queue);

        ProviderDispatchQueue loaded = provider.loadQueue(ctx);

        assertThat(loaded.size()).isEqualTo(1);
        ProviderDispatchQueue.Entry entry = loaded.peekHead();
        assertThat(entry.remaining()).isEqualTo(24);
        assertThat(entry.deliveryId()).isEqualTo(deliveryId);
        assertThat(entry.forbiddenSourceInventories()).containsExactly(CHEST_POS);
    }
    @Test
    @DisplayName("network-reserved queued stock is not subtracted twice")
    void networkReservedQueuedStockIsNotSubtractedTwice() {
        UUID deliveryId = UUID.randomUUID();
        ProviderDispatchQueue queue = new ProviderDispatchQueue();
        queue.enqueue("minecraft:diamond", null, 16, REQUESTER, deliveryId, Set.of(CHEST_POS));
        provider.saveQueue(ctx, queue);
        ILogisticsNetwork network = (ILogisticsNetwork) Proxy.newProxyInstance(
                ILogisticsNetwork.class.getClassLoader(),
                new Class<?>[] {ILogisticsNetwork.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("hasActiveItemReservation")) return true;
                    throw new UnsupportedOperationException(method.getName());
                });

        ProviderModule.InventoryScan scan = scan(network);

        assertThat(scan.availableItems().values())
                .as("the network reservation already accounts for this queued dispatch")
                .containsExactly(64L);
        assertThat(diamondSources(scan))
                .containsExactlyInAnyOrderEntriesOf(Map.of(CHEST_POS, 32L, UPSTREAM_POS, 32L));
    }

}

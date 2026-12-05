package com.logistics.pipe.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.test.MinecraftTestEnvironment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The edge's stock list must be the whole network, not a slice of it.
 *
 * <p>The screen can only search what it was sent, so a list truncated before sorting means the item a
 * player wants is simply absent — and which items are absent changes between syncs. These tests pin
 * both halves of that: everything is offered, and the cap is applied to a sorted list.
 */
@DisplayName("Edge stock rows")
class EdgeStockRowsTest extends MinecraftTestEnvironment {

    /** A snapshot of {@code count} distinct vanilla items, all with the same amount. */
    private static Map<ItemStack, Long> snapshotOf(int count) {
        Map<ItemStack, Long> snapshot = new LinkedHashMap<>();
        for (Item item : new ArrayList<>(BuiltInRegistries.ITEM.stream().toList())) {
            if (snapshot.size() >= count) break;
            // Air is a registered item but not a stock entry; skip it so the count is exact.
            if (!item.getDefaultInstance().isEmpty()) {
                snapshot.put(item.getDefaultInstance(), 64L);
            }
        }
        return snapshot;
    }

    @Test
    @DisplayName("more than 256 item types are all offered to the screen")
    void everyItemTypeIsSent() {
        Map<ItemStack, Long> snapshot = snapshotOf(300);
        assertThat(snapshot).hasSize(300);

        List<SyncGatewayScreenPacket.Row> rows =
                EdgeGatewayScreenHandler.toStockRows(snapshot, EdgeGatewayScreenHandler.MAX_STOCK_ROWS);

        // The regression: 256 was a page size applied before sorting, so 44 items were unreachable.
        assertThat(rows).hasSize(300);
    }

    @Test
    @DisplayName("the cap keeps the first names in sort order, not an arbitrary slice")
    void theCapAppliesAfterSorting() {
        List<SyncGatewayScreenPacket.Row> rows =
                EdgeGatewayScreenHandler.toStockRows(snapshotOf(300), 250);

        assertThat(rows).hasSize(250);
        List<String> names = rows.stream()
                .map(row -> row.item().getHoverName().getString().toLowerCase(java.util.Locale.ROOT))
                .toList();
        assertThat(names).isSorted();

        // Every kept name is alphabetically no later than every dropped one.
        List<String> all = EdgeGatewayScreenHandler.toStockRows(snapshotOf(300), 10_000).stream()
                .map(row -> row.item().getHoverName().getString().toLowerCase(java.util.Locale.ROOT))
                .toList();
        assertThat(names).containsExactlyElementsOf(all.subList(0, 250));
    }

    @Test
    @DisplayName("craftable stock is marked and carries no count")
    void craftableRowsAreFlagged() {
        Map<ItemStack, Long> snapshot = new LinkedHashMap<>();
        snapshot.put(net.minecraft.world.item.Items.DIAMOND.getDefaultInstance(), Long.MAX_VALUE);
        snapshot.put(net.minecraft.world.item.Items.IRON_INGOT.getDefaultInstance(), 12L);

        List<SyncGatewayScreenPacket.Row> rows =
                EdgeGatewayScreenHandler.toStockRows(snapshot, 100);

        assertThat(rows).hasSize(2);
        SyncGatewayScreenPacket.Row craftable = rows.stream().filter(SyncGatewayScreenPacket.Row::craftable)
                .findFirst().orElseThrow();
        assertThat(craftable.item().getItem()).isEqualTo(net.minecraft.world.item.Items.DIAMOND);
        assertThat(craftable.primary()).isZero();

        SyncGatewayScreenPacket.Row stored = rows.stream().filter(row -> !row.craftable())
                .findFirst().orElseThrow();
        assertThat(stored.primary()).isEqualTo(12);
    }
}

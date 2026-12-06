package com.logistics.pipe.requester;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.pipe.network.NetworkController;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.test.TestItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Produces measured browser/packet scaling data in build/reports/requester-performance.txt. */
class RequesterPerformanceHarnessTest extends MinecraftTestEnvironment {

    @Test
    void measureBrowserAndPacketScaling() throws Exception {
        StringBuilder report = new StringBuilder();
        report.append("Requester performance harness (measured on this machine, Java unit-test harness)\n");
        for (int types : new int[] {100, 1_000, 5_000, 10_000}) {
            List<RequesterItemEntry> entries = entries(types);
            long bestSearch = Long.MAX_VALUE;
            long bestSort = Long.MAX_VALUE;
            for (int iteration = 0; iteration < 5; iteration++) {
                long start = System.nanoTime();
                List<RequesterItemEntry> result = RequesterItemBrowser.apply(entries, "component_4999",
                        RequesterItemBrowser.Filter.ALL, RequesterItemBrowser.SortMode.NAME, true,
                        Set.of(), Map.of(), Map.of());
                bestSearch = Math.min(bestSearch, System.nanoTime() - start);
                start = System.nanoTime();
                result = RequesterItemBrowser.apply(entries, "", RequesterItemBrowser.Filter.STOCK,
                        RequesterItemBrowser.SortMode.STOCK, false, Set.of(), Map.of(), Map.of());
                bestSort = Math.min(bestSort, System.nanoTime() - start);
                if (iteration == 0) assertTrue(result.size() <= types);
            }

            int chunks = Math.max(1, (types + SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES - 1)
                    / SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES);
            long totalBytes = 0;
            long encodeNanos = 0;
            for (int chunk = 0; chunk < chunks; chunk++) {
                int from = chunk * SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES;
                int to = Math.min(types, from + SyncRequesterInventoryPacket.MAX_CHUNK_ENTRIES);
                List<SyncRequesterInventoryPacket.Entry> payload = new ArrayList<>();
                for (RequesterItemEntry entry : entries.subList(from, to)) {
                    payload.add(new SyncRequesterInventoryPacket.Entry(entry.item(), entry.stock(), entry.craftable()));
                }
                SyncRequesterInventoryPacket packet = new SyncRequesterInventoryPacket(
                        1, BlockPos.ZERO, 1, chunk, chunks, true, payload, List.of());
                RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
                long start = System.nanoTime();
                SyncRequesterInventoryPacket.CODEC.encode(buf, packet);
                encodeNanos += System.nanoTime() - start;
                totalBytes += buf.readableBytes();
                buf.release();
            }
            report.append(String.format(
                    "types=%d browser_exact_search_ms=%.3f browser_stock_sort_ms=%.3f full_chunks=%d full_bytes=%d encode_ms=%.3f%n",
                    types, bestSearch / 1_000_000.0, bestSort / 1_000_000.0, chunks, totalBytes, encodeNanos / 1_000_000.0));
        }
        measureServerSnapshotScaling(report);
        report.append("not_measured_here=initial GUI display time, scroll frame time, real integrated-server MSPT delta, client memory; see final report\n");
        Path output = Path.of("build/reports/requester-performance.txt");
        Files.createDirectories(output.getParent());
        Files.writeString(output, report);
    }

    private void measureServerSnapshotScaling(StringBuilder report) {
        for (int types : new int[] {1_000, 10_000}) {
            NetworkController controller = new NetworkController();
            java.util.LinkedHashMap<IItemKey, Long> supplies = new java.util.LinkedHashMap<>();
            List<RequesterItemEntry> entries = entries(types);
            for (int i = 0; i < types; i++) {
                IItemKey key = TestItemKey.of(entries.get(i).item());
                supplies.put(key, (long) i);
            }
            for (int provider = 0; provider < 20; provider++) {
                controller.registerSupply(new BlockPos(provider, 0, 0), supplies, 20);
            }
            for (int order = 0; order < 100; order++) {
                controller.placeOrder(TestItemKey.of(entries.get(order).item()), 64, new BlockPos(100 + order, 0, 0));
            }
            long bestSupply = Long.MAX_VALUE;
            long bestSort = Long.MAX_VALUE;
            long bestLightOrders = Long.MAX_VALUE;
            long bestMissingOrders = Long.MAX_VALUE;
            for (int iteration = 0; iteration < 3; iteration++) {
                long start = System.nanoTime();
                var capabilityMap = controller.getSupplyCapabilities();
                bestSupply = Math.min(bestSupply, System.nanoTime() - start);
                start = System.nanoTime();
                ArrayList<Map.Entry<IItemKey, com.logistics.core.lib.network.SupplyCapability>> sorted =
                        new ArrayList<>(capabilityMap.entrySet());
                sorted.sort((a, b) -> {
                    var as = a.getKey().toStack(1);
                    var bs = b.getKey().toStack(1);
                    int byItem = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(as.getItem())
                            .compareTo(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(bs.getItem()));
                    if (byItem != 0) return byItem;
                    return Integer.compare(as.getComponentsPatch().hashCode(), bs.getComponentsPatch().hashCode());
                });
                bestSort = Math.min(bestSort, System.nanoTime() - start);
                start = System.nanoTime();
                controller.snapshotOrders(64, false);
                bestLightOrders = Math.min(bestLightOrders, System.nanoTime() - start);
                start = System.nanoTime();
                controller.snapshotOrders(64, true);
                bestMissingOrders = Math.min(bestMissingOrders, System.nanoTime() - start);
            }
            report.append(String.format(
                    "server_types=%d providers=20 unfinished_orders=100 supply_snapshot_ms=%.3f inventory_sort_ms=%.3f order_snapshot_light_ms=%.3f order_snapshot_missing_ms=%.3f%n",
                    types, bestSupply / 1_000_000.0, bestSort / 1_000_000.0,
                    bestLightOrders / 1_000_000.0, bestMissingOrders / 1_000_000.0));
        }
    }

    private List<RequesterItemEntry> entries(int count) {
        List<RequesterItemEntry> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ItemStack stack = new ItemStack(Items.DIAMOND);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("component_" + i));
            result.add(new RequesterItemEntry(stack, i % 1000L == 0 ? 2_147_483_648L + i : i, i % 17 == 0));
        }
        return result;
    }
}

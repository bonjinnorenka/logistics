package com.logistics.pipe.requester;

import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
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
        report.append("not_measured_here=initial GUI display time, scroll frame time, real server-tick addition, client memory; see final report\n");
        Path output = Path.of("build/reports/requester-performance.txt");
        Files.createDirectories(output.getParent());
        Files.writeString(output, report);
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

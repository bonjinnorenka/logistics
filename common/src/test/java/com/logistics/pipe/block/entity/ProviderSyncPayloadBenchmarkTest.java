package com.logistics.pipe.block.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reproducible payload-size and CPU-cost benchmark for the provider queue sync fix.
 * Writes machine-readable results to {@code build/reports/provider-sync-benchmark.json}; timings
 * are informational and intentionally not asserted in CI.
 */
@DisplayName("Provider sync payload benchmark")
class ProviderSyncPayloadBenchmarkTest {
    private static final int[] QUEUE_SIZES = {1_056, 10_000};
    private static final int ROUNDS = 30;

    @Test
    void measureUnfilteredAndFilteredSyncPayloads() throws IOException {
        StringBuilder json = new StringBuilder("{\n");
        for (int sizeIndex = 0; sizeIndex < QUEUE_SIZES.length; sizeIndex++) {
            int size = QUEUE_SIZES[sizeIndex];
            CompoundTag unfiltered = persistentTag(size);
            CompoundTag filtered = PipeBlockEntity.filterProviderDispatchQueuesForSync(unfiltered);

            assertThat(filtered.getCompound("LogisticsData").getCompound("ModuleState")
                    .getCompound("providermodule").contains("dispatch_queue")).isFalse();
            assertThat(unfiltered.getCompound("LogisticsData").getCompound("ModuleState")
                    .getCompound("providermodule").getList("dispatch_queue", 10)).hasSize(size);

            Measurement legacy = measure(unfiltered);
            Measurement current = measure(filtered);
            if (sizeIndex > 0) json.append(",\n");
            json.append("  \"").append(size).append("\": {")
                    .append("\"legacyUncompressedBytes\": ").append(legacy.uncompressedBytes).append(',')
                    .append("\"legacyCompressedBytes\": ").append(legacy.compressedBytes).append(',')
                    .append("\"legacySerializeP50Nanos\": ").append(legacy.p50Nanos).append(',')
                    .append("\"filteredUncompressedBytes\": ").append(current.uncompressedBytes).append(',')
                    .append("\"filteredCompressedBytes\": ").append(current.compressedBytes).append(',')
                    .append("\"filteredSerializeP50Nanos\": ").append(current.p50Nanos).append('}');
        }
        json.append("\n}\n");

        Path report = Path.of("build", "reports", "provider-sync-benchmark.json");
        Files.createDirectories(report.getParent());
        Files.writeString(report, json.toString(), StandardCharsets.UTF_8);
    }

    private static Measurement measure(CompoundTag tag) throws IOException {
        // Warm the encoder before the measured rounds. The report compares the same binary NBT
        // encoding path a block-entity update ultimately uses, not a full network send.
        for (int i = 0; i < 5; i++) writeUncompressed(tag);
        List<Long> timings = new ArrayList<>();
        byte[] uncompressed = null;
        for (int i = 0; i < ROUNDS; i++) {
            long start = System.nanoTime();
            uncompressed = writeUncompressed(tag);
            timings.add(System.nanoTime() - start);
        }
        Collections.sort(timings);
        return new Measurement(uncompressed.length, gzip(uncompressed).length, timings.get(timings.size() / 2));
    }

    private static byte[] writeUncompressed(CompoundTag tag) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        NbtIo.write(tag, new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    private static byte[] gzip(byte[] input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(input);
        }
        return bytes.toByteArray();
    }

    private static CompoundTag persistentTag(int queueSize) {
        CompoundTag root = new CompoundTag();
        CompoundTag logistics = new CompoundTag();
        CompoundTag moduleStates = new CompoundTag();
        CompoundTag provider = new CompoundTag();
        provider.putInt("mode", 1);
        ListTag queue = new ListTag();
        for (int i = 0; i < queueSize; i++) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", "minecraft:iron_ingot");
            entry.putLong("amount", 64);
            entry.putIntArray("requester", new int[]{-72 + (i % 17), 83, 76 + (i % 19)});
            entry.putString("delivery_uuid", UUID.nameUUIDFromBytes(("delivery-" + i).getBytes(StandardCharsets.UTF_8)).toString());
            queue.add(entry);
        }
        provider.put("dispatch_queue", queue);
        moduleStates.put("providermodule", provider);
        logistics.put("ModuleState", moduleStates);
        logistics.putInt("PoweredArmMask", 0);
        logistics.putLong("Energy", 0);
        root.put("LogisticsData", logistics);
        return root;
    }

    private record Measurement(int uncompressedBytes, int compressedBytes, long p50Nanos) {}
}

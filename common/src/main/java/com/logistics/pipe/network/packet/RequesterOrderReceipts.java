package com.logistics.pipe.network.packet;

import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.ui.RequesterScreenHandler;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Restart-surviving replay cache access shared by single and batch order packets. */
final class RequesterOrderReceipts {
    private RequesterOrderReceipts() {}

    static List<LogisticsWorldData.OrderLine> line(ItemStack item, int amount) {
        return List.of(new LogisticsWorldData.OrderLine(item.copyWithCount(1), amount));
    }

    static List<LogisticsWorldData.OrderLine> lines(List<RequestBatchOrderPacket.Line> lines) {
        List<LogisticsWorldData.OrderLine> result = new ArrayList<>(lines.size());
        for (RequestBatchOrderPacket.Line line : lines) {
            result.add(new LogisticsWorldData.OrderLine(line.item().copyWithCount(1), line.amount()));
        }
        return result;
    }

    @Nullable
    static List<RequesterOrderResultPacket.LineResult> find(RequesterScreenHandler menu, long nonce,
            boolean batch, List<LogisticsWorldData.OrderLine> intent) {
        LogisticsWorldData.OrderReceiptLookup lookup = lookup(menu, nonce, batch, intent);
        return lookup.status() == LogisticsWorldData.OrderReceiptStatus.MATCH ? lookup.results() : null;
    }

    static LogisticsWorldData.OrderReceiptLookup lookup(RequesterScreenHandler menu, long nonce,
            boolean batch, List<LogisticsWorldData.OrderLine> intent) {
        Level level = level(menu);
        if (level == null) {
            return new LogisticsWorldData.OrderReceiptLookup(
                    LogisticsWorldData.OrderReceiptStatus.NOT_FOUND, List.of());
        }
        return LogisticsWorldData.lookupOrderReceipt(level, menu.getPipePos(), menu.viewerId(), nonce, batch, intent);
    }

    static void record(RequesterScreenHandler menu, long nonce, boolean batch,
            List<LogisticsWorldData.OrderLine> intent, List<RequesterOrderResultPacket.LineResult> results) {
        Level level = level(menu);
        boolean hasSideEffect = results.stream().anyMatch(result -> "ACCEPTED".equals(result.status()));
        if (level != null && hasSideEffect) {
            LogisticsWorldData.recordOrderReceipt(level, menu.getPipePos(), menu.viewerId(), nonce, batch, intent, results);
        }
    }

    @Nullable
    private static Level level(RequesterScreenHandler menu) {
        return menu.pipeEntity() == null ? null : menu.pipeEntity().getLevel();
    }
}

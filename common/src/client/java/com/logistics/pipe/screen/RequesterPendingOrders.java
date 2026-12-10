package com.logistics.pipe.screen;

import com.logistics.pipe.network.LogisticsWorldData;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded client-side memory of manual-order intents whose outcome may still be unknown.
 * Unlike screen instance fields, this survives closing and reopening the requester GUI for the
 * receipt TTL window, so repeating the same intent reuses its original nonce instead of risking
 * a duplicate logical order. It is intentionally not a permanent order journal.
 */
final class RequesterPendingOrders {
    private static final long TTL_MILLIS = 5L * 60L * 1000L;
    private static final int MAX_PENDING_INTENTS = 64;
    private static final int MAX_PENDING_PER_PIPE_KIND = 8;

    private record Key(String dimension, BlockPos pipePos, boolean batch) {}
    private record Pending(long nonce, List<LogisticsWorldData.OrderLine> intent, long createdAt) {}

    private static final LinkedHashMap<Key, List<Pending>> PENDING = new LinkedHashMap<>();

    private RequesterPendingOrders() {}

    static List<LogisticsWorldData.OrderLine> singleIntent(ItemStack item, int amount) {
        return List.of(new LogisticsWorldData.OrderLine(item.copyWithCount(1), amount));
    }

    static List<LogisticsWorldData.OrderLine> batchIntent(List<RequesterClientData.CartLine> lines) {
        List<LogisticsWorldData.OrderLine> intent = new ArrayList<>(lines.size());
        for (RequesterClientData.CartLine line : lines) {
            intent.add(new LogisticsWorldData.OrderLine(line.item().copyWithCount(1), line.amount()));
        }
        return List.copyOf(intent);
    }

    @Nullable
    static synchronized Long find(BlockPos pipePos, boolean batch, List<LogisticsWorldData.OrderLine> intent) {
        prune(System.currentTimeMillis());
        List<Pending> entries = PENDING.get(key(pipePos, batch));
        if (entries == null) return null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Pending pending = entries.get(i);
            if (intentsMatch(pending.intent(), intent)) return pending.nonce();
        }
        return null;
    }

    static synchronized void remember(BlockPos pipePos, boolean batch, long nonce,
            List<LogisticsWorldData.OrderLine> intent) {
        long now = System.currentTimeMillis();
        prune(now);
        Key key = key(pipePos, batch);
        List<Pending> entries = PENDING.computeIfAbsent(key, unused -> new ArrayList<>());
        entries.removeIf(pending -> pending.nonce() == nonce || intentsMatch(pending.intent(), intent));
        entries.add(new Pending(nonce, copyIntent(intent), now));
        while (entries.size() > MAX_PENDING_PER_PIPE_KIND) entries.removeFirst();
        while (PENDING.values().stream().mapToInt(List::size).sum() > MAX_PENDING_INTENTS) {
            var iterator = PENDING.entrySet().iterator();
            if (!iterator.hasNext()) break;
            Map.Entry<Key, List<Pending>> eldest = iterator.next();
            eldest.getValue().removeFirst();
            if (eldest.getValue().isEmpty()) iterator.remove();
        }
    }

    static synchronized void forget(BlockPos pipePos, boolean batch, long nonce) {
        Key key = key(pipePos, batch);
        List<Pending> entries = PENDING.get(key);
        if (entries == null) return;
        entries.removeIf(pending -> pending.nonce() == nonce);
        if (entries.isEmpty()) PENDING.remove(key);
    }

    static synchronized void clearForTests() {
        PENDING.clear();
    }

    static synchronized int sizeForTests() {
        prune(System.currentTimeMillis());
        return PENDING.values().stream().mapToInt(List::size).sum();
    }

    private static Key key(BlockPos pipePos, boolean batch) {
        Minecraft minecraft = Minecraft.getInstance();
        String dimension = minecraft == null || minecraft.level == null
                ? "<no-level>" : minecraft.level.dimension().location().toString();
        return new Key(dimension, pipePos.immutable(), batch);
    }

    private static void prune(long now) {
        var iterator = PENDING.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Key, List<Pending>> entry = iterator.next();
            entry.getValue().removeIf(pending -> now - pending.createdAt() > TTL_MILLIS);
            if (entry.getValue().isEmpty()) iterator.remove();
        }
    }

    private static List<LogisticsWorldData.OrderLine> copyIntent(List<LogisticsWorldData.OrderLine> intent) {
        List<LogisticsWorldData.OrderLine> copy = new ArrayList<>(intent.size());
        for (LogisticsWorldData.OrderLine line : intent) {
            copy.add(new LogisticsWorldData.OrderLine(line.item().copyWithCount(1), line.amount()));
        }
        return List.copyOf(copy);
    }

    private static boolean intentsMatch(
            List<LogisticsWorldData.OrderLine> left, List<LogisticsWorldData.OrderLine> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (a.amount() != b.amount() || !ItemStack.isSameItemSameComponents(a.item(), b.item())) return false;
        }
        return true;
    }
}

package com.logistics.pipe.requester;

import net.minecraft.core.registries.BuiltInRegistries;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Deterministic filter/sort pipeline for the client-side requester browser. */
public final class RequesterItemBrowser {
    public enum SortMode { NAME, STOCK, MOD, REGISTRY_ID, RECENT, FREQUENCY }
    public enum Filter { ALL, STOCK, CRAFTABLE, FAVORITES }

    private RequesterItemBrowser() {}

    public static List<RequesterItemEntry> apply(
            Collection<RequesterItemEntry> entries,
            String query,
            Filter filter,
            SortMode sort,
            boolean ascending,
            Set<RequesterItemIdentity> favorites,
            Map<RequesterItemIdentity, Long> recentTimes,
            Map<RequesterItemIdentity, Integer> frequencies) {
        RequesterSearchQuery parsed = RequesterSearchQuery.parse(query);
        List<RequesterItemEntry> visible = new ArrayList<>();
        for (RequesterItemEntry entry : entries) {
            if (!parsed.isEmpty() && !parsed.test(entry.item())) continue;
            if (filter == Filter.STOCK && entry.stock() <= 0) continue;
            if (filter == Filter.CRAFTABLE && !entry.craftable()) continue;
            if (filter == Filter.FAVORITES && !favorites.contains(entry.identity())) continue;
            visible.add(entry);
        }
        Comparator<RequesterItemEntry> comparator = comparator(sort, recentTimes, frequencies)
                .thenComparing(e -> BuiltInRegistries.ITEM.getKey(e.item().getItem()).toString())
                .thenComparingInt(e -> e.identity().components().hashCode());
        if (!ascending) comparator = comparator.reversed()
                .thenComparing(e -> BuiltInRegistries.ITEM.getKey(e.item().getItem()).toString())
                .thenComparingInt(e -> e.identity().components().hashCode());
        visible.sort(comparator);
        return visible;
    }

    private static Comparator<RequesterItemEntry> comparator(
            SortMode sort, Map<RequesterItemIdentity, Long> recentTimes,
            Map<RequesterItemIdentity, Integer> frequencies) {
        return switch (sort) {
            case NAME -> Comparator.comparing(e -> e.item().getHoverName().getString(), String.CASE_INSENSITIVE_ORDER);
            case STOCK -> Comparator.comparingLong(RequesterItemEntry::stock);
            case MOD -> Comparator.comparing(e -> BuiltInRegistries.ITEM.getKey(e.item().getItem()).getNamespace());
            case REGISTRY_ID -> Comparator.comparing(e -> BuiltInRegistries.ITEM.getKey(e.item().getItem()).toString());
            case RECENT -> Comparator.comparingLong(e -> recentTimes.getOrDefault(e.identity(), 0L));
            case FREQUENCY -> Comparator.comparingInt(e -> frequencies.getOrDefault(e.identity(), 0));
        };
    }
}

package com.logistics.pipe.screen;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.logistics.pipe.requester.RequesterAmounts;
import com.logistics.pipe.requester.RequesterItemIdentity;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-user client-side favorites, order history, frequencies and presets. */
public final class RequesterClientData {
    public record CartLine(ItemStack item, int amount) {}
    public record Preset(String name, List<CartLine> lines) {}
    public record HistoryLine(long time, ItemStack item, int amount) {}

    private static final int HISTORY_LIMIT = 200;
    private static final int PRESET_LIMIT = 64;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final RequesterClientData INSTANCE = new RequesterClientData();

    private final LinkedHashMap<RequesterItemIdentity, Integer> favoriteAmounts = new LinkedHashMap<>();
    private final LinkedHashMap<RequesterItemIdentity, Integer> frequencies = new LinkedHashMap<>();
    private final LinkedHashMap<RequesterItemIdentity, Long> recents = new LinkedHashMap<>();
    private final LinkedHashMap<RequesterItemIdentity, ItemStack> keys = new LinkedHashMap<>();
    private final List<HistoryLine> history = new ArrayList<>();
    private final List<Preset> presets = new ArrayList<>();
    private final Path fileOverride;
    private boolean loaded;
    private long mutationVersion;
    private boolean searchPersistenceEnabled = true;
    private String persistedSearch = "";
    private RequesterLayoutSettings layoutSettings = RequesterLayoutSettings.defaults();

    private RequesterClientData() {
        this(null);
    }

    private RequesterClientData(Path fileOverride) {
        this.fileOverride = fileOverride;
    }

    public static RequesterClientData get() {
        INSTANCE.load();
        return INSTANCE;
    }

    static RequesterClientData loadForTesting(Path file) {
        RequesterClientData data = new RequesterClientData(file);
        data.load();
        return data;
    }

    public boolean isFavorite(RequesterItemIdentity id) { return favoriteAmounts.containsKey(id); }
    public Map<RequesterItemIdentity, Integer> favoriteAmounts() { return favoriteAmounts; }
    public Map<RequesterItemIdentity, Integer> frequencies() { return frequencies; }
    public Map<RequesterItemIdentity, Long> recents() { return recents; }
    public List<HistoryLine> history() { return List.copyOf(history); }
    public List<Preset> presets() { return List.copyOf(presets); }
    public boolean searchPersistenceEnabled() { return searchPersistenceEnabled; }
    public String persistedSearch() { return persistedSearch; }
    public RequesterLayoutSettings layoutSettings() { return layoutSettings; }

    public void setLayoutSettings(RequesterLayoutSettings settings) {
        layoutSettings = settings == null ? RequesterLayoutSettings.defaults() : settings;
        save();
    }

    public void resetLayoutSettings() {
        setLayoutSettings(RequesterLayoutSettings.defaults());
    }

    public void setSearchPersistenceEnabled(boolean enabled) {
        searchPersistenceEnabled = enabled;
        save();
    }

    public void setPersistedSearch(String search) {
        persistedSearch = search == null ? "" : search;
        save();
    }

    public int defaultAmount(RequesterItemIdentity id) {
        return favoriteAmounts.getOrDefault(id, 1);
    }

    public void toggleFavorite(ItemStack item, RequesterItemIdentity id, int amount) {
        if (favoriteAmounts.remove(id) == null) {
            favoriteAmounts.put(id, RequesterAmounts.clamp(amount));
            keys.put(id, item.copy());
        }
        save();
    }

    public void recordOrder(ItemStack item, int amount) {
        RequesterItemIdentity id = RequesterItemIdentity.of(item);
        keys.put(id, item.copy());
        frequencies.merge(id, 1, Integer::sum);
        recents.put(id, System.currentTimeMillis());
        history.add(0, new HistoryLine(System.currentTimeMillis(), item.copy(), amount));
        while (history.size() > HISTORY_LIMIT) history.remove(history.size() - 1);
        save();
    }

    public void removeHistory(int index) {
        if (index >= 0 && index < history.size()) {
            history.remove(index);
            save();
        }
    }

    public void addPreset(String name, List<CartLine> lines) {
        if (name == null || name.isBlank() || lines.isEmpty() || presets.size() >= PRESET_LIMIT) return;
        presets.removeIf(p -> p.name().equals(name));
        presets.add(new Preset(name, aggregate(lines)));
        for (CartLine line : lines) keys.put(RequesterItemIdentity.of(line.item()), line.item().copy());
        save();
    }

    public void deletePreset(int index) {
        if (index >= 0 && index < presets.size()) {
            presets.remove(index);
            save();
        }
    }

    public static List<CartLine> aggregate(List<CartLine> lines) {
        LinkedHashMap<RequesterItemIdentity, Long> totals = new LinkedHashMap<>();
        LinkedHashMap<RequesterItemIdentity, ItemStack> items = new LinkedHashMap<>();
        for (CartLine line : lines) {
            if (line.item().isEmpty() || line.amount() <= 0) continue;
            RequesterItemIdentity id = RequesterItemIdentity.of(line.item());
            totals.merge(id, (long) line.amount(), Long::sum);
            items.putIfAbsent(id, line.item().copy());
        }
        List<CartLine> result = new ArrayList<>();
        for (Map.Entry<RequesterItemIdentity, Long> entry : totals.entrySet()) {
            long remaining = entry.getValue();
            while (remaining > 0) {
                int amount = (int) Math.min(RequesterAmounts.maxRequest(), remaining);
                result.add(new CartLine(items.get(entry.getKey()).copy(), amount));
                remaining -= amount;
            }
        }
        return List.copyOf(result);
    }

    private Path file() {
        return fileOverride != null ? fileOverride : Path.of("config", "logistics", "requester-client.json");
    }

    private void load() {
        if (loaded) return;
        loaded = true;
        Path file = file();
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file)) {
            Map<String, Object> root = GSON.fromJson(reader, new TypeToken<Map<String, Object>>() {}.getType());
            if (root == null) return;
            searchPersistenceEnabled = !(root.get("searchPersistence") instanceof Boolean b) || b;
            persistedSearch = String.valueOf(root.getOrDefault("search", ""));
            layoutSettings = readLayoutSettings(root.get("layoutSettings"));
            readKeyed(root.get("favorites"), favoriteAmounts);
            readKeyed(root.get("frequencies"), frequencies);
            Object recentObject = root.get("recents");
            if (recentObject instanceof Map<?, ?> recent) {
                for (Map.Entry<?, ?> e : recent.entrySet()) {
                    ItemStack stack = decodeKey(String.valueOf(e.getKey()));
                    if (!stack.isEmpty()) {
                        recents.put(RequesterItemIdentity.of(stack), ((Number) e.getValue()).longValue());
                        keys.put(RequesterItemIdentity.of(stack), stack);
                    }
                }
            }
            Object historyObject = root.get("history");
            if (historyObject instanceof List<?> rows) {
                for (Object rowObject : rows) if (rowObject instanceof Map<?, ?> row) {
                    ItemStack stack = decodeKey(String.valueOf(row.get("item")));
                    if (!stack.isEmpty()) history.add(new HistoryLine(
                            row.get("time") instanceof Number n ? n.longValue() : 0L, stack,
                            row.get("amount") instanceof Number n ? n.intValue() : 1));
                }
            }
            Object presetsObject = root.get("presets");
            if (presetsObject instanceof List<?> rows) {
                for (Object rowObject : rows) if (rowObject instanceof Map<?, ?> row) {
                    String name = String.valueOf(row.get("name"));
                    List<CartLine> lines = new ArrayList<>();
                    Object linesObject = row.get("lines");
                    if (linesObject instanceof List<?> lineRows) {
                        for (Object lineObject : lineRows) if (lineObject instanceof Map<?, ?> line) {
                            ItemStack stack = decodeKey(String.valueOf(line.get("item")));
                            if (!stack.isEmpty()) lines.add(new CartLine(stack,
                                    line.get("amount") instanceof Number n ? n.intValue() : 1));
                        }
                    }
                    if (!name.isBlank() && !lines.isEmpty()) presets.add(new Preset(name, lines));
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Corrupt per-user convenience data must never prevent the GUI from opening.
        }
    }

    private static RequesterLayoutSettings readLayoutSettings(Object object) {
        if (!(object instanceof Map<?, ?> map)) return RequesterLayoutSettings.defaults();
        return new RequesterLayoutSettings(
                RequesterLayoutSettings.parseMode(map.get("mode")),
                readInt(map.get("customMaxWidth"), RequesterLayoutSettings.DEFAULT_MAX_WIDTH),
                readInt(map.get("customMaxHeight"), RequesterLayoutSettings.DEFAULT_MAX_HEIGHT));
    }

    private static int readInt(Object value, int fallback) {
        if (value instanceof Number number) return number.intValue();
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private void readKeyed(Object object, LinkedHashMap<RequesterItemIdentity, Integer> target) {
        if (!(object instanceof Map<?, ?> map)) return;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            ItemStack stack = decodeKey(String.valueOf(e.getKey()));
            if (!stack.isEmpty()) {
                RequesterItemIdentity id = RequesterItemIdentity.of(stack);
                target.put(id, ((Number) e.getValue()).intValue());
                keys.put(id, stack);
            }
        }
    }

    public long mutationVersion() { return mutationVersion; }

    private void save() {
        mutationVersion++;
        try {
            Path file = file();
            Files.createDirectories(file.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("searchPersistence", searchPersistenceEnabled);
            root.put("search", persistedSearch);
            Map<String, Object> layoutOut = new LinkedHashMap<>();
            layoutOut.put("mode", layoutSettings.mode().name());
            layoutOut.put("customMaxWidth", layoutSettings.customMaxWidth());
            layoutOut.put("customMaxHeight", layoutSettings.customMaxHeight());
            root.put("layoutSettings", layoutOut);
            root.put("favorites", keyed(favoriteAmounts));
            root.put("frequencies", keyed(frequencies));
            Map<String, Long> recentOut = new LinkedHashMap<>();
            for (var e : recents.entrySet()) recentOut.put(encodeKey(e.getKey()), e.getValue());
            root.put("recents", recentOut);
            List<Map<String, Object>> historyOut = new ArrayList<>();
            for (HistoryLine line : history) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("time", line.time());
                row.put("item", encodeStack(line.item()));
                row.put("amount", line.amount());
                historyOut.add(row);
            }
            root.put("history", historyOut);
            List<Map<String, Object>> presetOut = new ArrayList<>();
            for (Preset preset : presets) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", preset.name());
                List<Map<String, Object>> lines = new ArrayList<>();
                for (CartLine line : preset.lines()) {
                    Map<String, Object> lineOut = new LinkedHashMap<>();
                    lineOut.put("item", encodeStack(line.item()));
                    lineOut.put("amount", line.amount());
                    lines.add(lineOut);
                }
                row.put("lines", lines);
                presetOut.add(row);
            }
            root.put("presets", presetOut);
            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(root, writer);
            }
        } catch (IOException ignored) {
        }
    }

    private Map<String, Integer> keyed(LinkedHashMap<RequesterItemIdentity, Integer> source) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (var e : source.entrySet()) out.put(encodeKey(e.getKey()), e.getValue());
        return out;
    }

    private String encodeKey(RequesterItemIdentity id) {
        ItemStack stack = keys.get(id);
        return stack != null ? encodeStack(stack) : id.itemId() + "|" + id.components().hashCode();
    }

    /** Full component-aware identity. The registry-aware ItemStack codec is used whenever a world
     * is open; the legacy hash form remains readable for older convenience files. */
    private static String encodeStack(ItemStack stack) {
        ItemStack single = stack.copyWithCount(1);
        if (Minecraft.getInstance().level != null) {
            try {
                var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
                JsonElement encoded = ItemStack.CODEC.encodeStart(ops, single).result().orElse(null);
                if (encoded != null) return encoded.toString();
            } catch (RuntimeException ignored) {
            }
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()) + "|" + stack.getComponentsPatch().hashCode();
    }

    /** Decodes items still present in the registry; entries from removed mods safely disappear. */
    private static ItemStack decodeKey(String encoded) {
        if (encoded.startsWith("{") && Minecraft.getInstance().level != null) {
            try {
                var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
                return ItemStack.CODEC.parse(ops, JsonParser.parseString(encoded)).result()
                        .map(stack -> stack.copyWithCount(1)).orElse(ItemStack.EMPTY);
            } catch (RuntimeException ignored) {
                return ItemStack.EMPTY;
            }
        }
        String[] parts = encoded.split("\\|", 2);
        var itemId = com.logistics.core.lib.resource.ResourceId.tryParse(parts[0]);
        if (itemId == null) return ItemStack.EMPTY;
        ResourceLocation item = itemId.toIdentifier();
        Item value = BuiltInRegistries.ITEM.get(item);
        if (value == null) return ItemStack.EMPTY;
        return new ItemStack(value);
    }
}

package com.logistics.pipe.network;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Small amount of world-scoped logistics metadata. The boot epoch distinguishes a fresh server
 * process from an ordinary chunk reload, allowing one-shot reconciliation without treating every
 * block-entity load as a restart.
 */
public class LogisticsWorldData extends SavedData {
    private static final String NAME = "logistics_world_data";
    private static final int VERSION = 1;
    private static final Map<MinecraftServer, Long> BOOT_EPOCHS = new WeakHashMap<>();

    private static final int MAX_TERMINAL_ORDERS = 10000;

    private long bootEpoch;
    private final LinkedHashMap<UUID, String> terminalOrders = new LinkedHashMap<>();

    public static final Factory<LogisticsWorldData> FACTORY = new Factory<>(
            LogisticsWorldData::new,
            (tag, registries) -> load(tag),
            DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    private static LogisticsWorldData load(CompoundTag tag) {
        LogisticsWorldData data = new LogisticsWorldData();
        data.bootEpoch = tag.getLong("boot_epoch");
        ListTag terminal = tag.getList("terminal_orders", Tag.TAG_COMPOUND);
        for (int i = 0; i < terminal.size(); i++) {
            CompoundTag entry = terminal.getCompound(i);
            try {
                data.terminalOrders.put(UUID.fromString(entry.getString("id")), entry.getString("state"));
            } catch (IllegalArgumentException ignored) {
                // Skip corrupt entries rather than rejecting the world save.
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("version", VERSION);
        tag.putLong("boot_epoch", bootEpoch);
        ListTag terminal = new ListTag();
        for (Map.Entry<UUID, String> entry : terminalOrders.entrySet()) {
            CompoundTag entryTag = new CompoundTag();
            entryTag.putString("id", entry.getKey().toString());
            entryTag.putString("state", entry.getValue());
            terminal.add(entryTag);
        }
        tag.put("terminal_orders", terminal);
        return tag;
    }

    /** Current server-boot epoch, incremented exactly once per MinecraftServer instance. */
    public static synchronized long currentBootEpoch(Level level) {
        MinecraftServer server = level.getServer();
        Long cached = BOOT_EPOCHS.get(server);
        if (cached != null) return cached;

        LogisticsWorldData data = server.overworld().getDataStorage().computeIfAbsent(FACTORY, NAME);
        data.bootEpoch++;
        data.setDirty();
        BOOT_EPOCHS.put(server, data.bootEpoch);
        return data.bootEpoch;
    }

    private static LogisticsWorldData get(Level level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, NAME);
    }

    /** Record a terminal order id. Ids are unique, so repeating the same transition is idempotent. */
    public static synchronized void recordTerminalOrder(Level level, UUID orderId, String state) {
        if (level.isClientSide() || orderId == null) return;
        LogisticsWorldData data = get(level);
        data.terminalOrders.remove(orderId);
        data.terminalOrders.put(orderId, state);
        while (data.terminalOrders.size() > MAX_TERMINAL_ORDERS) {
            UUID eldest = data.terminalOrders.keySet().iterator().next();
            data.terminalOrders.remove(eldest);
        }
        data.setDirty();
    }

    /** Whether this order reached a terminal state in a previous or current server run. */
    public static synchronized boolean isTerminalOrder(Level level, UUID orderId) {
        return orderId != null && get(level).terminalOrders.containsKey(orderId);
    }
}

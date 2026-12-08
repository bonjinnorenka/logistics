package com.logistics.pipe.network;

import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.resource.ResourceId;
import com.logistics.core.lib.storage.IItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    private static final int VERSION = 2;
    private static final Map<MinecraftServer, Long> BOOT_EPOCHS = new WeakHashMap<>();

    private static final int MAX_TERMINAL_ORDERS = 10000;

    /** Logical order state that must survive a normal server restart. Amounts are items, not stacks. */
    public record ActiveOrder(
            UUID orderId,
            ItemStack item,
            long queued,
            long inTransit,
            BlockPos requester,
            ResourceKey<Level> dimension,
            FulfillmentMode fulfillmentMode) {
        ActiveOrder copy() {
            return new ActiveOrder(orderId, item.copy(), queued, inTransit, requester, dimension, fulfillmentMode);
        }
    }

    private long bootEpoch;
    private final LinkedHashMap<UUID, String> terminalOrders = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, ActiveOrder> activeOrders = new LinkedHashMap<>();

    public static final Factory<LogisticsWorldData> FACTORY = new Factory<>(
            LogisticsWorldData::new,
            LogisticsWorldData::load,
            DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    private static LogisticsWorldData load(CompoundTag tag, HolderLookup.Provider registries) {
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
        RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag active = tag.getList("active_orders", Tag.TAG_COMPOUND);
        for (int i = 0; i < active.size(); i++) {
            CompoundTag entry = active.getCompound(i);
            try {
                UUID id = UUID.fromString(entry.getString("id"));
                var parsedItem = ItemStack.CODEC.parse(ops, entry.getCompound("item")).result();
                int[] requesterArray = entry.getIntArray("requester");
                if (parsedItem.isEmpty() || requesterArray.length < 3) continue;
                FulfillmentMode mode;
                try {
                    mode = FulfillmentMode.valueOf(entry.getString("fulfillment_mode"));
                } catch (IllegalArgumentException unknownMode) {
                    mode = FulfillmentMode.PARTIAL;
                }
                ResourceId dimensionId = ResourceId.tryParse(entry.getString("dimension"));
                ResourceKey<Level> dimension = dimensionId == null
                        ? Level.OVERWORLD
                        : ResourceKey.create(Registries.DIMENSION, dimensionId.toIdentifier());
                if (!data.terminalOrders.containsKey(id)) {
                    data.activeOrders.put(id, new ActiveOrder(
                        id,
                        parsedItem.get(),
                        entry.getLong("queued"),
                        entry.getLong("in_transit"),
                        new BlockPos(requesterArray[0], requesterArray[1], requesterArray[2]),
                        dimension,
                        mode));
                }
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
        RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag active = new ListTag();
        for (Map.Entry<UUID, ActiveOrder> activeEntry : activeOrders.entrySet()) {
            ActiveOrder order = activeEntry.getValue();
            CompoundTag entryTag = new CompoundTag();
            entryTag.putString("id", activeEntry.getKey().toString());
            ItemStack.CODEC.encodeStart(ops, order.item().copyWithCount(1)).result()
                    .ifPresent(itemTag -> entryTag.put("item", itemTag));
            entryTag.putLong("queued", order.queued());
            entryTag.putLong("in_transit", order.inTransit());
            entryTag.putIntArray("requester", new int[] {
                    order.requester().getX(), order.requester().getY(), order.requester().getZ()});
            entryTag.putString("dimension", order.dimension().location().toString());
            entryTag.putString("fulfillment_mode", order.fulfillmentMode().name());
            active.add(entryTag);
        }
        tag.put("active_orders", active);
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
        data.activeOrders.remove(orderId);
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

    /** Upsert one active logical order. No dirty mark is written when nothing changed. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, ItemStack item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode) {
        if (level.isClientSide() || orderId == null || item == null || requester == null) return;
        if (queued <= 0 && inTransit <= 0) return;
        LogisticsWorldData data = get(level);
        ActiveOrder existing = data.activeOrders.get(orderId);
        if (isUnchanged(existing, level, queued, inTransit, requester, fulfillmentMode)
                && ItemStack.isSameItemSameComponents(existing.item(), item)) {
            return;
        }
        upsertActiveOrderTemplate(level, orderId, item.copyWithCount(1), queued, inTransit, requester, fulfillmentMode);
    }

    /** Item-key variant used on the hot path; unchanged entries allocate no replacement ItemStack. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, IItemKey item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode) {
        if (level.isClientSide() || orderId == null || item == null || requester == null) return;
        if (queued <= 0 && inTransit <= 0) return;
        ActiveOrder existing = get(level).activeOrders.get(orderId);
        if (isUnchanged(existing, level, queued, inTransit, requester, fulfillmentMode)
                && item.matches(existing.item())) {
            return;
        }
        upsertActiveOrderTemplate(level, orderId, item.toStack(1), queued, inTransit, requester, fulfillmentMode);
    }

    private static boolean isUnchanged(ActiveOrder existing, Level level, long queued, long inTransit,
            BlockPos requester, FulfillmentMode fulfillmentMode) {
        return existing != null && existing.queued() == queued && existing.inTransit() == inTransit
                && existing.requester().equals(requester) && existing.dimension().equals(level.dimension())
                && existing.fulfillmentMode() == fulfillmentMode;
    }

    private static synchronized void upsertActiveOrderTemplate(Level level, UUID orderId, ItemStack template,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode) {
        LogisticsWorldData data = get(level);
        data.activeOrders.remove(orderId);
        data.activeOrders.put(orderId, new ActiveOrder(
                orderId, template, queued, inTransit, requester, level.dimension(), fulfillmentMode));
        data.setDirty();
    }

    /** Whether this order is already represented by the persistent active-order ledger. */
    public static synchronized boolean isActiveOrder(Level level, UUID orderId) {
        return orderId != null && get(level).activeOrders.containsKey(orderId);
    }

    /** Visit restorable active orders for one requester without copying the whole ledger. */
    public static synchronized void forEachRestorableActiveOrder(Level level, BlockPos requester,
            java.util.function.Consumer<ActiveOrder> visitor) {
        LogisticsWorldData data = get(level);
        for (ActiveOrder order : data.activeOrders.values()) {
            if (!order.dimension().equals(level.dimension()) || !order.requester().equals(requester)
                    || data.terminalOrders.containsKey(order.orderId())) {
                continue;
            }
            visitor.accept(order);
        }
    }

    /** Immutable snapshot used when a requester joins a network after world load. */
    public static synchronized List<ActiveOrder> activeOrderSnapshot(Level level) {
        List<ActiveOrder> result = new ArrayList<>();
        for (ActiveOrder order : get(level).activeOrders.values()) {
            if (order.dimension().equals(level.dimension())) {
                result.add(order.copy());
            }
        }
        return result;
    }
}

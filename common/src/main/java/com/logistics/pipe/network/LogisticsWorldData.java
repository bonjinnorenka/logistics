package com.logistics.pipe.network;

import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.OrderPurpose;
import com.logistics.core.lib.resource.ResourceId;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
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
import org.jetbrains.annotations.Nullable;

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
    private static final int VERSION = 4;
    private static final Map<MinecraftServer, Long> BOOT_EPOCHS = new WeakHashMap<>();

    private static final int MAX_TERMINAL_ORDERS = 10000;
    private static final int MAX_ORDER_RECEIPTS = 1024;
    private static final long ORDER_RECEIPT_TTL_MILLIS = 5L * 60L * 1000L;

    /** Logical order state that must survive a normal server restart. Amounts are items, not stacks. */
    public record ActiveOrder(
            UUID orderId,
            ItemStack item,
            long queued,
            long inTransit,
            BlockPos requester,
            ResourceKey<Level> dimension,
            FulfillmentMode fulfillmentMode,
            boolean committedIngredient,
            OrderPurpose purpose,
            @Nullable BlockPos destinationInventory) {

        public ActiveOrder(UUID orderId, ItemStack item, long queued, long inTransit, BlockPos requester,
                ResourceKey<Level> dimension, FulfillmentMode fulfillmentMode, boolean committedIngredient) {
            this(orderId, item, queued, inTransit, requester, dimension, fulfillmentMode,
                    committedIngredient, committedIngredient ? OrderPurpose.INGREDIENT : OrderPurpose.REQUEST, null);
        }

        ActiveOrder copy() {
            return new ActiveOrder(orderId, item.copy(), queued, inTransit, requester, dimension,
                    fulfillmentMode, committedIngredient, purpose, destinationInventory);
        }
    }


    /** One manual-order line in a client intent or its authoritative server result. */
    public record OrderLine(ItemStack item, int amount) {}

    /**
     * Restart-surviving manual-order receipt. Unlike the terminal-order ledger this is keyed by
     * client nonce and requester pipe/player so a retry after a server restart can be answered
     * without placing a second logical order.
     */
    public record OrderReceipt(
            BlockPos pipePos,
            ResourceKey<Level> dimension,
            UUID playerId,
            long nonce,
            boolean batch,
            List<OrderLine> intent,
            List<RequesterOrderResultPacket.LineResult> results,
            long createdAt) {}

    public enum OrderReceiptStatus { NOT_FOUND, MATCH, CONFLICT }

    /** Receipt lookup that distinguishes a reusable replay from a live nonce/intent conflict. */
    public record OrderReceiptLookup(
            OrderReceiptStatus status, List<RequesterOrderResultPacket.LineResult> results) {
        static OrderReceiptLookup notFound() {
            return new OrderReceiptLookup(OrderReceiptStatus.NOT_FOUND, List.of());
        }

        static OrderReceiptLookup conflict() {
            return new OrderReceiptLookup(OrderReceiptStatus.CONFLICT, List.of());
        }

        static OrderReceiptLookup match(List<RequesterOrderResultPacket.LineResult> results) {
            return new OrderReceiptLookup(OrderReceiptStatus.MATCH, copyResults(results));
        }
    }

    private long bootEpoch;
    private final LinkedHashMap<UUID, String> terminalOrders = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, ActiveOrder> activeOrders = new LinkedHashMap<>();
    private final LinkedHashMap<String, OrderReceipt> orderReceipts = new LinkedHashMap<>();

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
                        mode,
                        entry.getBoolean("committed_ingredient"),
                        readOrderPurpose(entry, entry.getBoolean("committed_ingredient")),
                        readPos(entry, "destination_inventory")));
                }
            } catch (IllegalArgumentException ignored) {
                // Skip corrupt entries rather than rejecting the world save.
            }
        }
        ListTag receipts = tag.getList("order_receipts", Tag.TAG_COMPOUND);
        for (int i = 0; i < receipts.size(); i++) {
            CompoundTag entry = receipts.getCompound(i);
            try {
                OrderReceipt receipt = readReceipt(entry, ops);
                if (receipt != null) data.orderReceipts.put(receiptKey(receipt.pipePos(), receipt.dimension(), receipt.playerId(), receipt.nonce()), receipt);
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
            entryTag.putBoolean("committed_ingredient", order.committedIngredient());
            entryTag.putString("order_purpose", order.purpose().name());
            if (order.destinationInventory() != null) {
                entryTag.putIntArray("destination_inventory", new int[] {
                        order.destinationInventory().getX(), order.destinationInventory().getY(),
                        order.destinationInventory().getZ()});
            }
            active.add(entryTag);
        }
        tag.put("active_orders", active);
        pruneReceipts(System.currentTimeMillis());
        ListTag receipts = new ListTag();
        for (OrderReceipt receipt : orderReceipts.values()) {
            CompoundTag entryTag = writeReceipt(receipt, ops);
            if (entryTag != null) receipts.add(entryTag);
        }
        tag.put("order_receipts", receipts);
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

    private static OrderPurpose readOrderPurpose(CompoundTag entry, boolean committedIngredient) {
        OrderPurpose fallback = committedIngredient ? OrderPurpose.INGREDIENT : OrderPurpose.REQUEST;
        try {
            String encoded = entry.getString("order_purpose");
            return encoded.isEmpty() ? fallback : OrderPurpose.valueOf(encoded);
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    @Nullable
    private static BlockPos readPos(CompoundTag entry, String key) {
        int[] pos = entry.getIntArray(key);
        return pos.length >= 3 ? new BlockPos(pos[0], pos[1], pos[2]) : null;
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
        upsertActiveOrder(level, orderId, item, queued, inTransit, requester, fulfillmentMode, false);
    }

    /** Upsert one active logical order. No dirty mark is written when nothing changed. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, ItemStack item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode,
            boolean committedIngredient) {
        upsertActiveOrder(level, orderId, item, queued, inTransit, requester, fulfillmentMode,
                committedIngredient, committedIngredient ? OrderPurpose.INGREDIENT : OrderPurpose.REQUEST, null);
    }

    /** Upsert one active logical order with its network-order purpose metadata. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, ItemStack item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode,
            boolean committedIngredient, OrderPurpose purpose, @Nullable BlockPos destinationInventory) {
        if (level.isClientSide() || orderId == null || item == null || requester == null) return;
        if (queued <= 0 && inTransit <= 0) return;
        LogisticsWorldData data = get(level);
        ActiveOrder existing = data.activeOrders.get(orderId);
        if (isUnchanged(existing, level, queued, inTransit, requester, fulfillmentMode,
                committedIngredient, purpose, destinationInventory)
                && ItemStack.isSameItemSameComponents(existing.item(), item)) {
            return;
        }
        upsertActiveOrderTemplate(level, orderId, item.copyWithCount(1), queued, inTransit, requester,
                fulfillmentMode, committedIngredient, purpose, destinationInventory);
    }

    /** Item-key variant used on the hot path; unchanged entries allocate no replacement ItemStack. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, IItemKey item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode) {
        upsertActiveOrder(level, orderId, item, queued, inTransit, requester, fulfillmentMode, false);
    }

    /** Item-key variant used on the hot path; unchanged entries allocate no replacement ItemStack. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, IItemKey item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode,
            boolean committedIngredient) {
        upsertActiveOrder(level, orderId, item, queued, inTransit, requester, fulfillmentMode,
                committedIngredient, committedIngredient ? OrderPurpose.INGREDIENT : OrderPurpose.REQUEST, null);
    }

    /** Item-key variant used on the hot path; unchanged entries allocate no replacement ItemStack. */
    public static synchronized void upsertActiveOrder(Level level, UUID orderId, IItemKey item,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode,
            boolean committedIngredient, OrderPurpose purpose, @Nullable BlockPos destinationInventory) {
        if (level.isClientSide() || orderId == null || item == null || requester == null) return;
        if (queued <= 0 && inTransit <= 0) return;
        ActiveOrder existing = get(level).activeOrders.get(orderId);
        if (isUnchanged(existing, level, queued, inTransit, requester, fulfillmentMode,
                committedIngredient, purpose, destinationInventory)
                && item.matches(existing.item())) {
            return;
        }
        upsertActiveOrderTemplate(level, orderId, item.toStack(1), queued, inTransit, requester,
                fulfillmentMode, committedIngredient, purpose, destinationInventory);
    }

    private static boolean isUnchanged(ActiveOrder existing, Level level, long queued, long inTransit,
            BlockPos requester, FulfillmentMode fulfillmentMode, boolean committedIngredient,
            OrderPurpose purpose, @Nullable BlockPos destinationInventory) {
        return existing != null && existing.queued() == queued && existing.inTransit() == inTransit
                && existing.requester().equals(requester) && existing.dimension().equals(level.dimension())
                && existing.fulfillmentMode() == fulfillmentMode
                && existing.committedIngredient() == committedIngredient
                && existing.purpose() == purpose
                && java.util.Objects.equals(existing.destinationInventory(), destinationInventory);
    }

    private static synchronized void upsertActiveOrderTemplate(Level level, UUID orderId, ItemStack template,
            long queued, long inTransit, BlockPos requester, FulfillmentMode fulfillmentMode,
            boolean committedIngredient, OrderPurpose purpose, @Nullable BlockPos destinationInventory) {
        LogisticsWorldData data = get(level);
        data.activeOrders.remove(orderId);
        data.activeOrders.put(orderId, new ActiveOrder(
                orderId, template, queued, inTransit, requester, level.dimension(), fulfillmentMode,
                committedIngredient, purpose, destinationInventory));
        data.setDirty();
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

    /** Cache the authoritative result of a manual order intent for restart-safe replay. */
    public static synchronized void recordOrderReceipt(Level level, BlockPos pipePos, UUID playerId,
            long nonce, boolean batch, List<OrderLine> intent,
            List<RequesterOrderResultPacket.LineResult> results) {
        if (level.isClientSide() || pipePos == null || playerId == null || intent.isEmpty()) return;
        LogisticsWorldData data = get(level);
        String key = receiptKey(pipePos, level.dimension(), playerId, nonce);
        long now = System.currentTimeMillis();
        OrderReceipt existing = data.orderReceipts.get(key);
        if (existing != null && now - existing.createdAt() <= ORDER_RECEIPT_TTL_MILLIS) return;
        data.orderReceipts.remove(key);
        data.orderReceipts.put(key, new OrderReceipt(pipePos, level.dimension(), playerId, nonce, batch,
                copyLines(intent), copyResults(results), now));
        data.pruneReceipts(now);
        data.setDirty();
    }

    /** Return a restart-surviving result only when nonce and complete intent both match. */
    public static synchronized List<RequesterOrderResultPacket.LineResult> findOrderReceipt(Level level,
            BlockPos pipePos, UUID playerId, long nonce, boolean batch, List<OrderLine> intent) {
        OrderReceiptLookup lookup = lookupOrderReceipt(level, pipePos, playerId, nonce, batch, intent);
        return lookup.status() == OrderReceiptStatus.MATCH ? copyResults(lookup.results()) : null;
    }

    /**
     * Look up a live restart-surviving receipt. A live receipt with the same nonce but different
     * batch flag or intent is a conflict, not an absence: callers must not treat it as a new order.
     */
    public static synchronized OrderReceiptLookup lookupOrderReceipt(Level level,
            BlockPos pipePos, UUID playerId, long nonce, boolean batch, List<OrderLine> intent) {
        if (level.isClientSide() || pipePos == null || playerId == null) return OrderReceiptLookup.notFound();
        LogisticsWorldData data = get(level);
        OrderReceipt receipt = data.orderReceipts.get(receiptKey(pipePos, level.dimension(), playerId, nonce));
        if (receipt == null) return OrderReceiptLookup.notFound();
        if (System.currentTimeMillis() - receipt.createdAt() > ORDER_RECEIPT_TTL_MILLIS) {
            return OrderReceiptLookup.notFound();
        }
        if (receipt.batch() != batch || !linesEqual(receipt.intent(), intent)) return OrderReceiptLookup.conflict();
        return OrderReceiptLookup.match(receipt.results());
    }

    /** Live manual-order receipt count, exposed for durability diagnostics and tests. */
    public static synchronized int activeOrderReceiptCount(Level level) {
        if (level.isClientSide()) return 0;
        LogisticsWorldData data = get(level);
        data.pruneReceipts(System.currentTimeMillis());
        return data.orderReceipts.size();
    }

    /** Live receipt count for one requester/player pair. */
    public static synchronized int activeOrderReceiptCount(Level level, BlockPos pipePos, UUID playerId) {
        if (level.isClientSide() || pipePos == null || playerId == null) return 0;
        LogisticsWorldData data = get(level);
        data.pruneReceipts(System.currentTimeMillis());
        int count = 0;
        for (OrderReceipt receipt : data.orderReceipts.values()) {
            if (receipt.dimension().equals(level.dimension()) && receipt.pipePos().equals(pipePos)
                    && receipt.playerId().equals(playerId)) {
                count++;
            }
        }
        return count;
    }

    private void pruneReceipts(long now) {
        orderReceipts.values().removeIf(receipt -> now - receipt.createdAt() > ORDER_RECEIPT_TTL_MILLIS);
        while (orderReceipts.size() > MAX_ORDER_RECEIPTS) {
            String eldest = orderReceipts.keySet().iterator().next();
            orderReceipts.remove(eldest);
        }
    }

    private static String receiptKey(BlockPos pipePos, ResourceKey<Level> dimension, UUID playerId, long nonce) {
        return dimension.location() + "|" + playerId + "|" + pipePos.getX() + ',' + pipePos.getY() + ',' + pipePos.getZ() + '|' + nonce;
    }

    private static List<OrderLine> copyLines(List<OrderLine> lines) {
        List<OrderLine> copy = new ArrayList<>(lines.size());
        for (OrderLine line : lines) copy.add(new OrderLine(line.item().copyWithCount(1), line.amount()));
        return List.copyOf(copy);
    }

    private static List<RequesterOrderResultPacket.LineResult> copyResults(
            List<RequesterOrderResultPacket.LineResult> results) {
        List<RequesterOrderResultPacket.LineResult> copy = new ArrayList<>(results.size());
        for (RequesterOrderResultPacket.LineResult result : results) {
            List<RequesterOrderResultPacket.Missing> missing = new ArrayList<>(result.missing().size());
            for (RequesterOrderResultPacket.Missing entry : result.missing()) {
                missing.add(new RequesterOrderResultPacket.Missing(entry.item().copyWithCount(1), entry.amount()));
            }
            copy.add(new RequesterOrderResultPacket.LineResult(
                    result.item().copyWithCount(1), result.amount(), result.status(), result.available(), List.copyOf(missing)));
        }
        return List.copyOf(copy);
    }

    private static boolean linesEqual(List<OrderLine> left, List<OrderLine> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            OrderLine a = left.get(i);
            OrderLine b = right.get(i);
            if (a.amount() != b.amount() || !ItemStack.isSameItemSameComponents(a.item(), b.item())) return false;
        }
        return true;
    }

    private static CompoundTag writeReceipt(OrderReceipt receipt, RegistryOps<Tag> ops) {
        CompoundTag tag = new CompoundTag();
        tag.putIntArray("pipe", new int[] {receipt.pipePos().getX(), receipt.pipePos().getY(), receipt.pipePos().getZ()});
        tag.putString("dimension", receipt.dimension().location().toString());
        tag.putString("player", receipt.playerId().toString());
        tag.putLong("nonce", receipt.nonce());
        tag.putBoolean("batch", receipt.batch());
        tag.putLong("created_at", receipt.createdAt());
        ListTag intent = new ListTag();
        for (OrderLine line : receipt.intent()) {
            CompoundTag lineTag = new CompoundTag();
            if (!putStack(lineTag, "stack", line.item(), ops)) return null;
            lineTag.putInt("amount", line.amount());
            intent.add(lineTag);
        }
        tag.put("intent", intent);
        ListTag results = new ListTag();
        for (RequesterOrderResultPacket.LineResult result : receipt.results()) {
            CompoundTag resultTag = new CompoundTag();
            if (!putStack(resultTag, "stack", result.item(), ops)) return null;
            resultTag.putInt("amount", result.amount());
            resultTag.putString("status", result.status());
            resultTag.putLong("available", result.available());
            ListTag missing = new ListTag();
            for (RequesterOrderResultPacket.Missing entry : result.missing()) {
                CompoundTag missingTag = new CompoundTag();
                if (!putStack(missingTag, "stack", entry.item(), ops)) return null;
                missingTag.putLong("amount", entry.amount());
                missing.add(missingTag);
            }
            resultTag.put("missing", missing);
            results.add(resultTag);
        }
        tag.put("results", results);
        return tag;
    }

    private static OrderReceipt readReceipt(CompoundTag tag, RegistryOps<Tag> ops) {
        int[] pipe = tag.getIntArray("pipe");
        if (pipe.length < 3) return null;
        ResourceId dimensionId = ResourceId.tryParse(tag.getString("dimension"));
        ResourceKey<Level> dimension = dimensionId == null
                ? Level.OVERWORLD
                : ResourceKey.create(Registries.DIMENSION, dimensionId.toIdentifier());
        UUID player = UUID.fromString(tag.getString("player"));
        List<OrderLine> intent = readLines(tag.getList("intent", Tag.TAG_COMPOUND), ops);
        List<RequesterOrderResultPacket.LineResult> results = readResults(tag.getList("results", Tag.TAG_COMPOUND), ops);
        if (intent == null || results == null || intent.isEmpty()) return null;
        return new OrderReceipt(new BlockPos(pipe[0], pipe[1], pipe[2]), dimension, player,
                tag.getLong("nonce"), tag.getBoolean("batch"), intent, results, tag.getLong("created_at"));
    }

    private static List<OrderLine> readLines(ListTag list, RegistryOps<Tag> ops) {
        List<OrderLine> lines = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            ItemStack stack = readStack(tag, "stack", ops);
            if (stack == null) return null;
            lines.add(new OrderLine(stack, tag.getInt("amount")));
        }
        return lines;
    }

    private static List<RequesterOrderResultPacket.LineResult> readResults(ListTag list, RegistryOps<Tag> ops) {
        List<RequesterOrderResultPacket.LineResult> results = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            ItemStack stack = readStack(tag, "stack", ops);
            if (stack == null) return null;
            List<RequesterOrderResultPacket.Missing> missing = new ArrayList<>();
            ListTag missingTags = tag.getList("missing", Tag.TAG_COMPOUND);
            for (int j = 0; j < missingTags.size(); j++) {
                CompoundTag missingTag = missingTags.getCompound(j);
                ItemStack missingStack = readStack(missingTag, "stack", ops);
                if (missingStack == null) return null;
                missing.add(new RequesterOrderResultPacket.Missing(missingStack, missingTag.getLong("amount")));
            }
            results.add(new RequesterOrderResultPacket.LineResult(stack, tag.getInt("amount"),
                    tag.getString("status"), tag.getLong("available"), List.copyOf(missing)));
        }
        return results;
    }

    private static boolean putStack(CompoundTag parent, String key, ItemStack stack, RegistryOps<Tag> ops) {
        if (stack.isEmpty()) {
            parent.putBoolean(key + "_empty", true);
            return true;
        }
        return ItemStack.CODEC.encodeStart(ops, stack.copyWithCount(1)).result()
                .filter(encoded -> encoded instanceof CompoundTag)
                .map(encoded -> {
                    parent.put(key, encoded);
                    return true;
                })
                .orElse(false);
    }

    private static ItemStack readStack(CompoundTag parent, String key, RegistryOps<Tag> ops) {
        if (parent.getBoolean(key + "_empty")) return ItemStack.EMPTY;
        if (!parent.contains(key)) return null;
        return ItemStack.CODEC.parse(ops, parent.getCompound(key)).result().orElse(null);
    }
}

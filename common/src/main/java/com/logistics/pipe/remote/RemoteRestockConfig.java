package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.List;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * What an edge keeps stocked, and which order it is waiting on.
 *
 * <h2>One order per setting</h2>
 * A setting holds the id of the single restock order it is waiting for, or {@code null} when it has
 * none. While that id is set nothing new is ordered, so a slow delivery can never be asked for
 * twice. How much of it is still on its way is read from the hub's order book rather than counted
 * here: that register is the one place that knows which order a delivery belongs to, so a manual
 * order for the same item cannot be mistaken for progress on this one.
 *
 * <h2>Retry timing is absolute</h2>
 * A refusal stores the game tick at which the setting may be tried again. Storing a tick rather than
 * a countdown is what keeps the retry interval independent of how many settings share the edge: the
 * round-robin decides how often a setting is <em>looked at</em>, never how long it <em>waits</em>.
 */
public final class RemoteRestockConfig {

    /** How many settings one edge may hold. Bounded so a tick cannot be made expensive. */
    public static final int MAX_SETTINGS = 9;

    /** Receiving slots an edge has, so the largest useful target is bounded by the slot count. */
    public static final int CAPACITY_SLOTS = 9;

    /** The largest target a single setting may hold, before the item's own stack size is applied. */
    public static final long MAX_TARGET = 4096;

    private static final String TAG_SETTINGS = "restock";
    private static final String TAG_ITEM = "item";
    private static final String TAG_TARGET = "target";
    private static final String TAG_REQUEST = "request";
    private static final String TAG_RETRY_AT = "retryAt";
    private static final String TAG_ENABLED = "enabled";

    /**
     * One item's stocking rule.
     *
     * @param item what to keep in stock
     * @param target how many the edge wants on hand
     * @param requestId the single restock order in flight, or {@code null} when none is
     * @param retryAtTick the game tick before which no new order may be placed
     */
    public record Setting(IItemKey item, long target, @Nullable java.util.UUID requestId, long retryAtTick) {

        public Setting(IItemKey item, long target) {
            this(item, target, null, 0);
        }

        /** How much more is wanted, from stock actually present here. */
        public long stillNeeded(long localStock) {
            return Math.max(0, effectiveTarget() - localStock);
        }

        /** The target after clamping it to what the receiving slots could ever hold. */
        public long effectiveTarget() {
            return Math.min(Math.min(MAX_TARGET, target), capacityFor(item));
        }

        /** Whether a refusal is still being waited out. */
        public boolean isWaiting(long now) {
            return now < retryAtTick;
        }

        public Setting withTarget(long newTarget) {
            return new Setting(item, Math.max(0, Math.min(MAX_TARGET, newTarget)), requestId, retryAtTick);
        }

        public Setting withRequest(@Nullable java.util.UUID id) {
            return new Setting(item, target, id, retryAtTick);
        }

        public Setting withRetryAt(long tick) {
            return new Setting(item, target, requestId, tick);
        }

        /** A one-line description for diagnostics. */
        public String describe(long now) {
            String waiting = isWaiting(now) ? " retryIn=" + (retryAtTick - now) : "";
            return "item=" + item + " target=" + effectiveTarget() + " rawTarget=" + target
                    + " request=" + requestId + waiting;
        }
    }

    /** The most of this item the receiving slots could hold, ignoring what is already there. */
    public static long capacityFor(IItemKey item) {
        return (long) CAPACITY_SLOTS * Math.max(1, item.toStack(1).getMaxStackSize());
    }

    private final List<Setting> settings = new ArrayList<>();
    private boolean enabled = true;
    private Runnable changeListener = () -> {};

    public void onChange(Runnable listener) {
        this.changeListener = listener == null ? () -> {} : listener;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        changeListener.run();
    }

    public List<Setting> settings() {
        return List.copyOf(settings);
    }

    public int size() {
        return settings.size();
    }

    /** The setting for an item, or {@code null} when the edge does not stock it. */
    public @Nullable Setting find(IItemKey item) {
        for (Setting setting : settings) {
            if (setting.item().equals(item)) return setting;
        }
        return null;
    }

    /**
     * Set (or replace) the target for an item.
     *
     * <p>The target is clamped to what the receiving slots can hold, so an unusable figure can
     * never be used as the reason to keep ordering more.
     *
     * @return false when the table is full and this is a new item
     */
    public boolean setTarget(ItemStack item, long target) {
        if (item.isEmpty() || target <= 0) return false;
        var key = ItemStorageLookup.of(item);
        long clamped = Math.min(Math.min(MAX_TARGET, target), capacityFor(key));

        for (int i = 0; i < settings.size(); i++) {
            if (!settings.get(i).item().equals(key)) continue;
            settings.set(i, settings.get(i).withTarget(clamped));
            changeListener.run();
            return true;
        }
        if (settings.size() >= MAX_SETTINGS) return false;

        settings.add(new Setting(key, clamped));
        changeListener.run();
        return true;
    }

    /** Why a rule could not be removed, so the screen can say something useful. */
    public enum RemoveResult {
        /** The rule and its target are gone. */
        REMOVED,
        /** No rule existed for that item. */
        ABSENT,
        /** An order is still open for it: removing the rule would forget who is waiting. */
        ORDER_IN_FLIGHT
    }

    /**
     * Remove a setting, unless it is still waiting on an order.
     *
     * <p>Forgetting a rule whose goods are already on their way loses the only record of why they
     * are coming; the edge would then keep delivering into a rule nobody can see. Refusing is the
     * simple, safe answer: the player either waits for the order or resolves it first.
     */
    public RemoveResult remove(ItemStack item) {
        if (item.isEmpty()) return RemoveResult.ABSENT;
        var key = ItemStorageLookup.of(item);
        for (Setting setting : settings) {
            if (!setting.item().equals(key)) continue;
            if (setting.requestId() != null) return RemoveResult.ORDER_IN_FLIGHT;
            settings.remove(setting);
            changeListener.run();
            return RemoveResult.REMOVED;
        }
        return RemoveResult.ABSENT;
    }

    public void clear() {
        if (settings.isEmpty()) return;
        settings.clear();
        changeListener.run();
    }

    /** Replace a setting wholesale, matched on its item. */
    public void put(Setting setting) {
        for (int i = 0; i < settings.size(); i++) {
            if (!settings.get(i).item().equals(setting.item())) continue;
            settings.set(i, setting);
            changeListener.run();
            return;
        }
        if (settings.size() < MAX_SETTINGS) {
            settings.add(setting);
            changeListener.run();
        }
    }

    /**
     * Record that an order was placed for an item.
     *
     * @return false when there is no setting for the item
     */
    public boolean beginOrder(IItemKey item, java.util.UUID requestId) {
        for (int i = 0; i < settings.size(); i++) {
            Setting setting = settings.get(i);
            if (!setting.item().equals(item)) continue;
            settings.set(i, setting.withRequest(requestId).withRetryAt(0));
            changeListener.run();
            return true;
        }
        return false;
    }

    /** Forget the order a setting was waiting on, keeping its target. */
    public void clearOrder(IItemKey item) {
        for (int i = 0; i < settings.size(); i++) {
            Setting setting = settings.get(i);
            if (!setting.item().equals(item)) continue;
            if (setting.requestId() == null) return;
            settings.set(i, setting.withRequest(null));
            changeListener.run();
            return;
        }
    }

    /** Block a setting from ordering until the given tick. */
    public void retryAt(IItemKey item, long tick) {
        for (int i = 0; i < settings.size(); i++) {
            Setting setting = settings.get(i);
            if (!setting.item().equals(item)) continue;
            settings.set(i, setting.withRetryAt(tick));
            changeListener.run();
            return;
        }
    }

    // ==================== NBT ====================

    public void save(CompoundTag parent, HolderLookup.Provider registries) {
        CompoundTag root = new CompoundTag();
        root.putBoolean(TAG_ENABLED, enabled);
        ListTag list = new ListTag();
        for (Setting setting : settings) {
            CompoundTag tag = new CompoundTag();
            ItemStack.CODEC
                    .encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), setting.item().toStack(1))
                    .result()
                    .ifPresent(encoded -> tag.put(TAG_ITEM, encoded));
            tag.putLong(TAG_TARGET, setting.target());
            tag.putLong(TAG_RETRY_AT, setting.retryAtTick());
            if (setting.requestId() != null) tag.putString(TAG_REQUEST, setting.requestId().toString());
            list.add(tag);
        }
        root.put("settings", list);
        parent.put(TAG_SETTINGS, root);
    }

    /**
     * Restore the table.
     *
     * <p>An in-flight order is restored with its id but no assumption about its state: the delivery
     * may or may not still be coming. The next evaluation asks the hub, and if the hub cannot say,
     * the setting holds the id and orders nothing until it can.
     *
     * @return how many entries could not be read
     */
    public int load(CompoundTag parent, HolderLookup.Provider registries) {
        settings.clear();
        enabled = true;
        if (parent == null || !parent.contains(TAG_SETTINGS)) return 0;

        CompoundTag root = parent.getCompound(TAG_SETTINGS);
        enabled = !root.contains(TAG_ENABLED) || root.getBoolean(TAG_ENABLED);

        ListTag list = root.getList("settings", CompoundTag.TAG_COMPOUND);
        int problems = 0;
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof CompoundTag tag) || !tag.contains(TAG_ITEM)) {
                problems++;
                continue;
            }
            ItemStack stack = ItemStack.CODEC
                    .parse(registries.createSerializationContext(NbtOps.INSTANCE), tag.get(TAG_ITEM))
                    .result()
                    .orElse(ItemStack.EMPTY);
            if (stack.isEmpty()) {
                problems++;
                continue;
            }
            if (settings.size() >= MAX_SETTINGS) {
                problems++;
                continue;
            }
            java.util.UUID request = null;
            if (tag.contains(TAG_REQUEST)) {
                try {
                    request = java.util.UUID.fromString(tag.getString(TAG_REQUEST));
                } catch (IllegalArgumentException malformed) {
                    problems++;
                }
            }
            settings.add(new Setting(ItemStorageLookup.of(stack),
                    Math.min(MAX_TARGET, tag.getLong(TAG_TARGET)), request, tag.getLong(TAG_RETRY_AT)));
        }
        return problems;
    }
}

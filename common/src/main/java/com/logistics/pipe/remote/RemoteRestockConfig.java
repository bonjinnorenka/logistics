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
 * What an edge keeps stocked, and what it has already asked for.
 *
 * <h2>Why each setting remembers its own request</h2>
 * A restock must not be re-asked every tick, so each setting holds the id of the order it
 * outstanding, plus how much of that order has not yet arrived. "Needed" is then computed from
 * local stock, target, and this pending figure — never from stock alone, or a slow delivery would
 * be ordered again and again while the first one is still in transit.
 *
 * <p>A setting also remembers the numeric target across restarts. It deliberately does <em>not</em>
 * resume a pending order after a restart: the central order accounting does not survive, so the
 * only safe assumption is that the goods may or may not still be coming. Resuming blindly risks
 * over-ordering; the edge instead forgets the order and re-evaluates from its real stock once the
 * link is healthy again.
 */
public final class RemoteRestockConfig {

    /** How many settings one edge may hold. Bounded so a tick cannot be made expensive. */
    public static final int MAX_SETTINGS = 9;

    /** The largest target a single setting may hold. */
    public static final long MAX_TARGET = 4096;

    private static final String TAG_SETTINGS = "restock";
    private static final String TAG_ITEM = "item";
    private static final String TAG_TARGET = "target";
    private static final String TAG_PENDING = "pending";
    private static final String TAG_REQUEST = "request";
    private static final String TAG_ENABLED = "enabled";
    private static final String TAG_COOLDOWN = "cooldown";

    /**
     * One item's stocking rule.
     *
     * @param item what to keep in stock
     * @param target how many the edge wants on hand
     * @param pending how many are ordered but not yet arrived
     * @param requestId the order currently in flight, or {@code null} when none is
     * @param cooldownTicks ticks to wait before asking again after a refusal
     */
    public record Setting(IItemKey item, long target, long ordered, @Nullable java.util.UUID requestId,
            int cooldownTicks, long deliveredForRequest) {

        public Setting(IItemKey item, long target, long pending, @Nullable java.util.UUID requestId,
                int cooldownTicks) {
            this(item, target, pending, requestId, cooldownTicks,
                    requestId == null ? 0 : Math.max(0, pending));
        }

        /** How much of the current request is still on its way. */
        public long pending() {
            if (requestId == null) return 0;
            return Math.max(0, ordered - deliveredForRequest);
        }

        /** How many more are wanted, given what is here and what is already on its way. */
        public long stillNeeded(long localStock) {
            return Math.max(0, Math.min(MAX_TARGET, target) - localStock - pending());
        }

        public boolean isWaiting() {
            return cooldownTicks > 0;
        }

        public Setting withTarget(long newTarget) {
            return new Setting(item, Math.max(0, Math.min(MAX_TARGET, newTarget)), ordered, requestId,
                    cooldownTicks, deliveredForRequest);
        }

        public Setting withPending(long newPending) {
            long delivered = ordered - Math.max(0, newPending);
            return new Setting(item, target, ordered, requestId, cooldownTicks, delivered);
        }

        public Setting withRequest(@Nullable java.util.UUID id) {
            // Clearing the request clears what was ordered with it, or the next evaluation would
            // subtract a figure nothing is coming to satisfy.
            if (id == null) return new Setting(item, target, 0, null, cooldownTicks, 0);
            return new Setting(item, target, ordered, id, cooldownTicks, deliveredForRequest);
        }

        public Setting withCooldown(int ticks) {
            return new Setting(item, target, ordered, requestId, Math.max(0, ticks), deliveredForRequest);
        }

        public Setting tickCooldown() {
            return cooldownTicks <= 0 ? this : withCooldown(cooldownTicks - 1);
        }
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

    /**
     * Set (or replace) the target for an item.
     *
     * @return false when the table is full and this is a new item
     */
    public boolean setTarget(ItemStack item, long target) {
        if (item.isEmpty() || target <= 0) return false;
        var key = ItemStorageLookup.of(item);

        for (int i = 0; i < settings.size(); i++) {
            if (!settings.get(i).item().equals(key)) continue;
            settings.set(i, settings.get(i).withTarget(target));
            changeListener.run();
            return true;
        }
        if (settings.size() >= MAX_SETTINGS) return false;

        settings.add(new Setting(key, Math.min(MAX_TARGET, target), 0, null, 0));
        changeListener.run();
        return true;
    }

    /** Remove a setting outright. Any order it had outstanding keeps running to completion. */
    public boolean remove(ItemStack item) {
        if (item.isEmpty()) return false;
        var key = ItemStorageLookup.of(item);
        boolean removed = settings.removeIf(setting -> setting.item().equals(key));
        if (removed) changeListener.run();
        return removed;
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
     * Add to the pending figure for an item, keeping any amount already delivered off it.
     *
     * <p>Incremental on purpose: an order can be delivered before this is called (the whole chain is
     * synchronous), and {@link #recordArrival} would then have run first. Assigning the gross amount
     * would overwrite that reduction and leave a figure nothing ever lowers — the stock would look
     * permanently "on its way" and never be re-ordered.
     *
     * @return false when there is no setting for the item
     */
    public boolean addPending(IItemKey item, long amount, java.util.UUID requestId) {
        for (int i = 0; i < settings.size(); i++) {
            Setting setting = settings.get(i);
            if (!setting.item().equals(item)) continue;

            // Pending is derived, never accumulated: what was ordered for the current request minus
            // what has arrived for it. Keeping a running counter meant an arrival that landed before
            // this call was silently overwritten, and the stock then looked "in flight" forever.
            long deliveredForRequest = setting.requestId() != null
                            && setting.requestId().equals(requestId)
                    ? setting.deliveredForRequest()
                    : 0;
            long ordered = Math.max(0, amount) + deliveredForRequest;
            settings.set(i, new Setting(setting.item(), setting.target(), ordered, requestId, 0,
                    deliveredForRequest));
            changeListener.run();
            return true;
        }
        return false;
    }

    /**
     * Reduce the pending figure for an item once some of its order has arrived.
     *
     * <p>This is what lets the next evaluation see the truth: delivered goods now count as local
     * stock, so the pending figure must drop by the same amount or the shortfall would be understated
     * and the branch would be re-ordered too little.
     *
     * @return how much was taken off the pending figures
     */
    public long recordArrival(IItemKey item, long amount) {
        if (amount <= 0) return 0;
        long remaining = amount;
        long recorded = 0;
        for (int i = 0; i < settings.size() && remaining > 0; i++) {
            Setting setting = settings.get(i);
            if (!setting.item().equals(item)) continue;

            long take = Math.min(remaining, setting.pending());
            if (take <= 0) continue;
            settings.set(i, new Setting(setting.item(), setting.target(), setting.ordered(),
                    setting.requestId(), setting.cooldownTicks(), setting.deliveredForRequest() + take));
            remaining -= take;
            recorded += take;
        }
        if (recorded > 0) changeListener.run();
        return recorded;
    }

    /**
     * Forget every in-flight order.
     *
     * <p>Used when the link was interrupted: the orders may or may not still be coming, and this end
     * cannot tell. Forgetting them makes the next evaluation re-read real stock, which favours a
     * missed restock over a duplicated one.
     */
    public void forgetPendingOrders() {
        boolean changed = false;
        for (int i = 0; i < settings.size(); i++) {
            Setting setting = settings.get(i);
            if (setting.requestId() == null) continue;
            settings.set(i, setting.withRequest(null).withPending(0));
            changed = true;
        }
        if (changed) changeListener.run();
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
            tag.putLong(TAG_PENDING, setting.pending());
            tag.putInt(TAG_COOLDOWN, setting.cooldownTicks());
            if (setting.requestId() != null) tag.putString(TAG_REQUEST, setting.requestId().toString());
            list.add(tag);
        }
        root.put("settings", list);
        parent.put(TAG_SETTINGS, root);
    }

    /**
     * Restore the table.
     *
     * <p>Pending orders are deliberately dropped: see {@link #forgetPendingOrders}.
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
            // Pending is intentionally not restored: the in-flight order did not survive.
            settings.add(new Setting(ItemStorageLookup.of(stack),
                    Math.min(MAX_TARGET, tag.getLong(TAG_TARGET)), 0, null, 0));
        }
        return problems;
    }
}

package com.logistics.pipe.remote;

import java.util.UUID;

import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Keeps an edge's stock topped up by ordering the shortfall from its hub.
 *
 * <h2>Pacing</h2>
 * One setting is examined per {@code INTERVAL} ticks, round-robin, so a full table of settings
 * costs a bounded amount of work no matter how large it is. A refused order waits {@code RETRY}
 * ticks before that setting is tried again, which stops a temporarily empty centre from being
 * hammered every second.
 *
 * <h2>What "pending" means</h2>
 * The shortfall is {@code target - local - pending}, where pending is the amount of the order this
 * end already placed. Counting it is what prevents a slow delivery from being ordered repeatedly;
 * the figure falls only when an order is actually delivered to the edge, or when the link is
 * interrupted and the figure is discarded.
 */
public final class RemoteRestocker {

    /** How often any setting is re-examined, in ticks. */
    public static final int INTERVAL = 20;

    /** How long a refused setting waits before trying again. */
    public static final int RETRY = 200;

    /** Outcome of one evaluation, for tests and diagnostics. */
    public enum Action {
        /** Nothing to do: disabled, or stock is already sufficient. */
        IDLE,
        /** An order was placed for the shortfall. */
        ORDERED,
        /** Waiting out a refusal cooldown. */
        COOLDOWN,
        /** The shortfall could not be ordered right now; a retry is scheduled. */
        REFUSED,
        /** The link is not usable, so nothing was attempted. */
        UNAVAILABLE
    }

    private RemoteRestocker() {}

    /**
     * Is the edge's stock for one setting, counted from items actually present.
     *
     * <p>Only the received slots count. Items queued for the hub are leaving, and items in flight
     * from the hub are counted as pending instead.
     */
    public static long localStock(net.minecraft.world.Container received, ItemStack item) {
        long total = 0;
        for (int slot = 0; slot < received.getContainerSize(); slot++) {
            ItemStack stack = received.getItem(slot);
            if (stack.isEmpty()) continue;
            if (!ItemStorageLookup.of(stack).equals(ItemStorageLookup.of(item))) continue;
            total += stack.getCount();
        }
        return total;
    }

    /**
     * Evaluate one setting.
     *
     * @param setting the rule to apply
     * @param received the edge's received slots
     * @param orderer places an order and returns the hub's answer, or {@code null} when it cannot
     * @return what was done
     */
    public static Action evaluate(RemoteRestockConfig.Setting setting, net.minecraft.world.Container received,
            java.util.function.LongFunction<RemoteOrder> orderer) {
        if (setting.isWaiting()) return Action.COOLDOWN;

        ItemStack item = setting.item().toStack(1);
        long local = localStock(received, item);
        long needed = setting.stillNeeded(local);
        if (needed <= 0) return Action.IDLE;

        RemoteOrder order = orderer.apply(needed);
        if (order == null) return Action.UNAVAILABLE;
        if (order.state() == RemoteOrder.State.REJECTED) return Action.REFUSED;
        return Action.ORDERED;
    }

    /** A fresh request id for an automatic restock. */
    public static UUID newRequestId() {
        return UUID.randomUUID();
    }

    /** Whether an order supposedly still in flight is in fact still open. */
    public static boolean isStillInFlight(@Nullable RemoteOrder order) {
        return order != null && order.isOpen();
    }
}

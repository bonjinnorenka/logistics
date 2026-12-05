package com.logistics.pipe.remote;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Keeps an edge's stock topped up by ordering the shortfall from its hub.
 *
 * <h2>Pacing</h2>
 * One setting is examined per {@code INTERVAL} ticks, round-robin, so a full table of settings
 * costs a bounded amount of work no matter how large it is. A refused setting becomes eligible again
 * {@code RETRY} ticks later, measured as an absolute tick. Expressing the wait as a deadline is what
 * makes the two numbers independent: the round-robin decides how often a setting is inspected, never
 * how long it waits, so a full table and a single setting retry at the same delay.
 *
 * <h2>Order accounting</h2>
 * The hub's order book is the source of truth. A setting remembers only <em>which</em> order it is
 * waiting for; whether that order is still open, complete, refused or gone is asked of the hub. That
 * is what keeps a manual order for the same item from being read as progress on a restock order.
 */
public final class RemoteRestocker {

    /** How often any setting is re-examined, in ticks. */
    public static final int INTERVAL = 20;

    /** How long a refused setting waits before trying again, in ticks. */
    public static final int RETRY = 200;

    /** Outcome of one evaluation, for tests and diagnostics. */
    public enum Action {
        /** Nothing to do: stock is already sufficient. */
        IDLE,
        /** An order was placed for the shortfall. */
        ORDERED,
        /** An order is still open at the hub; nothing new may be placed. */
        IN_FLIGHT,
        /** A refusal is still being waited out. */
        WAITING,
        /** The order ended in a way that may or may not have delivered; a player must decide. */
        NEEDS_ATTENTION,
        /** The order's state cannot be determined; the id is kept and nothing new is ordered. */
        UNRESOLVED
    }

    /** What the hub says about the order a setting is waiting for. */
    public enum OrderStatus {
        /** No order is recorded for this id. */
        NONE,
        /** Accepted and still working its way through the centre. */
        ACTIVE,
        /** Delivered to the edge. */
        COMPLETED,
        /** The centre refused it. */
        REJECTED,
        /** Abandoned before delivery. */
        CANCELLED,
        /** The hub is unloaded, or could not be asked. */
        UNKNOWN
    }

    /**
     * What one evaluation decided.
     *
     * @param action what to do
     * @param amount how many to order, when the action is {@link Action#ORDERED}
     * @param setting the setting after this evaluation
     * @param detail a line for the log, explaining the decision
     */
    public record Plan(Action action, long amount, RemoteRestockConfig.Setting setting, String detail) {}

    private RemoteRestocker() {}

    /**
     * Stock for one item, counted from items physically present in the receiving slots.
     *
     * <p>Items queued for the hub are leaving, and items in flight from the hub are tracked by the
     * hub's order, not here.
     */
    public static long localStock(net.minecraft.world.Container received, ItemStack item) {
        long total = 0;
        var key = ItemStorageLookup.of(item);
        for (int slot = 0; slot < received.getContainerSize(); slot++) {
            ItemStack stack = received.getItem(slot);
            if (stack.isEmpty()) continue;
            if (!ItemStorageLookup.of(stack).equals(key)) continue;
            total += stack.getCount();
        }
        return total;
    }

    /**
     * How many more of an item the receiving slots would take right now.
     *
     * <p>Empty slots count their stack limit, matching slots count only their remaining room. The
     * answer therefore respects an item's own stack size and whatever other settings have already
     * filled, which is what bounds an order to something the branch can actually hold.
     */
    public static long freeSpaceFor(net.minecraft.world.Container received, ItemStack item) {
        var key = ItemStorageLookup.of(item);
        int limit = item.getMaxStackSize();
        long free = 0;
        for (int slot = 0; slot < received.getContainerSize(); slot++) {
            ItemStack stack = received.getItem(slot);
            if (stack.isEmpty()) {
                free += limit;
                continue;
            }
            if (!ItemStorageLookup.of(stack).equals(key)) continue;
            free += Math.max(0, Math.min(limit, stack.getMaxStackSize()) - stack.getCount());
        }
        return free;
    }

    /**
     * Decide what to do with one setting.
     *
     * @param now the current game tick
     * @param setting the rule
     * @param localStock stock physically present at the edge
     * @param status what the hub says about {@code setting.requestId()}
     * @param freeSpace how much more the edge could accept
     */
    public static Plan plan(long now, RemoteRestockConfig.Setting setting, long localStock,
            OrderStatus status, long freeSpace) {
        if (setting.requestId() != null) {
            return planWithOrder(now, setting, localStock, status, freeSpace);
        }
        if (setting.isWaiting(now)) {
            return new Plan(Action.WAITING, 0, setting,
                    "waiting until tick " + setting.retryAtTick() + " before retrying");
        }
        return planNewOrder(now, setting, localStock, freeSpace);
    }

    static Plan planWithOrder(long now, RemoteRestockConfig.Setting setting, long localStock,
            OrderStatus status, long freeSpace) {
        return switch (status) {
            case ACTIVE -> new Plan(Action.IN_FLIGHT, 0, setting, "order " + setting.requestId() + " still active");
            // Unknowable: keep the id so the same order is never placed twice, and order nothing
            // until the hub can say what became of it.
            case UNKNOWN, NONE -> new Plan(Action.UNRESOLVED, 0, setting,
                    "order " + setting.requestId() + " state unknown (" + status + "); holding");
            case COMPLETED -> planNewOrder(now, setting.withRequest(null), localStock, freeSpace);
            case REJECTED -> {
                // A refusal is a fact: nothing was ever dispatched, so asking again is safe.
                long retryAt = now + RETRY;
                yield new Plan(Action.WAITING, 0, setting.withRequest(null).withRetryAt(retryAt),
                        "order rejected; retrying at tick " + retryAt);
            }
            // A cancelled order may have delivered part or all of its goods before it was cancelled.
            // Ordering again could double up, so the id is kept and the setting stops until a player
            // looks at the branch and decides.
            case CANCELLED -> new Plan(Action.NEEDS_ATTENTION, 0, setting,
                    "order cancelled with delivery uncertain; resolve it before restocking continues");
        };
    }

    private static Plan planNewOrder(long now, RemoteRestockConfig.Setting setting, long localStock,
            long freeSpace) {
        long needed = setting.stillNeeded(localStock);
        if (needed <= 0) {
            return new Plan(Action.IDLE, 0, setting,
                    "stock " + localStock + " meets target " + setting.effectiveTarget());
        }
        long amount = Math.min(needed, freeSpace);
        if (amount <= 0) {
            return new Plan(Action.IDLE, 0, setting,
                    "short by " + needed + " but the branch has no room");
        }
        return new Plan(Action.ORDERED, amount, setting.withRequest(null),
                "short by " + needed + ", ordering " + amount);
    }

    /** A fresh request id for an automatic restock. */
    public static java.util.UUID newRequestId() {
        return java.util.UUID.randomUUID();
    }

    /** Whether an order supposedly still in flight is in fact still open. */
    public static boolean isStillInFlight(@Nullable RemoteOrder order) {
        return order != null && order.isOpen();
    }

    /** Map a hub order to the status this end reasons about. */
    public static OrderStatus statusOf(@Nullable RemoteOrder order) {
        if (order == null) return OrderStatus.NONE;
        return switch (order.state()) {
            case PLACED, ARRIVED_AT_HUB -> OrderStatus.ACTIVE;
            case ARRIVED_AT_EDGE -> OrderStatus.COMPLETED;
            case REJECTED -> OrderStatus.REJECTED;
            case CANCELLED -> OrderStatus.CANCELLED;
        };
    }

    /** The item key a setting refers to, for callers that need to log it. */
    public static IItemKey keyOf(RemoteRestockConfig.Setting setting) {
        return setting.item();
    }
}

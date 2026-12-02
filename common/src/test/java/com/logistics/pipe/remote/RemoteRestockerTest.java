package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.pipe.remote.RemoteRestockConfig.Setting;
import com.logistics.pipe.remote.RemoteRestocker.Action;
import com.logistics.pipe.remote.RemoteRestocker.OrderStatus;
import com.logistics.pipe.remote.RemoteRestocker.Plan;
import com.logistics.test.MinecraftTestEnvironment;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Restock pacing, order ownership and capacity limits.
 *
 * <p>The retry tests simulate the edge's round-robin exactly as the block entity runs it, because the
 * bug they guard against is a unit mismatch between the wall-clock wait and the loop that is supposed
 * to honour it.
 */
@DisplayName("Remote restocker")
class RemoteRestockerTest extends MinecraftTestEnvironment {

    private static final int INTERVAL = RemoteRestocker.INTERVAL;
    private static final int RETRY = RemoteRestocker.RETRY;

    private static final List<ItemStack> NINE_ITEMS = List.of(
            new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_INGOT),
            new ItemStack(Items.GOLD_INGOT), new ItemStack(Items.COPPER_INGOT),
            new ItemStack(Items.EMERALD), new ItemStack(Items.COAL),
            new ItemStack(Items.REDSTONE), new ItemStack(Items.LAPIS_LAZULI),
            new ItemStack(Items.QUARTZ));

    /**
     * Run the scheduler the way the edge does and report the game ticks between a refusal and the
     * next attempt on that setting.
     *
     * <p>This mirrors the edge's round-robin: one setting every {@code INTERVAL} ticks, the deadline
     * stored as an absolute tick. The implementation this replaced decremented a per-setting counter
     * once per visit, so the wait multiplied by the table size — measured at 3980 ticks for one
     * setting and 35980 for nine, against the {@code RETRY} of 200 both were meant to honour. The
     * assertions below fail on that behaviour, which is the point of keeping them.
     */
    private long ticksUntilRetry(int settingCount) {
        var config = new RemoteRestockConfig();
        for (int i = 0; i < settingCount; i++) config.setTarget(NINE_ITEMS.get(i), 8);

        IItemKey watched = config.settings().getFirst().item();
        long refusedAt = -1;
        long orderAt = -1;

        for (long now = 0; now <= 200_000L; now += INTERVAL) {
            List<Setting> all = config.settings();
            int cursor = Math.floorMod((int) (now / INTERVAL), all.size());
            Setting setting = all.get(cursor);

            Plan plan = RemoteRestocker.plan(now, setting, 0, OrderStatus.NONE, 576);
            if (plan.action() != Action.ORDERED) continue;
            config.put(plan.setting());

            if (!setting.item().equals(watched)) {
                // Every other setting is refused too, so they all hold deadlines at once.
                config.retryAt(setting.item(), now + RETRY);
                continue;
            }
            if (refusedAt < 0) {
                refusedAt = now;
                config.retryAt(setting.item(), now + RETRY);
            } else {
                orderAt = now;
                break;
            }
        }
        assertThat(refusedAt).as("the first order was refused").isNotNegative();
        assertThat(orderAt).as("the setting was retried").isNotNegative();
        return orderAt - refusedAt;
    }

    @Test
    @DisplayName("one setting retries after RETRY ticks")
    void oneSetting_retriesAfterRetryTicks() {
        assertThat(ticksUntilRetry(1)).isEqualTo(RETRY);
    }

    @Test
    @DisplayName("a full table retries within one scan period of RETRY")
    void nineSettings_retryWithinOneScanPeriod() {
        // The deadline itself is never stretched. A setting can only be *acted on* when its turn in
        // the round-robin comes up, so the observed delay is the deadline rounded up to the next
        // visit — never a multiple of the table size, which is what the old countdown did.
        long scanPeriod = (long) 9 * INTERVAL;
        assertThat(ticksUntilRetry(9))
                .isGreaterThanOrEqualTo(RETRY)
                .isLessThan(RETRY + scanPeriod);
    }

    @Test
    @DisplayName("the retry does not grow with the number of settings")
    void tableSize_doesNotScaleTheDelay() {
        long one = ticksUntilRetry(1);
        long nine = ticksUntilRetry(9);

        // Nine settings used to wait 180x longer (200 countdown steps, one per 180-tick visit).
        assertThat(nine).isLessThan(one + 9L * INTERVAL);
        assertThat(nine).isLessThan(RETRY * 2L);
    }

    @Test
    @DisplayName("no new order is placed while the previous one is still active")
    void activeOrder_blocksANewOrder() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 20);
        IItemKey key = config.settings().getFirst().item();
        UUID request = UUID.randomUUID();
        config.beginOrder(key, request);

        Plan plan = RemoteRestocker.plan(100, config.settings().getFirst(), 0, OrderStatus.ACTIVE, 999);

        assertThat(plan.action()).isEqualTo(Action.IN_FLIGHT);
        assertThat(plan.amount()).isZero();
        assertThat(plan.setting().requestId()).isEqualTo(request);
    }

    @Test
    @DisplayName("an unreadable order is kept rather than replaced")
    void unknownOrder_isKeptAndBlocksOrdering() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 20);
        IItemKey key = config.settings().getFirst().item();
        UUID request = UUID.randomUUID();
        config.beginOrder(key, request);

        Plan plan = RemoteRestocker.plan(100, config.settings().getFirst(), 0, OrderStatus.UNKNOWN, 999);

        assertThat(plan.action()).isEqualTo(Action.UNRESOLVED);
        assertThat(plan.setting().requestId()).isEqualTo(request);
    }

    @Test
    @DisplayName("a completed order is cleared and the real stock is re-read")
    void completedOrder_reEvaluatesStock() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 20);
        IItemKey key = config.settings().getFirst().item();
        config.beginOrder(key, UUID.randomUUID());

        Plan full = RemoteRestocker.plan(100, config.settings().getFirst(), 20, OrderStatus.COMPLETED, 999);
        assertThat(full.action()).isEqualTo(Action.IDLE);
        assertThat(full.setting().requestId()).isNull();

        Plan short_ = RemoteRestocker.plan(100, config.settings().getFirst(), 5, OrderStatus.COMPLETED, 999);
        assertThat(short_.action()).isEqualTo(Action.ORDERED);
        assertThat(short_.amount()).isEqualTo(15);
    }

    @Test
    @DisplayName("a refusal schedules the retry exactly RETRY ticks later")
    void refusal_schedulesRetryAtRetryTicks() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 20);
        IItemKey key = config.settings().getFirst().item();
        config.beginOrder(key, UUID.randomUUID());

        long now = 400;
        Plan plan = RemoteRestocker.plan(now, config.settings().getFirst(), 0, OrderStatus.REJECTED, 999);

        assertThat(plan.action()).isEqualTo(Action.WAITING);
        assertThat(plan.setting().requestId()).isNull();
        assertThat(plan.setting().retryAtTick()).isEqualTo(now + RETRY);
        assertThat(RemoteRestocker.plan(now + RETRY - 1, plan.setting(), 0, OrderStatus.NONE, 999).action())
                .isEqualTo(Action.WAITING);
        assertThat(RemoteRestocker.plan(now + RETRY, plan.setting(), 0, OrderStatus.NONE, 999).action())
                .isEqualTo(Action.ORDERED);
    }

    @Test
    @DisplayName("an order never exceeds the room the branch actually has")
    void order_isCappedByFreeSpace() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 500);

        Plan plan = RemoteRestocker.plan(0, config.settings().getFirst(), 0, OrderStatus.NONE, 64);

        assertThat(plan.action()).isEqualTo(Action.ORDERED);
        assertThat(plan.amount()).isEqualTo(64);
    }

    @Test
    @DisplayName("a target above the slot capacity is clamped")
    void target_isClampedToSlotCapacity() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), RemoteRestockConfig.MAX_TARGET);

        assertThat(config.settings().getFirst().target())
                .isEqualTo(RemoteRestockConfig.CAPACITY_SLOTS * 64L);
    }

    @Test
    @DisplayName("a target for an unstackable item is clamped to one per slot")
    void unstackableTarget_isClampedToSlots() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND_PICKAXE), RemoteRestockConfig.MAX_TARGET);

        assertThat(config.settings().getFirst().target())
                .isEqualTo(RemoteRestockConfig.CAPACITY_SLOTS);
    }

    @Test
    @DisplayName("free space counts empty slots and the room left in partial stacks")
    void freeSpace_countsPartialStacks() {
        var received = new SimpleContainer(RemoteRestockConfig.CAPACITY_SLOTS);
        received.setItem(0, new ItemStack(Items.DIAMOND, 10));
        received.setItem(1, new ItemStack(Items.IRON_INGOT, 64));

        long free = RemoteRestocker.freeSpaceFor(received, new ItemStack(Items.DIAMOND));

        // Seven empty slots at 64, plus 54 left in the partial diamond stack.
        assertThat(free).isEqualTo(7L * 64 + 54);
    }

    @Test
    @DisplayName("free space respects an unstackable item")
    void freeSpace_respectsUnstackable() {
        var received = new SimpleContainer(RemoteRestockConfig.CAPACITY_SLOTS);
        assertThat(RemoteRestocker.freeSpaceFor(received, new ItemStack(Items.DIAMOND_PICKAXE)))
                .isEqualTo(9);
    }

    @Test
    @DisplayName("local stock counts only the item asked for")
    void localStock_countsOnlyThatItem() {
        var received = new SimpleContainer(RemoteRestockConfig.CAPACITY_SLOTS);
        received.setItem(0, new ItemStack(Items.DIAMOND, 3));
        received.setItem(1, new ItemStack(Items.IRON_INGOT, 5));

        assertThat(RemoteRestocker.localStock(received, new ItemStack(Items.DIAMOND))).isEqualTo(3);
    }

    @Test
    @DisplayName("settings survive a save and load with their order id")
    void saveLoad_keepsInFlightOrder() {
        var saved = new RemoteRestockConfig();
        saved.setTarget(new ItemStack(Items.DIAMOND), 12);
        UUID request = UUID.randomUUID();
        saved.beginOrder(saved.settings().getFirst().item(), request);

        var tag = new net.minecraft.nbt.CompoundTag();
        saved.save(tag, registries());

        var restored = new RemoteRestockConfig();
        assertThat(restored.load(tag, registries())).isZero();

        assertThat(restored.settings()).hasSize(1);
        assertThat(restored.settings().getFirst().target()).isEqualTo(12);
        assertThat(restored.settings().getFirst().requestId()).isEqualTo(request);
    }

    @Test
    @DisplayName("a setting with an order in flight cannot be removed")
    void removingSettingWithOrder_isRefusedSoTheRequestIdSurvives() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 12);
        UUID request = UUID.randomUUID();
        config.beginOrder(config.settings().getFirst().item(), request);

        assertThat(config.remove(new ItemStack(Items.DIAMOND)))
                .isEqualTo(RemoteRestockConfig.RemoveResult.ORDER_IN_FLIGHT);
        assertThat(config.settings()).hasSize(1);
        assertThat(config.settings().getFirst().requestId()).isEqualTo(request);
    }

    @Test
    @DisplayName("a setting without an order is removed, and removing it twice is absent")
    void removingIdleSetting_succeedsOnce() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 12);

        assertThat(config.remove(new ItemStack(Items.DIAMOND)))
                .isEqualTo(RemoteRestockConfig.RemoveResult.REMOVED);
        assertThat(config.settings()).isEmpty();
        assertThat(config.remove(new ItemStack(Items.DIAMOND)))
                .isEqualTo(RemoteRestockConfig.RemoveResult.ABSENT);
    }

    @Test
    @DisplayName("a cancelled order stops the setting instead of ordering again")
    void cancelledOrder_needsAPlayerInsteadOfRetrying() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 12);
        Setting setting = config.settings().getFirst();
        UUID request = UUID.randomUUID();
        config.beginOrder(setting.item(), request);

        Plan plan = RemoteRestocker.planWithOrder(1000L, config.settings().getFirst(),
                0, OrderStatus.CANCELLED, 64 * 9);

        assertThat(plan.action()).isEqualTo(Action.NEEDS_ATTENTION);
        assertThat(plan.amount()).isZero();
        assertThat(plan.setting().requestId()).isEqualTo(request);
        assertThat(plan.setting().retryAtTick()).isZero();
        assertThat(plan.detail()).contains("cancelled");
    }

    @Test
    @DisplayName("a rejected order is retried, because nothing was ever dispatched")
    void rejectedOrder_isRetried() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.DIAMOND), 12);
        Setting setting = config.settings().getFirst();
        config.beginOrder(setting.item(), UUID.randomUUID());

        Plan plan = RemoteRestocker.planWithOrder(1000L, config.settings().getFirst(),
                0, OrderStatus.REJECTED, 64 * 9);

        assertThat(plan.action()).isEqualTo(Action.WAITING);
        assertThat(plan.setting().requestId()).isNull();
        assertThat(plan.setting().retryAtTick()).isEqualTo(1000L + RETRY);
    }

    @Test
    @DisplayName("an in-flight order whose hub is unloaded is held, never re-ordered")
    void unloadedHub_doesNotReorder() {
        var config = new RemoteRestockConfig();
        config.setTarget(new ItemStack(Items.IRON_INGOT), 64);
        config.beginOrder(config.settings().getFirst().item(), UUID.randomUUID());
        Setting setting = config.settings().getFirst();
        assertThat(setting.requestId()).isNotNull();

        // NONE is what the edge sees when the hub (or its chunk) is gone: the order's fate is unknown.
        Plan plan = RemoteRestocker.plan(500, setting, 0, OrderStatus.NONE, 576);

        assertThat(plan.action()).isEqualTo(Action.UNRESOLVED);
        assertThat(plan.setting().requestId()).isEqualTo(setting.requestId());
        assertThat(plan.setting().stillNeeded(0)).isPositive();
    }
}

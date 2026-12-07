package com.logistics.pipe.runtime;

import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@DisplayName("TravelingItem fixed-speed movement")
class TravelingItemTest extends MinecraftTestEnvironment {

    private static final float TOLERANCE = 0.0001f;

    private TravelingItem createItem(float speed) {
        return new TravelingItem(new ItemStack(Items.DIAMOND, 1), Direction.NORTH, speed);
    }

    @Test
    @DisplayName("resetting the TTL gives an expired item a fresh delivery window")
    void resetTtlReopensTheDeliveryWindow() {
        TravelingItem item = createItem(0.05f);
        item.setRemainingTtl(0);
        assertThat(item.isExpired()).isTrue();

        item.resetTtl();

        assertThat(item.isExpired()).isFalse();
        assertThat(item.getRemainingTtl()).isGreaterThan(0);
    }

    @Test
    @DisplayName("moves exactly at the pipe's fixed speed")
    void fixedSpeedMovement() {
        TravelingItem item = createItem(0.02f);

        boolean completed = item.tick(0.16f);

        assertThat(completed).isFalse();
        assertThat(item.getSpeed()).isCloseTo(0.16f, within(TOLERANCE));
        assertThat(item.getProgress()).isCloseTo(0.16f, within(TOLERANCE));
    }

    @Test
    @DisplayName("immediately adopts a new pipe speed without inertia")
    void speedChangesImmediately() {
        TravelingItem item = createItem(1.0f);
        item.tick(1.0f);
        assertThat(item.getProgress()).isCloseTo(1.0f, within(TOLERANCE));

        item.setProgress(0.0f);
        item.tick(0.16f);

        assertThat(item.getSpeed()).isCloseTo(0.16f, within(TOLERANCE));
        assertThat(item.getProgress()).isCloseTo(0.16f, within(TOLERANCE));
    }

    @Test
    @DisplayName("reaches the segment end in one tick at 1.0 block per tick")
    void oneBlockPerTickCompletion() {
        TravelingItem item = createItem(0.02f);

        assertThat(item.tick(1.0f)).isTrue();
        assertThat(item.getProgress()).isGreaterThanOrEqualTo(TravelingItem.SERVER_EXIT_THRESHOLD);
    }

    @Test
    @DisplayName("caps speed at 1.0 block per tick")
    void speedIsCappedAtOneBlockPerTick() {
        TravelingItem item = createItem(0.02f);

        item.tick(2.5f);

        assertThat(item.getSpeed()).isCloseTo(1.0f, within(TOLERANCE));
    }

    @Test
    @DisplayName("falls back to a safe positive speed for invalid fixed speeds")
    void invalidSpeedFallsBack() {
        TravelingItem zero = createItem(0.5f);
        zero.tick(0.0f);
        assertThat(zero.getSpeed()).isEqualTo(TravelingItem.DEFAULT_MIN_SPEED);

        TravelingItem negative = createItem(0.5f);
        negative.tick(-1.0f);
        assertThat(negative.getSpeed()).isEqualTo(TravelingItem.DEFAULT_MIN_SPEED);

        TravelingItem nan = createItem(0.5f);
        nan.tick(Float.NaN);
        assertThat(nan.getSpeed()).isEqualTo(TravelingItem.DEFAULT_MIN_SPEED);

        TravelingItem infinite = createItem(0.5f);
        infinite.tick(Float.POSITIVE_INFINITY);
        assertThat(infinite.getSpeed()).isEqualTo(TravelingItem.DEFAULT_MIN_SPEED);
    }

    @Test
    @DisplayName("tracks progress accurately over multiple ticks")
    void progressAccuracy() {
        TravelingItem item = createItem(0.1f);

        for (int i = 0; i < 5; i++) {
            item.tick(0.1f);
        }

        assertThat(item.getProgress()).isCloseTo(0.5f, within(TOLERANCE));
    }

    @Test
    @DisplayName("maintains direction through ticks")
    void directionPersistence() {
        TravelingItem item = createItem(0.05f);

        item.tick(0.08f);
        item.tick(0.08f);

        assertThat(item.getDirection()).isEqualTo(Direction.NORTH);
    }

    @Test
    @DisplayName("updates direction and marks the item as routed")
    void directionChange() {
        TravelingItem item = createItem(0.05f);

        assertThat(item.isRouted()).isFalse();
        item.setDirection(Direction.SOUTH);

        assertThat(item.getDirection()).isEqualTo(Direction.SOUTH);
        assertThat(item.isRouted()).isTrue();
    }

    @Test
    @DisplayName("copies the item stack on construction")
    void itemStackCopying() {
        ItemStack original = new ItemStack(Items.DIAMOND, 5);
        TravelingItem item = new TravelingItem(original, Direction.NORTH, 0.05f);

        original.setCount(10);

        assertThat(item.getStack().getCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("preserves the item stack through ticks")
    void itemStackPersistence() {
        TravelingItem item = createItem(0.05f);

        item.tick(0.08f);
        item.tick(0.08f);

        assertThat(item.getStack().getItem()).isEqualTo(Items.DIAMOND);
        assertThat(item.getStack().getCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("stores the insertion game time used for hand-off phase ordering")
    void insertionGameTime() {
        TravelingItem item = createItem(0.05f);

        assertThat(item.getInsertedAtGameTime()).isEqualTo(-1L);
        item.setInsertedAtGameTime(1234L);

        assertThat(item.getInsertedAtGameTime()).isEqualTo(1234L);
    }
}

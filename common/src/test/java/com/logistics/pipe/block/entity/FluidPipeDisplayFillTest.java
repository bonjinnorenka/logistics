package com.logistics.pipe.block.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Fluid pipe display fill")
class FluidPipeDisplayFillTest {
    @Test
    @DisplayName("the eased empty fade eventually crosses the shared BER cutoff")
    void easedEmptyFadeEventuallyStopsRenderEligibility() {
        float displayFill = 1.0F;
        int elapsedTicks = 0;
        while (FluidPipeBlockEntity.displayFluidVisible(false, displayFill) && elapsedTicks < 200) {
            elapsedTicks++;
            displayFill = FluidPipeBlockEntity.easedDisplayFill(displayFill, 0.0F, 1.0F);
        }

        assertThat(displayFill).isLessThanOrEqualTo(FluidPipeBlockEntity.DISPLAY_FILL_EMPTY_EPSILON);
        assertThat(FluidPipeBlockEntity.displayFluidVisible(false, displayFill)).isFalse();
        assertThat(elapsedTicks).isLessThan(200);
    }

    @Test
    @DisplayName("physical fluid re-entry overrides the empty eased-fill cutoff")
    void fluidReentryRestoresRenderEligibility() {
        assertThat(FluidPipeBlockEntity.displayFluidVisible(false, 0.0F)).isFalse();
        assertThat(FluidPipeBlockEntity.displayFluidVisible(true, 0.0F)).isTrue();
    }

    @Test
    @DisplayName("the cutoff boundary itself is treated as empty")
    void cutoffBoundaryIsEmpty() {
        assertThat(FluidPipeBlockEntity.displayFluidVisible(false, FluidPipeBlockEntity.DISPLAY_FILL_EMPTY_EPSILON))
                .isFalse();
        assertThat(FluidPipeBlockEntity.displayFluidVisible(
                        false, Math.nextUp(FluidPipeBlockEntity.DISPLAY_FILL_EMPTY_EPSILON)))
                .isTrue();
    }
}

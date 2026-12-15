package com.logistics.pipe;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.pipe.Module;
import com.logistics.core.lib.pipe.PipeContext;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ItemPipe ingress fast-path contract")
class ItemPipeIngressContractTest {
    @Test
    @DisplayName("a module overriding canAcceptFrom is detected even without a manual ingress flag")
    void overridingCanAcceptFromIsDetectedAutomatically() {
        ItemPipe pipe = new ItemPipe(new RejectingModule());

        assertThat(pipe.filtersPipeIngress(null)).isTrue();
    }

    @Test
    @DisplayName("transport-only modules keep the ingress fast path")
    void transportOnlyModuleKeepsFastPath() {
        ItemPipe pipe = new ItemPipe(new Module() {});

        assertThat(pipe.filtersPipeIngress(null)).isFalse();
    }

    private static final class RejectingModule implements Module {
        @Override
        public boolean canAcceptFrom(PipeContext ctx, Direction from, ItemStack stack) {
            return false;
        }
    }
}

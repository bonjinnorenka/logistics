package com.logistics.pipe.modules;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.pipe.PipeTypes;
import com.logistics.test.FakePipeAccess;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ExternalItemInputModule")
class ExternalItemInputModuleTest extends MinecraftTestEnvironment {

    @Test
    @DisplayName("basic logistics pipe accepts insertion from a connected non-pipe inventory")
    void basicPipe_acceptsConnectedNonPipeInput() {
        FakePipeAccess access = new FakePipeAccess()
                .setConnection(Direction.UP, PipeConnection.Type.INVENTORY);
        PipeContext ctx = new PipeContext(null, BlockPos.ZERO, null, access);

        assertThat(PipeTypes.BASIC_LOGISTICS_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isTrue();
    }

    @Test
    @DisplayName("basic logistics pipe rejects insertion from a disconnected direction")
    void basicPipe_rejectsDisconnectedDirection() {
        FakePipeAccess access = new FakePipeAccess()
                .setConnection(Direction.UP, PipeConnection.Type.NONE);
        PipeContext ctx = new PipeContext(null, BlockPos.ZERO, null, access);

        assertThat(PipeTypes.BASIC_LOGISTICS_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
    }

    @Test
    @DisplayName("transport and other logistics pipes keep rejecting non-pipe insertion")
    void otherPipes_keepRejectingNonPipeInput() {
        FakePipeAccess access = new FakePipeAccess()
                .setConnection(Direction.UP, PipeConnection.Type.INVENTORY);
        PipeContext ctx = new PipeContext(null, BlockPos.ZERO, null, access);

        assertThat(PipeTypes.STONE_TRANSPORT_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
        assertThat(PipeTypes.COPPER_TRANSPORT_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
        assertThat(PipeTypes.GOLD_TRANSPORT.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
        assertThat(PipeTypes.PROVIDER_LOGISTICS_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
        assertThat(PipeTypes.REQUESTER_LOGISTICS_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
        assertThat(PipeTypes.SUPPLIER_LOGISTICS_PIPE.canAcceptFrom(ctx, Direction.UP, ItemStack.EMPTY)).isFalse();
    }

    @Test
    @DisplayName("pipes still accept insertion from another pipe")
    void basicPipe_stillAcceptsPipeInput() {
        FakePipeAccess access = new FakePipeAccess()
                .setConnection(Direction.NORTH, PipeConnection.Type.PIPE);
        PipeContext ctx = new PipeContext(null, BlockPos.ZERO, null, access);

        assertThat(PipeTypes.BASIC_LOGISTICS_PIPE.canAcceptFrom(ctx, Direction.NORTH, ItemStack.EMPTY)).isTrue();
    }
}

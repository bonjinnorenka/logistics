package com.logistics.pipe.network.packet;

import com.logistics.test.MinecraftTestEnvironment;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequestBatchOrderPacketTest extends MinecraftTestEnvironment {
    @Test
    void maximumBatchRoundTripsWithoutLoss() {
        List<RequestBatchOrderPacket.Line> lines = new ArrayList<>();
        for (int i = 0; i < RequestBatchOrderPacket.MAX_LINES; i++) {
            lines.add(new RequestBatchOrderPacket.Line(new ItemStack(Items.DIAMOND), i + 1));
        }
        RequestBatchOrderPacket packet = new RequestBatchOrderPacket(7, BlockPos.ZERO, 42, lines);
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        RequestBatchOrderPacket.CODEC.encode(buf, packet);
        RequestBatchOrderPacket decoded = RequestBatchOrderPacket.CODEC.decode(buf);
        assertEquals(RequestBatchOrderPacket.MAX_LINES, decoded.lines().size());
        assertEquals(32, decoded.lines().get(31).amount());
        buf.release();
    }

    @Test
    void negativeAndOversizedLineCountsAreRejected() {
        assertInvalidCount(-1);
        assertInvalidCount(RequestBatchOrderPacket.MAX_LINES + 1);
    }

    private void assertInvalidCount(int count) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        buf.writeVarInt(1);
        buf.writeBlockPos(BlockPos.ZERO);
        buf.writeVarLong(1);
        buf.writeVarInt(count);
        assertThrows(DecoderException.class, () -> RequestBatchOrderPacket.CODEC.decode(buf));
        buf.release();
    }
}

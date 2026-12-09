package com.logistics.pipe.network.packet;

import com.logistics.test.MinecraftTestEnvironment;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaxAmountPacketTest extends MinecraftTestEnvironment {
    @Test
    void requestRoundTripsExactComponentIdentityAndRevision() {
        ItemStack stack = namedStack();
        RequestMaxAmountPacket packet = new RequestMaxAmountPacket(
                9, new BlockPos(1, 2, 3), stack, 123456789L, 77L);
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        RequestMaxAmountPacket.CODEC.encode(buf, packet);
        RequestMaxAmountPacket decoded = RequestMaxAmountPacket.CODEC.decode(buf);
        assertEquals(9, decoded.containerId());
        assertEquals(new BlockPos(1, 2, 3), decoded.pipePos());
        assertEquals(123456789L, decoded.nonce());
        assertEquals(77L, decoded.inventoryRevision());
        assertTrue(ItemStack.isSameItemSameComponents(stack, decoded.item()));
        buf.release();
    }

    @Test
    void resultRoundTripsLargeAmountAndExactComponentIdentity() {
        ItemStack stack = namedStack();
        MaxAmountResultPacket packet = new MaxAmountResultPacket(
                9, new BlockPos(1, 2, 3), 123456789L, stack, 65_536L, 77L,
                MaxAmountResultPacket.STATUS_UNCERTAIN);
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        MaxAmountResultPacket.CODEC.encode(buf, packet);
        MaxAmountResultPacket decoded = MaxAmountResultPacket.CODEC.decode(buf);
        assertEquals(65_536L, decoded.amount());
        assertEquals(77L, decoded.inventoryRevision());
        assertEquals(MaxAmountResultPacket.STATUS_UNCERTAIN, decoded.status());
        assertTrue(ItemStack.isSameItemSameComponents(stack, decoded.item()));
        buf.release();
    }

    private static ItemStack namedStack() {
        ItemStack stack = new ItemStack(Items.DIAMOND);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("component-sensitive"));
        return stack;
    }
}

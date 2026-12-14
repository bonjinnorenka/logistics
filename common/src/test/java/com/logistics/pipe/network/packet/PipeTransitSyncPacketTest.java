package com.logistics.pipe.network.packet;

import com.logistics.test.MinecraftTestEnvironment;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PipeTransitSyncPacketTest extends MinecraftTestEnvironment {
    @Test
    void repeatedStacksAndMetadataOnlyEntriesRoundTrip() {
        ItemStack first = new ItemStack(Items.DIAMOND, 1);
        ItemStack repeatedLargerCount = new ItemStack(Items.DIAMOND, 17);
        ItemStack named = new ItemStack(Items.EMERALD, 3);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("component-sensitive"));

        PipeTransitSyncPacket packet = new PipeTransitSyncPacket(List.of(new PipeTransitSyncPacket.PipeBatch(
                new BlockPos(4, 64, -8),
                false,
                List.of(
                        new PipeTransitSyncPacket.Entry(11, first, Direction.EAST, 0.16f, 0.0f, false, 100),
                        new PipeTransitSyncPacket.Entry(12, repeatedLargerCount, Direction.WEST, 0.16f, 0.25f, true, 101),
                        new PipeTransitSyncPacket.Entry(13, named, Direction.UP, 0.2f, 0.5f, true, 102),
                        new PipeTransitSyncPacket.Entry(14, ItemStack.EMPTY, Direction.DOWN, 0.16f, 0.75f, true, 103)),
                List.of(15, 16))));

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        PipeTransitSyncPacket.CODEC.encode(buf, packet);
        PipeTransitSyncPacket decoded = PipeTransitSyncPacket.CODEC.decode(buf);
        assertEquals(1, decoded.pipes().size());
        PipeTransitSyncPacket.PipeBatch batch = decoded.pipes().getFirst();
        assertEquals(new BlockPos(4, 64, -8), batch.pos());
        assertFalse(batch.full());
        assertEquals(List.of(15, 16), batch.removed());
        assertEquals(4, batch.upserted().size());

        assertEquals(1, batch.upserted().get(0).stack().getCount());
        assertEquals(17, batch.upserted().get(1).stack().getCount());
        assertTrue(ItemStack.isSameItemSameComponents(first, batch.upserted().get(0).stack()));
        assertTrue(ItemStack.isSameItemSameComponents(named, batch.upserted().get(2).stack()));
        assertTrue(batch.upserted().get(3).stack().isEmpty());
        assertEquals(Direction.DOWN, batch.upserted().get(3).direction());
        assertTrue(batch.upserted().get(3).insertedAtGameTime() < 0);
        buf.release();
    }
}

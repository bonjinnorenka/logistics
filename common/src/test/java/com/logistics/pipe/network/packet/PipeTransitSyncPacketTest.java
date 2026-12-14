package com.logistics.pipe.network.packet;

import com.logistics.test.MinecraftTestEnvironment;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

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
    @Test
    void decoderRejectsExcessivePaletteCountBeforeAllocating() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        buf.writeVarInt(PipeTransitSyncPacket.MAX_ENTRIES_PER_PACKET + 1);

        assertThrows(DecoderException.class, () -> PipeTransitSyncPacket.CODEC.decode(buf));
        buf.release();
    }

    @Test
    void decoderRejectsExcessivePipeCountBeforeAllocating() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        buf.writeVarInt(0);
        buf.writeVarInt(PipeTransitSyncPacket.MAX_PIPES_PER_PACKET + 1);

        assertThrows(DecoderException.class, () -> PipeTransitSyncPacket.CODEC.decode(buf));
        buf.release();
    }

    @Test
    void manyComponentSensitivePaletteEntriesRoundTrip() {
        List<PipeTransitSyncPacket.Entry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < 256; i++) {
            ItemStack stack = new ItemStack(Items.EMERALD, 1 + (i % 17));
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("distinct-" + i));
            entries.add(new PipeTransitSyncPacket.Entry(i + 1, stack, Direction.EAST, 0.16f, 0.0f, false, -1));
        }
        PipeTransitSyncPacket packet = new PipeTransitSyncPacket(List.of(new PipeTransitSyncPacket.PipeBatch(
                BlockPos.ZERO, false, entries, List.of())));

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        PipeTransitSyncPacket.CODEC.encode(buf, packet);
        PipeTransitSyncPacket decoded = PipeTransitSyncPacket.CODEC.decode(buf);

        assertEquals(256, decoded.pipes().getFirst().upserted().size());
        for (int i = 0; i < 256; i++) {
            assertEquals(Component.literal("distinct-" + i),
                    decoded.pipes().getFirst().upserted().get(i).stack().get(DataComponents.CUSTOM_NAME));
        }
        buf.release();
    }

    @Test
    void resyncRateLimitAllowsRecoveryButBoundsBurstAndRepeatPositions() {
        Object server = new Object();
        UUID player = UUID.randomUUID();
        BlockPos first = new BlockPos(1, 64, 1);

        assertTrue(PipeTransitSyncRequestPacket.tryAcquireResync(server, player, first, 100));
        assertFalse(PipeTransitSyncRequestPacket.tryAcquireResync(server, player, first, 110));
        assertTrue(PipeTransitSyncRequestPacket.tryAcquireResync(server, player, first, 120));

        Object burstServer = new Object();
        UUID burstPlayer = UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            assertTrue(PipeTransitSyncRequestPacket.tryAcquireResync(
                    burstServer, burstPlayer, new BlockPos(i, 64, 0), 200));
        }
        assertFalse(PipeTransitSyncRequestPacket.tryAcquireResync(
                burstServer, burstPlayer, new BlockPos(4, 64, 0), 200));
        assertTrue(PipeTransitSyncRequestPacket.tryAcquireResync(
                burstServer, burstPlayer, new BlockPos(4, 64, 0), 220));
    }

    @Test
    void resyncRequestRoundTrip() {
        PipeTransitSyncRequestPacket packet = new PipeTransitSyncRequestPacket(new BlockPos(3, 70, -9));
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());

        PipeTransitSyncRequestPacket.CODEC.encode(buf, packet);
        assertEquals(packet, PipeTransitSyncRequestPacket.CODEC.decode(buf));
        buf.release();
    }

}

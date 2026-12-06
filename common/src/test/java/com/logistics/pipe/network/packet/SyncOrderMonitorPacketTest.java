package com.logistics.pipe.network.packet;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.test.MinecraftTestEnvironment;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

class SyncOrderMonitorPacketTest extends MinecraftTestEnvironment {

    @Test
    void streamCodecRoundTripsOrderFacts() {
        SyncOrderMonitorPacket original = new SyncOrderMonitorPacket(
                7,
                new BlockPos(10, 64, -20),
                true,
                List.of(new SyncOrderMonitorPacket.Row(
                        "12345678-1234-1234-1234-123456789abc",
                        new ItemStack(Items.CHEST),
                        2,
                        1,
                        0,
                        1,
                        2,
                        new BlockPos(1, 64, 1),
                        new BlockPos(9, 64, 1),
                        true,
                        1,
                        0,
                        List.of(new ItemStack(Items.OAK_PLANKS)),
                        "in_transit",
                        1000,
                        2000,
                        3,
                        4)));

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries());
        SyncOrderMonitorPacket.CODEC.encode(buf, original);
        SyncOrderMonitorPacket decoded = SyncOrderMonitorPacket.CODEC.decode(buf);

        assertThat(decoded.containerId()).isEqualTo(original.containerId());
        assertThat(decoded.pos()).isEqualTo(original.pos());
        assertThat(decoded.powered()).isEqualTo(original.powered());
        assertThat(decoded.rows()).hasSize(1);
        var expectedRow = original.rows().get(0);
        var decodedRow = decoded.rows().get(0);
        assertThat(decodedRow.orderId()).isEqualTo(expectedRow.orderId());
        assertThat(ItemStack.isSameItemSameComponents(decodedRow.item(), expectedRow.item())).isTrue();
        assertThat(decodedRow.ordered()).isEqualTo(expectedRow.ordered());
        assertThat(decodedRow.delivered()).isEqualTo(expectedRow.delivered());
        assertThat(decodedRow.queued()).isEqualTo(expectedRow.queued());
        assertThat(decodedRow.inTransit()).isEqualTo(expectedRow.inTransit());
        assertThat(decodedRow.reserved()).isEqualTo(expectedRow.reserved());
        assertThat(decodedRow.source()).isEqualTo(expectedRow.source());
        assertThat(decodedRow.requester()).isEqualTo(expectedRow.requester());
        assertThat(decodedRow.remote()).isEqualTo(expectedRow.remote());
        assertThat(decodedRow.remoteArrived()).isEqualTo(expectedRow.remoteArrived());
        assertThat(decodedRow.remoteOutstanding()).isEqualTo(expectedRow.remoteOutstanding());
        assertThat(decodedRow.state()).isEqualTo(expectedRow.state());
        assertThat(decodedRow.createdAt()).isEqualTo(expectedRow.createdAt());
        assertThat(decodedRow.updatedAt()).isEqualTo(expectedRow.updatedAt());
        assertThat(decodedRow.failed()).isEqualTo(expectedRow.failed());
        assertThat(decodedRow.interrupted()).isEqualTo(expectedRow.interrupted());
        assertThat(decodedRow.missing()).hasSize(1);
        assertThat(ItemStack.isSameItemSameComponents(decodedRow.missing().get(0), expectedRow.missing().get(0))).isTrue();
    }
}

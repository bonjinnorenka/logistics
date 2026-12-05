package com.logistics.pipe.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import java.lang.reflect.Method;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Client-side gateway menu synchronisation, at a position that is not the world origin. */
@DisplayName("Gateway client menu synchronisation")
class GatewayClientMenuSyncTest {
    private static final BlockPos GATEWAY_POS = new BlockPos(123, 64, -456);

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ensurePipeMenuTypesRegistered();
    }

    @Test
    @DisplayName("hub client menu adopts the synced position before creating actions")
    void hubClientMenuAdoptsSyncedPosition() {
        HubGatewayScreenHandler menu = new HubGatewayScreenHandler(7, new Inventory(null));
        assertThat(menu.pos()).isEqualTo(BlockPos.ZERO);

        assertThat(menu.applySync(sync(menu.containerId, GATEWAY_POS))).isTrue();
        assertThat(menu.pos()).isEqualTo(GATEWAY_POS);

        GatewayActionPacket packet = GatewayActionPacket.setPair(menu.pos(), "client-sync");
        assertThat(packet.pos()).isEqualTo(GATEWAY_POS);
    }

    @Test
    @DisplayName("edge client menu adopts the synced position before creating actions")
    void edgeClientMenuAdoptsSyncedPosition() {
        EdgeGatewayScreenHandler menu = new EdgeGatewayScreenHandler(9, new Inventory(null));

        assertThat(menu.applySync(sync(menu.containerId, GATEWAY_POS))).isTrue();
        assertThat(menu.pos()).isEqualTo(GATEWAY_POS);

        ItemStack diamond = new ItemStack(Items.DIAMOND);
        assertThat(GatewayActionPacket.order(menu.pos(), diamond, 3).pos()).isEqualTo(GATEWAY_POS);
        assertThat(GatewayActionPacket.setRestock(menu.pos(), diamond, 12).pos()).isEqualTo(GATEWAY_POS);
        assertThat(GatewayActionPacket.removeRestock(menu.pos(), diamond).pos()).isEqualTo(GATEWAY_POS);
        assertThat(GatewayActionPacket.toggleRestock(menu.pos()).pos()).isEqualTo(GATEWAY_POS);
        assertThat(GatewayActionPacket.resolveOrder(menu.pos(), diamond).pos()).isEqualTo(GATEWAY_POS);
        assertThat(GatewayActionPacket.collect(menu.pos()).pos()).isEqualTo(GATEWAY_POS);
    }

    @Test
    @DisplayName("a snapshot for a different gateway does not rebind a synchronised menu")
    void mismatchedSnapshotDoesNotRebindSynchronisedMenu() {
        EdgeGatewayScreenHandler menu = new EdgeGatewayScreenHandler(11, new Inventory(null));
        assertThat(menu.applySync(sync(menu.containerId, GATEWAY_POS))).isTrue();

        assertThat(menu.applySync(sync(menu.containerId, GATEWAY_POS.offset(1, 0, 0)))).isFalse();
        assertThat(menu.pos()).isEqualTo(GATEWAY_POS);
    }

    private static SyncGatewayScreenPacket sync(int containerId, BlockPos pos) {
        return new SyncGatewayScreenPacket(
                containerId,
                pos,
                SyncGatewayScreenPacket.Header.EMPTY,
                SyncGatewayScreenPacket.Status.NONE,
                SyncGatewayScreenPacket.Sections.EMPTY);
    }

    private static void ensurePipeMenuTypesRegistered() {
        try {
            if (LogisticsPipe.SCREEN.HUB_GATEWAY != null) return;
            Method register = LogisticsPipe.SCREEN.class.getDeclaredMethod("register");
            register.setAccessible(true);
            register.invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}

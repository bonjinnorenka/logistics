package com.logistics.pipe.screen;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.logistics.pipe.ui.HubGatewayScreenHandler;
import java.lang.reflect.Method;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Action packets created by the gateway screens: withheld before sync, correctly addressed after it. */
@DisplayName("Gateway screen action packets")
class GatewayActionSenderTest {
    private static final BlockPos GATEWAY_POS = new BlockPos(-501, 72, 1209);

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ensurePipeMenuTypesRegistered();
    }

    @Test
    @DisplayName("hub actions are withheld before the first snapshot and use the synced position")
    void hubActionsWaitForSyncThenUseSyncedPosition() {
        HubGatewayScreenHandler menu = new HubGatewayScreenHandler(7, new Inventory(null));

        assertThat(createPairAction(menu, "before-sync")).isEmpty();

        menu.applySync(sync(menu.containerId, GATEWAY_POS));
        Optional<GatewayActionPacket> packet = createPairAction(menu, "after-sync");

        assertThat(packet).isPresent();
        assertThat(packet.get().pos()).isEqualTo(GATEWAY_POS);
        assertThat(packet.get().action()).isEqualTo(GatewayActionPacket.Action.SET_PAIR);
    }

    @Test
    @DisplayName("every edge action uses the synced position")
    void everyEdgeActionUsesSyncedPosition() {
        EdgeGatewayScreenHandler menu = new EdgeGatewayScreenHandler(9, new Inventory(null));
        ItemStack diamond = new ItemStack(Items.DIAMOND);

        assertThat(GatewayActionSender.create(menu, GatewayActionPacket::collect)).isEmpty();

        menu.applySync(sync(menu.containerId, GATEWAY_POS));

        assertPosition(GatewayActionSender.create(menu, pos -> GatewayActionPacket.setPair(pos, "edge-pair")));
        assertPosition(GatewayActionSender.create(menu, pos -> GatewayActionPacket.order(pos, diamond, 3)));
        assertPosition(GatewayActionSender.create(menu, pos -> GatewayActionPacket.setRestock(pos, diamond, 12)));
        assertPosition(GatewayActionSender.create(menu, pos -> GatewayActionPacket.removeRestock(pos, diamond)));
        assertPosition(GatewayActionSender.create(menu, GatewayActionPacket::toggleRestock));
        assertPosition(GatewayActionSender.create(menu, pos -> GatewayActionPacket.resolveOrder(pos, diamond)));
        assertPosition(GatewayActionSender.create(menu, GatewayActionPacket::collect));
    }

    private static Optional<GatewayActionPacket> createPairAction(HubGatewayScreenHandler menu, String pairId) {
        return GatewayActionSender.create(menu, pos -> GatewayActionPacket.setPair(pos, pairId));
    }

    private static void assertPosition(Optional<GatewayActionPacket> packet) {
        assertThat(packet).isPresent();
        assertThat(packet.get().pos()).isEqualTo(GATEWAY_POS);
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

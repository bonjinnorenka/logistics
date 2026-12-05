package com.logistics.pipe.network;

import com.logistics.core.lib.network.OrderSnapshot;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.test.TestItemKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TerminalOrderSnapshotTest extends MinecraftTestEnvironment {
    @Test
    void completedOrderRemainsVisibleAsTerminalEvidence() {
        NetworkController controller = new NetworkController();
        BlockPos provider = new BlockPos(0, 0, 0);
        BlockPos requester = new BlockPos(1, 0, 0);
        IItemKey diamond = new TestItemKey(Items.DIAMOND);
        controller.registerSupply(provider, Map.of(diamond, 64L), 1);
        UUID id = controller.placeOrder(diamond, 32, requester);
        NetworkController.DispatchCommand cmd = controller.nextDispatchable();
        assertNotNull(cmd);
        controller.recordDispatched(id, 32);
        controller.notifyDelivery(id, requester, diamond, 32);

        OrderSnapshot terminal = controller.snapshotOrders(10).stream()
                .filter(row -> row.orderId().equals(id)).findFirst().orElseThrow();
        assertEquals("completed", terminal.stateKey());
        assertEquals(32, terminal.delivered());
        assertTrue(terminal.createdAt() > 0);
        assertTrue(terminal.updatedAt() >= terminal.createdAt());
    }

    @Test
    void missingIngredientFailureIsTerminalNotSilentlyDropped() {
        NetworkController controller = new NetworkController();
        BlockPos crafter = new BlockPos(0, 0, 0);
        BlockPos requester = new BlockPos(1, 0, 0);
        IItemKey plank = new TestItemKey(Items.OAK_PLANKS);
        controller.registerSupply(crafter, Map.of(plank, 0L), 5);
        UUID id = controller.placeOrder(plank, 4, requester);
        assertNull(controller.nextDispatchable());
        assertEquals("failed", controller.snapshotOrders(10).stream()
                .filter(row -> row.orderId().equals(id)).findFirst().orElseThrow().stateKey());
    }
}

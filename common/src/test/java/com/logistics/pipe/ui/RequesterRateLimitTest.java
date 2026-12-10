package com.logistics.pipe.ui;

import com.logistics.test.MinecraftTestEnvironment;
import com.logistics.pipe.network.LogisticsWorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.SimpleContainer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RequesterRateLimitTest extends MinecraftTestEnvironment {
    @Test
    void nonceReplayIsRejected() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        menu.setPipePos(new BlockPos(100, 0, 0));
        assertTrue(menu.allowOrderRequest(42));
        assertFalse(menu.allowOrderRequest(42));
    }

    @Test
    void orderCooldownIsSharedAcrossReopenedMenus() {
        BlockPos pos = new BlockPos(101, 0, 0);
        RequesterScreenHandler first = new RequesterScreenHandler(1, new SimpleContainer(36));
        first.setPipePos(pos);
        RequesterScreenHandler reopened = new RequesterScreenHandler(2, new SimpleContainer(36));
        reopened.setPipePos(pos);

        assertTrue(first.allowOrderRequest(1));
        assertFalse(reopened.allowOrderRequest(2), "closing and reopening the GUI must not bypass the cooldown");
    }

    @Test
    void cachedOrderResultIsReturnedForReplayedNonce() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        menu.setPipePos(new BlockPos(102, 0, 0));
        assertTrue(menu.allowOrderRequest(77));
        var result = java.util.List.of(new com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult(
                net.minecraft.world.item.ItemStack.EMPTY, 1, "ACCEPTED", 0, java.util.List.of()));
        menu.recordOrderResult(77, result);
        assertEquals(result, menu.cachedOrderResult(77));
    }

    @Test
    void cachedResultCannotBeBorrowedByADifferentIntentWithTheSameNonce() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        menu.setPipePos(new BlockPos(103, 0, 0));
        var diamond = java.util.List.of(new LogisticsWorldData.OrderLine(new ItemStack(Items.DIAMOND), 10));
        var emerald = java.util.List.of(new LogisticsWorldData.OrderLine(new ItemStack(Items.EMERALD), 10));
        assertTrue(menu.allowOrderRequest(88, diamond));
        var result = java.util.List.of(new com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult(
                new ItemStack(Items.DIAMOND), 10, "ACCEPTED", 0, java.util.List.of()));
        menu.recordOrderResult(88, result);

        assertEquals(result, menu.cachedOrderResult(88, diamond));
        assertNull(menu.cachedOrderResult(88, emerald));
        assertFalse(menu.allowOrderRequest(88, emerald));
    }

    @Test
    void firstCompletedOrderResultCannotBeOverwrittenByNonceCollision() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        menu.setPipePos(new BlockPos(103, 1, 0));
        var diamondIntent = java.util.List.of(new LogisticsWorldData.OrderLine(new ItemStack(Items.DIAMOND), 10));
        assertTrue(menu.allowOrderRequest(89, diamondIntent));
        var accepted = java.util.List.of(new com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult(
                new ItemStack(Items.DIAMOND), 10, "ACCEPTED", 0, java.util.List.of()));
        var duplicateRejected = java.util.List.of(new com.logistics.pipe.network.packet.RequesterOrderResultPacket.LineResult(
                new ItemStack(Items.EMERALD), 10, "DUPLICATE_REQUEST", 0, java.util.List.of()));
        menu.recordOrderResult(89, accepted);
        menu.recordOrderResult(89, duplicateRejected);

        assertEquals(accepted, menu.cachedOrderResult(89, diamondIntent));
    }

    @Test
    void maxCalculationCooldownIsSharedAcrossReopenedMenus() {
        BlockPos pos = new BlockPos(104, 0, 0);
        RequesterScreenHandler first = new RequesterScreenHandler(1, new SimpleContainer(36));
        first.setPipePos(pos);
        RequesterScreenHandler reopened = new RequesterScreenHandler(2, new SimpleContainer(36));
        reopened.setPipePos(pos);

        assertTrue(first.allowMaxRequest());
        assertFalse(reopened.allowMaxRequest());
    }


    @Test
    void oneHundredImmediateOrderAttemptsOnlyReserveTheFirstNonce() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        menu.setPipePos(new BlockPos(105, 0, 0));
        assertTrue(menu.allowOrderRequest(1000));
        int accepted = 0;
        for (int i = 1; i <= 100; i++) {
            if (menu.allowOrderRequest(1000 + i)) accepted++;
        }
        assertEquals(0, accepted, "the shared 500ms server cooldown must dominate a 100-click burst");
    }

    @Test
    void oneHundredImmediateMaxCalculationsOnlyReserveTheFirst() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        menu.setPipePos(new BlockPos(106, 0, 0));
        assertTrue(menu.allowMaxRequest());
        int accepted = 0;
        for (int i = 0; i < 99; i++) {
            if (menu.allowMaxRequest()) accepted++;
        }
        assertEquals(0, accepted, "MAX dry-run spam must stay server-throttled across 100 clicks");
    }

    @Test
    void maxOnlySpamCannotGrowAdmissionKeysWithoutBound() throws Exception {
        for (int i = 0; i < 1_100; i++) {
            RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
            menu.setPipePos(new BlockPos(10_000 + i, 0, 0));
            assertTrue(menu.allowMaxRequest());
        }
        var field = RequesterScreenHandler.class.getDeclaredField("ORDER_ADMISSION");
        field.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) field.get(null)).size() <= 1024);
    }

    @Test
    void refreshAndPreviewHaveIndependentMinimumIntervals() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        assertTrue(menu.allowRefreshRequest());
        assertFalse(menu.allowRefreshRequest());
        assertTrue(menu.allowPreviewRequest());
        assertFalse(menu.allowPreviewRequest());
    }
}

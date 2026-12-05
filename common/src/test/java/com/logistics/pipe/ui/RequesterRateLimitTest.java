package com.logistics.pipe.ui;

import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.world.SimpleContainer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RequesterRateLimitTest extends MinecraftTestEnvironment {
    @Test
    void nonceReplayIsRejected() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        assertTrue(menu.allowOrderRequest(42));
        assertFalse(menu.allowOrderRequest(42));
    }

    @Test
    void orderRateIsBoundedPerMenu() {
        RequesterScreenHandler menu = new RequesterScreenHandler(1, new SimpleContainer(36));
        for (int i = 0; i < 8; i++) assertTrue(menu.allowOrderRequest(i + 1));
        assertFalse(menu.allowOrderRequest(99));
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

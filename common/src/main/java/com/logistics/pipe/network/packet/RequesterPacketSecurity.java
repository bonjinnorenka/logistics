package com.logistics.pipe.network.packet;

import com.logistics.pipe.ui.RequesterScreenHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/** Shared server-side validation for every requester-originated packet. */
public final class RequesterPacketSecurity {
    private RequesterPacketSecurity() {}

    @Nullable
    public static RequesterScreenHandler validateMenu(ServerPlayer player, int containerId, BlockPos pipePos) {
        if (!(player.containerMenu instanceof RequesterScreenHandler menu)) return null;
        if (menu.containerId != containerId) return null;
        if (!menu.getPipePos().equals(pipePos)) return null;
        if (!menu.stillValid(player)) return null;
        return menu;
    }
}

package com.logistics.core.lib.pipe;

import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;

/**
 * A module whose wrench interaction only opens a configuration screen.
 *
 * <p>Plain empty-hand use delegates to the same menu-opening path as the wrench. Shift-empty-hand use
 * is deliberately left alone so modules can keep a separate clearing gesture. Modules whose wrench
 * changes connections or directions must not implement this interface.
 */
public interface MenuModule extends Module {
    @Override
    default InteractionResult onUseWithoutItem(PipeContext ctx, UseOnContext usage) {
        Player player = usage.getPlayer();
        if (player == null || player.isShiftKeyDown()) return InteractionResult.PASS;
        return onWrench(ctx, player);
    }
}

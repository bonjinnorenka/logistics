package com.logistics.pipe.item;

import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.ui.OrderMonitorScreenHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;

/** Handheld read-only diagnostic tool for the order state of a logistics pipe network. */
public class OrderMonitorItem extends Item {
    public OrderMonitorItem(Properties properties) {
        super(properties.stacksTo(1));
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        if (!(context.getLevel().getBlockEntity(context.getClickedPos()) instanceof PipeBlockEntity pipe)) {
            return InteractionResult.PASS;
        }
        if (context.getLevel().isClientSide()) return InteractionResult.SUCCESS;
        if (!(context.getPlayer() instanceof ServerPlayer player)) return InteractionResult.PASS;

        player.openMenu(new SimpleMenuProvider(
                (syncId, inventory, p) -> OrderMonitorScreenHandler.create(syncId, inventory, pipe),
                Component.translatable("item.logistics.pipe.order_monitor")));
        return InteractionResult.CONSUME;
    }
}

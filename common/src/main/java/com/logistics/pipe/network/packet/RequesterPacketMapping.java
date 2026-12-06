package com.logistics.pipe.network.packet;

import com.logistics.pipe.requester.OrderRequestResult;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

final class RequesterPacketMapping {
    private RequesterPacketMapping() {}

    static RequesterOrderResultPacket.LineResult toLineResult(ItemStack item, int amount, OrderRequestResult result) {
        List<RequesterOrderResultPacket.Missing> missing = new ArrayList<>();
        for (OrderRequestResult.MissingItem entry : result.missing()) {
            missing.add(new RequesterOrderResultPacket.Missing(entry.item(), entry.amount()));
        }
        return new RequesterOrderResultPacket.LineResult(
                item, amount, result.status().name(), result.available(), List.copyOf(missing));
    }
}

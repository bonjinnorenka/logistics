package com.logistics.pipe.requester;

import net.minecraft.world.item.ItemStack;

/** One item type in the requester browser, with count-independent stock facts. */
public record RequesterItemEntry(ItemStack item, long stock, boolean craftable) {
    public RequesterItemEntry {
        item = item.copy();
        item.setCount(1);
        stock = Math.max(0L, stock);
    }

    public RequesterItemIdentity identity() {
        return RequesterItemIdentity.of(item);
    }
}

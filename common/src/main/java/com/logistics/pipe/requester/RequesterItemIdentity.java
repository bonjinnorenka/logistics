package com.logistics.pipe.requester;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Stable item identity for requester selection and client-side persistence keys. */
public record RequesterItemIdentity(ResourceLocation itemId, DataComponentPatch components) {
    public static RequesterItemIdentity of(ItemStack stack) {
        return new RequesterItemIdentity(
                BuiltInRegistries.ITEM.getKey(stack.getItem()), stack.getComponentsPatch());
    }

    public boolean matches(ItemStack stack) {
        return !stack.isEmpty() && of(stack).equals(this);
    }

    public String stableKey() {
        return itemId + "#" + components.hashCode();
    }
}

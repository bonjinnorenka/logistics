package com.logistics.pipe.screen;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;

/** Client key bindings owned by the requester screen. Registration is loader-specific. */
public final class RequesterKeybinds {
    public static final KeyMapping SELECT_JEI_ITEM = new KeyMapping(
            "key.logistics.requester.select_jei_item", InputConstants.KEY_G, "key.categories.logistics");

    private RequesterKeybinds() {}
}

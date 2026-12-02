package com.logistics.pipe.screen;

import net.minecraft.client.gui.GuiGraphics;

/**
 * The flat panel both gateway screens are drawn on.
 *
 * <p>Drawn rather than textured: these screens are text and rows, so a slab with a one-pixel border
 * reads better than a slot grid, and it keeps the two ends looking like the same tool. Colours are
 * the ones vanilla uses for dark GUI surfaces so the panel does not clash with the item icons.
 */
final class GatewayScreenStyle {

    static final int BODY = 0xF01A1A1A;
    static final int BORDER = 0xFF4A4A4A;
    static final int HEADER = 0xFFB0B0B0;
    static final int TEXT = 0xFFD8D8D8;
    static final int MUTED = 0xFF8A8A8A;
    static final int ACCENT = 0xFFFFD060;
    static final int WARN = 0xFFFF7060;
    static final int ROW_ALT = 0x30FFFFFF;

    private GatewayScreenStyle() {}

    static void panel(GuiGraphics graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, BODY);
        graphics.fill(x, y, x + width, y + 1, BORDER);
        graphics.fill(x, y + height - 1, x + width, y + height, BORDER);
        graphics.fill(x, y, x + 1, y + height, BORDER);
        graphics.fill(x + width - 1, y, x + width, y + height, BORDER);
    }

    static void separator(GuiGraphics graphics, int x, int y, int width) {
        graphics.fill(x, y, x + width, y + 1, BORDER);
    }
}

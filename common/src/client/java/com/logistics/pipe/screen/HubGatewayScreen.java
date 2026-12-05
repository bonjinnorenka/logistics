package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.ui.HubGatewayScreenHandler;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import java.util.List;

/**
 * The hub's screen: pair state, connection, buffers and the orders the branches placed.
 *
 * <p>Read-only apart from the pair id. The hub is where orders are decided, so a control that could
 * place one here would be a second way to ask, with its own validation to keep in step.
 */
public class HubGatewayScreen extends AbstractContainerScreen<HubGatewayScreenHandler> {

    private static final int WIDTH = 222;
    private static final int HEIGHT = 176;

    private EditBox pairField;
    private Button applyButton;
    private Button clearButton;

    public HubGatewayScreen(HubGatewayScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title);
        this.imageWidth = WIDTH;
        this.imageHeight = HEIGHT;
    }

    @Override
    protected void init() {
        super.init();

        pairField = new EditBox(font, leftPos + 44, topPos + 20, 108, 14,
                Component.translatable("gui.logistics.gateway.pair_id"));
        pairField.setMaxLength(64);
        pairField.setHint(Component.translatable("gui.logistics.gateway.pair_id.hint"));
        pairField.setValue(getMenu().view().header().pairId());
        addRenderableWidget(pairField);

        applyButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.apply"),
                        button -> GatewayActionSender.send(getMenu(),
                                pos -> GatewayActionPacket.setPair(pos, pairField.getValue())))
                .bounds(leftPos + 156, topPos + 19, 34, 16)
                .build());

        clearButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.clear"),
                        button -> GatewayActionSender.send(getMenu(),
                                pos -> GatewayActionPacket.setPair(pos, "")))
                .bounds(leftPos + 192, topPos + 19, 24, 16)
                .build());
        updateButtons();
    }

    /** Called by the loader receiver when a snapshot arrives for this menu. */
    public void applySync(SyncGatewayScreenPacket packet) {
        if (!getMenu().applySync(packet)) return;
        // Only refill the field when the player is not editing it, or typing would be wiped every
        // second by the gateway's own echo of the value.
        if (pairField != null && !pairField.isFocused()) {
            pairField.setValue(packet.header().pairId());
        }
        updateButtons();
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        GatewayScreenStyle.panel(graphics, leftPos, topPos, imageWidth, imageHeight);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        SyncGatewayScreenPacket view = getMenu().view();
        SyncGatewayScreenPacket.Header header = view.header();

        graphics.drawString(font, title, 6, 6, GatewayScreenStyle.HEADER, false);
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.pair_id"),
                6, 23, GatewayScreenStyle.TEXT, false);

        drawMessage(graphics, view.status());

        int y = 42;
        graphics.drawString(font, line("gui.logistics.gateway.partner", partnerText(header)),
                6, y, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable(header.linked()
                        ? "gui.logistics.gateway.state.linked"
                        : "gui.logistics.gateway.state.unlinked"),
                6, y + 11, header.linked() ? GatewayScreenStyle.ACCENT : GatewayScreenStyle.WARN, false);
        graphics.drawString(font, line("gui.logistics.gateway.buffer", header.buffer()),
                116, y + 11, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable(header.network()),
                6, y + 23, GatewayScreenStyle.MUTED, false);

        GatewayScreenStyle.separator(graphics, 6, y + 34, imageWidth - 12);
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.orders"),
                6, y + 39, GatewayScreenStyle.HEADER, false);
        drawRows(graphics, view.sections().orders(), y + 51);
    }

    private String partnerText(SyncGatewayScreenPacket.Header header) {
        return header.partner().isEmpty()
                ? Component.translatable("gui.logistics.gateway.partner.none").getString()
                : header.partner();
    }

    private void drawRows(GuiGraphics graphics, List<SyncGatewayScreenPacket.Row> rows, int startY) {
        if (rows.isEmpty()) {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.orders.empty"),
                    8, startY, GatewayScreenStyle.MUTED, false);
            return;
        }

        int maxRows = (HEIGHT - startY - 22) / 12;
        for (int i = 0; i < Math.min(rows.size(), maxRows); i++) {
            SyncGatewayScreenPacket.Row row = rows.get(i);
            int y = startY + i * 12;
            graphics.renderItem(row.item(), 6, y - 2);
            graphics.drawString(font, row.item().getHoverName(), 26, y, GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, row.secondary() + "/" + row.primary(), 130, y,
                    GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable(row.label()), 176, y,
                    GatewayScreenStyle.MUTED, false);
        }

        if (rows.size() > maxRows) {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.orders.more",
                            rows.size() - maxRows),
                    8, startY + maxRows * 12, GatewayScreenStyle.MUTED, false);
        }
    }

    private void updateButtons() {
        boolean ready = getMenu().hasSyncedPosition();
        if (applyButton != null) applyButton.active = ready;
        if (clearButton != null) clearButton.active = ready;
    }

    private void drawMessage(GuiGraphics graphics, SyncGatewayScreenPacket.Status status) {
        Component message = getMenu().hasSyncedPosition()
                ? GatewayMessages.resolve(status)
                : Component.translatable("gui.logistics.gateway.status.syncing");
        if (message.getString().isEmpty()) return;
        graphics.drawString(font, message, 6, HEIGHT - 14, GatewayScreenStyle.ACCENT, false);
    }

    private Component line(String key, String value) {
        return Component.translatable(key, value == null ? "" : value);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode != InputConstants.KEY_ESCAPE && pairField != null && pairField.isFocused()) {
            pairField.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}

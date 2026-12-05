package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import java.util.List;

/**
 * Edge gateway configuration and diagnostics.
 *
 * <p>Remote Gateway v2 deliberately has no order picker or restock editor here. Branch logistics are
 * performed by ordinary Requester, Supplier, Provider, Sink and Extractor pipes; this screen only
 * pairs the gateway, explains the link state, and exposes the recovery control for cargo left in the
 * gateway's public receive slots.
 */
public class EdgeGatewayScreen extends AbstractContainerScreen<EdgeGatewayScreenHandler> {
    private static final int WIDTH = 236;
    private static final int HEIGHT = 224;

    private EditBox pairField;
    private Button applyButton;
    private Button clearButton;
    private Button collectButton;

    public EdgeGatewayScreen(EdgeGatewayScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title);
        this.imageWidth = WIDTH;
        this.imageHeight = HEIGHT;
    }

    private SyncGatewayScreenPacket view() {
        return getMenu().view();
    }

    @Override
    protected void init() {
        super.init();

        pairField = new EditBox(font, leftPos + 6, topPos + 22, 142, 14,
                Component.translatable("gui.logistics.gateway.pair_id"));
        pairField.setMaxLength(64);
        pairField.setHint(Component.translatable("gui.logistics.gateway.pair_id.hint"));
        pairField.setValue(view().header().pairId());
        addRenderableWidget(pairField);

        applyButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.apply"),
                        b -> GatewayActionSender.send(getMenu(),
                                pos -> GatewayActionPacket.setPair(pos, pairField.getValue())))
                .bounds(leftPos + 152, topPos + 21, 36, 16).build());
        clearButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.clear"),
                        b -> GatewayActionSender.send(getMenu(),
                                pos -> GatewayActionPacket.setPair(pos, "")))
                .bounds(leftPos + 192, topPos + 21, 38, 16).build());

        // Recovery, not normal operation: forwarding goods are never shown here, but items stranded
        // in the public received slots by an abnormal path can be collected by the operator.
        collectButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.collect"),
                        b -> GatewayActionSender.send(getMenu(), GatewayActionPacket::collect))
                .bounds(leftPos + 6, topPos + HEIGHT - 34, WIDTH - 12, 16).build());
        updateButtons();
    }

    /** Called by the loader receiver when a snapshot arrives for this menu. */
    public void applySync(SyncGatewayScreenPacket packet) {
        if (!getMenu().applySync(packet)) return;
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
        SyncGatewayScreenPacket.Header header = view().header();
        graphics.drawString(font, title, 6, 7, GatewayScreenStyle.HEADER, false);
        graphics.drawString(font, line("gui.logistics.gateway.partner", partnerText(header)),
                6, 43, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable(header.linked()
                        ? "gui.logistics.gateway.state.linked"
                        : "gui.logistics.gateway.state.unlinked"),
                6, 54, header.linked() ? GatewayScreenStyle.ACCENT : GatewayScreenStyle.WARN, false);
        graphics.drawString(font, line("gui.logistics.gateway.buffer", header.buffer()),
                106, 54, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable(header.network()),
                6, 66, GatewayScreenStyle.MUTED, false);

        GatewayScreenStyle.separator(graphics, 6, 76, WIDTH - 12);
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.orders"),
                6, 82, GatewayScreenStyle.HEADER, false);
        drawRows(graphics, view().sections().orders(), 94, 4, true);

        graphics.drawString(font, Component.translatable("gui.logistics.gateway.stock.title"),
                6, 146, GatewayScreenStyle.HEADER, false);
        drawRows(graphics, view().sections().stock(), 158, 3, false);

        Component message = getMenu().hasSyncedPosition()
                ? GatewayMessages.resolve(view().status())
                : Component.translatable("gui.logistics.gateway.status.syncing");
        if (!message.getString().isEmpty()) {
            graphics.drawString(font, message, 6, HEIGHT - 13, GatewayScreenStyle.ACCENT, false);
        }
    }

    private String partnerText(SyncGatewayScreenPacket.Header header) {
        return header.partner().isEmpty()
                ? Component.translatable("gui.logistics.gateway.partner.none").getString()
                : header.partner();
    }

    private void drawRows(GuiGraphics graphics, List<SyncGatewayScreenPacket.Row> rows, int startY,
            int maxRows, boolean progress) {
        if (rows.isEmpty()) {
            graphics.drawString(font, Component.translatable(progress
                            ? "gui.logistics.gateway.orders.empty" : "gui.logistics.gateway.stock.none"),
                    8, startY, GatewayScreenStyle.MUTED, false);
            return;
        }
        for (int i = 0; i < Math.min(rows.size(), maxRows); i++) {
            SyncGatewayScreenPacket.Row row = rows.get(i);
            int y = startY + i * 12;
            graphics.renderItem(row.item(), 6, y - 2);
            graphics.drawString(font, row.item().getHoverName(), 26, y, GatewayScreenStyle.TEXT, false);
            String amount = progress && row.secondary() >= 0
                    ? row.secondary() + "/" + row.primary()
                    : Long.toString(row.primary());
            graphics.drawString(font, amount, 166, y, GatewayScreenStyle.MUTED, false);
            if (row.craftable()) {
                graphics.drawString(font, Component.translatable("gui.logistics.gateway.craftable"),
                        202, y, GatewayScreenStyle.ACCENT, false);
            } else if (!row.label().isEmpty()) {
                graphics.drawString(font, Component.translatable(row.label()),
                        202, y, GatewayScreenStyle.MUTED, false);
            }
        }
    }

    private void updateButtons() {
        boolean ready = getMenu().hasSyncedPosition();
        if (applyButton != null) applyButton.active = ready;
        if (clearButton != null) clearButton.active = ready;
        if (collectButton != null) collectButton.active = ready;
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

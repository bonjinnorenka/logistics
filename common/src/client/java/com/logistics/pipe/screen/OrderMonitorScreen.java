package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.ui.OrderMonitorScreenHandler;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/** Read-only Crafting-Monitor-style view for ordinary, supplier, crafting and remote orders. */
public class OrderMonitorScreen extends AbstractContainerScreen<OrderMonitorScreenHandler> {
    private static final int WIDTH = 248;
    private static final int HEIGHT = 202;
    private static final int ROWS_PER_PAGE = 8;

    private int page;
    private int selected = -1;
    private Button previous;
    private Button next;

    public OrderMonitorScreen(OrderMonitorScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title);
        imageWidth = WIDTH;
        imageHeight = HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        previous = addRenderableWidget(Button.builder(Component.literal("‹"), b -> changePage(-1))
                .bounds(leftPos + 176, topPos + 113, 20, 16).build());
        next = addRenderableWidget(Button.builder(Component.literal("›"), b -> changePage(1))
                .bounds(leftPos + 220, topPos + 113, 20, 16).build());
    }

    /** Loader packet hook: accept only snapshots addressed to this open menu. */
    public void applySync(SyncOrderMonitorPacket packet) {
        if (!getMenu().applySync(packet)) return;
        if (selected >= packet.rows().size()) selected = -1;
        int pages = Math.max(1, (packet.rows().size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        page = Math.min(page, pages - 1);
    }

    private void changePage(int delta) {
        int count = getMenu().view().rows().size();
        int pages = Math.max(1, (count + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        page = Math.floorMod(page + delta, pages);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        GatewayScreenStyle.panel(graphics, leftPos, topPos, imageWidth, imageHeight);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        List<SyncOrderMonitorPacket.Row> rows = getMenu().view().rows();
        graphics.drawString(font, title, 6, 6, GatewayScreenStyle.HEADER, false);
        graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.pos",
                getMenu().pos().toShortString()), 92, 6, GatewayScreenStyle.MUTED, false);
        graphics.drawString(font, Component.translatable(getMenu().view().powered()
                ? "gui.logistics.order_monitor.powered"
                : "gui.logistics.order_monitor.unpowered"), 190, 6,
                getMenu().view().powered() ? GatewayScreenStyle.MUTED : GatewayScreenStyle.WARN, false);

        if (!getMenu().hasSyncedPosition()) {
            graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.syncing"),
                    8, 34, GatewayScreenStyle.MUTED, false);
            return;
        }
        if (rows.isEmpty()) {
            graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.empty"),
                    8, 34, GatewayScreenStyle.MUTED, false);
        }

        int first = page * ROWS_PER_PAGE;
        int end = Math.min(rows.size(), first + ROWS_PER_PAGE);
        for (int i = first; i < end; i++) {
            SyncOrderMonitorPacket.Row row = rows.get(i);
            int rel = i - first;
            int y = 20 + rel * 11;
            if (i == selected) graphics.fill(4, y - 2, 239, y + 9, 0x553A688C);
            graphics.renderItem(row.item(), 6, y - 2);
            graphics.drawString(font, row.item().getHoverName(), 25, y, GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, row.delivered() + "/" + row.ordered() + " (-" + (Math.max(0, row.ordered() - row.delivered() - row.failed() - row.interrupted())) + ")",
                    105, y, GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable(stateKey(row)), 151, y,
                    GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable(row.remote()
                    ? "gui.logistics.order_monitor.remote"
                    : "gui.logistics.order_monitor.local"), 210, y, GatewayScreenStyle.MUTED, false);
        }

        int pages = Math.max(1, (rows.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        graphics.drawString(font, (page + 1) + "/" + pages, 200, 117, GatewayScreenStyle.MUTED, false);
        GatewayScreenStyle.separator(graphics, 5, 124, imageWidth - 10);
        drawDetail(graphics, rows);
    }

    private void drawDetail(GuiGraphics graphics, List<SyncOrderMonitorPacket.Row> rows) {
        graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.detail"),
                6, 130, GatewayScreenStyle.HEADER, false);
        if (selected < 0 || selected >= rows.size()) {
            graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.select"),
                    6, 142, GatewayScreenStyle.MUTED, false);
            return;
        }
        SyncOrderMonitorPacket.Row row = rows.get(selected);
        int y = 142;
        graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.id",
                row.orderId().substring(0, Math.min(8, row.orderId().length()))), 6, y, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.amounts",
                Math.max(0, row.ordered() - row.delivered() - row.failed() - row.interrupted()), row.queued(), row.reserved(), row.inTransit()),
                6, y + 11, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.source",
                row.source().equals(net.minecraft.core.BlockPos.ZERO) ? "-" : row.source().toShortString()),
                6, y + 22, GatewayScreenStyle.TEXT, false);
        graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.destination",
                row.requester().toShortString()), 6, y + 33, GatewayScreenStyle.TEXT, false);
        if (row.remote()) {
            graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.remote_progress",
                    row.remoteArrived(), row.remoteOutstanding()), 6, y + 44, GatewayScreenStyle.TEXT, false);
        }
        if (!row.missing().isEmpty()) {
            StringBuilder missing = new StringBuilder();
            for (ItemStack stack : row.missing()) {
                if (missing.length() > 0) missing.append(", ");
                missing.append(stack.getHoverName().getString());
            }
            graphics.drawString(font, Component.translatable("gui.logistics.order_monitor.missing", missing.toString()),
                    6, y + 55, GatewayScreenStyle.WARN, false);
        }
    }

    private String stateKey(SyncOrderMonitorPacket.Row row) {
        if ("unknown".equals(row.state())) return "gui.logistics.order_monitor.state.unknown";
        if (!row.missing().isEmpty()) return "gui.logistics.order_monitor.state.missing_ingredients";
        if (row.queued() > 0 && row.inTransit() > 0) return "gui.logistics.order_monitor.state.processing";
        if (row.inTransit() > 0) return "gui.logistics.order_monitor.state.in_transit";
        if (row.queued() > 0 || row.remoteOutstanding() > 0) return "gui.logistics.order_monitor.state.waiting";
        if (row.remoteArrived() > 0) return "gui.logistics.order_monitor.state.remote_buffer";
        return "gui.logistics.order_monitor.state.unknown";
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int relX = (int) mouseX - leftPos;
        int relY = (int) mouseY - topPos;
        if (relX >= 4 && relX < 240) {
            int index = (relY - 20) / 11;
            int rowY = 20 + index * 11;
            if (index >= 0 && index < ROWS_PER_PAGE && relY >= rowY && relY < rowY + 11) {
                int actual = page * ROWS_PER_PAGE + index;
                if (actual < getMenu().view().rows().size()) {
                    selected = actual;
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }
}

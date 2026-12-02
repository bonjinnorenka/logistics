package com.logistics.pipe.screen;

import com.logistics.core.lib.platform.ClientNetworking;
import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.screen.widget.NetworkItemButton;
import com.logistics.pipe.screen.widget.PageButton;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The branch's screen: three tabs over one compact panel.
 *
 * <h2>Layout</h2>
 * The order tab is the requester's proven arrangement — search, an 8×3 grid of item slots, paging and
 * a quantity field — because that is already how a player picks an item anywhere else in this mod.
 * The restock tab reuses the same grid's selection rather than adding a second picker, and the
 * collect tab is a plain list.
 *
 * <p>Switching tabs is a client-side decision: it changes nothing the server needs to know, so no
 * packet is sent for it.
 */
public class EdgeGatewayScreen extends AbstractContainerScreen<EdgeGatewayScreenHandler> {

    private static final int WIDTH = 236;
    private static final int HEIGHT = 232;
    private static final int GRID_COLUMNS = 8;
    private static final int GRID_ROWS = 3;
    private static final int SLOT = 25;
    private static final int VISIBLE_RESTOCK_ROWS = 9;

    private enum Tab {
        ORDER, RESTOCK, COLLECT
    }

    private Tab tab = Tab.ORDER;

    private EditBox searchBox;
    private EditBox amountField;
    private EditBox pairField;
    private Button orderButton;
    private Button addRestockButton;
    private Button toggleButton;
    private Button collectButton;
    private PageButton prevPage;
    private PageButton nextPage;

    private final List<NetworkItemButton> itemButtons = new ArrayList<>();
    private final List<Button> restockRowButtons = new ArrayList<>();
    private @Nullable NetworkItemButton selected;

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

        int tabY = topPos + 6;
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.tab.order"),
                        b -> switchTab(Tab.ORDER))
                .bounds(leftPos + 6, tabY, 70, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.tab.restock"),
                        b -> switchTab(Tab.RESTOCK))
                .bounds(leftPos + 80, tabY, 70, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.tab.collect"),
                        b -> switchTab(Tab.COLLECT))
                .bounds(leftPos + 154, tabY, 76, 16).build());

        pairField = new EditBox(font, leftPos + 34, topPos + 27, 118, 12,
                Component.translatable("gui.logistics.gateway.pair_id"));
        pairField.setMaxLength(64);
        pairField.setHint(Component.translatable("gui.logistics.gateway.pair_id.hint"));
        pairField.setValue(view().header().pairId());
        addRenderableWidget(pairField);

        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.apply"),
                        b -> ClientNetworking.send(
                                GatewayActionPacket.setPair(getMenu().pos(), pairField.getValue())))
                .bounds(leftPos + 156, topPos + 26, 34, 14).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.clear"),
                        b -> ClientNetworking.send(GatewayActionPacket.setPair(getMenu().pos(), "")))
                .bounds(leftPos + 194, topPos + 26, 22, 14).build());

        searchBox = new EditBox(font, leftPos + 6, topPos + 56, WIDTH - 12, 12,
                Component.translatable("gui.logistics.gateway.search"));
        searchBox.setMaxLength(50);
        searchBox.setHint(Component.translatable("gui.logistics.gateway.search"));
        searchBox.setResponder(query -> refreshItems());
        addRenderableWidget(searchBox);

        for (int row = 0; row < GRID_ROWS; row++) {
            for (int column = 0; column < GRID_COLUMNS; column++) {
                NetworkItemButton button = new NetworkItemButton(
                        leftPos + 6 + column * SLOT, topPos + 72 + row * SLOT, this::onItemClicked);
                itemButtons.add(button);
                addRenderableWidget(button);
            }
        }

        prevPage = new PageButton(leftPos + 96, topPos + 150, false, () -> {
            getMenu().view();
            page(-1);
        });
        addRenderableWidget(prevPage);
        nextPage = new PageButton(leftPos + 118, topPos + 150, true, () -> page(1));
        addRenderableWidget(nextPage);

        amountField = new EditBox(font, leftPos + 130, topPos + 166, 42, 14,
                Component.translatable("gui.logistics.gateway.amount"));
        amountField.setValue("1");
        amountField.setMaxLength(4);
        amountField.setFilter(text -> text.isEmpty() || text.matches("\\d{1,4}"));
        addRenderableWidget(amountField);

        addRenderableWidget(Button.builder(Component.literal("-"),
                        b -> adjustAmount(-1))
                .bounds(leftPos + 114, topPos + 166, 14, 14).build());
        addRenderableWidget(Button.builder(Component.literal("+"),
                        b -> adjustAmount(1))
                .bounds(leftPos + 174, topPos + 166, 14, 14).build());
        addRenderableWidget(Button.builder(Component.literal("+64"),
                        b -> adjustAmount(64))
                .bounds(leftPos + 190, topPos + 166, 26, 14).build());

        orderButton = Button.builder(Component.translatable("gui.logistics.gateway.order"),
                        b -> placeOrder())
                .bounds(leftPos + 6, topPos + 188, 108, 16).build();
        addRenderableWidget(orderButton);

        addRestockButton = Button.builder(Component.translatable("gui.logistics.gateway.restock.add"),
                        b -> addRestock())
                .bounds(leftPos + 118, topPos + 188, 112, 16).build();
        addRenderableWidget(addRestockButton);

        toggleButton = Button.builder(Component.empty(), b -> ClientNetworking.send(
                        GatewayActionPacket.toggleRestock(getMenu().pos())))
                .bounds(leftPos + 6, topPos + 56, WIDTH - 12, 16).build();
        addRenderableWidget(toggleButton);

        collectButton = Button.builder(Component.translatable("gui.logistics.gateway.collect"),
                        b -> ClientNetworking.send(GatewayActionPacket.collect(getMenu().pos())))
                .bounds(leftPos + 6, topPos + 56, WIDTH - 12, 16).build();
        addRenderableWidget(collectButton);

        buildRestockRowButtons();
        applyTabVisibility();
        refreshItems();
    }

    /**
     * The per-row controls of the restock tab.
     *
     * <p>One small button column per row, created once: nine rows of four buttons is a fixed set, and
     * rebuilding widgets on every snapshot would reset focus and hover for no gain. Their target row
     * is looked up from the current snapshot at click time, so a removed rule cannot be edited through
     * a stale button.
     */
    private void buildRestockRowButtons() {
        for (int row = 0; row < VISIBLE_RESTOCK_ROWS; row++) {
            final int index = row;
            int y = topPos + 76 + row * 16;
            restockRowButtons.add(addRenderableWidget(Button.builder(Component.literal("-"),
                            b -> changeTarget(index, -1))
                    .bounds(leftPos + 148, y, 12, 14).build()));
            restockRowButtons.add(addRenderableWidget(Button.builder(Component.literal("+"),
                            b -> changeTarget(index, 1))
                    .bounds(leftPos + 162, y, 12, 14).build()));
            restockRowButtons.add(addRenderableWidget(Button.builder(Component.literal("x"),
                            b -> removeRestock(index))
                    .bounds(leftPos + 196, y, 14, 14).build()));
            restockRowButtons.add(addRenderableWidget(Button.builder(Component.literal("!"),
                            b -> resolveRestock(index))
                    .bounds(leftPos + 212, y, 14, 14).build()));
        }
    }

    private void switchTab(Tab next) {
        tab = next;
        applyTabVisibility();
        refreshItems();
    }

    /** Show only the widgets the current tab uses; hidden widgets still receive clicks. */
    private void applyTabVisibility() {
        boolean order = tab == Tab.ORDER;
        boolean restock = tab == Tab.RESTOCK;

        searchBox.visible = order;
        for (NetworkItemButton button : itemButtons) button.visible = order;
        prevPage.visible = order;
        nextPage.visible = order;
        amountField.visible = order;
        orderButton.visible = order;
        addRestockButton.visible = order;

        toggleButton.visible = restock;
        for (Button button : restockRowButtons) button.visible = restock;

        collectButton.visible = tab == Tab.COLLECT;

        toggleButton.setMessage(Component.translatable(view().status().restockEnabled()
                ? "gui.logistics.gateway.restock.enabled"
                : "gui.logistics.gateway.restock.disabled"));
    }

    private void adjustAmount(int delta) {
        int current;
        try {
            current = Integer.parseInt(amountField.getValue());
        } catch (NumberFormatException e) {
            current = 1;
        }
        int next = Math.max(1, Math.min(com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity.MAX_MANUAL_ORDER,
                current + delta));
        amountField.setValue(String.valueOf(next));
    }

    private void placeOrder() {
        ItemStack item = selectedItem();
        if (item.isEmpty()) return;
        ClientNetworking.send(GatewayActionPacket.order(getMenu().pos(), item.copyWithCount(1), amount()));
    }

    private void addRestock() {
        ItemStack item = selectedItem();
        if (item.isEmpty()) return;
        ClientNetworking.send(GatewayActionPacket.setRestock(getMenu().pos(), item.copyWithCount(1), amount()));
    }

    private long amount() {
        try {
            return Math.max(1, Long.parseLong(amountField.getValue()));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private ItemStack selectedItem() {
        return selected == null ? ItemStack.EMPTY : selected.getItem();
    }

    private void onItemClicked(NetworkItemButton button) {
        if (selected != null) selected.setSelected(false);
        selected = button;
        button.setSelected(true);
        updateButtons();
    }

    private void changeTarget(int row, int delta) {
        SyncGatewayScreenPacket.Row entry = restockRow(row);
        if (entry == null) return;
        long target = Math.max(1, entry.primary() + delta);
        ClientNetworking.send(GatewayActionPacket.setRestock(
                getMenu().pos(), entry.item().copyWithCount(1), target));
    }

    private void removeRestock(int row) {
        SyncGatewayScreenPacket.Row entry = restockRow(row);
        if (entry == null) return;
        ClientNetworking.send(GatewayActionPacket.removeRestock(
                getMenu().pos(), entry.item().copyWithCount(1)));
    }

    private void resolveRestock(int row) {
        SyncGatewayScreenPacket.Row entry = restockRow(row);
        if (entry == null) return;
        ClientNetworking.send(GatewayActionPacket.resolveOrder(
                getMenu().pos(), entry.item().copyWithCount(1)));
    }

    @Nullable
    private SyncGatewayScreenPacket.Row restockRow(int index) {
        List<SyncGatewayScreenPacket.Row> rows = view().sections().restock();
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    private int page;

    private void page(int delta) {
        int pages = totalPages();
        page = Math.max(0, Math.min(pages - 1, page + delta));
        refreshItems();
    }

    private int totalPages() {
        int size = filteredStock().size();
        int perPage = GRID_COLUMNS * GRID_ROWS;
        return Math.max(1, (size + perPage - 1) / perPage);
    }

    /** The hub's stock, filtered by the search box, with the item's own name as the key. */
    private List<SyncGatewayScreenPacket.Row> filteredStock() {
        String query = searchBox == null ? "" : searchBox.getValue().toLowerCase(Locale.ROOT).trim();
        List<SyncGatewayScreenPacket.Row> all = view().sections().stock();
        if (query.isEmpty()) return all;

        String[] keywords = query.split("\\s+");
        List<SyncGatewayScreenPacket.Row> out = new ArrayList<>();
        for (SyncGatewayScreenPacket.Row row : all) {
            String name = row.item().getHoverName().getString().toLowerCase(Locale.ROOT);
            boolean matches = true;
            for (String keyword : keywords) {
                if (!name.contains(keyword)) {
                    matches = false;
                    break;
                }
            }
            if (matches) out.add(row);
        }
        return out;
    }

    private void refreshItems() {
        if (searchBox == null) return;

        List<SyncGatewayScreenPacket.Row> rows = filteredStock();
        int perPage = GRID_COLUMNS * GRID_ROWS;
        int start = page * perPage;

        for (int i = 0; i < itemButtons.size(); i++) {
            NetworkItemButton button = itemButtons.get(i);
            int index = start + i;
            if (index >= rows.size()) {
                button.setItem(ItemStack.EMPTY, 0);
                button.setSelected(false);
                continue;
            }
            SyncGatewayScreenPacket.Row row = rows.get(index);
            button.setItem(row.item(), row.primary());
            boolean isSelected = selected != null
                    && ItemStack.isSameItemSameComponents(selected.getItem(), row.item());
            button.setSelected(isSelected);
            if (isSelected) selected = button;
        }

        prevPage.active = page > 0;
        nextPage.active = page < totalPages() - 1;
        updateButtons();
    }

    private void updateButtons() {
        boolean hasSelection = !selectedItem().isEmpty();
        orderButton.active = hasSelection;
        addRestockButton.active = hasSelection;
    }

    public void applySync(SyncGatewayScreenPacket packet) {
        if (!getMenu().applySync(packet)) return;
        if (pairField != null && !pairField.isFocused()) {
            pairField.setValue(packet.header().pairId());
        }
        if (toggleButton != null) {
            applyTabVisibility();
        }
        refreshItems();
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        GatewayScreenStyle.panel(graphics, leftPos, topPos, imageWidth, imageHeight);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        SyncGatewayScreenPacket view = view();
        SyncGatewayScreenPacket.Header header = view.header();

        graphics.drawString(font, title, 6, 6 - 12, GatewayScreenStyle.HEADER, false);
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.pair_id"),
                6, 29, GatewayScreenStyle.TEXT, false);

        String partner = header.partner().isEmpty()
                ? Component.translatable("gui.logistics.gateway.partner.none").getString()
                : header.partner();
        graphics.drawString(font, Component.translatable(header.linked()
                        ? "gui.logistics.gateway.state.linked"
                        : "gui.logistics.gateway.state.unlinked"),
                6, 45, header.linked() ? GatewayScreenStyle.ACCENT : GatewayScreenStyle.WARN, false);
        graphics.drawString(font, partner, 48, 45, GatewayScreenStyle.MUTED, false);

        graphics.drawString(font, GatewayMessages.resolve(view.status()),
                6, HEIGHT - 36, GatewayScreenStyle.ACCENT, false);

        switch (tab) {
            case ORDER -> renderOrderTab(graphics, view);
            case RESTOCK -> renderRestockTab(graphics, view);
            case COLLECT -> renderCollectTab(graphics, view);
        }
    }

    private void renderOrderTab(GuiGraphics graphics, SyncGatewayScreenPacket view) {
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.amount.label"),
                6, 170, GatewayScreenStyle.MUTED, false);
        graphics.drawString(font, pageText(), 148, 152, GatewayScreenStyle.MUTED, false);

        List<SyncGatewayScreenPacket.Row> orders = view.sections().orders();
        int visible = Math.min(orders.size(), 3);
        for (int i = 0; i < visible; i++) {
            SyncGatewayScreenPacket.Row row = orders.get(i);
            int y = HEIGHT - 52 + i * 0;
            graphics.renderItem(row.item(), 6, y);
            graphics.drawString(font, row.secondary() + "/" + row.primary(), 26, y + 4,
                    GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable(row.label()), 90, y + 4,
                    GatewayScreenStyle.MUTED, false);
        }
    }

    private String pageText() {
        return (page + 1) + "/" + totalPages();
    }

    private void renderRestockTab(GuiGraphics graphics, SyncGatewayScreenPacket view) {
        List<SyncGatewayScreenPacket.Row> rows = view.sections().restock();
        if (rows.isEmpty()) {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.restock.empty"),
                    6, 80, GatewayScreenStyle.MUTED, false);
            return;
        }

        int visible = Math.min(rows.size(), VISIBLE_RESTOCK_ROWS);
        for (int i = 0; i < visible; i++) {
            SyncGatewayScreenPacket.Row row = rows.get(i);
            int y = 78 + i * 16;
            if (i % 2 == 1) graphics.fill(6, y - 2, WIDTH - 6, y + 14, GatewayScreenStyle.ROW_ALT);

            graphics.renderItem(row.item(), 8, y);
            graphics.drawString(font, trim(row.item().getHoverName().getString(), 66),
                    28, y + 4, GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, String.valueOf(row.primary()), 128, y + 4,
                    GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, String.valueOf(row.secondary()), 180, y + 4,
                    GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable(row.label()), 100, y + 4,
                    GatewayScreenStyle.MUTED, false);
        }

        graphics.drawString(font, Component.translatable("gui.logistics.gateway.restock.hint"),
                6, HEIGHT - 26, GatewayScreenStyle.MUTED, false);
    }

    private void renderCollectTab(GuiGraphics graphics, SyncGatewayScreenPacket view) {
        List<SyncGatewayScreenPacket.Row> rows = view.sections().received();
        if (rows.isEmpty()) {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.collect.empty"),
                    6, 80, GatewayScreenStyle.MUTED, false);
            return;
        }

        for (int i = 0; i < Math.min(rows.size(), 9); i++) {
            SyncGatewayScreenPacket.Row row = rows.get(i);
            int y = 78 + i * 16;
            graphics.renderItem(row.item(), 8, y);
            graphics.drawString(font, trim(row.item().getHoverName().getString(), 120),
                    28, y + 4, GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, "x" + row.primary(), 160, y + 4,
                    GatewayScreenStyle.ACCENT, false);
        }

        graphics.drawString(font, Component.translatable("gui.logistics.gateway.collect.hint"),
                6, HEIGHT - 26, GatewayScreenStyle.MUTED, false);
    }

    private String trim(String text, int width) {
        return font.width(text) <= width ? text : font.plainSubstrByWidth(text, width - 6) + "…";
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode != InputConstants.KEY_ESCAPE) {
            if (searchBox != null && searchBox.isFocused()) {
                searchBox.keyPressed(keyCode, scanCode, modifiers);
                return true;
            }
            if (amountField != null && amountField.isFocused()) {
                amountField.keyPressed(keyCode, scanCode, modifiers);
                return true;
            }
            if (pairField != null && pairField.isFocused()) {
                pairField.keyPressed(keyCode, scanCode, modifiers);
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        if (tab == Tab.ORDER) {
            for (NetworkItemButton button : itemButtons) {
                if (button.visible && button.isHoveredOrFocused() && !button.getItem().isEmpty()) {
                    List<Component> tooltip = new ArrayList<>();
                    tooltip.add(button.getItem().getHoverName());
                    tooltip.add(Component.translatable("gui.logistics.gateway.stock", button.getAvailableAmount()));
                    graphics.renderTooltip(font, tooltip, java.util.Optional.empty(), mouseX, mouseY);
                    break;
                }
            }
        }
    }
}

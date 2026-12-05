package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.GatewayActionPacket;
import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import com.logistics.pipe.screen.widget.NetworkItemButton;
import com.logistics.pipe.screen.widget.PageButton;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity;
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
 * The order tab is the requester's arrangement — search, a grid of item slots, paging and a quantity
 * field — because that is how a player already picks an item elsewhere in this mod. The restock tab
 * reuses that tab's selection instead of adding a second picker, and the collect tab is a list.
 *
 * <p>Restock rules are drawn as rows rather than as widgets per row: nine rows of six buttons would
 * leave no width for the numbers a player needs to read. One rule is selected by clicking its row,
 * and the strip at the bottom acts on that selection.
 */
public class EdgeGatewayScreen extends AbstractContainerScreen<EdgeGatewayScreenHandler> {

    private static final int WIDTH = 236;
    private static final int HEIGHT = 264;
    private static final int GRID_COLUMNS = 8;
    private static final int GRID_ROWS = 3;
    private static final int SLOT = 25;
    private static final int MAX_RESTOCK_ROWS = 9;
    private static final int ROW_HEIGHT = 16;
    private static final int RESTOCK_ROWS_TOP = 100;

    private enum Tab {
        ORDER, RESTOCK, COLLECT
    }

    private Tab tab = Tab.ORDER;
    private int page;
    private int selectedRule = -1;

    private EditBox searchBox;
    private EditBox amountField;
    private EditBox pairField;
    private Button pairApplyButton;
    private Button pairClearButton;
    private Button orderButton;
    private Button addRestockButton;
    private Button toggleButton;
    private Button collectButton;
    @Nullable
    private Button targetDown;
    @Nullable
    private Button targetUp;
    @Nullable
    private Button targetDownMany;
    @Nullable
    private Button targetUpMany;
    @Nullable
    private Button removeRule;
    @Nullable
    private Button resolveRule;
    private PageButton prevPage;
    private PageButton nextPage;

    private final List<NetworkItemButton> itemButtons = new ArrayList<>();
    @Nullable
    private NetworkItemButton selected;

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

        int tabY = topPos + 18;
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.tab.order"),
                        b -> switchTab(Tab.ORDER))
                .bounds(leftPos + 6, tabY, 70, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.tab.restock"),
                        b -> switchTab(Tab.RESTOCK))
                .bounds(leftPos + 80, tabY, 70, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.gateway.tab.collect"),
                        b -> switchTab(Tab.COLLECT))
                .bounds(leftPos + 154, tabY, 76, 16).build());

        pairField = new EditBox(font, leftPos + 6, topPos + 36, 142, 12,
                Component.translatable("gui.logistics.gateway.pair_id"));
        pairField.setMaxLength(64);
        pairField.setHint(Component.translatable("gui.logistics.gateway.pair_id.hint"));
        pairField.setValue(view().header().pairId());
        addRenderableWidget(pairField);

        pairApplyButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.apply"),
                        b -> GatewayActionSender.send(getMenu(),
                                pos -> GatewayActionPacket.setPair(pos, pairField.getValue())))
                .bounds(leftPos + 152, topPos + 35, 36, 14).build());
        pairClearButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.logistics.gateway.clear"),
                        b -> GatewayActionSender.send(getMenu(),
                                pos -> GatewayActionPacket.setPair(pos, "")))
                .bounds(leftPos + 192, topPos + 35, 38, 14).build());

        searchBox = new EditBox(font, leftPos + 6, topPos + 76, WIDTH - 12, 12,
                Component.translatable("gui.logistics.gateway.search"));
        searchBox.setMaxLength(50);
        searchBox.setHint(Component.translatable("gui.logistics.gateway.search"));
        searchBox.setResponder(query -> refreshItems());
        addRenderableWidget(searchBox);

        for (int row = 0; row < GRID_ROWS; row++) {
            for (int column = 0; column < GRID_COLUMNS; column++) {
                NetworkItemButton button = new NetworkItemButton(
                        leftPos + 6 + column * SLOT, topPos + 92 + row * SLOT, this::onItemClicked);
                itemButtons.add(button);
                addRenderableWidget(button);
            }
        }

        prevPage = new PageButton(leftPos + 96, topPos + 170, false, () -> page(-1));
        addRenderableWidget(prevPage);
        nextPage = new PageButton(leftPos + 118, topPos + 170, true, () -> page(1));
        addRenderableWidget(nextPage);

        amountField = new EditBox(font, leftPos + 130, topPos + 190, 42, 14,
                Component.translatable("gui.logistics.gateway.amount"));
        amountField.setValue("1");
        amountField.setMaxLength(4);
        amountField.setFilter(text -> text.isEmpty() || text.matches("\\d{1,4}"));
        addRenderableWidget(amountField);

        addRenderableWidget(Button.builder(Component.literal("-"), b -> adjustAmount(-1))
                .bounds(leftPos + 114, topPos + 190, 14, 14).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> adjustAmount(1))
                .bounds(leftPos + 174, topPos + 190, 14, 14).build());
        addRenderableWidget(Button.builder(Component.literal("+64"), b -> adjustAmount(64))
                .bounds(leftPos + 190, topPos + 190, 26, 14).build());

        orderButton = Button.builder(Component.translatable("gui.logistics.gateway.order"), b -> placeOrder())
                .bounds(leftPos + 6, topPos + 210, 108, 16).build();
        addRenderableWidget(orderButton);

        addRestockButton = Button.builder(
                        Component.translatable("gui.logistics.gateway.restock.add"), b -> addRestock())
                .bounds(leftPos + 118, topPos + 210, 112, 16).build();
        addRenderableWidget(addRestockButton);

        toggleButton = Button.builder(Component.empty(),
                        b -> GatewayActionSender.send(getMenu(), GatewayActionPacket::toggleRestock))
                .bounds(leftPos + 6, topPos + 76, WIDTH - 12, 16).build();
        addRenderableWidget(toggleButton);

        collectButton = Button.builder(Component.translatable("gui.logistics.gateway.collect"),
                        b -> GatewayActionSender.send(getMenu(), GatewayActionPacket::collect))
                .bounds(leftPos + 6, topPos + 76, WIDTH - 12, 16).build();
        addRenderableWidget(collectButton);

        buildRuleControls();
        applyTabVisibility();
        refreshItems();
    }

    /** The strip that acts on the selected restock rule. */
    private void buildRuleControls() {
        int y = topPos + HEIGHT - 20;
        targetDown = addRenderableWidget(Button.builder(Component.literal("-1"), b -> changeTarget(-1))
                .bounds(leftPos + 6, y, 24, 16).build());
        targetUp = addRenderableWidget(Button.builder(Component.literal("+1"), b -> changeTarget(1))
                .bounds(leftPos + 32, y, 24, 16).build());
        targetDownMany = addRenderableWidget(Button.builder(Component.literal("-64"), b -> changeTarget(-64))
                .bounds(leftPos + 58, y, 30, 16).build());
        targetUpMany = addRenderableWidget(Button.builder(Component.literal("+64"), b -> changeTarget(64))
                .bounds(leftPos + 90, y, 30, 16).build());
        removeRule = addRenderableWidget(Button.builder(Component.literal("x"), b -> removeRestock())
                .bounds(leftPos + 168, y, 20, 16).build());
        resolveRule = addRenderableWidget(Button.builder(Component.literal("!"), b -> resolveRestock())
                .bounds(leftPos + 190, y, 20, 16).build());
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
        toggleButton.setMessage(Component.translatable(view().status().restockEnabled()
                ? "gui.logistics.gateway.restock.enabled"
                : "gui.logistics.gateway.restock.disabled"));
        boolean hasRule = restock && selectedRule >= 0 && restockRow(selectedRule) != null;
        boolean ready = getMenu().hasSyncedPosition();
        for (Button button : new Button[]{targetDown, targetUp, targetDownMany, targetUpMany, removeRule,
                resolveRule}) {
            if (button != null) {
                button.visible = hasRule;
                button.active = ready;
            }
        }

        pairApplyButton.active = ready;
        pairClearButton.active = ready;
        toggleButton.active = ready;
        collectButton.active = ready;
        collectButton.visible = tab == Tab.COLLECT;
    }

    private void adjustAmount(int delta) {
        int current;
        try {
            current = Integer.parseInt(amountField.getValue());
        } catch (NumberFormatException e) {
            current = 1;
        }
        int next = Math.max(1, Math.min(EdgeGatewayBlockEntity.MAX_MANUAL_ORDER, current + delta));
        amountField.setValue(String.valueOf(next));
    }

    private void placeOrder() {
        ItemStack item = selectedItem();
        if (item.isEmpty()) return;
        GatewayActionSender.send(getMenu(),
                pos -> GatewayActionPacket.order(pos, item.copyWithCount(1), amount()));
    }

    private void addRestock() {
        ItemStack item = selectedItem();
        if (item.isEmpty()) return;
        GatewayActionSender.send(getMenu(),
                pos -> GatewayActionPacket.setRestock(pos, item.copyWithCount(1), amount()));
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

    private void changeTarget(long delta) {
        SyncGatewayScreenPacket.Row entry = restockRow(selectedRule);
        if (entry == null) return;
        long target = Math.max(1, entry.primary() + delta);
        GatewayActionSender.send(getMenu(),
                pos -> GatewayActionPacket.setRestock(pos, entry.item().copyWithCount(1), target));
    }

    private void removeRestock() {
        SyncGatewayScreenPacket.Row entry = restockRow(selectedRule);
        if (entry == null) return;
        GatewayActionSender.send(getMenu(),
                pos -> GatewayActionPacket.removeRestock(pos, entry.item().copyWithCount(1)));
        selectedRule = -1;
    }

    private void resolveRestock() {
        SyncGatewayScreenPacket.Row entry = restockRow(selectedRule);
        if (entry == null) return;
        GatewayActionSender.send(getMenu(),
                pos -> GatewayActionPacket.resolveOrder(pos, entry.item().copyWithCount(1)));
    }

    @Nullable
    private SyncGatewayScreenPacket.Row restockRow(int index) {
        List<SyncGatewayScreenPacket.Row> rows = view().sections().restock();
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    private void page(int delta) {
        page = Math.max(0, Math.min(totalPages() - 1, page + delta));
        refreshItems();
    }

    private int totalPages() {
        int size = filteredStock().size();
        int perPage = GRID_COLUMNS * GRID_ROWS;
        return Math.max(1, (size + perPage - 1) / perPage);
    }

    /** The hub's stock, filtered by the search box, matching every space-separated word. */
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
            boolean isSelected =
                    selected != null && ItemStack.isSameItemSameComponents(selected.getItem(), row.item());
            button.setSelected(isSelected);
            if (isSelected) selected = button;
        }

        prevPage.active = page > 0;
        nextPage.active = page < totalPages() - 1;
        updateButtons();
    }

    private void updateButtons() {
        boolean hasSelection = !selectedItem().isEmpty();
        boolean ready = getMenu().hasSyncedPosition();
        orderButton.active = ready && hasSelection;
        addRestockButton.active = ready && hasSelection;
    }

    public void applySync(SyncGatewayScreenPacket packet) {
        if (!getMenu().applySync(packet)) return;
        if (pairField != null && !pairField.isFocused()) {
            pairField.setValue(packet.header().pairId());
        }
        if (toggleButton != null) applyTabVisibility();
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

        graphics.drawString(font, title, 6, 6, GatewayScreenStyle.HEADER, false);
        String partner = header.partner().isEmpty()
                ? Component.translatable("gui.logistics.gateway.partner.none").getString()
                : header.partner();
        graphics.drawString(font, Component.translatable(header.linked()
                        ? "gui.logistics.gateway.state.linked"
                        : "gui.logistics.gateway.state.unlinked"),
                6, 52, header.linked() ? GatewayScreenStyle.ACCENT : GatewayScreenStyle.WARN, false);
        graphics.drawString(font, trim(partner, WIDTH - 70), 64, 52, GatewayScreenStyle.MUTED, false);

        Component message = getMenu().hasSyncedPosition()
                ? GatewayMessages.resolve(view.status())
                : Component.translatable("gui.logistics.gateway.status.syncing");
        graphics.drawString(font, message, 6, 64, GatewayScreenStyle.ACCENT, false);

        switch (tab) {
            case ORDER -> renderOrderTab(graphics, view);
            case RESTOCK -> renderRestockTab(graphics, view);
            case COLLECT -> renderCollectTab(graphics, view);
        }
    }

    private void renderOrderTab(GuiGraphics graphics, SyncGatewayScreenPacket view) {
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.amount.label"),
                6, 193, GatewayScreenStyle.MUTED, false);
        graphics.drawString(font, pageText(), 148, 174, GatewayScreenStyle.MUTED, false);

        int orders = view.sections().orders().size();
        Component summary = orders == 0
                ? Component.translatable("gui.logistics.gateway.orders.empty")
                : Component.translatable("gui.logistics.gateway.orders.pending", orders);
        graphics.drawString(font, summary, 6, 230, GatewayScreenStyle.MUTED, false);

        if (orders > 0) {
            SyncGatewayScreenPacket.Row first = view.sections().orders().get(0);
            graphics.renderItem(first.item(), 6, topPos + 242);
            graphics.drawString(font, first.item().getHoverName(), 26, 246, GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, "x" + first.primary(), 150, 246, GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable(first.label()), 180, 246,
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
                    6, 104, GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.restock.hint"),
                    6, 116, GatewayScreenStyle.MUTED, false);
            return;
        }

        // Column headers, so the three numbers per row do not need a legend.
        graphics.drawString(font, Component.translatable("gui.logistics.gateway.restock.header"),
                100, 88, GatewayScreenStyle.MUTED, false);

        int visible = Math.min(rows.size(), MAX_RESTOCK_ROWS);
        for (int i = 0; i < visible; i++) {
            SyncGatewayScreenPacket.Row row = rows.get(i);
            int y = RESTOCK_ROWS_TOP + i * ROW_HEIGHT;
            if (i == selectedRule) {
                graphics.fill(6, topPos + y - 1, WIDTH - 6, topPos + y + ROW_HEIGHT - 2,
                        GatewayScreenStyle.ROW_ALT);
            } else if (i % 2 == 1) {
                graphics.fill(6, topPos + y - 1, WIDTH - 6, topPos + y + ROW_HEIGHT - 2,
                        GatewayScreenStyle.ROW_ALT & 0x30FFFFFF);
            }

            graphics.renderItem(row.item(), 8, topPos + y);
            graphics.drawString(font, trim(row.item().getHoverName().getString(), 66), 28, topPos + y + 4,
                    GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, String.valueOf(row.primary()), 100, topPos + y + 4,
                    GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, String.valueOf(row.secondary()), 132, topPos + y + 4,
                    GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, row.tertiary() > 0 ? "+" + row.tertiary() : "-", 158,
                    topPos + y + 4, GatewayScreenStyle.MUTED, false);
            graphics.drawString(font, trim(Component.translatable(row.label()).getString(), 56), 176,
                    topPos + y + 4, GatewayScreenStyle.MUTED, false);
        }

        if (rows.size() > visible) {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.orders.more",
                    rows.size() - visible), 6, HEIGHT - 34, GatewayScreenStyle.MUTED, false);
        }

        if (selectedRule >= 0 && restockRow(selectedRule) != null) {
            graphics.drawString(font, trim(restockRow(selectedRule).item().getHoverName().getString(), 74),
                    124, HEIGHT - 15, GatewayScreenStyle.TEXT, false);
        } else {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.restock.hint"),
                    6, HEIGHT - 15, GatewayScreenStyle.MUTED, false);
        }
    }

    private void renderCollectTab(GuiGraphics graphics, SyncGatewayScreenPacket view) {
        List<SyncGatewayScreenPacket.Row> rows = view.sections().received();
        if (rows.isEmpty()) {
            graphics.drawString(font, Component.translatable("gui.logistics.gateway.collect.empty"),
                    6, 104, GatewayScreenStyle.MUTED, false);
            return;
        }

        for (int i = 0; i < Math.min(rows.size(), 8); i++) {
            SyncGatewayScreenPacket.Row row = rows.get(i);
            int y = 100 + i * 16;
            graphics.renderItem(row.item(), 8, topPos + y);
            graphics.drawString(font, trim(row.item().getHoverName().getString(), 118), 28, topPos + y + 4,
                    GatewayScreenStyle.TEXT, false);
            graphics.drawString(font, "x" + row.primary(), 160, topPos + y + 4,
                    GatewayScreenStyle.ACCENT, false);
        }

        graphics.drawString(font, Component.translatable("gui.logistics.gateway.collect.hint"),
                6, HEIGHT - 32, GatewayScreenStyle.MUTED, false);
    }

    private String trim(String text, int width) {
        return font.width(text) <= width ? text : font.plainSubstrByWidth(text, width - 6) + "…";
    }

    /** Rows are drawn, not widgets, so the click is resolved against their arithmetic. */
    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (tab == Tab.RESTOCK && button == 0) {
            int relativeY = (int) mouseY - (topPos + RESTOCK_ROWS_TOP);
            int relativeX = (int) mouseX - leftPos;
            if (relativeY >= 0 && relativeX >= 6 && relativeX <= WIDTH - 6) {
                int index = relativeY / ROW_HEIGHT;
                if (index < MAX_RESTOCK_ROWS && index < view().sections().restock().size()) {
                    selectedRule = selectedRule == index ? -1 : index;
                    applyTabVisibility();
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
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

        if (tab != Tab.ORDER) return;
        for (NetworkItemButton button : itemButtons) {
            if (!button.visible || !button.isHoveredOrFocused() || button.getItem().isEmpty()) continue;
            List<Component> tooltip = new ArrayList<>();
            tooltip.add(button.getItem().getHoverName());
            tooltip.add(Component.translatable("gui.logistics.gateway.stock", button.getAvailableAmount()));
            graphics.renderTooltip(font, tooltip, java.util.Optional.empty(), mouseX, mouseY);
            return;
        }
    }
}

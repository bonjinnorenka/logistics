package com.logistics.pipe.screen;

import com.logistics.core.lib.platform.ClientNetworking;
import com.logistics.pipe.network.packet.CraftPreviewResultPacket;
import com.logistics.pipe.network.packet.RefreshRequesterInventoryPacket;
import com.logistics.pipe.network.packet.RequestBatchOrderPacket;
import com.logistics.pipe.network.packet.RequestCraftPreviewPacket;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.network.packet.SyncOrderMonitorPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.pipe.requester.RequesterAmounts;
import com.logistics.pipe.requester.RequesterInventorySyncState;
import com.logistics.pipe.requester.RequesterItemBrowser;
import com.logistics.pipe.requester.RequesterItemEntry;
import com.logistics.pipe.requester.RequesterItemIdentity;
import com.logistics.pipe.ui.RequesterScreenHandler;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Resolution-independent requester screen with virtualized item rendering and integrated order tools. */
public class RequesterScreen extends AbstractContainerScreen<RequesterScreenHandler> {
    private enum Mode { BROWSE, CART, ORDERS, PREVIEW, PRESETS, HISTORY }

    private static final int CELL = 20;
    private final Random random = new Random();
    private EditBox searchBox;
    private EditBox amountBox;
    private EditBox presetNameBox;
    private Button requestButton;
    private Mode mode = Mode.BROWSE;
    private RequesterItemBrowser.Filter filter = RequesterItemBrowser.Filter.ALL;
    private RequesterItemBrowser.SortMode sort = RequesterItemBrowser.SortMode.NAME;
    private boolean ascending = true;
    private final List<RequesterItemEntry> visible = new ArrayList<>();
    private RequesterItemIdentity selected;
    private ItemStack selectedStack = ItemStack.EMPTY;
    private int scrollRow;
    private int rowScroll;
    private boolean syncing = true;
    private String status = "";
    private long lastResultTime;
    private List<RequesterClientData.CartLine> cart = new ArrayList<>();
    private SyncOrderMonitorPacket orders;
    private CraftPreviewResultPacket preview;
    private final long sessionSeed = System.nanoTime();
    private int listX, listY, cols, rows;
    private boolean stackMode;
    private String lastPersistedSearch;
    private String browserSignature;
    private boolean orderInFlight;
    private boolean batchInFlight;

    public RequesterScreen(RequesterScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title);
    }

    @Override
    protected void init() {
        imageWidth = Math.min(width - 12, 440);
        imageHeight = Math.min(height - 12, 320);
        super.init();
        rebuildLayout();
    }

    private void rebuildLayout() {
        String previousSearch = searchBox == null
                ? (RequesterClientData.get().searchPersistenceEnabled() ? RequesterClientData.get().persistedSearch() : "")
                : searchBox.getValue();
        String previousAmount = amountBox == null ? "1" : amountBox.getValue();
        String previousPresetName = presetNameBox == null ? "" : presetNameBox.getValue();
        clearWidgets();
        int x = leftPos, y = topPos;
        searchBox = new EditBox(font, x + 52, y + 7, Math.max(70, imageWidth - 146), 16,
                Component.translatable("gui.logistics.requester.search"));
        searchBox.setMaxLength(80);
        searchBox.setValue(previousSearch);
        addRenderableWidget(searchBox);
        addRenderableWidget(Button.builder(Component.literal("×"), b -> { searchBox.setValue(""); setFocused(searchBox); })
                .bounds(x + imageWidth - 90, y + 6, 14, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.filter." + filter.name().toLowerCase(Locale.ROOT)),
                        b -> cycleFilter()).bounds(x + imageWidth - 74, y + 6, 68, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.sort." + sort.name().toLowerCase(Locale.ROOT)),
                        b -> cycleSort()).bounds(x + imageWidth - 90, y + 24, 56, 16).build());
        addRenderableWidget(Button.builder(Component.literal(ascending ? "↑" : "↓"), b -> { ascending = !ascending; init(minecraft, width, height); })
                .bounds(x + imageWidth - 32, y + 24, 26, 16).build());
        int tabWidth = Math.max(42, (imageWidth - 12) / Mode.values().length);
        int tx = x + 6;
        for (Mode m : Mode.values()) {
            String key = "gui.logistics.requester.mode." + m.name().toLowerCase(Locale.ROOT);
            addRenderableWidget(Button.builder(Component.translatable(key), b -> setMode(m))
                    .bounds(tx, y + 42, tabWidth - 2, 16).build());
            tx += tabWidth;
        }

        listX = x + 8;
        listY = y + 64;
        cols = Math.max(2, (imageWidth - 24) / CELL);
        rows = Math.max(1, (imageHeight - 164) / CELL);

        // Bottom controls are laid out in three compact rows. Coordinates are relative and use
        // small labels on purpose: at GUI scale 3 / narrow windows every control must remain inside
        // the panel rather than overlapping the request action.
        int qy = y + imageHeight - 76;
        amountBox = new EditBox(font, x + 76, qy, 38, 16,
                Component.translatable("gui.logistics.requester.amount"));
        amountBox.setMaxLength(3);
        amountBox.setFilter(value -> value.chars().allMatch(Character::isDigit));
        amountBox.setValue(previousAmount);
        addRenderableWidget(amountBox);
        addStepButton(x + 4, qy, "-64", -64);
        addStepButton(x + 28, qy, "-10", -10);
        addStepButton(x + 52, qy, "-1", -1);
        addStepButton(x + 118, qy, "+1", 1);
        addStepButton(x + 142, qy, "+10", 10);
        addStepButton(x + 166, qy, "+64", 64);
        addRenderableWidget(Button.builder(Component.literal(stackMode ? "st" : "it"),
                b -> { stackMode = !stackMode; init(minecraft, width, height); })
                .bounds(x + 194, qy, 22, 16).build());

        int ay = y + imageHeight - 56;
        addRenderableWidget(Button.builder(Component.literal("1st"), b -> quick(1)).bounds(x + 4, ay, 24, 16).build());
        addRenderableWidget(Button.builder(Component.literal("64"), b -> quick(64)).bounds(x + 30, ay, 24, 16).build());
        addRenderableWidget(Button.builder(Component.literal("256"), b -> quick(256)).bounds(x + 56, ay, 28, 16).build());
        addRenderableWidget(Button.builder(Component.literal("max"), b -> quick(576)).bounds(x + 86, ay, 28, 16).build());
        requestButton = addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.request"),
                b -> requestSelected()).bounds(x + 118, ay, 54, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.refresh"),
                b -> refresh()).bounds(x + 176, ay, 48, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.preview"),
                b -> previewSelected()).bounds(x + 228, ay, 54, 16).build());
        if (imageWidth >= 300) {
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.cart"),
                    b -> addCart()).bounds(x + imageWidth - 70, ay, 30, 16).build());
            addRenderableWidget(Button.builder(Component.literal("★"),
                    b -> favorite()).bounds(x + imageWidth - 36, ay, 30, 16).build());
        }

        int py = y + imageHeight - 36;
        presetNameBox = new EditBox(font, x + 4, py, 70, 16,
                Component.translatable("gui.logistics.requester.save_preset"));
        presetNameBox.setMaxLength(24);
        presetNameBox.setValue(previousPresetName);
        addRenderableWidget(presetNameBox);
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.submit_cart"),
                b -> submitCart()).bounds(x + 78, py, 58, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.save"),
                b -> savePreset()).bounds(x + 140, py, 48, 16).build());
        if (imageWidth < 300) {
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.cart"),
                    b -> addCart()).bounds(x + 192, py, 30, 16).build());
            addRenderableWidget(Button.builder(Component.literal("★"),
                    b -> favorite()).bounds(x + 226, py, 30, 16).build());
        }
        addRenderableWidget(Button.builder(Component.literal(RequesterClientData.get().searchPersistenceEnabled() ? "P" : "p"),
                b -> { RequesterClientData.get().setSearchPersistenceEnabled(!RequesterClientData.get().searchPersistenceEnabled()); init(minecraft,width,height); })
                .bounds(x + imageWidth - 22, py, 16, 16).build());
        refreshVisible(false);
    }

    private void addStepButton(int x, int y, String label, int delta) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> adjust(delta)).bounds(x, y, 26, 16).build());
    }

    private void setMode(Mode mode) {
        this.mode = mode;
        rowScroll = 0;
    }

    private void cycleFilter() {
        filter = RequesterItemBrowser.Filter.values()[(filter.ordinal() + 1) % RequesterItemBrowser.Filter.values().length];
        init(minecraft, width, height);
    }

    private void cycleSort() {
        sort = RequesterItemBrowser.SortMode.values()[(sort.ordinal() + 1) % RequesterItemBrowser.SortMode.values().length];
        init(minecraft, width, height);
    }

    private void adjust(int delta) {
        int amount = RequesterAmounts.parse(amountBox.getValue(), 1);
        if (stackMode && selectedStack.getMaxStackSize() > 1) delta *= selectedStack.getMaxStackSize();
        amountBox.setValue(String.valueOf(RequesterAmounts.clamp(amount + delta)));
    }

    private void quick(int amount) {
        amountBox.setValue(String.valueOf(Math.min(576, amount)));
    }

    private int amount() {
        return RequesterAmounts.parse(amountBox.getValue(), 1);
    }

    private void refreshVisible(boolean resetScroll) {
        RequesterClientData data = RequesterClientData.get();
        String query = searchBox == null ? "" : searchBox.getValue();
        String signature = query + '\u0001' + filter + '\u0001' + sort + '\u0001' + ascending
                + '\u0001' + getMenu().syncState().revision() + '\u0001' + data.mutationVersion();
        if (!resetScroll && signature.equals(browserSignature)) return;
        browserSignature = signature;
        visible.clear();
        visible.addAll(RequesterItemBrowser.apply(getMenu().syncState().entries(), query,
                filter, sort, ascending, data.favoriteAmounts().keySet(), data.recents(), data.frequencies()));
        if (resetScroll) scrollRow = 0;
        int maxScroll = Math.max(0, (visible.size() + cols - 1) / cols - rows);
        scrollRow = Mth.clamp(scrollRow, 0, maxScroll);
        if (selected != null && visible.stream().noneMatch(e -> e.identity().equals(selected))) {
            if (getMenu().syncState().get(selected) == null) {
                selected = null;
                selectedStack = ItemStack.EMPTY;
            }
        }
        updateRequestButton();
    }

    private void updateRequestButton() {
        if (requestButton != null) requestButton.active = selected != null && mode == Mode.BROWSE && !orderInFlight;
    }

    private void requestSelected() {
        if (selected == null || orderInFlight) return;
        orderInFlight = true;
        long nonce = sessionSeed + random.nextLong();
        ClientNetworking.send(new RequestItemPacket(getMenu().getPipePos(), selectedStack, amount(), getMenu().containerId, nonce));
    }

    private void previewSelected() {
        if (selected == null) return;
        ClientNetworking.send(new RequestCraftPreviewPacket(
                getMenu().containerId, getMenu().getPipePos(), selectedStack, amount(), random.nextLong()));
        setMode(Mode.PREVIEW);
    }

    private void refresh() {
        syncing = true;
        ClientNetworking.send(new RefreshRequesterInventoryPacket(getMenu().containerId, getMenu().getPipePos()));
    }

    private void favorite() {
        if (selected != null) RequesterClientData.get().toggleFavorite(selectedStack, selected, amount());
    }

    private void addCart() {
        if (selected == null) return;
        cart.add(new RequesterClientData.CartLine(selectedStack.copy(), amount()));
        cart = new ArrayList<>(RequesterClientData.aggregate(cart));
    }

    private void submitCart() {
        if (cart.isEmpty() || batchInFlight) return;
        batchInFlight = true;
        List<RequestBatchOrderPacket.Line> lines = new ArrayList<>();
        for (RequesterClientData.CartLine line : cart) lines.add(new RequestBatchOrderPacket.Line(line.item(), line.amount()));
        ClientNetworking.send(new RequestBatchOrderPacket(getMenu().containerId, getMenu().getPipePos(), random.nextLong(), lines));
    }

    private void savePreset() {
        if (cart.isEmpty()) return;
        String name = presetNameBox == null ? "" : presetNameBox.getValue().trim();
        if (name.isEmpty()) name = "Preset " + (RequesterClientData.get().presets().size() + 1);
        RequesterClientData.get().addPreset(name, cart);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (searchBox != null && searchBox.isMouseOver(mouseX, mouseY)) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        if (amountBox != null && amountBox.isMouseOver(mouseX, mouseY)) {
            int step = hasShiftDown() ? 64 : hasControlDown() ? 10 : 1;
            adjust((int) Math.signum(verticalAmount) * step);
            return true;
        }
        if (mode == Mode.BROWSE) {
            scrollRow = Mth.clamp(scrollRow - (int) verticalAmount, 0,
                    Math.max(0, (visible.size() + cols - 1) / cols - rows));
        } else {
            rowScroll = Math.max(0, rowScroll - (int) verticalAmount);
        }
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (mode == Mode.BROWSE && mouseX >= listX && mouseX < listX + cols * CELL
                && mouseY >= listY && mouseY < listY + rows * CELL) {
            int col = (int) (mouseX - listX) / CELL;
            int row = (int) (mouseY - listY) / CELL;
            int index = (scrollRow + row) * cols + col;
            if (index >= 0 && index < visible.size()) {
                selected = visible.get(index).identity();
                selectedStack = visible.get(index).item().copy();
                amountBox.setValue(String.valueOf(RequesterClientData.get().defaultAmount(selected)));
                updateRequestButton();
                return true;
            }
        }
        if (mode != Mode.BROWSE) {
            int row = (int) ((mouseY - listY) / 12) + rowScroll;
            if (mouseX >= listX && mouseX < leftPos + imageWidth - 8 && mouseY >= listY && mouseY < listY + rows * CELL) {
                return handleRowClick(row, button);
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean handleRowClick(int row, int button) {
        if (mode == Mode.CART && row >= 0 && row < cart.size()) {
            if (button == 1) cart.remove(row);
            else {
                RequesterClientData.CartLine line = cart.get(row);
                int delta = hasShiftDown() ? 10 : 1;
                cart.set(row, new RequesterClientData.CartLine(line.item(), RequesterAmounts.clamp(line.amount() + delta)));
            }
            return true;
        }
        if (mode == Mode.HISTORY) {
            List<RequesterClientData.HistoryLine> history = RequesterClientData.get().history();
            if (row >= 0 && row < history.size()) {
                if (button == 1) RequesterClientData.get().removeHistory(row);
                else if (!history.get(row).item().isEmpty()) {
                    cart.add(new RequesterClientData.CartLine(history.get(row).item(), history.get(row).amount()));
                    setMode(Mode.CART);
                }
                return true;
            }
        }
        if (mode == Mode.PRESETS) {
            List<RequesterClientData.Preset> presets = RequesterClientData.get().presets();
            if (row >= 0 && row < presets.size()) {
                if (button == 1) RequesterClientData.get().deletePreset(row);
                else {
                    cart.clear();
                    cart.addAll(presets.get(row).lines());
                    setMode(Mode.CART);
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (hasControlDown() && keyCode == 70) { // Ctrl+F
            setFocused(searchBox);
            searchBox.setFocused(true);
            return true;
        }
        if (keyCode == 261) { // delete clears focused search
            if (searchBox != null && searchBox.isFocused()) searchBox.setValue("");
        }
        boolean editing = (searchBox != null && searchBox.isFocused()) || (amountBox != null && amountBox.isFocused())
                || (presetNameBox != null && presetNameBox.isFocused());
        if (!editing && !selectedStack.isEmpty() && (keyCode == 82 || keyCode == 85)) { // R recipes / U uses when JEI exists
            try {
                boolean shown = keyCode == 82
                        ? RequesterJeiPlugin.showRecipes(selectedStack)
                        : RequesterJeiPlugin.showUses(selectedStack);
                if (shown) return true;
            } catch (NoClassDefFoundError ignored) {
                // JEI is optional.
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        String search = searchBox == null ? "" : searchBox.getValue();
        if (!search.equals(lastPersistedSearch)) {
            lastPersistedSearch = search;
            if (RequesterClientData.get().searchPersistenceEnabled()) RequesterClientData.get().setPersistedSearch(search);
        }
        refreshVisible(false);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = leftPos, y = topPos;
        graphics.fill(x - 2, y - 2, x + imageWidth + 2, y + imageHeight + 2, 0xFF151515);
        graphics.fill(x, y, x + imageWidth, y + imageHeight, 0xFF303030);
        graphics.fill(x + 4, y + 60, x + imageWidth - 4, y + imageHeight - 110, 0xFF202020);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        if (mode == Mode.BROWSE) renderGrid(graphics, mouseX, mouseY); else renderRows(graphics, mouseX, mouseY);
        renderFooter(graphics);
        renderTooltip(graphics, mouseX, mouseY);
        renderItemTooltip(graphics, mouseX, mouseY);
    }

    private void renderGrid(GuiGraphics graphics, int mouseX, int mouseY) {
        int count = rows * cols;
        int first = scrollRow * cols;
        for (int i = 0; i < count && first + i < visible.size(); i++) {
            int col = i % cols, row = i / cols;
            int x = listX + col * CELL, y = listY + row * CELL;
            RequesterItemEntry entry = visible.get(first + i);
            boolean isSelected = entry.identity().equals(selected);
            graphics.fill(x, y, x + 18, y + 18, isSelected ? 0xFF6E8E5A : 0xFF444444);
            graphics.renderItem(entry.item(), x + 1, y + 1);
            if (entry.stock() <= 0 && entry.craftable()) {
                graphics.drawString(font, "C", x + 10, y + 1, 0x66CCFF, false);
            }
            String stock = RequesterAmounts.formatStock(entry.stock());
            graphics.drawString(font, stock, x + 19 - font.width(stock), y + 11,
                    entry.stock() > 0 ? 0xFFFFFF : 0x777777, false);
        }
        drawScrollbar(graphics, (visible.size() + cols - 1) / cols, scrollRow);
        String pos = visible.size() + " " + Component.translatable("gui.logistics.requester.types").getString();
        graphics.drawString(font, pos, leftPos + 8, listY - 10, 0xA0A0A0, false);
    }

    private void drawScrollbar(GuiGraphics graphics, int totalRows, int current) {
        int x = leftPos + imageWidth - 10, y = listY;
        int h = rows * CELL;
        graphics.fill(x, y, x + 6, y + h, 0xFF181818);
        if (totalRows > rows) {
            int thumbH = Math.max(10, h * rows / totalRows);
            int thumbY = y + (h - thumbH) * current / Math.max(1, totalRows - rows);
            graphics.fill(x + 1, thumbY, x + 5, thumbY + thumbH, 0xFF909090);
        }
    }

    private void renderRows(GuiGraphics graphics, int mouseX, int mouseY) {
        List<String> lines = switch (mode) {
            case CART -> cartLines();
            case ORDERS -> orderLines();
            case PREVIEW -> previewLines();
            case PRESETS -> presetLines();
            case HISTORY -> historyLines();
            case BROWSE -> List.of();
        };
        int maxRows = Math.max(1, rows * CELL / 12);
        for (int i = 0; i < maxRows && rowScroll + i < lines.size(); i++) {
            String line = lines.get(rowScroll + i);
            graphics.drawString(font, line, listX, listY + i * 12, 0xE0E0E0, false);
        }
        drawScrollbar(graphics, lines.size(), rowScroll);
    }

    private List<String> cartLines() {
        List<String> lines = new ArrayList<>();
        if (cart.isEmpty()) lines.add(Component.translatable("gui.logistics.requester.cart_empty").getString());
        for (RequesterClientData.CartLine line : cart) {
            lines.add(tr("gui.logistics.requester.cart_line", line.amount(), line.item().getHoverName().getString()));
        }
        return lines;
    }

    private List<String> orderLines() {
        List<String> lines = new ArrayList<>();
        if (orders == null || orders.rows().isEmpty()) {
            lines.add(Component.translatable("gui.logistics.requester.no_orders").getString());
            return lines;
        }
        for (SyncOrderMonitorPacket.Row row : orders.rows()) {
            long remaining = Math.max(0, row.ordered() - row.delivered());
            String id = row.orderId() == null ? tr("gui.logistics.requester.unknown") : row.orderId().toString().substring(0, 8);
            String state = row.state() == null || row.state().isEmpty() ? tr("gui.logistics.requester.unknown") : row.state();
            String time = row.createdAt() <= 0 ? "" : "  " + ((System.currentTimeMillis() - row.createdAt()) / 1000) + "s";
            lines.add(tr("gui.logistics.requester.order_line", id, row.item().getHoverName().getString(),
                    row.ordered(), row.delivered(), remaining, state) + time);
        }
        return lines;
    }

    private List<String> previewLines() {
        List<String> lines = new ArrayList<>();
        if (preview == null) {
            lines.add(Component.translatable("gui.logistics.requester.preview_empty").getString());
            return lines;
        }
        lines.add(tr(preview.canFulfill() ? "gui.logistics.requester.preview_possible" : "gui.logistics.requester.preview_impossible",
                preview.target().getHoverName().getString(), preview.requested()));
        lines.add(tr("gui.logistics.requester.preview_totals", preview.targetStock(), preview.craftNeeded())
                + (preview.capacityLimited() ? tr("gui.logistics.requester.preview_capacity") : "")
                + (preview.cycleDetected() ? tr("gui.logistics.requester.preview_cycle") : "")
                + (preview.truncated() ? tr("gui.logistics.requester.preview_truncated") : ""));
        for (CraftPreviewResultPacket.Line line : preview.lines()) {
            lines.add(" ".repeat(Math.min(12, line.depth() * 2)) + tr("gui.logistics.requester.preview_line",
                    line.item().getHoverName().getString(), line.required(), line.stockUsed(), line.craftAmount())
                    + (line.missing() > 0 ? tr("gui.logistics.requester.preview_missing", line.missing()) : ""));
        }
        return lines;
    }

    private List<String> presetLines() {
        List<String> lines = new ArrayList<>();
        List<RequesterClientData.Preset> presets = RequesterClientData.get().presets();
        if (presets.isEmpty()) lines.add(tr("gui.logistics.requester.no_presets"));
        for (RequesterClientData.Preset preset : presets) {
            lines.add(tr("gui.logistics.requester.preset_line", preset.name(), preset.lines().size()));
        }
        return lines;
    }

    private List<String> historyLines() {
        List<String> lines = new ArrayList<>();
        List<RequesterClientData.HistoryLine> history = RequesterClientData.get().history();
        if (history.isEmpty()) lines.add(tr("gui.logistics.requester.no_history"));
        for (RequesterClientData.HistoryLine line : history) {
            lines.add(tr("gui.logistics.requester.history_line", line.amount(), line.item().getHoverName().getString()));
        }
        return lines;
    }

    private void renderFooter(GuiGraphics graphics) {
        int y = topPos + imageHeight - 104;
        String selection = selectedStack.isEmpty() ? tr("gui.logistics.requester.no_selection") : selectedStack.getHoverName().getString();
        graphics.drawString(font, selection, leftPos + 6, y, 0xFFFFFF, false);
        RequesterItemEntry entry = selected == null ? null : getMenu().syncState().get(selected);
        if (entry != null) {
            String stock = tr("gui.logistics.requester.selected_stock", entry.stock())
                    + (entry.craftable() ? "  " + tr("gui.logistics.requester.craftable") : "");
            graphics.drawString(font, stock, leftPos + 150, y, 0xA0A0A0, false);
            String stackText = RequesterAmounts.stackText(amount(), selectedStack.getMaxStackSize());
            graphics.drawString(font, stackText, leftPos + 370, y, 0xA0A0A0, false);
        }
        if (System.currentTimeMillis() - lastResultTime < 10_000 && !status.isEmpty()) {
            graphics.drawString(font, status, leftPos + 6, y + 14, status.startsWith("ACCEPTED") ? 0x7CFC98 : 0xFF8080, false);
        } else if (syncing) {
            graphics.drawString(font, Component.translatable("gui.logistics.requester.updating"), leftPos + 6, y + 14, 0xAAAAAA, false);
        }
    }

    private static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private void renderItemTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        if (mode != Mode.BROWSE || mouseX < listX || mouseX >= listX + cols * CELL || mouseY < listY || mouseY >= listY + rows * CELL) return;
        int col = (int) (mouseX - listX) / CELL, row = (int) (mouseY - listY) / CELL;
        int index = (scrollRow + row) * cols + col;
        if (index < visible.size()) {
            RequesterItemEntry entry = visible.get(index);
            List<Component> tooltip = new ArrayList<>();
            tooltip.add(entry.item().getHoverName());
            tooltip.add(Component.translatable("gui.logistics.requester.tooltip_stock", entry.stock()));
            if (entry.craftable()) tooltip.add(Component.translatable("gui.logistics.requester.craftable"));
            graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
        }
    }

    public Rect2i jeiDropArea() {
        return new Rect2i(listX, listY, cols * CELL, rows * CELL);
    }

    public void acceptJeiItem(ItemStack stack) {
        if (stack.isEmpty()) return;
        RequesterItemIdentity id = RequesterItemIdentity.of(stack);
        if (getMenu().syncState().get(id) != null) {
            selected = id;
            selectedStack = stack.copy();
            mode = Mode.BROWSE;
            updateRequestButton();
        } else {
            searchBox.setValue(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            mode = Mode.BROWSE;
        }
    }

    public void handleInventorySync(SyncRequesterInventoryPacket packet) {
        var result = getMenu().applySync(packet);
        if (result == RequesterInventorySyncState.Result.RESYNC_NEEDED) refresh();
        else if (result == RequesterInventorySyncState.Result.APPLIED) syncing = false;
    }

    /** Backward-compatible receiver name used by loader client wiring. */
    public void applySync(SyncRequesterInventoryPacket packet) {
        handleInventorySync(packet);
    }

    public void handleOrders(SyncOrderMonitorPacket packet) {
        if (packet.containerId() == getMenu().containerId) this.orders = packet;
    }

    public void handleOrderResult(RequesterOrderResultPacket packet) {
        if (packet.containerId() != getMenu().containerId) return;
        orderInFlight = false;
        batchInFlight = false;
        StringBuilder builder = new StringBuilder();
        for (RequesterOrderResultPacket.LineResult result : packet.results()) {
            if (!builder.isEmpty()) builder.append("; ");
            builder.append(result.status()).append(' ').append(result.amount()).append('×')
                    .append(result.item().getHoverName().getString());
            if ("ACCEPTED".equals(result.status())) {
                RequesterClientData.get().recordOrder(result.item(), result.amount());
                cart.removeIf(line -> com.logistics.pipe.requester.RequesterItemIdentity.of(line.item())
                        .equals(com.logistics.pipe.requester.RequesterItemIdentity.of(result.item()))
                        && line.amount() == result.amount());
            }
        }
        status = builder.toString();
        lastResultTime = System.currentTimeMillis();
    }

    public void handlePreview(CraftPreviewResultPacket packet) {
        if (packet.containerId() == getMenu().containerId) this.preview = packet;
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, 8, 8, 0xFFFFFF, false);
    }
}

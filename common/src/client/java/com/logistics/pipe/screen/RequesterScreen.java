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
import net.minecraft.client.gui.components.Tooltip;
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
    private boolean lastResultAccepted;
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
    private long orderNonce;
    private long batchNonce;
    private long orderSentAt;
    private long batchSentAt;
    private List<RequesterClientData.CartLine> pendingBatchLines = List.of();
    private boolean batchOutcomeUnknown;
    private long previewNonce;
    private long previewRequestedAt;
    private ItemStack previewTarget = ItemStack.EMPTY;
    private int previewAmount;
    private boolean popupOpen;
    private int contentBottom;
    private int centerInfoX;
    private int centerInfoWidth;

    public RequesterScreen(RequesterScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title);
    }

    @Override
    protected void init() {
        imageWidth = Math.min(width - 12, 432);
        imageHeight = Math.min(height - 12, 346);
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

        // The Browse layout intentionally follows the old Logistics Pipes requester: title and
        // paging at the top, a large item grid, search directly beneath it, then three columns
        // of filter/content, sort/amount, and selected-item/request controls.
        listX = x + 16;
        listY = y + 38;
        cols = Math.max(2, (imageWidth - 32) / CELL);
        int bottomHeight = 112;
        rows = Math.min(8, Math.max(1, (imageHeight - 38 - 24 - bottomHeight - 12) / CELL));
        contentBottom = listY + rows * CELL;

        addRenderableWidget(Button.builder(Component.literal("<"), b -> page(-1))
                .bounds(x + imageWidth - 128, y + 7, 18, 16).build());
        addRenderableWidget(Button.builder(Component.literal(">"), b -> page(1))
                .bounds(x + imageWidth - 28, y + 7, 18, 16).build());
        if (mode != Mode.BROWSE) {
            addRenderableWidget(Button.builder(Component.literal("←"), b -> setMode(Mode.BROWSE))
                    .bounds(x + 8, y + 7, 20, 16).build());
        }

        int searchY = contentBottom + 4;
        searchBox = new EditBox(font, listX, searchY, imageWidth - 32, 18,
                Component.translatable("gui.logistics.requester.search"));
        searchBox.setMaxLength(80);
        searchBox.setValue(previousSearch);
        searchBox.setTextColor(0xFFFFFF);
        searchBox.setTextColorUneditable(0xAAAAAA);
        searchBox.setResponder(value -> refreshVisible(false));
        addRenderableWidget(searchBox);

        int bottomY = searchY + 24;
        int leftX = x + 12;
        int leftWidth = 82;
        popupOpen = popupOpen && imageWidth >= 330;
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.more"), b -> { popupOpen = !popupOpen; init(minecraft, width, height); })
                .bounds(leftX, bottomY, leftWidth, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.filter." + filter.name().toLowerCase(Locale.ROOT)),
                        b -> cycleFilter()).bounds(leftX, bottomY + 22, leftWidth, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.content"), b -> previewSelected())
                .bounds(leftX, bottomY + 44, leftWidth, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.refresh"),
                b -> refresh()).bounds(leftX, bottomY + 66, leftWidth, 16).build());

        int rightWidth = 116;
        int rightX = x + imageWidth - rightWidth - 12;
        int centerWidth = 150;
        int centerX = x + Math.max(102, (imageWidth - centerWidth) / 2);
        centerX = Math.min(centerX, rightX - centerWidth - 6);
        centerX = Math.max(x + 100, centerX);
        centerInfoX = centerX - x + 25;
        centerInfoWidth = Math.max(40, rightX - (centerX + 25) - 8);

        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.sort." + sort.name().toLowerCase(Locale.ROOT)),
                        b -> cycleSort()).bounds(centerX + 25, bottomY + 25, 66, 15).build());
        addRenderableWidget(Button.builder(Component.literal(ascending ? "↑" : "↓"), b -> { ascending = !ascending; init(minecraft, width, height); })
                .tooltip(Tooltip.create(Component.translatable("gui.logistics.requester.sort_direction_tooltip")))
                .bounds(centerX + 95, bottomY + 25, 20, 15).build());

        int amountY = bottomY + 47;
        addStepButton(centerX, amountY, "--", -64, 20);
        addStepButton(centerX + 22, amountY, "-", -1, 18);
        amountBox = new EditBox(font, centerX + 42, amountY, 42, 16,
                Component.translatable("gui.logistics.requester.amount"));
        amountBox.setMaxLength(3);
        amountBox.setFilter(value -> value.chars().allMatch(Character::isDigit));
        amountBox.setValue(previousAmount);
        addRenderableWidget(amountBox);
        addStepButton(centerX + 86, amountY, "+", 1, 18);
        addStepButton(centerX + 106, amountY, "++", 10, 20);
        addStepButton(centerX + 128, amountY, "+++", 64, 22);

        int quickY = amountY + 20;
        addRenderableWidget(Button.builder(Component.literal("1"), b -> quick(1)).bounds(centerX, quickY, 18, 16).build());
        addRenderableWidget(Button.builder(Component.literal("64"), b -> quick(64)).bounds(centerX + 20, quickY, 24, 16).build());
        addRenderableWidget(Button.builder(Component.literal("256"), b -> quick(256)).bounds(centerX + 46, quickY, 30, 16).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.amount_max"), b -> quick(576)).bounds(centerX + 78, quickY, 26, 16).build());
        addRenderableWidget(Button.builder(Component.literal(stackMode ? "st" : "it"),
                b -> { stackMode = !stackMode; init(minecraft, width, height); })
                .tooltip(Tooltip.create(Component.translatable(stackMode
                        ? "gui.logistics.requester.stack_mode_tooltip" : "gui.logistics.requester.item_mode_tooltip")))
                .bounds(centerX + 106, quickY, 28, 16).build());

        addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.presets_button"), b -> setMode(Mode.PRESETS))
                .bounds(rightX + 8, bottomY, rightWidth - 16, 16).build());
        requestButton = addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.request"),
                b -> requestSelected()).bounds(rightX, bottomY + 62, rightWidth, 22).build());

        if (popupOpen) {
            int px = leftX;
            int py = bottomY + 88;
            addRenderableWidget(Button.builder(Component.literal("+"), b -> addCart()).bounds(px, py, 20, 16).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.mode.cart"), b -> setMode(Mode.CART)).bounds(px + 22, py, 34, 16).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.mode.orders"), b -> setMode(Mode.ORDERS)).bounds(px + 58, py, 42, 16).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.mode.history"), b -> setMode(Mode.HISTORY)).bounds(px + 102, py, 44, 16).build());
            addRenderableWidget(Button.builder(Component.literal("★"), b -> favorite()).bounds(px + 148, py, 20, 16).build());
            presetNameBox = new EditBox(font, px + 170, py, 58, 16,
                    Component.translatable("gui.logistics.requester.save_preset"));
            presetNameBox.setMaxLength(24);
            presetNameBox.setValue(previousPresetName);
            addRenderableWidget(presetNameBox);
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.submit_cart"), b -> submitCart()).bounds(px + 230, py, 46, 16).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.save"), b -> savePreset()).bounds(px + 278, py, 34, 16).build());
        }
        refreshVisible(false);
    }

    private void page(int direction) {
        scrollRow = Mth.clamp(scrollRow + direction * rows, 0,
                Math.max(0, (visible.size() + cols - 1) / cols - rows));
    }

    private void addStepButton(int x, int y, String label, int delta, int width) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> adjust(delta)).bounds(x, y, width, 16).build());
    }

    private void setMode(Mode mode) {
        this.mode = mode;
        rowScroll = 0;
        if (minecraft != null) init(minecraft, width, height);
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
        orderNonce = sessionSeed + random.nextLong();
        orderSentAt = System.currentTimeMillis();
        ClientNetworking.send(new RequestItemPacket(getMenu().getPipePos(), selectedStack, amount(), getMenu().containerId, orderNonce));
    }

    private void previewSelected() {
        if (selected == null) return;
        previewNonce = sessionSeed + random.nextLong();
        previewRequestedAt = System.currentTimeMillis();
        previewTarget = selectedStack.copy();
        previewAmount = amount();
        preview = null;
        ClientNetworking.send(new RequestCraftPreviewPacket(
                getMenu().containerId, getMenu().getPipePos(), selectedStack, amount(), previewNonce));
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
        if (selected == null || batchInFlight) return;
        cart.add(new RequesterClientData.CartLine(selectedStack.copy(), amount()));
        cart = new ArrayList<>(RequesterClientData.aggregate(cart));
    }

    private void submitCart() {
        if (cart.isEmpty() || batchInFlight || batchOutcomeUnknown) return;
        if (cart.size() > RequestBatchOrderPacket.MAX_LINES) {
            status = tr("gui.logistics.requester.batch_too_large", RequestBatchOrderPacket.MAX_LINES);
            lastResultTime = System.currentTimeMillis();
            return;
        }
        batchInFlight = true;
        batchNonce = sessionSeed + random.nextLong();
        batchSentAt = System.currentTimeMillis();
        pendingBatchLines = List.copyOf(cart);
        List<RequestBatchOrderPacket.Line> lines = new ArrayList<>();
        for (RequesterClientData.CartLine line : pendingBatchLines) lines.add(new RequestBatchOrderPacket.Line(line.item(), line.amount()));
        ClientNetworking.send(new RequestBatchOrderPacket(getMenu().containerId, getMenu().getPipePos(), batchNonce, lines));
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
        refreshVisible(false);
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
        if (batchInFlight && (mode == Mode.CART || mode == Mode.HISTORY || mode == Mode.PRESETS)) return true;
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
        if (editing) {
            if (searchBox != null && searchBox.isFocused() && searchBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (amountBox != null && amountBox.isFocused() && amountBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (presetNameBox != null && presetNameBox.isFocused() && presetNameBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (minecraft != null && minecraft.options.keyInventory.matches(keyCode, scanCode)) return true;
        }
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
        long now = System.currentTimeMillis();
        if (orderInFlight && now - orderSentAt > 5_000) {
            orderInFlight = false;
            status = localizedOrderStatus("UNKNOWN_RESULT");
            lastResultTime = now;
        }
        if (batchInFlight && now - batchSentAt > 8_000) {
            batchInFlight = false;
            batchOutcomeUnknown = true;
            pendingBatchLines = List.of();
            status = localizedOrderStatus("UNKNOWN_RESULT");
            lastResultTime = now;
        }
        if (batchOutcomeUnknown && cart.isEmpty()) batchOutcomeUnknown = false;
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
        // Vanilla-like light panel with a simple bevel, matching the visual language of the
        // old Logistics Pipes requester without copying its texture assets.
        graphics.fill(x, y, x + imageWidth, y + imageHeight, 0xFFC6C6C6);
        graphics.fill(x, y, x + imageWidth, y + 2, 0xFFFFFFFF);
        graphics.fill(x, y, x + 2, y + imageHeight, 0xFFFFFFFF);
        graphics.fill(x, y + imageHeight - 2, x + imageWidth, y + imageHeight, 0xFF555555);
        graphics.fill(x + imageWidth - 2, y, x + imageWidth, y + imageHeight, 0xFF555555);
        graphics.fill(x + 3, y + 3, x + imageWidth - 3, y + imageHeight - 3, 0xFFC6C6C6);

        int listRight = listX + cols * CELL;
        int listBottom = listY + rows * CELL;
        graphics.fill(listX - 2, listY - 2, listRight + 2, listBottom + 2, 0xFF4A4A4A);
        graphics.fill(listX - 1, listY - 1, listRight + 1, listBottom + 1, 0xFF8B8B8B);
        graphics.fill(listX, listY, listRight, listBottom, 0xFF9D9D9D);

        int bottomY = contentBottom + 28;
        int slotX = x + imageWidth - 84;
        int slotY = bottomY + 20;
        graphics.fill(slotX - 2, slotY - 2, slotX + 30, slotY + 30, 0xFF4A4A4A);
        graphics.fill(slotX - 1, slotY - 1, slotX + 29, slotY + 29, 0xFF8B8B8B);
        graphics.fill(slotX, slotY, slotX + 28, slotY + 28, 0xFF9D9D9D);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        if (mode == Mode.BROWSE) renderGrid(graphics, mouseX, mouseY); else renderRows(graphics, mouseX, mouseY);
        renderFooter(graphics, mouseX, mouseY);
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
            graphics.renderItem(entry.item(), x + 1, y + 1);
            if (isSelected) {
                graphics.fill(x - 1, y - 1, x + 19, y + 1, 0xFF111111);
                graphics.fill(x - 1, y + 18, x + 19, y + 20, 0xFF111111);
                graphics.fill(x - 1, y - 1, x + 1, y + 20, 0xFF111111);
                graphics.fill(x + 18, y - 1, x + 20, y + 20, 0xFF111111);
                graphics.fill(x, y, x + 18, y + 1, 0xFFFFFFFF);
                graphics.fill(x, y + 17, x + 18, y + 18, 0xFFFFFFFF);
                graphics.fill(x, y, x + 1, y + 18, 0xFFFFFFFF);
                graphics.fill(x + 17, y, x + 18, y + 18, 0xFFFFFFFF);
            }
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 200);
            String stock = RequesterAmounts.formatStock(entry.stock());
            int stockWidth = font.width(stock);
            if (stockWidth <= 15) {
                graphics.drawString(font, stock, x + 18 - stockWidth, y + 11,
                        entry.stock() > 0 ? 0xFFFFFF : 0x777777, true);
            } else {
                float scale = 15.0f / stockWidth;
                graphics.pose().translate(x + 19, y + 18, 0);
                graphics.pose().scale(scale, scale, 1.0f);
                graphics.drawString(font, stock, -stockWidth, -8,
                        entry.stock() > 0 ? 0xFFFFFF : 0x777777, true);
            }
            graphics.pose().popPose();
        }
        drawScrollbar(graphics, (visible.size() + cols - 1) / cols, scrollRow);
        String pos = visible.size() + " " + Component.translatable("gui.logistics.requester.types").getString();
        graphics.drawString(font, pos, listX, listY - 10, 0x333333, false);
        if (System.currentTimeMillis() - lastResultTime < 10_000 && !status.isEmpty()) {
            graphics.drawString(font, status, listX + 74, listY - 10,
                    lastResultAccepted ? 0x126B22 : 0x8B1A1A, false);
        } else if (syncing) {
            graphics.drawString(font, Component.translatable("gui.logistics.requester.updating"), listX + 74, listY - 10, 0x555555, false);
        }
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
            long remaining = Math.max(0, row.ordered() - row.delivered() - row.failed() - row.interrupted());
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
            if (previewRequestedAt > 0) {
                boolean timeout = System.currentTimeMillis() - previewRequestedAt > 5_000;
                lines.add(tr(timeout ? "gui.logistics.requester.preview_timeout" : "gui.logistics.requester.preview_calculating"));
            } else {
                lines.add(Component.translatable("gui.logistics.requester.preview_empty").getString());
            }
            return lines;
        }
        lines.add(tr(preview.uncertain() ? "gui.logistics.requester.preview_unknown" : preview.canFulfill() ? "gui.logistics.requester.preview_possible" : "gui.logistics.requester.preview_impossible",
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

    private void renderFooter(GuiGraphics graphics, int mouseX, int mouseY) {
        int bottomY = contentBottom + 28;
        int slotX = leftPos + imageWidth - 84;
        int slotY = bottomY + 20;
        if (!selectedStack.isEmpty()) {
            graphics.renderItem(selectedStack, slotX + 6, slotY + 6);
            graphics.renderItemDecorations(font, selectedStack, slotX + 6, slotY + 6);
        }
        int infoX = leftPos + centerInfoX;
        int infoWidth = centerInfoWidth;
        String name = selectedStack.isEmpty() ? tr("gui.logistics.requester.no_selection") : selectedStack.getHoverName().getString();
        String clippedName = clipWithEllipsis(name, infoWidth);
        graphics.drawString(font, clippedName, infoX, bottomY + 2, 0x333333, false);
        if (!selectedStack.isEmpty()) {
            RequesterItemEntry selectedEntry = selected == null ? null : getMenu().syncState().get(selected);
            String stock = selectedEntry == null ? "-" : String.format("%,d", selectedEntry.stock());
            graphics.drawString(font, font.plainSubstrByWidth(stock, infoWidth), infoX, bottomY + 12, 0x555555, false);
            if (!clippedName.equals(name) && mouseX >= infoX && mouseX < infoX + infoWidth
                    && mouseY >= bottomY && mouseY < bottomY + 20) {
                graphics.renderTooltip(font, selectedStack.getHoverName(), mouseX, mouseY);
            }
        }

    }

    private String clipWithEllipsis(String text, int width) {
        if (font.width(text) <= width) return text;
        String ellipsis = "…";
        int textWidth = width - font.width(ellipsis);
        if (textWidth <= 0) return font.plainSubstrByWidth(text, width);
        return font.plainSubstrByWidth(text, textWidth) + ellipsis;
    }

    private static String localizedOrderStatus(String status) {
        return tr("gui.logistics.requester.order_status." + status.toLowerCase(Locale.ROOT));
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
        boolean single = orderInFlight && packet.nonce() == orderNonce;
        boolean batch = batchInFlight && packet.nonce() == batchNonce;
        if (!single && !batch) return; // delayed, replayed, or unrelated response
        if (single) orderInFlight = false;
        if (batch) {
            batchInFlight = false;
            batchOutcomeUnknown = false;
            cart = new ArrayList<>(RequesterOrderResults.removeAcceptedBatchLines(cart, pendingBatchLines, packet.results()));
            pendingBatchLines = List.of();
        }
        StringBuilder builder = new StringBuilder();
        for (RequesterOrderResultPacket.LineResult result : packet.results()) {
            if (!builder.isEmpty()) builder.append("; ");
            builder.append(localizedOrderStatus(result.status())).append(' ').append(result.amount()).append('×')
                    .append(result.item().getHoverName().getString());
            if (!result.missing().isEmpty()) {
                builder.append(" ").append(tr("gui.logistics.requester.missing")).append(" ");
                for (int i = 0; i < result.missing().size(); i++) {
                    if (i > 0) builder.append(", ");
                    var missing = result.missing().get(i);
                    builder.append(missing.amount()).append('×').append(missing.item().getHoverName().getString());
                }
            }
            if ("ACCEPTED".equals(result.status())) {
                RequesterClientData.get().recordOrder(result.item(), result.amount());
            }
        }
        status = builder.toString();
        lastResultAccepted = RequesterOrderResults.allAccepted(packet.results());
        lastResultTime = System.currentTimeMillis();
    }

    public void handlePreview(CraftPreviewResultPacket packet) {
        if (packet.containerId() != getMenu().containerId || packet.nonce() != previewNonce) return;
        if (!ItemStack.isSameItemSameComponents(packet.target(), previewTarget) || packet.requested() != previewAmount) return;
        this.preview = packet;
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        String heading = tr("gui.logistics.requester.title");
        graphics.drawString(font, heading, (imageWidth - font.width(heading)) / 2 - 30, 11, 0x333333, false);
        int totalRows = Math.max(1, (visible.size() + cols - 1) / cols);
        int totalPages = Math.max(1, (totalRows + rows - 1) / rows);
        int page = Math.min(totalPages, scrollRow / Math.max(1, rows) + 1);
        String pages = tr("gui.logistics.requester.page") + " " + page + " / " + totalPages;
        graphics.drawString(font, pages, imageWidth - 106, 11, 0x333333, false);
    }
}

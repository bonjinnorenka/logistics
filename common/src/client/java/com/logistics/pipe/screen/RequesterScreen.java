package com.logistics.pipe.screen;

import com.logistics.core.lib.platform.ClientNetworking;
import com.logistics.pipe.network.packet.CraftPreviewResultPacket;
import com.logistics.pipe.network.packet.MaxAmountResultPacket;
import com.logistics.pipe.network.packet.RefreshRequesterInventoryPacket;
import com.logistics.pipe.network.packet.RequestBatchOrderPacket;
import com.logistics.pipe.network.packet.RequestCraftPreviewPacket;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RequestMaxAmountPacket;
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
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;

/** Resolution-independent requester screen with virtualized item rendering and integrated order tools. */
public class RequesterScreen extends AbstractContainerScreen<RequesterScreenHandler> {
    private enum Mode { BROWSE, CART, ORDERS, PREVIEW, PRESETS, HISTORY, SETTINGS }

    private record BrowseState(
            RequesterItemBrowser.Filter filter,
            RequesterItemBrowser.SortMode sort,
            boolean ascending,
            RequesterItemIdentity selected,
            ItemStack selectedStack,
            boolean selectedUnavailable,
            int scrollRow,
            int rowScroll,
            boolean popupOpen,
            String amount,
            List<RequesterClientData.CartLine> cart) {}

    private record BrowseStateKey(ResourceKey<Level> dimension, BlockPos pipePos) {}

    private static final int BROWSE_STATE_LIMIT = 32;
    private static final Map<BrowseStateKey, BrowseState> BROWSE_STATES = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<BrowseStateKey, BrowseState> eldest) {
            return size() > BROWSE_STATE_LIMIT;
        }
    };

    private final Random random = new Random();
    private final List<Renderable> popupRenderables = new ArrayList<>();
    private final List<GuiEventListener> popupWidgets = new ArrayList<>();
    private EditBox searchBox;
    private EditBox amountBox;
    private EditBox presetNameBox;
    private EditBox maxWidthBox;
    private EditBox maxHeightBox;
    private Button requestButton;
    private Button submitCartButton;
    private Button maxButton;
    private Mode mode = Mode.BROWSE;
    private RequesterItemBrowser.Filter filter = RequesterItemBrowser.Filter.ALL;
    private RequesterItemBrowser.SortMode sort = RequesterItemBrowser.SortMode.NAME;
    private boolean ascending = true;
    private final List<RequesterItemEntry> visible = new ArrayList<>();
    private RequesterItemIdentity selected;
    private ItemStack selectedStack = ItemStack.EMPTY;
    private boolean selectedUnavailable;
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
    private String lastPersistedSearch;
    private String browserSignature;
    private boolean orderInFlight;
    private boolean batchInFlight;
    private long orderNonce;
    private long batchNonce;
    private long orderSentAt;
    private long batchSentAt;
    private ItemStack pendingOrderItem = ItemStack.EMPTY;
    private int pendingOrderAmount;
    private int orderRetransmits;
    private int batchRetransmits;
    private List<RequesterClientData.CartLine> pendingBatchLines = List.of();
    private boolean batchOutcomeUnknown;
    private long previewNonce;
    private long previewRequestedAt;
    private ItemStack previewTarget = ItemStack.EMPTY;
    private int previewAmount;
    private boolean popupOpen;
    private long orderCooldownUntil;
    private boolean maxInFlight;
    private long maxNonce;
    private long maxRequestedAt;
    private ItemStack maxTarget = ItemStack.EMPTY;
    private long maxInventoryRevision;
    private RequesterLayout.Metrics layout;
    private RequesterSettingsLayout.Metrics settingsLayout;
    private String initialAmount = "1";
    private boolean browseStateRestored;

    public RequesterScreen(RequesterScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title);
    }

    private void restoreBrowseState() {
        if (browseStateRestored) return;
        browseStateRestored = true;
        BrowseState state = BROWSE_STATES.get(browseStateKey());
        if (state == null) return;
        filter = state.filter();
        sort = state.sort();
        ascending = state.ascending();
        selected = state.selected();
        selectedStack = state.selectedStack().copy();
        selectedUnavailable = state.selectedUnavailable();
        scrollRow = state.scrollRow();
        rowScroll = state.rowScroll();
        boolean popupChanged = popupOpen != state.popupOpen();
        popupOpen = state.popupOpen();
        initialAmount = state.amount();
        if (amountBox != null) amountBox.setValue(state.amount());
        cart = copyCart(state.cart());
        if (popupChanged && minecraft != null) init(minecraft, width, height);
    }

    private void rememberBrowseState() {
        String amount = amountBox == null ? initialAmount : amountBox.getValue();
        BROWSE_STATES.put(browseStateKey(), new BrowseState(
                filter, sort, ascending, selected, selectedStack.copy(), selectedUnavailable,
                scrollRow, rowScroll, popupOpen, amount, copyCart(cart)));
    }

    private BrowseStateKey browseStateKey() {
        ResourceKey<Level> dimension = minecraft != null && minecraft.level != null ? minecraft.level.dimension() : null;
        return new BrowseStateKey(dimension, getMenu().getPipePos());
    }

    public static void clearBrowseStates() {
        BROWSE_STATES.clear();
    }

    private static List<RequesterClientData.CartLine> copyCart(List<RequesterClientData.CartLine> source) {
        List<RequesterClientData.CartLine> copy = new ArrayList<>();
        for (RequesterClientData.CartLine line : source) {
            copy.add(new RequesterClientData.CartLine(line.item().copy(), line.amount()));
        }
        return copy;
    }

    @Override
    public void removed() {
        rememberBrowseState();
        super.removed();
    }

    @Override
    protected void init() {
        layout = RequesterLayout.compute(width, height, popupOpen, RequesterClientData.get().layoutSettings());
        settingsLayout = RequesterSettingsLayout.compute(width, height);
        imageWidth = layout.imageWidth;
        imageHeight = layout.imageHeight;
        super.init();
        rebuildLayout();
    }

    private void rebuildLayout() {
        String previousSearch = searchBox == null
                ? (RequesterClientData.get().searchPersistenceEnabled() ? RequesterClientData.get().persistedSearch() : "")
                : searchBox.getValue();
        String previousAmount = amountBox == null ? initialAmount : amountBox.getValue();
        String previousPresetName = presetNameBox == null ? "" : presetNameBox.getValue();
        RequesterLayoutSettings currentLayoutSettings = RequesterClientData.get().layoutSettings();
        String previousMaxWidth = maxWidthBox == null
                ? settingsWidthText(currentLayoutSettings) : maxWidthBox.getValue();
        String previousMaxHeight = maxHeightBox == null
                ? settingsHeightText(currentLayoutSettings) : maxHeightBox.getValue();
        boolean maxWidthFocused = maxWidthBox != null && maxWidthBox.isFocused();
        boolean maxHeightFocused = maxHeightBox != null && maxHeightBox.isFocused();
        clearWidgets();
        popupRenderables.clear();
        popupWidgets.clear();
        int x = leftPos, y = topPos;

        // The Browse layout intentionally follows the old Logistics Pipes requester: title and
        // paging at the top, a large item grid, search directly beneath it, then three columns
        // of filter/content, sort/amount, and selected-item/request controls.
        listX = x + layout.listX;
        listY = y + layout.listY;
        cols = layout.cols;
        rows = layout.rows;

        if (mode == Mode.SETTINGS) {
            addSettingsWidgets(currentLayoutSettings, previousMaxWidth, previousMaxHeight,
                    maxWidthFocused, maxHeightFocused);
            refreshVisible(false);
            return;
        }

        RequesterLayout.Rect previousPage = layout.control(RequesterLayout.Control.PAGE_PREVIOUS);
        addRenderableWidget(Button.builder(Component.literal("<"), b -> page(-1))
                .bounds(x + previousPage.x(), y + previousPage.y(), previousPage.width(), previousPage.height()).build());
        RequesterLayout.Rect nextPage = layout.control(RequesterLayout.Control.PAGE_NEXT);
        addRenderableWidget(Button.builder(Component.literal(">"), b -> page(1))
                .bounds(x + nextPage.x(), y + nextPage.y(), nextPage.width(), nextPage.height()).build());
        if (mode != Mode.BROWSE) {
            RequesterLayout.Rect back = layout.control(RequesterLayout.Control.BACK);
            addRenderableWidget(Button.builder(Component.literal("←"), b -> setMode(Mode.BROWSE))
                    .bounds(x + back.x(), y + back.y(), back.width(), back.height()).build());
        }
        RequesterLayout.Rect settings = layout.control(RequesterLayout.Control.SETTINGS);
        addRenderableWidget(Button.builder(Component.literal("⚙"), b -> setMode(Mode.SETTINGS))
                .tooltip(Tooltip.create(Component.translatable("gui.logistics.requester.settings.open_tooltip")))
                .bounds(x + settings.x(), y + settings.y(), settings.width(), settings.height()).build());

        RequesterLayout.Rect search = layout.control(RequesterLayout.Control.SEARCH);
        searchBox = new EditBox(font, x + search.x(), y + search.y(), search.width(), search.height(),
                Component.translatable("gui.logistics.requester.search"));
        searchBox.setMaxLength(80);
        searchBox.setValue(previousSearch);
        searchBox.setTextColor(0xFFFFFF);
        searchBox.setTextColorUneditable(0xAAAAAA);
        searchBox.setResponder(value -> refreshVisible(false));
        addRenderableWidget(searchBox);

        RequesterLayout.Rect more = controlRect(RequesterLayout.Control.MORE);
        Button moreButton = Button.builder(Component.translatable(layout.style == RequesterLayout.Style.STANDARD
                        ? "gui.logistics.requester.more_standard" : "gui.logistics.requester.more"),
                        b -> { popupOpen = !popupOpen; init(minecraft, width, height); })
                .tooltip(Tooltip.create(Component.translatable("gui.logistics.requester.more")))
                .bounds(more.x(), more.y(), more.width(), more.height()).build();
        if (popupLayerControl(RequesterLayout.Control.MORE)) addPopupRenderableWidget(moreButton);
        else addRenderableWidget(moreButton);
        RequesterLayout.Rect filterRect = controlRect(RequesterLayout.Control.FILTER);
        addRenderableWidget(Button.builder(filterLabel(), b -> cycleFilter())
                .bounds(filterRect.x(), filterRect.y(), filterRect.width(), filterRect.height()).build());
        RequesterLayout.Rect content = controlRect(RequesterLayout.Control.CONTENT);
        addRenderableWidget(Button.builder(Component.translatable(layout.style == RequesterLayout.Style.SPACIOUS
                        ? "gui.logistics.requester.content" : layout.style == RequesterLayout.Style.STANDARD
                        ? "gui.logistics.requester.content_standard" : "gui.logistics.requester.content_compact"), b -> previewSelected())
                .bounds(content.x(), content.y(), content.width(), content.height()).build());
        if (hasControl(RequesterLayout.Control.REFRESH)) {
            RequesterLayout.Rect refresh = controlRect(RequesterLayout.Control.REFRESH);
            Button refreshButton = Button.builder(Component.translatable(layout.style == RequesterLayout.Style.STANDARD
                            ? "gui.logistics.requester.refresh_standard" : "gui.logistics.requester.refresh"),
                    b -> refresh())
                    .tooltip(Tooltip.create(Component.translatable("gui.logistics.requester.refresh")))
                    .bounds(refresh.x(), refresh.y(), refresh.width(), refresh.height()).build();
            if (popupLayerControl(RequesterLayout.Control.REFRESH)) addPopupRenderableWidget(refreshButton);
            else addRenderableWidget(refreshButton);
        }

        RequesterLayout.Rect sortRect = controlRect(RequesterLayout.Control.SORT);
        addRenderableWidget(Button.builder(sortLabel(), b -> cycleSort())
                .bounds(sortRect.x(), sortRect.y(), sortRect.width(), sortRect.height()).build());
        RequesterLayout.Rect direction = controlRect(RequesterLayout.Control.SORT_DIRECTION);
        addRenderableWidget(Button.builder(Component.literal(ascending ? "↑" : "↓"), b -> { ascending = !ascending; init(minecraft, width, height); })
                .tooltip(Tooltip.create(Component.translatable("gui.logistics.requester.sort_direction_tooltip")))
                .bounds(direction.x(), direction.y(), direction.width(), direction.height()).build());

        addStepButton(RequesterLayout.Control.AMOUNT_MINUS_HUGE, "---", -64);
        addStepButton(RequesterLayout.Control.AMOUNT_MINUS_LARGE, "--", -10);
        addStepButton(RequesterLayout.Control.AMOUNT_MINUS, "-", -1);
        RequesterLayout.Rect amount = controlRect(RequesterLayout.Control.AMOUNT_BOX);
        amountBox = new EditBox(font, amount.x(), amount.y(), amount.width(), amount.height(),
                Component.translatable("gui.logistics.requester.amount"));
        amountBox.setMaxLength(7);
        amountBox.setFilter(value -> value.chars().allMatch(Character::isDigit));
        amountBox.setValue(previousAmount);
        addRenderableWidget(amountBox);
        addStepButton(RequesterLayout.Control.AMOUNT_PLUS, "+", 1);
        addStepButton(RequesterLayout.Control.AMOUNT_PLUS_SMALL, "++", 10);
        addStepButton(RequesterLayout.Control.AMOUNT_PLUS_LARGE, "+++", 64);

        addControlButton(RequesterLayout.Control.QUICK_ONE, Component.literal("1"), b -> quick(1));
        maxButton = null;
        if (hasControl(RequesterLayout.Control.QUICK_MAX)) {
            RequesterLayout.Rect maxRect = controlRect(RequesterLayout.Control.QUICK_MAX);
            maxButton = addRenderableWidget(Button.builder(
                    Component.translatable("gui.logistics.requester.amount_max"), b -> requestMaxAmount())
                    .tooltip(Tooltip.create(Component.translatable("gui.logistics.requester.amount_max_tooltip")))
                    .bounds(maxRect.x(), maxRect.y(), maxRect.width(), maxRect.height()).build());
        }

        addControlButton(RequesterLayout.Control.PRESETS,
                Component.translatable(layout.style == RequesterLayout.Style.STANDARD
                        ? "gui.logistics.requester.presets_standard" : "gui.logistics.requester.presets_button"),
                b -> setMode(Mode.PRESETS));
        RequesterLayout.Rect request = controlRect(RequesterLayout.Control.REQUEST);
        requestButton = addRenderableWidget(Button.builder(Component.translatable("gui.logistics.requester.request"),
                b -> requestSelected()).bounds(request.x(), request.y(), request.width(), request.height()).build());

        if (popupOpen) {
            addPopupControlButton(RequesterLayout.Control.POPUP_ADD_CART, Component.literal("+"), b -> addCart());
            addPopupControlButton(RequesterLayout.Control.POPUP_CART,
                    Component.translatable("gui.logistics.requester.mode.cart"), b -> setMode(Mode.CART));
            addPopupControlButton(RequesterLayout.Control.POPUP_ORDERS,
                    Component.translatable("gui.logistics.requester.mode.orders"), b -> setMode(Mode.ORDERS));
            addPopupControlButton(RequesterLayout.Control.POPUP_HISTORY,
                    Component.translatable("gui.logistics.requester.mode.history"), b -> setMode(Mode.HISTORY));
            addPopupControlButton(RequesterLayout.Control.POPUP_FAVORITE, Component.literal("★"), b -> favorite());
            RequesterLayout.Rect presetName = controlRect(RequesterLayout.Control.POPUP_PRESET_NAME);
            presetNameBox = new EditBox(font, presetName.x(), presetName.y(), presetName.width(), presetName.height(),
                    Component.translatable("gui.logistics.requester.save_preset"));
            presetNameBox.setMaxLength(24);
            presetNameBox.setValue(previousPresetName);
            addPopupRenderableWidget(presetNameBox);
            RequesterLayout.Rect submitCart = controlRect(RequesterLayout.Control.POPUP_SUBMIT_CART);
            submitCartButton = addPopupRenderableWidget(Button.builder(
                    Component.translatable(layout.style == RequesterLayout.Style.SPACIOUS
                            ? "gui.logistics.requester.submit_cart" : "gui.logistics.requester.submit_cart_compact"),
                    b -> submitCart()).bounds(submitCart.x(), submitCart.y(), submitCart.width(), submitCart.height()).build());
            addPopupControlButton(RequesterLayout.Control.POPUP_SAVE,
                    Component.translatable("gui.logistics.requester.save"), b -> savePreset());
        }
        refreshVisible(false);
    }

    private static String settingsWidthText(RequesterLayoutSettings settings) {
        return switch (settings.mode()) {
            case STANDARD, FULLSCREEN -> "";
            case CUSTOM -> String.valueOf(settings.customMaxWidth());
        };
    }

    private static String settingsHeightText(RequesterLayoutSettings settings) {
        return switch (settings.mode()) {
            case STANDARD, FULLSCREEN -> "";
            case CUSTOM -> String.valueOf(settings.customMaxHeight());
        };
    }

    private void addSettingsWidgets(
            RequesterLayoutSettings settings,
            String previousMaxWidth,
            String previousMaxHeight,
            boolean maxWidthFocused,
            boolean maxHeightFocused) {
        RequesterLayout.Rect back = settingsLayout.back();
        addRenderableWidget(Button.builder(Component.literal("←"), b -> setMode(Mode.BROWSE))
                .bounds(back.x(), back.y(), back.width(), back.height()).build());

        RequesterLayout.Rect modeRect = settingsLayout.mode();
        addRenderableWidget(Button.builder(
                Component.translatable("gui.logistics.requester.settings.mode."
                        + settings.mode().name().toLowerCase(Locale.ROOT)),
                b -> cycleLayoutMode())
                .bounds(modeRect.x(), modeRect.y(), modeRect.width(), modeRect.height()).build());

        RequesterLayout.Rect reset = settingsLayout.reset();
        addRenderableWidget(Button.builder(
                Component.translatable("gui.logistics.requester.settings.reset_defaults"),
                b -> resetLayoutSettings()).bounds(reset.x(), reset.y(), reset.width(), reset.height()).build());

        RequesterLayout.Rect widthRect = settingsLayout.widthBox();
        maxWidthBox = new EditBox(font, widthRect.x(), widthRect.y(), widthRect.width(), widthRect.height(),
                Component.translatable("gui.logistics.requester.settings.max_width"));
        maxWidthBox.setMaxLength(4);
        maxWidthBox.setFilter(value -> value.chars().allMatch(Character::isDigit));
        maxWidthBox.setValue(previousMaxWidth);
        maxWidthBox.setEditable(settings.mode() == RequesterLayoutSettings.Mode.CUSTOM);
        maxWidthBox.setResponder(this::customWidthChanged);
        addRenderableWidget(maxWidthBox);

        RequesterLayout.Rect heightRect = settingsLayout.heightBox();
        maxHeightBox = new EditBox(font, heightRect.x(), heightRect.y(), heightRect.width(), heightRect.height(),
                Component.translatable("gui.logistics.requester.settings.max_height"));
        maxHeightBox.setMaxLength(4);
        maxHeightBox.setFilter(value -> value.chars().allMatch(Character::isDigit));
        maxHeightBox.setValue(previousMaxHeight);
        maxHeightBox.setEditable(settings.mode() == RequesterLayoutSettings.Mode.CUSTOM);
        maxHeightBox.setResponder(this::customHeightChanged);
        addRenderableWidget(maxHeightBox);

        if (maxWidthFocused) {
            maxWidthBox.setFocused(true);
            setFocused(maxWidthBox);
        } else if (maxHeightFocused) {
            maxHeightBox.setFocused(true);
            setFocused(maxHeightBox);
        }
    }

    private void cycleLayoutMode() {
        RequesterLayoutSettings settings = RequesterClientData.get().layoutSettings();
        RequesterLayoutSettings.Mode[] modes = RequesterLayoutSettings.Mode.values();
        RequesterLayoutSettings.Mode next = modes[(settings.mode().ordinal() + 1) % modes.length];
        RequesterClientData.get().setLayoutSettings(settings.withMode(next));
        maxWidthBox = null;
        maxHeightBox = null;
        if (minecraft != null) init(minecraft, width, height);
    }

    private void resetLayoutSettings() {
        RequesterClientData.get().resetLayoutSettings();
        maxWidthBox = null;
        maxHeightBox = null;
        if (minecraft != null) init(minecraft, width, height);
    }

    private void customWidthChanged(String value) {
        RequesterLayoutSettings settings = RequesterClientData.get().layoutSettings();
        if (settings.mode() != RequesterLayoutSettings.Mode.CUSTOM) return;
        Integer width = parseSettingsInt(value);
        if (width == null || width == settings.customMaxWidth()
                || !RequesterLayoutSettings.isValidCustomWidth(width)) return;
        RequesterClientData.get().setLayoutSettings(settings.withCustomSize(width, settings.customMaxHeight()));
        reinitPreservingSettingsFocus();
    }

    private void customHeightChanged(String value) {
        RequesterLayoutSettings settings = RequesterClientData.get().layoutSettings();
        if (settings.mode() != RequesterLayoutSettings.Mode.CUSTOM) return;
        Integer height = parseSettingsInt(value);
        if (height == null || height == settings.customMaxHeight()
                || !RequesterLayoutSettings.isValidCustomHeight(height)) return;
        RequesterClientData.get().setLayoutSettings(settings.withCustomSize(settings.customMaxWidth(), height));
        reinitPreservingSettingsFocus();
    }

    private void reinitPreservingSettingsFocus() {
        boolean widthFocused = maxWidthBox != null && maxWidthBox.isFocused();
        boolean heightFocused = maxHeightBox != null && maxHeightBox.isFocused();
        if (minecraft == null) return;
        init(minecraft, width, height);
        if (widthFocused && maxWidthBox != null) {
            maxWidthBox.setFocused(true);
            setFocused(maxWidthBox);
        } else if (heightFocused && maxHeightBox != null) {
            maxHeightBox.setFocused(true);
            setFocused(maxHeightBox);
        }
    }

    private static Integer parseSettingsInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException | NullPointerException ignored) {
            return null;
        }
    }

    private int cell() {
        return layout == null ? RequesterLayout.CELL : layout.cellSize;
    }

    private boolean hasControl(RequesterLayout.Control control) {
        return layout.control(control) != null;
    }

    private RequesterLayout.Rect controlRect(RequesterLayout.Control control) {
        return absoluteRect(layout.control(control));
    }

    private RequesterLayout.Rect absoluteRect(RequesterLayout.Rect rect) {
        return new RequesterLayout.Rect(leftPos + rect.x(), topPos + rect.y(), rect.width(), rect.height());
    }

    private void addControlButton(RequesterLayout.Control control, Component label, Button.OnPress onPress) {
        if (!hasControl(control)) return;
        RequesterLayout.Rect rect = controlRect(control);
        Button button = Button.builder(label, onPress).bounds(rect.x(), rect.y(), rect.width(), rect.height()).build();
        if (popupLayerControl(control)) addPopupRenderableWidget(button);
        else addRenderableWidget(button);
    }

    private boolean popupLayerControl(RequesterLayout.Control control) {
        if (!popupVisible()) return false;
        return switch (control) {
            case MORE, REFRESH, PRESETS, POPUP_ADD_CART, POPUP_CART, POPUP_ORDERS, POPUP_HISTORY,
                    POPUP_FAVORITE, POPUP_PRESET_NAME, POPUP_SUBMIT_CART, POPUP_SAVE -> true;
            default -> false;
        };
    }

    private void addPopupControlButton(RequesterLayout.Control control, Component label, Button.OnPress onPress) {
        if (!hasControl(control)) return;
        RequesterLayout.Rect rect = controlRect(control);
        addPopupRenderableWidget(Button.builder(label, onPress).bounds(rect.x(), rect.y(), rect.width(), rect.height()).build());
    }

    private <T extends GuiEventListener & Renderable & NarratableEntry> T addPopupRenderableWidget(T widget) {
        popupRenderables.add(widget);
        popupWidgets.add(widget);
        return addRenderableWidget(widget);
    }

    private boolean popupVisible() {
        return popupOpen && layout != null && layout.popupBounds != null && mode != Mode.SETTINGS;
    }

    private boolean popupContains(double mouseX, double mouseY) {
        if (!popupVisible()) return false;
        RequesterLayout.Rect bounds = absoluteRect(layout.popupBounds);
        return mouseX >= bounds.x() && mouseX < bounds.right() && mouseY >= bounds.y() && mouseY < bounds.bottom();
    }

    private Component filterLabel() {
        String suffix = filter.name().toLowerCase(Locale.ROOT);
        return Component.translatable((layout.style == RequesterLayout.Style.STANDARD
                ? "gui.logistics.requester.filter.standard." : "gui.logistics.requester.filter.") + suffix);
    }

    private Component sortLabel() {
        String suffix = sort.name().toLowerCase(Locale.ROOT);
        return Component.translatable((layout.style == RequesterLayout.Style.STANDARD
                ? "gui.logistics.requester.sort.standard." : "gui.logistics.requester.sort.") + suffix);
    }

    private void page(int direction) {
        scrollRow = Mth.clamp(scrollRow + direction * rows, 0,
                RequesterLayout.maxScrollRows(visible.size(), cols, rows));
    }

    private void addStepButton(RequesterLayout.Control control, String label, int delta) {
        RequesterLayout.Rect rect = controlRect(control);
        addStepButton(rect.x(), rect.y(), label, delta, rect.width());
    }

    private void addStepButton(int x, int y, String label, int delta, int width) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> adjust(delta)).bounds(x, y, width, 16).build());
    }

    private void setMode(Mode mode) {
        this.mode = mode;
        if (mode != Mode.BROWSE) popupOpen = false;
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

    static int wheelStep(boolean shift, boolean control) {
        return shift ? 64 : control ? 10 : 1;
    }

    private void adjust(int delta) {
        int amount = RequesterAmounts.parse(amountBox.getValue(), 1);
        long next;
        if (amount == 1 && delta == 10) next = 10;
        else if (amount == 1 && delta == 64) next = 64;
        else next = (long) amount + delta;
        amountBox.setValue(String.valueOf(RequesterAmounts.clamp(next)));
    }

    private void quick(int amount) {
        amountBox.setValue(String.valueOf(RequesterAmounts.clamp(amount)));
    }

    private void requestMaxAmount() {
        if (selected == null || selectedUnavailable || maxInFlight || orderInputLocked()) return;
        maxInFlight = true;
        maxNonce = sessionSeed + random.nextLong();
        maxRequestedAt = System.currentTimeMillis();
        maxTarget = selectedStack.copy();
        maxInventoryRevision = getMenu().syncState().revision();
        ClientNetworking.send(new RequestMaxAmountPacket(
                getMenu().containerId, getMenu().getPipePos(), selectedStack, maxNonce, maxInventoryRevision));
        status = tr("gui.logistics.requester.max_calculating");
        lastResultTime = System.currentTimeMillis();
        updateRequestButton();
    }

    private int amount() {
        return RequesterAmounts.parse(amountBox.getValue(), 1);
    }

    private void refreshVisible(boolean resetScroll) {
        RequesterClientData data = RequesterClientData.get();
        String query = searchBox == null ? "" : searchBox.getValue();
        String signature = query + '\u0001' + filter + '\u0001' + sort + '\u0001' + ascending
                + '\u0001' + cols + '\u0001' + rows
                + '\u0001' + getMenu().syncState().revision() + '\u0001' + data.mutationVersion();
        if (!resetScroll && signature.equals(browserSignature)) {
            updateRequestButton();
            return;
        }
        browserSignature = signature;
        visible.clear();
        visible.addAll(RequesterItemBrowser.apply(getMenu().syncState().entries(), query,
                filter, sort, ascending, data.favoriteAmounts().keySet(), data.recents(), data.frequencies()));
        if (resetScroll) scrollRow = 0;
        int maxScroll = RequesterLayout.maxScrollRows(visible.size(), cols, rows);
        scrollRow = Mth.clamp(scrollRow, 0, maxScroll);
        if (selected != null && visible.stream().noneMatch(e -> e.identity().equals(selected))) {
            if (getMenu().syncState().get(selected) == null) {
                if (!selectedUnavailable) {
                    selected = null;
                    selectedStack = ItemStack.EMPTY;
                }
            } else {
                selectedUnavailable = false;
            }
        }
        updateRequestButton();
    }

    private void updateRequestButton() {
        boolean locked = orderInputLocked();
        if (requestButton != null) requestButton.active = selected != null && !selectedUnavailable && mode == Mode.BROWSE && !locked;
        if (submitCartButton != null) submitCartButton.active = !cart.isEmpty() && !locked;
        if (maxButton != null) maxButton.active = selected != null && !selectedUnavailable && mode == Mode.BROWSE && !maxInFlight && !locked;
    }

    private boolean orderInputLocked() {
        return orderInFlight || batchInFlight || System.currentTimeMillis() < orderCooldownUntil;
    }

    private void requestSelected() {
        if (selected == null || selectedUnavailable || orderInputLocked() || mode != Mode.BROWSE) return;
        int requestedAmount = amount();
        var pendingIntent = RequesterPendingOrders.singleIntent(selectedStack, requestedAmount);
        Long reusedNonce = RequesterPendingOrders.find(getMenu().getPipePos(), false, pendingIntent);
        if (reusedNonce == null) {
            boolean retryUnknownResult = !pendingOrderItem.isEmpty()
                    && ItemStack.isSameItemSameComponents(pendingOrderItem, selectedStack)
                    && pendingOrderAmount == requestedAmount;
            orderNonce = retryUnknownResult ? orderNonce : sessionSeed + random.nextLong();
        } else {
            orderNonce = reusedNonce;
        }
        orderInFlight = true;
        orderSentAt = System.currentTimeMillis();
        orderRetransmits = 0;
        pendingOrderItem = selectedStack.copy();
        pendingOrderAmount = requestedAmount;
        RequesterPendingOrders.remember(getMenu().getPipePos(), false, orderNonce, pendingIntent);
        ClientNetworking.send(new RequestItemPacket(getMenu().getPipePos(), pendingOrderItem, pendingOrderAmount, getMenu().containerId, orderNonce));
        updateRequestButton();
    }

    private void previewSelected() {
        if (selected == null || selectedUnavailable) return;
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
        if (selected == null || selectedUnavailable || batchInFlight) return;
        cart.add(new RequesterClientData.CartLine(selectedStack.copy(), amount()));
        cart = new ArrayList<>(RequesterClientData.aggregate(cart));
    }

    private void submitCart() {
        if (cart.isEmpty() || orderInputLocked()) return;
        if (cart.size() > RequestBatchOrderPacket.MAX_LINES) {
            status = tr("gui.logistics.requester.batch_too_large", RequestBatchOrderPacket.MAX_LINES);
            lastResultTime = System.currentTimeMillis();
            return;
        }
        List<RequesterClientData.CartLine> submitted = List.copyOf(cart);
        var pendingIntent = RequesterPendingOrders.batchIntent(submitted);
        Long reusedNonce = RequesterPendingOrders.find(getMenu().getPipePos(), true, pendingIntent);
        if (reusedNonce == null) {
            boolean retryUnknownResult = batchOutcomeUnknown && sameCartLines(pendingBatchLines, submitted);
            batchNonce = retryUnknownResult ? batchNonce : sessionSeed + random.nextLong();
        } else {
            batchNonce = reusedNonce;
        }
        batchInFlight = true;
        batchSentAt = System.currentTimeMillis();
        batchRetransmits = 0;
        pendingBatchLines = submitted;
        RequesterPendingOrders.remember(getMenu().getPipePos(), true, batchNonce, pendingIntent);
        List<RequestBatchOrderPacket.Line> lines = new ArrayList<>();
        for (RequesterClientData.CartLine line : pendingBatchLines) lines.add(new RequestBatchOrderPacket.Line(line.item(), line.amount()));
        ClientNetworking.send(new RequestBatchOrderPacket(getMenu().containerId, getMenu().getPipePos(), batchNonce, lines));
    }

    private static boolean sameCartLines(
            List<RequesterClientData.CartLine> left, List<RequesterClientData.CartLine> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (a.amount() != b.amount() || !ItemStack.isSameItemSameComponents(a.item(), b.item())) return false;
        }
        return true;
    }

    private void savePreset() {
        if (cart.isEmpty()) return;
        String name = presetNameBox == null ? "" : presetNameBox.getValue().trim();
        if (name.isEmpty()) name = "Preset " + (RequesterClientData.get().presets().size() + 1);
        RequesterClientData.get().addPreset(name, cart);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (popupContains(mouseX, mouseY)) {
            for (GuiEventListener widget : popupWidgets) {
                if (widget.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) return true;
            }
            return true;
        }
        if (searchBox != null && searchBox.isMouseOver(mouseX, mouseY)) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        if (amountBox != null && amountBox.isMouseOver(mouseX, mouseY)) {
            adjust((int) Math.signum(verticalAmount) * wheelStep(hasShiftDown(), hasControlDown()));
            return true;
        }
        if (mode == Mode.BROWSE) {
            scrollRow = Mth.clamp(scrollRow - (int) verticalAmount, 0,
                    RequesterLayout.maxScrollRows(visible.size(), cols, rows));
        } else {
            int maxScroll = Math.max(0, detailLines().size() - maxDetailRows());
            rowScroll = Mth.clamp(rowScroll - (int) verticalAmount, 0, maxScroll);
        }
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        refreshVisible(false);
        if (mode == Mode.SETTINGS) {
            if (isWithin(maxWidthBox, mouseX, mouseY) && maxWidthBox.mouseClicked(mouseX, mouseY, button)) {
                setFocused(maxWidthBox);
                if (button == 0) setDragging(true);
                return true;
            }
            if (isWithin(maxHeightBox, mouseX, mouseY) && maxHeightBox.mouseClicked(mouseX, mouseY, button)) {
                setFocused(maxHeightBox);
                if (button == 0) setDragging(true);
                return true;
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (popupContains(mouseX, mouseY)) {
            for (GuiEventListener widget : popupWidgets) {
                if (widget.mouseClicked(mouseX, mouseY, button)) {
                    setFocused(widget);
                    if (button == 0) setDragging(true);
                    return true;
                }
            }
            return true;
        }
        if (mode == Mode.BROWSE && mouseX >= listX && mouseX < listX + cols * cell()
                && mouseY >= listY && mouseY < listY + rows * cell()) {
            int col = (int) (mouseX - listX) / cell();
            int row = (int) (mouseY - listY) / cell();
            int x = listX + col * cell();
            int y = listY + row * cell();
            int index = (scrollRow + row) * cols + col;
            if (popupCoversCell(x, y)) return true;
            if (index >= 0 && index < visible.size()) {
                selected = visible.get(index).identity();
                selectedStack = visible.get(index).item().copy();
                selectedUnavailable = false;
                amountBox.setValue(String.valueOf(RequesterClientData.get().defaultAmount(selected)));
                updateRequestButton();
                return true;
            }
        }
        if (mode != Mode.BROWSE) {
            int row = (int) ((mouseY - listY) / 12) + rowScroll;
            if (mouseX >= listX && mouseX < leftPos + imageWidth - 8 && mouseY >= listY && mouseY < listY + rows * cell()) {
                return handleRowClick(row, button);
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private static boolean isWithin(EditBox box, double mouseX, double mouseY) {
        return box != null
                && mouseX >= box.getX()
                && mouseX < box.getX() + box.getWidth()
                && mouseY >= box.getY()
                && mouseY < box.getY() + box.getHeight();
    }

    private boolean handleRowClick(int row, int button) {
        if (batchInFlight && (mode == Mode.CART || mode == Mode.HISTORY || mode == Mode.PRESETS)) return true;
        if (mode == Mode.CART && row >= 0 && row < cart.size()) {
            if (button == 1) cart.remove(row);
            else {
                RequesterClientData.CartLine line = cart.get(row);
                int delta = hasShiftDown() ? 10 : 1;
                cart.set(row, new RequesterClientData.CartLine(line.item(), RequesterAmounts.clamp((long) line.amount() + delta)));
            }
            return true;
        }
        if (mode == Mode.HISTORY) {
            List<RequesterClientData.HistoryLine> history = RequesterClientData.get().history();
            if (row >= 0 && row < history.size()) {
                if (button == 1) RequesterClientData.get().removeHistory(row);
                else if (!history.get(row).item().isEmpty()) {
                    List<RequesterClientData.CartLine> merged = new ArrayList<>(cart);
                    merged.addAll(RequesterClientData.aggregate(List.of(new RequesterClientData.CartLine(
                            history.get(row).item(), history.get(row).amount()))));
                    merged = new ArrayList<>(RequesterClientData.aggregate(merged));
                    if (merged.size() > RequestBatchOrderPacket.MAX_LINES) {
                        status = tr("gui.logistics.requester.batch_too_large", RequestBatchOrderPacket.MAX_LINES);
                        lastResultTime = System.currentTimeMillis();
                    } else {
                        cart = merged;
                        setMode(Mode.CART);
                    }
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
                    cart.addAll(RequesterClientData.aggregate(presets.get(row).lines()));
                    setMode(Mode.CART);
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        boolean browserControlsVisible = mode != Mode.SETTINGS;
        if (browserControlsVisible && hasControlDown() && keyCode == 70 && searchBox != null) { // Ctrl+F
            setFocused(searchBox);
            searchBox.setFocused(true);
            return true;
        }
        if (keyCode == 261) { // delete clears focused search
            if (browserControlsVisible && searchBox != null && searchBox.isFocused()) searchBox.setValue("");
        }
        if (RequesterKeybinds.SELECT_JEI_ITEM.matches(keyCode, scanCode)) {
            try {
                ItemStack hovered = RequesterJeiPlugin.hasKeyboardFocus()
                        ? ItemStack.EMPTY : RequesterJeiPlugin.itemStackUnderMouse();
                if (!hovered.isEmpty()) {
                    acceptJeiItem(hovered);
                    return true;
                }
            } catch (NoClassDefFoundError ignored) {
                // JEI is optional.
            }
        }
        boolean editing = (browserControlsVisible && searchBox != null && searchBox.isFocused())
                || (browserControlsVisible && amountBox != null && amountBox.isFocused())
                || (browserControlsVisible && presetNameBox != null && presetNameBox.isFocused())
                || (maxWidthBox != null && maxWidthBox.isFocused()) || (maxHeightBox != null && maxHeightBox.isFocused());
        if (editing) {
            if (browserControlsVisible && searchBox != null && searchBox.isFocused() && searchBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (browserControlsVisible && amountBox != null && amountBox.isFocused() && amountBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (browserControlsVisible && presetNameBox != null && presetNameBox.isFocused() && presetNameBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (maxWidthBox != null && maxWidthBox.isFocused() && maxWidthBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (maxHeightBox != null && maxHeightBox.isFocused() && maxHeightBox.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (minecraft != null && minecraft.options.keyInventory.matches(keyCode, scanCode)) return true;
        }
        if (!editing) {
            try {
                if (!RequesterJeiPlugin.hasKeyboardFocus()) {
                    boolean showRecipe = RequesterJeiPlugin.isShowRecipeKey(keyCode, scanCode);
                    boolean showUses = RequesterJeiPlugin.isShowUsesKey(keyCode, scanCode);
                    if (showRecipe || showUses) {
                        ItemStack target = requesterItemUnderMouse();
                        boolean shown = !target.isEmpty() && (showRecipe
                                ? RequesterJeiPlugin.showRecipes(target)
                                : RequesterJeiPlugin.showUses(target));
                        if (shown) return true;
                    }
                }
            } catch (NoClassDefFoundError ignored) {
                // JEI is optional.
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private ItemStack requesterItemUnderMouse() {
        if (minecraft == null || minecraft.getWindow().getWidth() <= 0 || minecraft.getWindow().getHeight() <= 0) {
            return ItemStack.EMPTY;
        }
        double mouseX = minecraft.mouseHandler.xpos() * width / minecraft.getWindow().getWidth();
        double mouseY = minecraft.mouseHandler.ypos() * height / minecraft.getWindow().getHeight();
        return jeiIngredientAt(mouseX, mouseY).map(JeiIngredientHit::stack).orElse(ItemStack.EMPTY);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        long now = System.currentTimeMillis();
        if (orderInFlight && now - orderSentAt > 5_000) {
            if (orderRetransmits < 3) {
                orderRetransmits++;
                orderSentAt = now;
                ClientNetworking.send(new RequestItemPacket(
                        getMenu().getPipePos(), pendingOrderItem, pendingOrderAmount, getMenu().containerId, orderNonce));
            } else if (orderRetransmits == 3) {
                orderRetransmits++;
                orderInFlight = false;
                status = localizedOrderStatus("UNKNOWN_RESULT");
                lastResultTime = now;
                updateRequestButton();
            }
        }
        if (batchInFlight && now - batchSentAt > 8_000) {
            if (batchRetransmits < 3) {
                batchRetransmits++;
                batchSentAt = now;
                List<RequestBatchOrderPacket.Line> lines = new ArrayList<>();
                for (RequesterClientData.CartLine line : pendingBatchLines) {
                    lines.add(new RequestBatchOrderPacket.Line(line.item(), line.amount()));
                }
                ClientNetworking.send(new RequestBatchOrderPacket(getMenu().containerId, getMenu().getPipePos(), batchNonce, lines));
            } else if (batchRetransmits == 3) {
                batchRetransmits++;
                batchInFlight = false;
                batchOutcomeUnknown = true;
                status = localizedOrderStatus("UNKNOWN_RESULT");
                lastResultTime = now;
                updateRequestButton();
            }
        }
        if (maxInFlight && now - maxRequestedAt > 5_000) {
            maxInFlight = false;
            status = tr("gui.logistics.requester.max_timeout");
            lastResultTime = now;
            updateRequestButton();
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
        if (mode == Mode.SETTINGS) {
            renderSettingsPanelBackground(graphics);
            return;
        }
        int x = leftPos, y = topPos;
        // Vanilla-like light panel with a simple bevel, matching the visual language of the
        // old Logistics Pipes requester without copying its texture assets.
        int border = RequesterLayout.OUTER_BORDER_THICKNESS;
        graphics.fill(x, y, x + imageWidth, y + imageHeight, 0xFFC6C6C6);
        graphics.fill(x, y, x + imageWidth, y + border, 0xFFFFFFFF);
        graphics.fill(x, y, x + border, y + imageHeight, 0xFFFFFFFF);
        graphics.fill(x, y + imageHeight - border, x + imageWidth, y + imageHeight, 0xFF555555);
        graphics.fill(x + imageWidth - border, y, x + imageWidth, y + imageHeight, 0xFF555555);
        graphics.fill(x + border + 1, y + border + 1, x + imageWidth - border - 1,
                y + imageHeight - border - 1, 0xFFC6C6C6);

        int frame = RequesterLayout.FRAME_THICKNESS;
        int listRight = listX + cols * cell();
        int listBottom = listY + rows * cell();
        graphics.fill(listX - frame, listY - frame, listRight + frame, listBottom + frame, 0xFF4A4A4A);
        graphics.fill(listX - frame + 1, listY - frame + 1, listRight + frame - 1, listBottom + frame - 1,
                0xFF8B8B8B);
        graphics.fill(listX, listY, listRight, listBottom, 0xFF9D9D9D);

        RequesterLayout.Rect slot = absoluteRect(layout.selectionSlot);
        graphics.fill(slot.x() - frame, slot.y() - frame, slot.right() + frame, slot.bottom() + frame,
                0xFF4A4A4A);
        graphics.fill(slot.x() - frame + 1, slot.y() - frame + 1, slot.right() + frame - 1,
                slot.bottom() + frame - 1, 0xFF8B8B8B);
        graphics.fill(slot.x(), slot.y(), slot.right(), slot.bottom(), 0xFF9D9D9D);
    }

    private void renderSettingsPanelBackground(GuiGraphics graphics) {
        int x = settingsLayout.x();
        int y = settingsLayout.y();
        int right = x + settingsLayout.width();
        int bottom = y + settingsLayout.height();
        graphics.fill(x - 2, y - 2, right + 2, bottom + 2, 0xFF4A4A4A);
        graphics.fill(x - 1, y - 1, right + 1, bottom + 1, 0xFF8B8B8B);
        graphics.fill(x, y, right, bottom, 0xFF2F2F2F);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        if (mode == Mode.BROWSE) renderGrid(graphics, mouseX, mouseY);
        else if (mode == Mode.SETTINGS) renderSettingsPanel(graphics);
        else renderRows(graphics, mouseX, mouseY);
        if (mode != Mode.SETTINGS) renderFooter(graphics, mouseX, mouseY);
        if (popupVisible()) renderPopupOverlay(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
        renderItemTooltip(graphics, mouseX, mouseY);
    }

    private void renderPopupOverlay(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        RequesterLayout.Rect bounds = absoluteRect(layout.popupBounds);
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 250);
        graphics.fill(bounds.x(), bounds.y(), bounds.right(), bounds.bottom(), 0xFF4A4A4A);
        graphics.fill(bounds.x() + 1, bounds.y() + 1, bounds.right() - 1, bounds.bottom() - 1, 0xFF8B8B8B);
        graphics.fill(bounds.x() + 2, bounds.y() + 2, bounds.right() - 2, bounds.bottom() - 2, 0xFF9D9D9D);
        for (Renderable renderable : popupRenderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
        graphics.pose().popPose();
    }

    private void renderGrid(GuiGraphics graphics, int mouseX, int mouseY) {
        int count = rows * cols;
        int first = scrollRow * cols;
        for (int i = 0; i < count && first + i < visible.size(); i++) {
            int col = i % cols, row = i / cols;
            int x = listX + col * cell(), y = listY + row * cell();
            if (popupCoversCell(x, y)) continue;
            RequesterItemEntry entry = visible.get(first + i);
            boolean isSelected = entry.identity().equals(selected);
            graphics.renderItem(entry.item(), x + 1, y + 1);
            if (isSelected) {
                int c = cell();
                graphics.fill(x - 1, y - 1, x + c - 1, y + 1, 0xFF111111);
                graphics.fill(x - 1, y + c - 2, x + c - 1, y + c, 0xFF111111);
                graphics.fill(x - 1, y - 1, x + 1, y + c, 0xFF111111);
                graphics.fill(x + c - 2, y - 1, x + c, y + c, 0xFF111111);
                graphics.fill(x, y, x + c - 2, y + 1, 0xFFFFFFFF);
                graphics.fill(x, y + c - 3, x + c - 2, y + c - 2, 0xFFFFFFFF);
                graphics.fill(x, y, x + 1, y + c - 2, 0xFFFFFFFF);
                graphics.fill(x + c - 3, y, x + c - 2, y + c - 2, 0xFFFFFFFF);
            }
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 200);
            String stock = RequesterAmounts.formatStock(entry.stock());
            int stockWidth = font.width(stock);
            int stockSpace = cell() - 5;
            if (stockWidth <= stockSpace) {
                graphics.drawString(font, stock, x + cell() - 2 - stockWidth, y + cell() - 9,
                        entry.stock() > 0 ? 0xFFFFFF : 0x777777, true);
            } else {
                float scale = (float) stockSpace / stockWidth;
                graphics.pose().translate(x + cell() - 1, y + cell() - 2, 0);
                graphics.pose().scale(scale, scale, 1.0f);
                graphics.drawString(font, stock, -stockWidth, -8,
                        entry.stock() > 0 ? 0xFFFFFF : 0x777777, true);
            }
            graphics.pose().popPose();
        }
        drawScrollbar(graphics, (visible.size() + cols - 1) / cols, scrollRow, rows);
        String pos = visible.size() + " " + Component.translatable("gui.logistics.requester.types").getString();
        boolean standard = layout.style == RequesterLayout.Style.STANDARD;
        int posX = standard ? leftPos + 43 : listX;
        int posY = standard ? topPos + 6 : listY - 10;
        graphics.drawString(font, pos, posX, posY, 0x333333, false);
        if (!standard) {
            if (System.currentTimeMillis() - lastResultTime < 10_000 && !status.isEmpty()) {
                graphics.drawString(font, status, listX + 74, listY - 10,
                        lastResultAccepted ? 0x126B22 : 0x8B1A1A, false);
            } else if (syncing) {
                graphics.drawString(font, Component.translatable("gui.logistics.requester.updating"), listX + 74, listY - 10, 0x555555, false);
            }
        }
    }

    private boolean popupCoversCell(int x, int y) {
        if (!popupVisible() || layout.style != RequesterLayout.Style.STANDARD) return false;
        RequesterLayout.Rect bounds = absoluteRect(layout.popupBounds);
        return x < bounds.right() && x + cell() > bounds.x()
                && y < bounds.bottom() && y + cell() > bounds.y();
    }

    private void drawScrollbar(GuiGraphics graphics, int totalRows, int current, int visibleRows) {
        boolean standard = layout.style == RequesterLayout.Style.STANDARD;
        int width = standard ? 4 : 6;
        int x = standard ? leftPos + imageWidth - width - 2 : leftPos + imageWidth - 10;
        int y = listY;
        int h = rows * cell();
        graphics.fill(x, y, x + width, y + h, 0xFF181818);
        if (totalRows > visibleRows) {
            int thumbH = Math.max(10, h * visibleRows / totalRows);
            int thumbY = y + (h - thumbH) * current / Math.max(1, totalRows - visibleRows);
            graphics.fill(x + 1, thumbY, x + width - 1, thumbY + thumbH, 0xFF909090);
        }
    }

    private void renderSettingsPanel(GuiGraphics graphics) {
        graphics.drawString(font, Component.translatable("gui.logistics.requester.settings.title"),
                settingsLayout.titleX(), settingsLayout.titleY(), 0xFFFFFF, false);
        graphics.drawString(font, Component.translatable("gui.logistics.requester.settings.max_width"),
                settingsLayout.widthLabelX(), settingsLayout.widthLabelY(), 0xFFFFFF, false);
        graphics.drawString(font, Component.translatable("gui.logistics.requester.settings.max_height"),
                settingsLayout.heightLabelX(), settingsLayout.heightLabelY(), 0xFFFFFF, false);

        boolean invalid = false;
        if (RequesterClientData.get().layoutSettings().mode() == RequesterLayoutSettings.Mode.CUSTOM) {
            Integer width = maxWidthBox == null ? null : parseSettingsInt(maxWidthBox.getValue());
            Integer height = maxHeightBox == null ? null : parseSettingsInt(maxHeightBox.getValue());
            invalid = width == null || height == null
                    || !RequesterLayoutSettings.isValidCustomWidth(width)
                    || !RequesterLayoutSettings.isValidCustomHeight(height);
        }
        int textColor = invalid ? 0xFF6666 : 0xCCCCCC;
        String range = tr("gui.logistics.requester.settings.range",
                RequesterLayoutSettings.MIN_CUSTOM_WIDTH, RequesterLayoutSettings.MAX_CUSTOM_WIDTH,
                RequesterLayoutSettings.MIN_CUSTOM_HEIGHT, RequesterLayoutSettings.MAX_CUSTOM_HEIGHT);
        graphics.drawString(font, font.plainSubstrByWidth(range, settingsLayout.textWidth()),
                settingsLayout.rangeX(), settingsLayout.rangeY(), textColor, false);
        String hint = tr("gui.logistics.requester.settings.hint");
        graphics.drawString(font, font.plainSubstrByWidth(hint, settingsLayout.textWidth()),
                settingsLayout.hintX(), settingsLayout.hintY(), 0xAAAAAA, false);
    }

    private void renderRows(GuiGraphics graphics, int mouseX, int mouseY) {
        List<String> lines = detailLines();
        rowScroll = Mth.clamp(rowScroll, 0, Math.max(0, lines.size() - maxDetailRows()));
        int maxRows = maxDetailRows();
        for (int i = 0; i < maxRows && rowScroll + i < lines.size(); i++) {
            String line = lines.get(rowScroll + i);
            graphics.drawString(font, line, listX, listY + i * 12, 0xE0E0E0, false);
        }
        drawScrollbar(graphics, lines.size(), rowScroll, maxDetailRows());
    }

    private int maxDetailRows() {
        return Math.max(1, rows * cell() / 12);
    }

    private List<String> detailLines() {
        return switch (mode) {
            case CART -> cartLines();
            case ORDERS -> orderLines();
            case PREVIEW -> previewLines();
            case PRESETS -> presetLines();
            case HISTORY -> historyLines();
            case SETTINGS, BROWSE -> List.of();
        };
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
        RequesterLayout.Rect slot = absoluteRect(layout.selectionSlot);
        if (!selectedStack.isEmpty()) {
            int itemOffset = Math.max(1, (slot.width() - 16) / 2);
            graphics.renderItem(selectedStack, slot.x() + itemOffset, slot.y() + itemOffset);
            graphics.renderItemDecorations(font, selectedStack, slot.x() + itemOffset, slot.y() + itemOffset);
        }
        boolean tooltipMode = layout.selectionInfoMode == RequesterLayout.SelectionInfoMode.TOOLTIP;
        if (!selectedStack.isEmpty() && tooltipMode && mouseX >= slot.x() && mouseX < slot.right()
                && mouseY >= slot.y() && mouseY < slot.bottom()) {
            RequesterItemEntry selectedEntry = selected == null ? null : getMenu().syncState().get(selected);
            String stock = selectedEntry == null
                    ? (selectedUnavailable ? tr("gui.logistics.requester.jei_item_unavailable") : "-")
                    : String.format("%,d", selectedEntry.stock());
            graphics.renderComponentTooltip(font, List.of(
                    selectedStack.getHoverName(),
                    Component.translatable("gui.logistics.requester.tooltip_stock", stock)), mouseX, mouseY);
        }
        RequesterLayout.Rect info = absoluteRect(layout.selectionText);
        if (tooltipMode || info.width() <= 0) return;
        boolean statusVisible = System.currentTimeMillis() - lastResultTime < 10_000 && !status.isEmpty();
        if (layout.style == RequesterLayout.Style.STANDARD && statusVisible) {
            graphics.drawString(font, clipWithEllipsis(status, info.width()), info.x(), info.y(),
                    lastResultAccepted ? 0x126B22 : 0x8B1A1A, false);
            if (info.height() >= 18 && !selectedStack.isEmpty()) {
                String name = selectedStack.getHoverName().getString();
                String clippedName = clipWithEllipsis(name, info.width());
                graphics.drawString(font, clippedName, info.x(), info.y() + 9, 0x555555, false);
                if (!clippedName.equals(name) && mouseX >= info.x() && mouseX < info.right()
                        && mouseY >= info.y() && mouseY < info.bottom()) {
                    graphics.renderTooltip(font, selectedStack.getHoverName(), mouseX, mouseY);
                }
            }
            return;
        }
        String name = selectedStack.isEmpty() ? tr("gui.logistics.requester.no_selection") : selectedStack.getHoverName().getString();
        String clippedName = clipWithEllipsis(name, info.width());
        graphics.drawString(font, clippedName, info.x(), info.y(), 0x333333, false);
        if (!selectedStack.isEmpty() && info.height() >= 18) {
            RequesterItemEntry selectedEntry = selected == null ? null : getMenu().syncState().get(selected);
            String stock = selectedEntry == null
                    ? (selectedUnavailable ? tr("gui.logistics.requester.jei_item_unavailable") : "-")
                    : String.format("%,d", selectedEntry.stock());
            graphics.drawString(font, font.plainSubstrByWidth(stock, info.width()), info.x(), info.y() + 9,
                    selectedUnavailable ? 0x8B1A1A : 0x555555, false);
        }
        if (!selectedStack.isEmpty() && !clippedName.equals(name) && mouseX >= info.x() && mouseX < info.right()
                && mouseY >= info.y() && mouseY < info.bottom()) {
            graphics.renderTooltip(font, selectedStack.getHoverName(), mouseX, mouseY);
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
        if (popupContains(mouseX, mouseY)) return;
        if (mode != Mode.BROWSE || mouseX < listX || mouseX >= listX + cols * cell() || mouseY < listY || mouseY >= listY + rows * cell()) return;
        int col = (int) (mouseX - listX) / cell(), row = (int) (mouseY - listY) / cell();
        int index = (scrollRow + row) * cols + col;
        if (popupCoversCell(listX + col * cell(), listY + row * cell())) return;
        if (index < visible.size()) {
            RequesterItemEntry entry = visible.get(index);
            List<Component> tooltip = new ArrayList<>();
            tooltip.add(entry.item().getHoverName());
            tooltip.add(Component.translatable("gui.logistics.requester.tooltip_stock", entry.stock()));
            if (entry.craftable()) tooltip.add(Component.translatable("gui.logistics.requester.craftable"));
            graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
        }
    }

    public record JeiIngredientHit(ItemStack stack, Rect2i area) {}

    public Rect2i jeiDropArea() {
        return new Rect2i(listX, listY, cols * cell(), rows * cell());
    }

    public List<Rect2i> jeiDropAreas() {
        Rect2i grid = jeiDropArea();
        if (!popupVisible()) return List.of(grid);
        RequesterLayout.Rect popup = absoluteRect(layout.popupBounds);
        int gridBottom = grid.getY() + grid.getHeight();
        int aboveHeight = Math.max(0, Math.min(popup.y(), gridBottom) - grid.getY());
        int belowY = Math.max(grid.getY(), popup.bottom());
        int belowHeight = Math.max(0, gridBottom - belowY);
        List<Rect2i> areas = new ArrayList<>();
        if (aboveHeight > 0) areas.add(new Rect2i(grid.getX(), grid.getY(), grid.getWidth(), aboveHeight));
        if (belowHeight > 0) areas.add(new Rect2i(grid.getX(), belowY, grid.getWidth(), belowHeight));
        return areas;
    }

    public Optional<JeiIngredientHit> jeiIngredientAt(double mouseX, double mouseY) {
        if (popupContains(mouseX, mouseY)) return Optional.empty();
        if (mode == Mode.BROWSE && mouseX >= listX && mouseX < listX + cols * cell()
                && mouseY >= listY && mouseY < listY + rows * cell()) {
            int col = (int) (mouseX - listX) / cell();
            int row = (int) (mouseY - listY) / cell();
            int x = listX + col * cell();
            int y = listY + row * cell();
            int index = (scrollRow + row) * cols + col;
            if (popupCoversCell(x, y)) return Optional.empty();
            if (index >= 0 && index < visible.size()) {
                return Optional.of(new JeiIngredientHit(
                        visible.get(index).item().copy(), new Rect2i(x, y, cell(), cell())));
            }
        }
        if (mode != Mode.SETTINGS && layout != null && !selectedStack.isEmpty()) {
            Rect2i slot = toRect2i(absoluteRect(layout.selectionSlot));
            if (mouseX >= slot.getX() && mouseX < slot.getX() + slot.getWidth()
                    && mouseY >= slot.getY() && mouseY < slot.getY() + slot.getHeight()) {
                return Optional.of(new JeiIngredientHit(selectedStack.copy(), slot));
            }
        }
        return Optional.empty();
    }

    public List<Rect2i> jeiExtraAreas() {
        if (mode == Mode.SETTINGS && settingsLayout != null) {
            return List.of(new Rect2i(settingsLayout.x(), settingsLayout.y(), settingsLayout.width(), settingsLayout.height()));
        }
        return List.of();
    }

    private static Rect2i toRect2i(RequesterLayout.Rect rect) {
        return new Rect2i(rect.x(), rect.y(), rect.width(), rect.height());
    }

    public int jeiGuiLeft() { return leftPos; }
    public int jeiGuiTop() { return topPos; }
    public int jeiGuiWidth() { return imageWidth; }
    public int jeiGuiHeight() { return imageHeight; }
    public int jeiScreenWidth() { return width; }
    public int jeiScreenHeight() { return height; }

    public void acceptJeiItem(ItemStack stack) {
        if (stack.isEmpty()) return;
        RequesterItemIdentity id = RequesterItemIdentity.of(stack);
        RequesterItemEntry entry = getMenu().syncState().get(id);
        selected = id;
        selectedStack = entry == null ? stack.copy() : entry.item().copy();
        selectedUnavailable = entry == null;
        mode = Mode.BROWSE;
        if (entry == null) {
            status = tr("gui.logistics.requester.jei_item_unavailable");
            lastResultAccepted = false;
            lastResultTime = System.currentTimeMillis();
        } else {
            status = "";
            revealAcceptedJeiItem();
        }
        if (minecraft != null) init(minecraft, width, height);
        else if (cols > 0 && rows > 0) refreshVisible(true);
        if (entry != null) {
            scrollToVisibleItem(id);
            if (amountBox != null) amountBox.setValue(String.valueOf(RequesterClientData.get().defaultAmount(id)));
        }
        updateRequestButton();
    }

    private void revealAcceptedJeiItem() {
        RequesterClientData data = RequesterClientData.get();
        if (searchBox != null) {
            if (!searchBox.getValue().isEmpty()) searchBox.setValue("");
        } else if (data.searchPersistenceEnabled() && !data.persistedSearch().isEmpty()) {
            data.setPersistedSearch("");
        }
        filter = RequesterItemBrowser.Filter.ALL;
    }

    private void scrollToVisibleItem(RequesterItemIdentity id) {
        if (cols <= 0 || rows <= 0) return;
        for (int i = 0; i < visible.size(); i++) {
            if (visible.get(i).identity().equals(id)) {
                int itemRow = i / cols;
                scrollRow = Mth.clamp(itemRow - rows / 2, 0,
                        RequesterLayout.maxScrollRows(visible.size(), cols, rows));
                return;
            }
        }
    }

    public void handleInventorySync(SyncRequesterInventoryPacket packet) {
        var result = getMenu().applySync(packet);
        restoreBrowseState();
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
        boolean single = packet.nonce() == orderNonce && (orderInFlight || !pendingOrderItem.isEmpty());
        boolean batch = packet.nonce() == batchNonce && (batchInFlight || batchOutcomeUnknown);
        if (!single && !batch) return; // delayed, replayed, or unrelated response
        if (single) {
            orderInFlight = false;
            pendingOrderItem = ItemStack.EMPTY;
            RequesterPendingOrders.forget(getMenu().getPipePos(), false, packet.nonce());
        }
        if (batch) {
            batchInFlight = false;
            batchOutcomeUnknown = false;
            RequesterPendingOrders.forget(getMenu().getPipePos(), true, packet.nonce());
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
        orderCooldownUntil = Math.max(orderCooldownUntil, lastResultTime + 500);
        updateRequestButton();
    }

    public void handleMaxAmount(MaxAmountResultPacket packet) {
        if (packet.containerId() != getMenu().containerId || packet.nonce() != maxNonce) return;
        if (!ItemStack.isSameItemSameComponents(packet.item(), maxTarget)) return;
        if (packet.inventoryRevision() != maxInventoryRevision
                || packet.inventoryRevision() != getMenu().syncState().revision()) return;
        maxInFlight = false;
        if (packet.amount() > 0) {
            amountBox.setValue(String.valueOf(RequesterAmounts.clamp((int) Math.min(Integer.MAX_VALUE, packet.amount()))));
        }
        status = switch (packet.status()) {
            case MaxAmountResultPacket.STATUS_EXACT -> tr("gui.logistics.requester.max_exact", packet.amount());
            case MaxAmountResultPacket.STATUS_UNCERTAIN -> tr("gui.logistics.requester.max_uncertain", packet.amount());
            default -> tr("gui.logistics.requester.max_unavailable");
        };
        lastResultAccepted = packet.amount() > 0;
        lastResultTime = System.currentTimeMillis();
        updateRequestButton();
    }

    public void handlePreview(CraftPreviewResultPacket packet) {
        if (packet.containerId() != getMenu().containerId || packet.nonce() != previewNonce) return;
        if (!ItemStack.isSameItemSameComponents(packet.target(), previewTarget) || packet.requested() != previewAmount) return;
        this.preview = packet;
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        if (mode == Mode.SETTINGS) return;
        int totalPages = RequesterLayout.pageCount(visible.size(), cols, rows);
        int page = RequesterLayout.currentPage(visible.size(), cols, rows, scrollRow);
        if (layout.style == RequesterLayout.Style.STANDARD) {
            String pages = page + "/" + totalPages;
            graphics.drawString(font, pages, imageWidth - 72, 6, 0x333333, false);
            return;
        }
        String heading = tr("gui.logistics.requester.title");
        graphics.drawString(font, heading, (imageWidth - font.width(heading)) / 2 - 30, 11, 0x333333, false);
        String pages = tr("gui.logistics.requester.page") + " " + page + " / " + totalPages;
        graphics.drawString(font, pages, imageWidth - 106, 11, 0x333333, false);
    }
}

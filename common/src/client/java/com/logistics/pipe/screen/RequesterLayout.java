package com.logistics.pipe.screen;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Pure layout calculation for the requester screen, kept independent from Minecraft client state. */
public final class RequesterLayout {
    public static final int CELL = 20;
    public static final int STANDARD_CELL = 18;
    public static final int STANDARD_WIDTH = 176;
    public static final int STANDARD_HEIGHT = 222;
    public static final int STANDARD_POPUP_HEIGHT = 240;

    private static final int SCREEN_MARGIN = 6;
    private static final int CONTROL_HEIGHT = 16;
    private static final int SPACIOUS_LIST_X = 16;
    private static final int SPACIOUS_LIST_Y = 38;
    private static final int COMPACT_LIST_X = 10;
    private static final int COMPACT_LIST_Y = 30;
    private static final int POPUP_ROW_WIDTH = 312;

    private RequesterLayout() {}

    public enum Style { STANDARD, SPACIOUS, COMPACT, NARROW }

    public enum SelectionInfoMode { TEXT, TOOLTIP }

    public enum Control {
        PAGE_PREVIOUS,
        PAGE_NEXT,
        BACK,
        SETTINGS,
        SEARCH,
        MORE,
        FILTER,
        CONTENT,
        REFRESH,
        SORT,
        SORT_DIRECTION,
        AMOUNT_MINUS_HUGE,
        AMOUNT_MINUS_LARGE,
        AMOUNT_MINUS,
        AMOUNT_BOX,
        AMOUNT_PLUS,
        AMOUNT_PLUS_SMALL,
        AMOUNT_PLUS_LARGE,
        QUICK_ONE,
        QUICK_MAX,
        PRESETS,
        REQUEST,
        POPUP_ADD_CART,
        POPUP_CART,
        POPUP_ORDERS,
        POPUP_HISTORY,
        POPUP_FAVORITE,
        POPUP_PRESET_NAME,
        POPUP_SUBMIT_CART,
        POPUP_SAVE
    }

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean intersects(Rect other) {
            return x < other.right() && other.x() < right() && y < other.bottom() && other.y() < bottom();
        }
    }

    private record Segment(Control control, int x, int width) {}

    public static final class Metrics {
        public final Style style;
        public final int imageWidth;
        public final int imageHeight;
        public final int listX;
        public final int listY;
        public final int cols;
        public final int rows;
        public final int cellSize;
        public final int contentBottom;
        public final int bottomY;
        public final int footerHeight;
        public final Rect selectionSlot;
        public final Rect selectionText;
        public final SelectionInfoMode selectionInfoMode;
        private final EnumMap<Control, Rect> controls;

        private Metrics(
                Style style,
                int imageWidth,
                int imageHeight,
                int listX,
                int listY,
                int cols,
                int rows,
                int cellSize,
                int contentBottom,
                int bottomY,
                int footerHeight,
                Rect selectionSlot,
                Rect selectionText,
                SelectionInfoMode selectionInfoMode,
                EnumMap<Control, Rect> controls) {
            this.style = style;
            this.imageWidth = imageWidth;
            this.imageHeight = imageHeight;
            this.listX = listX;
            this.listY = listY;
            this.cols = cols;
            this.rows = rows;
            this.cellSize = cellSize;
            this.contentBottom = contentBottom;
            this.bottomY = bottomY;
            this.footerHeight = footerHeight;
            this.selectionSlot = selectionSlot;
            this.selectionText = selectionText;
            this.selectionInfoMode = selectionInfoMode;
            this.controls = controls;
        }

        public Rect control(Control control) {
            return controls.get(control);
        }

        public Map<Control, Rect> controls() {
            return Map.copyOf(controls);
        }
    }

    public static Metrics compute(int screenWidth, int screenHeight, boolean popupOpen) {
        return compute(screenWidth, screenHeight, popupOpen, RequesterLayoutSettings.defaults());
    }

    public static Metrics compute(
            int screenWidth, int screenHeight, boolean popupOpen, RequesterLayoutSettings settings) {
        if (settings.mode() == RequesterLayoutSettings.Mode.STANDARD) {
            return buildStandard(screenWidth, screenHeight, popupOpen);
        }
        int availableWidth = Math.min(Math.max(200, screenWidth - SCREEN_MARGIN * 2), screenWidth - 4);
        int availableHeight = Math.min(Math.max(160, screenHeight - SCREEN_MARGIN * 2), screenHeight - 4);
        int imageWidth = Math.min(availableWidth, settings.effectiveMaxWidth());
        int imageHeight = Math.min(availableHeight, settings.effectiveMaxHeight());

        Metrics spacious = build(Style.SPACIOUS, imageWidth, imageHeight, popupOpen);
        if (spacious.rows >= 8 && imageWidth >= 405) return spacious;
        if (imageWidth >= 405) return build(Style.COMPACT, imageWidth, imageHeight, popupOpen);
        return build(Style.NARROW, imageWidth, imageHeight, popupOpen);
    }

    /**
     * Vanilla-container-sized layout. The upper half follows a large chest grid (9 columns at
     * 18 px spacing), while the lower half is reserved for requester-specific search and ordering.
     */
    private static Metrics buildStandard(int screenWidth, int screenHeight, boolean popupOpen) {
        int maxWidth = Math.max(1, screenWidth - 4);
        int maxHeight = Math.max(1, screenHeight - 4);
        int availableWidth = Math.min(maxWidth, Math.max(120, screenWidth - SCREEN_MARGIN * 2));
        int availableHeight = Math.min(maxHeight, Math.max(120, screenHeight - SCREEN_MARGIN * 2));
        int imageWidth = Math.min(STANDARD_WIDTH, availableWidth);
        int preferredHeight = popupOpen ? STANDARD_POPUP_HEIGHT : STANDARD_HEIGHT;
        int imageHeight = Math.min(preferredHeight, availableHeight);

        int listY = 18;
        int footerReserve = 96 + (popupOpen ? 18 : 0);
        int cols = Math.max(1, Math.min(9, (imageWidth - 14) / STANDARD_CELL));
        int rows = Math.max(1, Math.min(6, (imageHeight - listY - footerReserve) / STANDARD_CELL));
        int listX = Math.max(4, (imageWidth - cols * STANDARD_CELL) / 2);
        int contentBottom = listY + rows * STANDARD_CELL;
        int bottomY = contentBottom + 20;

        EnumMap<Control, Rect> controls = new EnumMap<>(Control.class);
        controls.put(Control.BACK, new Rect(6, 4, 16, 13));
        controls.put(Control.SETTINGS, new Rect(24, 4, 16, 13));
        controls.put(Control.PAGE_PREVIOUS, new Rect(imageWidth - 46, 4, 16, 13));
        controls.put(Control.PAGE_NEXT, new Rect(imageWidth - 28, 4, 16, 13));
        controls.put(Control.SEARCH, new Rect(listX, contentBottom + 3,
                Math.max(40, imageWidth - listX * 2), 15));

        int innerX = Math.max(5, listX - 1);
        int innerWidth = imageWidth - innerX * 2;
        addRow(controls, innerX, bottomY, innerWidth, 162, List.of(
                new Segment(Control.FILTER, 0, 38),
                new Segment(Control.SORT, 40, 52),
                new Segment(Control.SORT_DIRECTION, 94, 16),
                new Segment(Control.CONTENT, 112, 50)));
        addRow(controls, innerX, bottomY + 18, innerWidth, 162, List.of(
                new Segment(Control.AMOUNT_MINUS_HUGE, 0, 20),
                new Segment(Control.AMOUNT_MINUS_LARGE, 22, 20),
                new Segment(Control.AMOUNT_MINUS, 44, 16),
                new Segment(Control.AMOUNT_BOX, 62, 36),
                new Segment(Control.AMOUNT_PLUS, 100, 16),
                new Segment(Control.AMOUNT_PLUS_SMALL, 118, 20),
                new Segment(Control.AMOUNT_PLUS_LARGE, 140, 22)));

        int selectionY = bottomY + 36;
        Rect selectionSlot = new Rect(innerX, selectionY, 20, 20);
        int requestWidth = Math.max(42, Math.min(59, innerWidth * 59 / 162));
        Rect request = new Rect(innerX + innerWidth - requestWidth, selectionY, requestWidth, 20);
        controls.put(Control.REQUEST, request);
        int selectionTextX = selectionSlot.right() + 4;
        Rect selectionText = new Rect(selectionTextX, selectionY + 1,
                Math.max(0, request.x() - selectionTextX - 4), 19);

        if (popupOpen) {
            addRow(controls, innerX, bottomY + 58, innerWidth, 162, List.of(
                    new Segment(Control.MORE, 0, 22),
                    new Segment(Control.POPUP_CART, 24, 30),
                    new Segment(Control.POPUP_ORDERS, 56, 40),
                    new Segment(Control.POPUP_HISTORY, 98, 42),
                    new Segment(Control.POPUP_FAVORITE, 142, 20)));
            addRow(controls, innerX, bottomY + 76, innerWidth, 162, List.of(
                    new Segment(Control.POPUP_ADD_CART, 0, 20),
                    new Segment(Control.POPUP_PRESET_NAME, 22, 58),
                    new Segment(Control.POPUP_SUBMIT_CART, 82, 46),
                    new Segment(Control.POPUP_SAVE, 130, 32)));
        } else {
            addRow(controls, innerX, bottomY + 58, innerWidth, 162, List.of(
                    new Segment(Control.QUICK_ONE, 0, 18),
                    new Segment(Control.QUICK_MAX, 20, 30),
                    new Segment(Control.REFRESH, 52, 34),
                    new Segment(Control.PRESETS, 88, 48),
                    new Segment(Control.MORE, 138, 24)));
        }

        SelectionInfoMode selectionInfoMode = selectionText.width() >= 44
                ? SelectionInfoMode.TEXT : SelectionInfoMode.TOOLTIP;
        return new Metrics(Style.STANDARD, imageWidth, imageHeight, listX, listY, cols, rows,
                STANDARD_CELL, contentBottom, bottomY, footerReserve, selectionSlot, selectionText,
                selectionInfoMode, controls);
    }

    private static Metrics build(Style style, int imageWidth, int imageHeight, boolean popupOpen) {
        int listX = style == Style.SPACIOUS ? SPACIOUS_LIST_X : COMPACT_LIST_X;
        int listY = style == Style.SPACIOUS ? SPACIOUS_LIST_Y : COMPACT_LIST_Y;
        int horizontalReserve = style == Style.SPACIOUS ? 32 : 28;
        int cols = Math.max(2, (imageWidth - horizontalReserve) / CELL);
        int footerHeight = switch (style) {
            case SPACIOUS -> 28 + 84 + (popupOpen ? 20 : 0) + 6;
            case COMPACT -> 23 + 54 + (popupOpen ? 18 : 0) + 6;
            case NARROW -> 22 + 52 + (popupOpen ? 18 : 0) + 6;
            case STANDARD -> throw new IllegalStateException("Standard has a dedicated layout");
        };
        int rows = Math.max(1, (imageHeight - listY - footerHeight) / CELL);
        int contentBottom = listY + rows * CELL;
        int bottomY = contentBottom + switch (style) {
            case SPACIOUS -> 28;
            case COMPACT -> 23;
            case NARROW -> 22;
            case STANDARD -> throw new IllegalStateException("Standard has a dedicated layout");
        };

        EnumMap<Control, Rect> controls = new EnumMap<>(Control.class);
        controls.put(Control.PAGE_PREVIOUS, new Rect(imageWidth - 128, 7, 18, 16));
        controls.put(Control.PAGE_NEXT, new Rect(imageWidth - 28, 7, 18, 16));
        controls.put(Control.BACK, new Rect(8, 7, 20, 16));
        controls.put(Control.SETTINGS, new Rect(Math.max(32, imageWidth - 150), 7, 20, 16));
        int searchY = contentBottom + (style == Style.SPACIOUS ? 4 : 3);
        int searchHeight = style == Style.SPACIOUS ? 18 : 16;
        int searchInset = style == Style.SPACIOUS ? 32 : 20;
        controls.put(Control.SEARCH, new Rect(listX, searchY, Math.max(80, imageWidth - searchInset), searchHeight));

        Rect selectionSlot;
        Rect selectionText;
        switch (style) {
            case SPACIOUS -> {
                selectionSlot = layoutSpacious(imageWidth, bottomY, controls);
                selectionText = selectionTextSpacious(imageWidth, bottomY, controls);
            }
            case COMPACT -> {
                selectionSlot = layoutCompact(imageWidth, bottomY, controls);
                selectionText = selectionTextCompact(imageWidth, bottomY);
            }
            case NARROW -> {
                selectionSlot = layoutNarrow(imageWidth, bottomY, controls);
                selectionText = selectionTextNarrow(imageWidth, bottomY, controls);
            }
            default -> throw new IllegalStateException("Unexpected style: " + style);
        }
        if (popupOpen) addPopupControls(controls, imageWidth, bottomY + switch (style) {
            case SPACIOUS -> 88;
            case COMPACT -> 56;
            case NARROW -> 54;
            case STANDARD -> throw new IllegalStateException("Standard has a dedicated layout");
        });

        SelectionInfoMode selectionInfoMode = style == Style.NARROW ? SelectionInfoMode.TOOLTIP : SelectionInfoMode.TEXT;
        return new Metrics(style, imageWidth, imageHeight, listX, listY, cols, rows, CELL, contentBottom, bottomY,
                footerHeight, selectionSlot, selectionText, selectionInfoMode, controls);
    }

    private static Rect layoutSpacious(int imageWidth, int bottomY, EnumMap<Control, Rect> controls) {
        int rightWidth = 116;
        int rightX = imageWidth - rightWidth - 12;
        int centerWidth = 190;
        int centerX = Math.max(92, (imageWidth - centerWidth) / 2);
        centerX = Math.min(centerX, rightX - centerWidth - 6);
        centerX = Math.max(92, centerX);

        int leftX = 12;
        int leftWidth = Math.min(130, Math.max(82, centerX - leftX - 8));
        controls.put(Control.MORE, new Rect(leftX, bottomY, leftWidth, CONTROL_HEIGHT));
        controls.put(Control.FILTER, new Rect(leftX, bottomY + 22, leftWidth, CONTROL_HEIGHT));
        controls.put(Control.CONTENT, new Rect(leftX, bottomY + 44, leftWidth, CONTROL_HEIGHT));
        controls.put(Control.REFRESH, new Rect(leftX, bottomY + 66, leftWidth, CONTROL_HEIGHT));

        controls.put(Control.SORT, new Rect(centerX + 25, bottomY + 25, 66, 15));
        controls.put(Control.SORT_DIRECTION, new Rect(centerX + 95, bottomY + 25, 20, 15));
        int amountY = bottomY + 47;
        controls.put(Control.AMOUNT_MINUS_HUGE, new Rect(centerX, amountY, 24, CONTROL_HEIGHT));
        controls.put(Control.AMOUNT_MINUS_LARGE, new Rect(centerX + 26, amountY, 22, CONTROL_HEIGHT));
        controls.put(Control.AMOUNT_MINUS, new Rect(centerX + 50, amountY, 18, CONTROL_HEIGHT));
        controls.put(Control.AMOUNT_BOX, new Rect(centerX + 70, amountY, 44, CONTROL_HEIGHT));
        controls.put(Control.AMOUNT_PLUS, new Rect(centerX + 116, amountY, 18, CONTROL_HEIGHT));
        controls.put(Control.AMOUNT_PLUS_SMALL, new Rect(centerX + 136, amountY, 22, CONTROL_HEIGHT));
        controls.put(Control.AMOUNT_PLUS_LARGE, new Rect(centerX + 160, amountY, 24, CONTROL_HEIGHT));

        int quickY = amountY + 20;
        controls.put(Control.QUICK_ONE, new Rect(centerX, quickY, 18, CONTROL_HEIGHT));
        controls.put(Control.QUICK_MAX, new Rect(centerX + 22, quickY, 34, CONTROL_HEIGHT));
        controls.put(Control.PRESETS, new Rect(rightX + 8, bottomY, rightWidth - 16, CONTROL_HEIGHT));
        controls.put(Control.REQUEST, new Rect(rightX, bottomY + 62, rightWidth, 22));
        return new Rect(imageWidth - 84, bottomY + 20, 28, 28);
    }

    private static Rect selectionTextSpacious(int imageWidth, int bottomY, EnumMap<Control, Rect> controls) {
        int rightX = imageWidth - 116 - 12;
        Rect sort = controls.get(Control.SORT);
        int infoX = sort.x();
        int infoWidth = Math.max(40, rightX - infoX - 8);
        return new Rect(infoX, bottomY + 2, infoWidth, 20);
    }

    private static Rect layoutCompact(int imageWidth, int bottomY, EnumMap<Control, Rect> controls) {
        controls.put(Control.MORE, new Rect(12, bottomY, 52, CONTROL_HEIGHT));
        controls.put(Control.FILTER, new Rect(66, bottomY, 56, CONTROL_HEIGHT));
        controls.put(Control.CONTENT, new Rect(12, bottomY + 18, 54, CONTROL_HEIGHT));
        controls.put(Control.REFRESH, new Rect(68, bottomY + 18, 54, CONTROL_HEIGHT));

        int centerX = 130;
        controls.put(Control.SORT, new Rect(centerX, bottomY, 62, CONTROL_HEIGHT));
        controls.put(Control.SORT_DIRECTION, new Rect(centerX + 64, bottomY, 20, CONTROL_HEIGHT));
        int rightX = imageWidth - 122;
        int amountY = bottomY + 18;
        addRow(controls, centerX, amountY, Math.max(96, rightX - centerX - 4), 184, List.of(
                new Segment(Control.AMOUNT_MINUS_HUGE, 0, 24),
                new Segment(Control.AMOUNT_MINUS_LARGE, 26, 22),
                new Segment(Control.AMOUNT_MINUS, 50, 18),
                new Segment(Control.AMOUNT_BOX, 70, 44),
                new Segment(Control.AMOUNT_PLUS, 116, 18),
                new Segment(Control.AMOUNT_PLUS_SMALL, 136, 22),
                new Segment(Control.AMOUNT_PLUS_LARGE, 160, 24)));

        int quickY = bottomY + 36;
        controls.put(Control.QUICK_ONE, new Rect(centerX, quickY, 18, CONTROL_HEIGHT));
        controls.put(Control.QUICK_MAX, new Rect(centerX + 22, quickY, 34, CONTROL_HEIGHT));

        controls.put(Control.PRESETS, new Rect(rightX, bottomY, 100, CONTROL_HEIGHT));
        controls.put(Control.REQUEST, new Rect(rightX, bottomY + 38, 68, CONTROL_HEIGHT));
        return new Rect(rightX + 72, bottomY + 18, 28, 28);
    }

    private static Rect selectionTextCompact(int imageWidth, int bottomY) {
        return new Rect(imageWidth - 122, bottomY + 18, 68, 18);
    }

    private static Rect layoutNarrow(int imageWidth, int bottomY, EnumMap<Control, Rect> controls) {
        int innerX = 12;
        int innerWidth = imageWidth - 24;
        int reservedForSlot = 34;
        addRow(controls, innerX, bottomY, innerWidth - reservedForSlot, 218, List.of(
                new Segment(Control.MORE, 0, 44),
                new Segment(Control.FILTER, 46, 54),
                new Segment(Control.CONTENT, 102, 60),
                new Segment(Control.REFRESH, 164, 54)));
        addRow(controls, innerX, bottomY + 18, innerWidth - reservedForSlot, 246, List.of(
                new Segment(Control.SORT, 0, 54),
                new Segment(Control.SORT_DIRECTION, 56, 18),
                new Segment(Control.AMOUNT_MINUS_HUGE, 76, 24),
                new Segment(Control.AMOUNT_MINUS_LARGE, 102, 22),
                new Segment(Control.AMOUNT_MINUS, 126, 18),
                new Segment(Control.AMOUNT_BOX, 146, 34),
                new Segment(Control.AMOUNT_PLUS, 182, 18),
                new Segment(Control.AMOUNT_PLUS_SMALL, 202, 20),
                new Segment(Control.AMOUNT_PLUS_LARGE, 224, 22)));
        addRow(controls, innerX, bottomY + 36, innerWidth, 258, List.of(
                new Segment(Control.QUICK_ONE, 0, 18),
                new Segment(Control.QUICK_MAX, 22, 34),
                new Segment(Control.REQUEST, 136, 66),
                new Segment(Control.PRESETS, 204, 54)));
        return new Rect(imageWidth - 40, bottomY + 4, 28, 28);
    }

    private static Rect selectionTextNarrow(int imageWidth, int bottomY, EnumMap<Control, Rect> controls) {
        Rect presets = controls.get(Control.PRESETS);
        int x = presets.right() + 4;
        int width = Math.max(0, imageWidth - 12 - x);
        return new Rect(x, bottomY + 39, width, 10);
    }

    private static void addPopupControls(EnumMap<Control, Rect> controls, int imageWidth, int y) {
        addPopupControls(controls, 12, y, imageWidth - 24);
    }

    private static void addPopupControls(EnumMap<Control, Rect> controls, int x, int y, int width) {
        addRow(controls, x, y, width, POPUP_ROW_WIDTH, List.of(
                new Segment(Control.POPUP_ADD_CART, 0, 20),
                new Segment(Control.POPUP_CART, 22, 34),
                new Segment(Control.POPUP_ORDERS, 58, 42),
                new Segment(Control.POPUP_HISTORY, 102, 44),
                new Segment(Control.POPUP_FAVORITE, 148, 20),
                new Segment(Control.POPUP_PRESET_NAME, 170, 58),
                new Segment(Control.POPUP_SUBMIT_CART, 230, 46),
                new Segment(Control.POPUP_SAVE, 278, 34)));
    }

    private static void addRow(
            EnumMap<Control, Rect> controls,
            int originX,
            int y,
            int availableWidth,
            int virtualWidth,
            List<Segment> segments) {
        int targetWidth = Math.max(1, Math.min(availableWidth, virtualWidth));
        double scale = (double) targetWidth / virtualWidth;
        for (Segment segment : segments) {
            int x = originX + (int) Math.round(segment.x() * scale);
            int right = originX + (int) Math.round((segment.x() + segment.width()) * scale);
            int width = Math.max(8, right - x);
            width = Math.min(width, originX + availableWidth - x);
            controls.put(segment.control(), new Rect(x, y, width, CONTROL_HEIGHT));
        }
    }

    public static int maxScrollRows(int itemCount, int cols, int rows) {
        return Math.max(0, totalRows(itemCount, cols) - rows);
    }

    public static int pageCount(int itemCount, int cols, int rows) {
        int totalRows = Math.max(1, totalRows(itemCount, cols));
        return Math.max(1, (totalRows + rows - 1) / rows);
    }

    public static int currentPage(int itemCount, int cols, int rows, int scrollRow) {
        if (itemCount <= 0) return 1;
        int lastVisibleRow = Math.min(totalRows(itemCount, cols) - 1, scrollRow + rows - 1);
        return Math.min(pageCount(itemCount, cols, rows), lastVisibleRow / Math.max(1, rows) + 1);
    }

    private static int totalRows(int itemCount, int cols) {
        return Math.max(0, (itemCount + cols - 1) / cols);
    }
}

package com.logistics.pipe.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Requester layout")
class RequesterLayoutTest {
    @Test
    @DisplayName("Standard uses the validated compressed layout at the FHD reference scales")
    void standardUsesCompressedReferenceLayouts() {
        RequesterLayout.Metrics scaleThree = RequesterLayout.compute(640, 360, false, standard());
        RequesterLayout.Metrics scaleFour = RequesterLayout.compute(480, 270, false, standard());

        assertThat(scaleThree.style).isEqualTo(RequesterLayout.Style.STANDARD);
        assertThat(scaleThree.imageWidth).isEqualTo(266);
        assertThat(scaleThree.imageHeight).isEqualTo(276);
        assertThat(scaleThree.cols).isEqualTo(14);
        assertThat(scaleThree.rows).isEqualTo(10);
        assertThat(scaleThree.cellSize).isEqualTo(18);
        assertThat(scaleThree.cols * scaleThree.rows).isEqualTo(140);

        assertThat(scaleFour.imageWidth).isEqualTo(230);
        assertThat(scaleFour.imageHeight).isEqualTo(240);
        assertThat(scaleFour.cols).isEqualTo(12);
        assertThat(scaleFour.rows).isEqualTo(8);
        assertThat(scaleFour.cols * scaleFour.rows).isEqualTo(96);
    }

    @Test
    @DisplayName("Standard capacity is derived from logical screen size rather than a fixed FHD scale")
    void standardCapacityFollowsLogicalScreenSize() {
        RequesterLayout.Metrics scaleTwo = RequesterLayout.compute(960, 540, false, standard());
        RequesterLayout.Metrics scaleThree = RequesterLayout.compute(640, 360, false, standard());
        RequesterLayout.Metrics scaleFour = RequesterLayout.compute(480, 270, false, standard());

        assertThat(scaleTwo.cols).isEqualTo(14);
        assertThat(scaleTwo.rows).isEqualTo(10);
        assertThat(scaleThree.cols).isEqualTo(14);
        assertThat(scaleThree.rows).isEqualTo(10);
        assertThat(scaleFour.cols).isEqualTo(12);
        assertThat(scaleFour.rows).isEqualTo(8);
    }

    @Test
    @DisplayName("opening the Standard additional panel overlays it without changing grid capacity")
    void standardPopupOverlaysWithoutChangingCapacity() {
        RequesterLayout.Metrics closed = RequesterLayout.compute(480, 270, false, standard());
        RequesterLayout.Metrics open = RequesterLayout.compute(480, 270, true, standard());

        assertThat(open.imageWidth).isEqualTo(closed.imageWidth);
        assertThat(open.imageHeight).isEqualTo(closed.imageHeight);
        assertThat(open.cols).isEqualTo(closed.cols);
        assertThat(open.rows).isEqualTo(closed.rows);
        assertThat(open.footerHeight).isEqualTo(closed.footerHeight);
        assertThat(open.popupBounds).isNotNull();
        assertThat(closed.popupBounds).isNull();
        assertLayoutUsable("standard popup", open);
    }

    @Test
    @DisplayName("Standard degrades by reducing rows and columns instead of leaving the screen")
    void standardDegradesOnSmallScreens() {
        RequesterLayout.Metrics layout = RequesterLayout.compute(150, 188, false, standard());

        assertThat(layout.imageWidth).isLessThanOrEqualTo(146);
        assertThat(layout.imageHeight).isLessThanOrEqualTo(184);
        assertThat(layout.cols).isLessThan(9);
        assertThat(layout.rows).isLessThan(6);
        assertLayoutUsable("small standard", layout);
    }

    @Test
    @DisplayName("narrow Standard falls back to the multi-row large-chest panel")
    void narrowStandardFallsBackToMultiRowPanel() {
        RequesterLayout.Metrics layout = RequesterLayout.compute(427, 240, false, standard());

        assertThat(layout.imageWidth).isEqualTo(176);
        assertThat(layout.cols).isEqualTo(9);
        assertThat(layout.rows).isEqualTo(6);
        assertThat(layout.footerHeight).isEqualTo(96);
        assertThat(layout.control(RequesterLayout.Control.REFRESH)).isNull();
        assertThat(layout.control(RequesterLayout.Control.PRESETS)).isNull();
        assertLayoutUsable("fallback standard", layout);
    }

    @Test
    @DisplayName("compressed Standard reserves enough width for the maximum editable amount")
    void compressedStandardAmountBoxSupportsSevenDigits() {
        RequesterLayout.Metrics layout = RequesterLayout.compute(480, 270, false, standard());

        assertThat(layout.control(RequesterLayout.Control.AMOUNT_BOX).width()).isGreaterThanOrEqualTo(50);
    }

    @Test
    @DisplayName("all controls stay inside the GUI and do not overlap across resolutions and GUI scales")
    void controlsStayInsideAndDoNotOverlapAcrossResolutions() {
        List<LogicalScreen> screens = new ArrayList<>();
        int[][] resolutions = {
            {1280, 720},
            {1600, 900},
            {1920, 1080},
            {2560, 1440},
            {3840, 2160},
            {3440, 1440}
        };
        for (int[] resolution : resolutions) {
            for (int scale = 1; scale <= 4; scale++) {
                screens.add(new LogicalScreen(
                        resolution[0] + "x" + resolution[1] + " scale " + scale,
                        ceilDiv(resolution[0], scale), ceilDiv(resolution[1], scale)));
            }
        }
        screens.add(new LogicalScreen("1280x720 auto", 427, 240));
        screens.add(new LogicalScreen("1920x1080 auto", 480, 270));
        screens.add(new LogicalScreen("2560x1440 auto", 427, 240));
        screens.add(new LogicalScreen("3840x2160 auto", 427, 240));
        screens.add(new LogicalScreen("dynamic narrow", 320, 240));
        screens.add(new LogicalScreen("dynamic wide", 900, 500));

        for (LogicalScreen screen : screens) {
            for (boolean popupOpen : new boolean[] {false, true}) {
                for (RequesterLayoutSettings.Mode mode : RequesterLayoutSettings.Mode.values()) {
                    RequesterLayout.Metrics layout = RequesterLayout.compute(screen.width(), screen.height(), popupOpen,
                            new RequesterLayoutSettings(mode, 640, 400));
                    assertLayoutUsable(screen + (popupOpen ? " popup" : "") + " " + mode, layout);
                }
            }
        }
    }

    @Test
    @DisplayName("window resizing recalculates capacity without leaving controls outside")
    void dynamicResizeRecalculatesLayout() {
        int[][] sizes = {
            {480, 270},
            {640, 360},
            {427, 240},
            {960, 540},
            {480, 270}
        };
        for (int[] size : sizes) {
            for (RequesterLayoutSettings.Mode mode : RequesterLayoutSettings.Mode.values()) {
                RequesterLayoutSettings settings = new RequesterLayoutSettings(mode, 640, 400);
                assertLayoutUsable(size[0] + "x" + size[1] + " " + mode,
                        RequesterLayout.compute(size[0], size[1], false, settings));
                assertLayoutUsable(size[0] + "x" + size[1] + " popup " + mode,
                        RequesterLayout.compute(size[0], size[1], true, settings));
            }
        }
    }

    @Test
    @DisplayName("narrow dynamic layout exposes selection details through a tooltip")
    void narrowSelectionDetailsUseTooltipFallback() {
        RequesterLayout.Metrics narrow = RequesterLayout.compute(260, 240, false, custom(640, 400));
        RequesterLayout.Metrics compact = RequesterLayout.compute(480, 270, false, fullscreen());
        RequesterLayout.Metrics spacious = RequesterLayout.compute(640, 360, false, fullscreen());

        assertThat(narrow.style).isEqualTo(RequesterLayout.Style.NARROW);
        assertThat(narrow.selectionText.width()).isLessThanOrEqualTo(0);
        assertThat(narrow.selectionInfoMode).isEqualTo(RequesterLayout.SelectionInfoMode.TOOLTIP);
        assertThat(compact.selectionInfoMode).isEqualTo(RequesterLayout.SelectionInfoMode.TEXT);
        assertThat(spacious.selectionInfoMode).isEqualTo(RequesterLayout.SelectionInfoMode.TEXT);
    }

    @Test
    @DisplayName("the final partial page is reported as the last page at maximum scroll")
    void finalPartialPageNumberIsConsistent() {
        int cols = 20;
        int rows = 2;
        int itemCount = 294;
        int maxScroll = RequesterLayout.maxScrollRows(itemCount, cols, rows);

        assertThat(RequesterLayout.pageCount(itemCount, cols, rows)).isEqualTo(8);
        assertThat(RequesterLayout.currentPage(itemCount, cols, rows, maxScroll)).isEqualTo(8);
        assertThat(RequesterLayout.currentPage(itemCount, cols, rows, 0)).isEqualTo(1);
    }

    @Test
    @DisplayName("Fullscreen mode preserves the uncapped dynamic layout")
    void fullscreenModePreservesUncappedLayout() {
        RequesterLayout.Metrics scaleTwo = RequesterLayout.compute(960, 540, false, fullscreen());
        RequesterLayout.Metrics scaleOne = RequesterLayout.compute(1920, 1080, false, fullscreen());

        assertThat(scaleTwo.imageWidth).isEqualTo(948);
        assertThat(scaleTwo.imageHeight).isEqualTo(528);
        assertThat(scaleTwo.cols).isEqualTo(45);
        assertThat(scaleTwo.rows).isEqualTo(18);
        assertThat(scaleTwo.cols * scaleTwo.rows).isEqualTo(810);
        assertThat(scaleOne.cols).isEqualTo(93);
        assertThat(scaleOne.rows).isEqualTo(45);
        assertThat(scaleOne.cols * scaleOne.rows).isEqualTo(4185);
    }

    @Test
    @DisplayName("closing the additional panel returns its vertical space to the dynamic item grid")
    void closedPopupDoesNotReserveSpaceInDynamicLayouts() {
        RequesterLayout.Metrics closed = RequesterLayout.compute(480, 270, false, fullscreen());
        RequesterLayout.Metrics open = RequesterLayout.compute(480, 270, true, fullscreen());

        assertThat(closed.footerHeight).isLessThan(open.footerHeight);
        assertThat(closed.rows).isGreaterThanOrEqualTo(open.rows);
        assertThat(closed.cols * closed.rows).isGreaterThan(open.cols * open.rows);
    }

    @Test
    @DisplayName("Custom mode applies width and height limits independently")
    void customModeAppliesIndependentLimits() {
        RequesterLayout.Metrics narrow = RequesterLayout.compute(960, 540, false, custom(500, 400));
        RequesterLayout.Metrics shortLayout = RequesterLayout.compute(960, 540, false, custom(640, 300));

        assertThat(narrow.imageWidth).isEqualTo(500);
        assertThat(narrow.imageHeight).isEqualTo(400);
        assertThat(shortLayout.imageWidth).isEqualTo(640);
        assertThat(shortLayout.imageHeight).isEqualTo(300);
    }

    @Test
    @DisplayName("Custom mode applies minimum, intermediate, maximum, and independent boundary values")
    void customBoundaryAndIntermediateSizesApplyIndependently() {
        int[][] sizes = {
            {200, 160},
            {200, 4096},
            {4096, 160},
            {4096, 4096},
            {500, 300}
        };
        for (int[] size : sizes) {
            RequesterLayout.Metrics layout = RequesterLayout.compute(5000, 5000, false, custom(size[0], size[1]));
            assertThat(layout.imageWidth).as("custom width " + size[0] + "x" + size[1]).isEqualTo(size[0]);
            assertThat(layout.imageHeight).as("custom height " + size[0] + "x" + size[1]).isEqualTo(size[1]);
        }
    }

    @Test
    @DisplayName("page and scroll calculations stay consistent when capacity changes")
    void pageAndScrollCalculationsStayConsistentAcrossCapacities() {
        int itemCount = 1000;
        int[][] capacities = {{30, 12}, {45, 18}, {22, 7}, {29, 9}, {2, 1}};
        for (int[] capacity : capacities) {
            int cols = capacity[0];
            int rows = capacity[1];
            int pageCount = RequesterLayout.pageCount(itemCount, cols, rows);
            int maxScroll = RequesterLayout.maxScrollRows(itemCount, cols, rows);
            assertThat(RequesterLayout.currentPage(itemCount, cols, rows, 0)).isEqualTo(1);
            assertThat(RequesterLayout.currentPage(itemCount, cols, rows, maxScroll)).isEqualTo(pageCount);
            assertThat(maxScroll).isLessThanOrEqualTo((itemCount + cols - 1) / cols);
        }
    }

    private static RequesterLayoutSettings standard() {
        return new RequesterLayoutSettings(RequesterLayoutSettings.Mode.STANDARD, 640, 400);
    }

    private static RequesterLayoutSettings custom(int width, int height) {
        return new RequesterLayoutSettings(RequesterLayoutSettings.Mode.CUSTOM, width, height);
    }

    private static RequesterLayoutSettings fullscreen() {
        return new RequesterLayoutSettings(RequesterLayoutSettings.Mode.FULLSCREEN, 640, 400);
    }

    private static void assertLayoutUsable(String label, RequesterLayout.Metrics layout) {
        assertThat(layout.imageWidth).as(label + " width").isPositive();
        assertThat(layout.imageHeight).as(label + " height").isPositive();
        assertThat(layout.cols).as(label + " cols").isGreaterThanOrEqualTo(1);
        assertThat(layout.rows).as(label + " rows").isGreaterThanOrEqualTo(1);
        assertThat(layout.listX + layout.cols * layout.cellSize)
                .as(label + " grid right")
                .isLessThanOrEqualTo(layout.imageWidth - 4);
        assertThat(layout.listY + layout.rows * layout.cellSize)
                .as(label + " grid bottom")
                .isLessThanOrEqualTo(layout.imageHeight - layout.footerHeight + layout.cellSize);

        List<Map.Entry<RequesterLayout.Control, RequesterLayout.Rect>> controls =
                new ArrayList<>(layout.controls().entrySet());
        for (Map.Entry<RequesterLayout.Control, RequesterLayout.Rect> entry : controls) {
            RequesterLayout.Rect rect = entry.getValue();
            assertThat(rect.x()).as(label + " " + entry.getKey() + " left").isGreaterThanOrEqualTo(0);
            assertThat(rect.y()).as(label + " " + entry.getKey() + " top").isGreaterThanOrEqualTo(0);
            assertThat(rect.right()).as(label + " " + entry.getKey() + " right").isLessThanOrEqualTo(layout.imageWidth);
            assertThat(rect.bottom()).as(label + " " + entry.getKey() + " bottom").isLessThanOrEqualTo(layout.imageHeight);
            assertThat(rect.width()).as(label + " " + entry.getKey() + " width").isPositive();
            assertThat(rect.height()).as(label + " " + entry.getKey() + " height").isPositive();
        }
        for (int i = 0; i < controls.size(); i++) {
            for (int j = i + 1; j < controls.size(); j++) {
                RequesterLayout.Rect first = controls.get(i).getValue();
                RequesterLayout.Rect second = controls.get(j).getValue();
                boolean standardOverlayOverlap = layout.popupBounds != null
                        && isStandardPopupControl(controls.get(i).getKey()) != isStandardPopupControl(controls.get(j).getKey());
                assertThat(first.intersects(second) && !standardOverlayOverlap)
                        .as(label + " overlap " + controls.get(i).getKey() + " / " + controls.get(j).getKey())
                        .isFalse();
            }
        }
        assertThat(layout.selectionSlot.right()).as(label + " selection slot right").isLessThanOrEqualTo(layout.imageWidth);
        assertThat(layout.selectionSlot.bottom()).as(label + " selection slot bottom").isLessThanOrEqualTo(layout.imageHeight);
        assertThat(layout.selectionText.right()).as(label + " selection text right").isLessThanOrEqualTo(layout.imageWidth);
        assertThat(layout.selectionText.bottom()).as(label + " selection text bottom").isLessThanOrEqualTo(layout.imageHeight);
    }


    private static boolean isStandardPopupControl(RequesterLayout.Control control) {
        return switch (control) {
            case MORE, REFRESH, PRESETS, POPUP_ADD_CART, POPUP_CART, POPUP_ORDERS, POPUP_HISTORY,
                    POPUP_FAVORITE, POPUP_PRESET_NAME, POPUP_SUBMIT_CART, POPUP_SAVE -> true;
            default -> false;
        };
    }

    private static int ceilDiv(int value, int divisor) {
        return (value + divisor - 1) / divisor;
    }

    private record LogicalScreen(String label, int width, int height) {
        @Override
        public String toString() {
            return label;
        }
    }
}

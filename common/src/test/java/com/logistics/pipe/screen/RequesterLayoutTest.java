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
    @DisplayName("FHD auto-scale logical space uses the compact layout and shows over 100 types per page")
    void fullHdAutoScaleCapacity() {
        RequesterLayout.Metrics layout = RequesterLayout.compute(480, 270, false);

        assertThat(layout.style).isEqualTo(RequesterLayout.Style.COMPACT);
        assertThat(layout.cols).isGreaterThanOrEqualTo(20);
        assertThat(layout.rows).isGreaterThanOrEqualTo(6);
        assertThat(layout.cols * layout.rows).isGreaterThanOrEqualTo(100);
    }

    @Test
    @DisplayName("FHD at GUI scale 3 keeps the spacious legacy layout and is not capped at eight rows")
    void fullHdScaleThreeKeepsLegacyLayout() {
        RequesterLayout.Metrics layout = RequesterLayout.compute(640, 360, false);

        assertThat(layout.style).isEqualTo(RequesterLayout.Style.SPACIOUS);
        assertThat(layout.rows).isGreaterThan(8);
        assertThat(layout.cols * layout.rows).isGreaterThan(160);
    }

    @Test
    @DisplayName("closing the additional panel returns its vertical space to the item grid")
    void closedPopupDoesNotReserveSpace() {
        RequesterLayout.Metrics closed = RequesterLayout.compute(480, 270, false);
        RequesterLayout.Metrics open = RequesterLayout.compute(480, 270, true);

        assertThat(closed.footerHeight).isLessThan(open.footerHeight);
        assertThat(closed.rows).isGreaterThanOrEqualTo(open.rows);
        assertThat(closed.cols * closed.rows).isGreaterThan(open.cols * open.rows);
    }

    @Test
    @DisplayName("all controls stay inside the GUI and do not overlap across resolutions and GUI scales")
    void controlsStayInsideAndDoNotOverlapAcrossResolutions() {
        List<LogicalScreen> screens = new ArrayList<>();
        int[][] resolutions = {
            {1280, 720},
            {1920, 1080},
            {2560, 1440},
            {3840, 2160}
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
                RequesterLayout.Metrics layout = RequesterLayout.compute(screen.width(), screen.height(), popupOpen);
                assertLayoutUsable(screen + (popupOpen ? " popup" : ""), layout);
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
            assertLayoutUsable(size[0] + "x" + size[1], RequesterLayout.compute(size[0], size[1], false));
            assertLayoutUsable(size[0] + "x" + size[1] + " popup", RequesterLayout.compute(size[0], size[1], true));
        }
    }

    @Test
    @DisplayName("narrow layout exposes selection details through a tooltip without reducing wider layout capacity")
    void narrowSelectionDetailsUseTooltipFallback() {
        RequesterLayout.Metrics narrow = RequesterLayout.compute(260, 240, false);
        RequesterLayout.Metrics compact = RequesterLayout.compute(480, 270, false);
        RequesterLayout.Metrics spacious = RequesterLayout.compute(640, 360, false);

        assertThat(narrow.style).isEqualTo(RequesterLayout.Style.NARROW);
        assertThat(narrow.selectionText.width()).isLessThanOrEqualTo(0);
        assertThat(narrow.selectionInfoMode).isEqualTo(RequesterLayout.SelectionInfoMode.TOOLTIP);
        assertThat(compact.selectionInfoMode).isEqualTo(RequesterLayout.SelectionInfoMode.TEXT);
        assertThat(spacious.selectionInfoMode).isEqualTo(RequesterLayout.SelectionInfoMode.TEXT);
        assertThat(compact.cols * compact.rows).isGreaterThanOrEqualTo(100);
        assertThat(spacious.rows).isGreaterThan(8);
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

    private static void assertLayoutUsable(String label, RequesterLayout.Metrics layout) {
        assertThat(layout.imageWidth).as(label + " width").isPositive();
        assertThat(layout.imageHeight).as(label + " height").isPositive();
        assertThat(layout.cols).as(label + " cols").isGreaterThanOrEqualTo(2);
        assertThat(layout.rows).as(label + " rows").isGreaterThanOrEqualTo(1);
        assertThat(layout.listX + layout.cols * RequesterLayout.CELL)
                .as(label + " grid right")
                .isLessThanOrEqualTo(layout.imageWidth - 8);
        assertThat(layout.listY + layout.rows * RequesterLayout.CELL)
                .as(label + " grid bottom")
                .isLessThanOrEqualTo(layout.imageHeight - layout.footerHeight + RequesterLayout.CELL);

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
                assertThat(first.intersects(second))
                        .as(label + " overlap " + controls.get(i).getKey() + " / " + controls.get(j).getKey())
                        .isFalse();
            }
        }
        assertThat(layout.selectionSlot.right()).as(label + " selection slot right").isLessThanOrEqualTo(layout.imageWidth);
        assertThat(layout.selectionSlot.bottom()).as(label + " selection slot bottom").isLessThanOrEqualTo(layout.imageHeight);
        assertThat(layout.selectionText.right()).as(label + " selection text right").isLessThanOrEqualTo(layout.imageWidth);
        assertThat(layout.selectionText.bottom()).as(label + " selection text bottom").isLessThanOrEqualTo(layout.imageHeight);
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

package com.logistics.pipe.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Requester settings layout")
class RequesterSettingsLayoutTest {
    @Test
    @DisplayName("settings panel is independent from a minimum-size custom requester GUI")
    void settingsPanelIsIndependentFromCustomRequesterSize() {
        RequesterLayout.Metrics requester = RequesterLayout.compute(960, 540, false,
                new RequesterLayoutSettings(RequesterLayoutSettings.Mode.CUSTOM, 200, 160));
        RequesterSettingsLayout.Metrics settings = RequesterSettingsLayout.compute(960, 540);

        assertThat(requester.imageWidth).isEqualTo(200);
        assertThat(requester.imageHeight).isEqualTo(160);
        assertThat(settings.width()).isEqualTo(RequesterSettingsLayout.PREFERRED_WIDTH);
        assertThat(settings.height()).isEqualTo(RequesterSettingsLayout.PREFERRED_HEIGHT);
        assertThat(settings.width()).isGreaterThan(requester.imageWidth);
    }

    @Test
    @DisplayName("all settings widgets stay inside the screen and panel without overlapping")
    void settingsWidgetsStayInsideAndDoNotOverlap() {
        List<LogicalScreen> screens = new ArrayList<>();
        int[][] resolutions = {
            {1280, 720},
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
            assertSettingsLayoutUsable(screen.toString(), screen.width(), screen.height());
        }
    }

    private static void assertSettingsLayoutUsable(String label, int screenWidth, int screenHeight) {
        RequesterSettingsLayout.Metrics metrics = RequesterSettingsLayout.compute(screenWidth, screenHeight);
        assertThat(metrics.x()).as(label + " panel left").isGreaterThanOrEqualTo(0);
        assertThat(metrics.y()).as(label + " panel top").isGreaterThanOrEqualTo(0);
        assertThat(metrics.x() + metrics.width()).as(label + " panel right").isLessThanOrEqualTo(screenWidth);
        assertThat(metrics.y() + metrics.height()).as(label + " panel bottom").isLessThanOrEqualTo(screenHeight);

        List<RequesterLayout.Rect> widgets = metrics.widgets();
        for (int i = 0; i < widgets.size(); i++) {
            RequesterLayout.Rect rect = widgets.get(i);
            assertThat(rect.x()).as(label + " widget " + i + " left").isGreaterThanOrEqualTo(metrics.x());
            assertThat(rect.y()).as(label + " widget " + i + " top").isGreaterThanOrEqualTo(metrics.y());
            assertThat(rect.right()).as(label + " widget " + i + " right").isLessThanOrEqualTo(metrics.x() + metrics.width());
            assertThat(rect.bottom()).as(label + " widget " + i + " bottom").isLessThanOrEqualTo(metrics.y() + metrics.height());
            assertThat(rect.width()).as(label + " widget " + i + " width").isPositive();
            assertThat(rect.height()).as(label + " widget " + i + " height").isPositive();
            for (int j = i + 1; j < widgets.size(); j++) {
                assertThat(rect.intersects(widgets.get(j)))
                        .as(label + " overlap " + i + " / " + j)
                        .isFalse();
            }
        }
        assertThat(metrics.hintY() + 8).as(label + " hint bottom").isLessThanOrEqualTo(metrics.y() + metrics.height());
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

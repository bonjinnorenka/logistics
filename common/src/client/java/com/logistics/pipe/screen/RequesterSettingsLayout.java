package com.logistics.pipe.screen;

/** Independent centered layout for the requester display-settings panel, in logical pixels. */
public final class RequesterSettingsLayout {
    public static final int PREFERRED_WIDTH = 360;
    public static final int PREFERRED_HEIGHT = 150;
    private static final int SCREEN_MARGIN = 6;

    private RequesterSettingsLayout() {}

    public record Metrics(
            int x,
            int y,
            int width,
            int height,
            RequesterLayout.Rect back,
            RequesterLayout.Rect mode,
            RequesterLayout.Rect reset,
            RequesterLayout.Rect widthBox,
            RequesterLayout.Rect heightBox,
            int titleX,
            int titleY,
            int widthLabelX,
            int widthLabelY,
            int heightLabelX,
            int heightLabelY,
            int rangeX,
            int rangeY,
            int hintX,
            int hintY,
            int textWidth) {
        public java.util.List<RequesterLayout.Rect> widgets() {
            return java.util.List.of(back, mode, reset, widthBox, heightBox);
        }
    }

    public static Metrics compute(int screenWidth, int screenHeight) {
        int panelWidth = Math.min(PREFERRED_WIDTH, screenWidth - SCREEN_MARGIN * 2);
        int panelHeight = Math.min(PREFERRED_HEIGHT, screenHeight - SCREEN_MARGIN * 2);
        int x = (screenWidth - panelWidth) / 2;
        int y = (screenHeight - panelHeight) / 2;

        boolean compact = panelWidth < 300;
        int controlY = compact ? y + 66 : y + 48;
        int rangeY = compact ? y + 122 : y + 104;
        int inputWidth = Math.max(24, Math.min(64, panelWidth - 110));

        RequesterLayout.Rect back = new RequesterLayout.Rect(x + 8, y + 22, 20, 16);
        RequesterLayout.Rect mode = new RequesterLayout.Rect(
                x + 34, y + 22, Math.max(48, Math.min(150, panelWidth - 42)), 16);
        RequesterLayout.Rect reset = compact
                ? new RequesterLayout.Rect(x + 8, y + 42, 80, 16)
                : new RequesterLayout.Rect(x + panelWidth - 90, y + 22, 80, 16);
        RequesterLayout.Rect widthBox = new RequesterLayout.Rect(x + 100, controlY, inputWidth, 16);
        RequesterLayout.Rect heightBox = new RequesterLayout.Rect(x + 100, controlY + 24, inputWidth, 16);

        return new Metrics(
                x,
                y,
                panelWidth,
                panelHeight,
                back,
                mode,
                reset,
                widthBox,
                heightBox,
                x + 10,
                y + 8,
                x + 10,
                controlY + 5,
                x + 10,
                controlY + 29,
                x + 10,
                rangeY,
                x + 10,
                rangeY + 12,
                panelWidth - 20);
    }
}

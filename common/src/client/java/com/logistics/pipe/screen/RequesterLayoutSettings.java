package com.logistics.pipe.screen;

/** Client-side maximum size preference for the requester GUI, in logical pixels. */
public record RequesterLayoutSettings(Mode mode, int customMaxWidth, int customMaxHeight) {
    public static final int DEFAULT_MAX_WIDTH = 640;
    public static final int DEFAULT_MAX_HEIGHT = 400;
    public static final int MIN_CUSTOM_WIDTH = 200;
    public static final int MIN_CUSTOM_HEIGHT = 160;
    public static final int MAX_CUSTOM_WIDTH = 4096;
    public static final int MAX_CUSTOM_HEIGHT = 4096;
    public static final RequesterLayoutSettings DEFAULT = new RequesterLayoutSettings(
            Mode.STANDARD, DEFAULT_MAX_WIDTH, DEFAULT_MAX_HEIGHT);

    public enum Mode { STANDARD, CUSTOM, FULLSCREEN }

    public RequesterLayoutSettings {
        if (mode == null) mode = Mode.STANDARD;
        customMaxWidth = clampCustomWidth(customMaxWidth);
        customMaxHeight = clampCustomHeight(customMaxHeight);
    }

    public static RequesterLayoutSettings defaults() {
        return DEFAULT;
    }

    public static int clampCustomWidth(int width) {
        return Math.max(MIN_CUSTOM_WIDTH, Math.min(MAX_CUSTOM_WIDTH, width));
    }

    public static int clampCustomHeight(int height) {
        return Math.max(MIN_CUSTOM_HEIGHT, Math.min(MAX_CUSTOM_HEIGHT, height));
    }

    public static boolean isValidCustomWidth(int width) {
        return width >= MIN_CUSTOM_WIDTH && width <= MAX_CUSTOM_WIDTH;
    }

    public static boolean isValidCustomHeight(int height) {
        return height >= MIN_CUSTOM_HEIGHT && height <= MAX_CUSTOM_HEIGHT;
    }

    public int effectiveMaxWidth() {
        return switch (mode) {
            case STANDARD -> DEFAULT_MAX_WIDTH;
            case CUSTOM -> customMaxWidth;
            case FULLSCREEN -> Integer.MAX_VALUE;
        };
    }

    public int effectiveMaxHeight() {
        return switch (mode) {
            case STANDARD -> DEFAULT_MAX_HEIGHT;
            case CUSTOM -> customMaxHeight;
            case FULLSCREEN -> Integer.MAX_VALUE;
        };
    }

    public RequesterLayoutSettings withMode(Mode newMode) {
        return new RequesterLayoutSettings(newMode, customMaxWidth, customMaxHeight);
    }

    public RequesterLayoutSettings withCustomSize(int width, int height) {
        return new RequesterLayoutSettings(Mode.CUSTOM, width, height);
    }

    public static Mode parseMode(Object value) {
        if (value instanceof String text) {
            try {
                return Mode.valueOf(text.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return Mode.STANDARD;
    }
}

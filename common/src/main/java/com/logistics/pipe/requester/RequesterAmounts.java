package com.logistics.pipe.requester;

/** Count formatting and validation shared by the requester screen and tests. */
public final class RequesterAmounts {
    public static final int MAX_REQUEST = 576;

    private RequesterAmounts() {}

    public static int clamp(int amount) {
        return Math.max(1, Math.min(MAX_REQUEST, amount));
    }

    public static int parse(String text, int fallback) {
        try {
            return clamp(Integer.parseInt(text));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Compact stock display. Values below 1000 stay exact; larger values use at most one decimal. */
    public static String formatStock(long amount) {
        amount = Math.max(0L, amount);
        if (amount < 1000) return String.valueOf(amount);
        if (amount < 1_000_000) return compact(amount, 1_000, "K");
        if (amount < 1_000_000_000) return compact(amount, 1_000_000, "M");
        return compact(amount, 1_000_000_000, "B");
    }

    private static String compact(long amount, long unit, String suffix) {
        long whole = amount / unit;
        if (whole >= 100) return whole + suffix;
        long tenths = (amount % unit) / (unit / 10);
        return tenths == 0 ? whole + suffix : whole + "." + tenths + suffix;
    }

    public static String stackText(int amount, int maxStackSize) {
        int size = Math.max(1, maxStackSize);
        long stacks = amount / size;
        long rest = amount % size;
        return rest == 0 ? stacks + "st" : stacks + "st+" + rest;
    }
}

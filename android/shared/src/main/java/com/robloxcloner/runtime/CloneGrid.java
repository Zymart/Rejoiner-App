package com.robloxcloner.runtime;

/** Shared geometry for the host and the floating game windows. */
public final class CloneGrid {
    private CloneGrid() {}

    // Keep title bars usable on phones where the system won't apply 720dp scaling.
    public static float layoutDensity(int width, int height, float density) {
        return Math.min(density, Math.max(0.75f, Math.min(width, height) / 720f));
    }

    public static int header(float density) {
        return Math.max(18, Math.round(26f * density));
    }

    public static final class Tile {
        public final int left, top, right, bottom;

        Tile(int x, int y, int w, int h) {
            left = x;
            top = y;
            right = x + w;
            bottom = y + h;
        }
    }

    /** Default portrait layout is one stack, in slot order. */
    public static Tile tile(boolean portrait, int left, int top, int right, int bottom,
                            float density, int index, int count) {
        int columns = portrait || count <= 1 ? 1 : (count <= 4 ? 2 : 3);
        return arrange(left, top, right, bottom, density, index, count, columns);
    }

    /** Fit the game surface to 16:9. Its title bar sits outside the game. */
    public static Tile arrange(int left, int top, int right, int bottom, float density,
                               int index, int count, int columns) {
        count = Math.max(1, count);
        columns = Math.max(1, Math.min(columns, count));
        int rows = (count + columns - 1) / columns;
        int bar = header(density);
        int gap = Math.max(3, Math.round(4f * density));
        int maxW = Math.max(1, (right - left - gap * (columns - 1)) / columns);
        int maxH = Math.max(1, (bottom - top - gap * (rows - 1)) / rows - bar);
        int w = Math.min(maxW, Math.round(maxH * 16f / 9f));
        int h = Math.max(1, Math.min(maxH, Math.round(w * 9f / 16f)));
        int slot = Math.max(0, index) % count;
        int x = left + (slot % columns) * (maxW + gap) + (maxW - w) / 2;
        int y = top + (slot / columns) * (h + bar + gap) + bar;
        return new Tile(x, y, w, h);
    }
}

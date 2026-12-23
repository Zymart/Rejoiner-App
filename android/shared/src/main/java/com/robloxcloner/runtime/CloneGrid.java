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

    /** A letterboxed game can be far from the requested slot while Android rotates. */
    public static boolean isVisibleWindow(int x, int y, int width, int height,
                                          int screenWidth, int screenHeight, int bar) {
        return x >= 0 && y >= 0 && width > 0 && height > 0
                && x + width <= screenWidth + 1 && y + height <= screenHeight + 1
                && height <= screenHeight - bar;
    }

    /** Fill down in portrait and across in landscape. Keep the title outside the game. */
    public static Tile tile(boolean portrait, int left, int top, int right, int bottom,
                            float density, int index, int count) {
        count = Math.max(1, count);
        int major = (int) Math.ceil(Math.sqrt(count));
        int minor = (count + major - 1) / major;
        int slot = Math.max(0, Math.min(index, count - 1));
        int row = slot / major;
        int col = slot % major;
        return fit(left, top, right, bottom, density, portrait ? row : col, portrait ? col : row,
                portrait ? minor : major, portrait ? major : minor, portrait ? 9f / 16f : 16f / 9f);
    }

    /** Manual presets keep the requested column count and row order. */
    public static Tile arrange(int left, int top, int right, int bottom, float density,
                               int index, int count, int columns) {
        count = Math.max(1, count);
        columns = Math.max(1, Math.min(columns, count));
        int rows = (count + columns - 1) / columns;
        int slot = Math.max(0, Math.min(index, count - 1));
        return fit(left, top, right, bottom, density, slot % columns, slot / columns,
                columns, rows, 16f / 9f);
    }

    private static Tile fit(int left, int top, int right, int bottom, float density,
                            int col, int row, int columns, int rows, float aspect) {
        int bar = header(density);
        int gap = Math.max(3, Math.round(4f * density));
        int maxW = Math.max(1, (right - left - gap * (columns - 1)) / columns);
        int maxH = Math.max(1, (bottom - top - gap * (rows - 1)) / rows - bar);
        int w = Math.max(1, Math.min(maxW, Math.round(maxH * aspect)));
        int h = Math.max(1, Math.min(maxH, Math.round(maxW / aspect)));
        int x = left + col * (maxW + gap) + (maxW - w) / 2;
        int y = top + row * (h + bar + gap) + bar;
        return new Tile(x, y, w, h);
    }
}

package com.robloxcloner.runtime;

/** Pixel geometry shared by Rejoiner and the floating window runtime. */
public final class CloneGrid {
    private CloneGrid() {}

    public static int portraitRotation(int width, int height, int rotation) {
        // Rotation zero can be landscape on a tablet. Preserve a live portrait orientation.
        if (width <= height) return rotation;
        return (rotation % 2 == 0) ? 1 : 0;
    }

    public static int header(float density) {
        return Math.max(26, Math.round(32f * density));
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

    /** Edges exclude system bars, cutouts and outer margins. Tile excludes the title bar. */
    public static Tile tile(boolean portrait, int left, int top, int right, int bottom,
                            float density, int index, int count) {
        int width = Math.max(1, right - left);
        int height = Math.max(1, bottom - top);
        int bar = header(density);
        if (count <= 1) {
            int w = Math.round(width * 0.78f);
            int h = Math.round((height - bar) * 0.76f);
            return new Tile(left + (width - w) / 2, top + bar + (height - bar - h) / 2, w, h);
        }

        int cols = portrait ? (count <= 2 ? 1 : 2) : (count <= 4 ? 2 : 3);
        int rows = (count + cols - 1) / cols;
        int gap = Math.max(6, Math.round(6f * density));
        int cellWidth = (width - gap * (cols - 1)) / cols;
        int rowHeight = (height - gap * (rows - 1)) / rows;
        int slot = Math.max(0, index) % count;
        return new Tile(left + (slot % cols) * (cellWidth + gap),
                top + (slot / cols) * (rowHeight + gap) + bar,
                Math.max(1, cellWidth), Math.max(1, rowHeight - bar));
    }
}

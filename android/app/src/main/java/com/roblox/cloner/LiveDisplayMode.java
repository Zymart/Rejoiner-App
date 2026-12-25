package com.roblox.cloner;

/** Resolution and density must travel together, including while Eco hides the full mode. */
final class LiveDisplayMode {
    static final LiveDisplayMode FAST = new LiveDisplayMode(640, 360, 120);
    static final LiveDisplayMode SD = new LiveDisplayMode(960, 540, 180);
    static final LiveDisplayMode HOME = new LiveDisplayMode(1080, 1920, 320);
    private static final LiveDisplayMode COMPACT_HOME = new LiveDisplayMode(720, 1280, 240);
    private static final LiveDisplayMode ECO_GAME = new LiveDisplayMode(320, 180, 100);
    private static final LiveDisplayMode ECO_HOME = new LiveDisplayMode(180, 320, 100);

    final int width;
    final int height;
    final int dpi;

    LiveDisplayMode(int width, int height, int dpi) {
        this.width = width;
        this.height = height;
        this.dpi = dpi;
    }

    static LiveDisplayMode game(boolean optimized, LiveDisplayMode preference) {
        if (preference != null && preference.width > preference.height) return preference;
        return optimized ? FAST : SD;
    }

    // Keep a natural portrait panel for the entire automatic session. Android
    // can then rotate its contents in either direction without changing the
    // meaning of ROTATION_0. A game link selects quality, never orientation.
    static LiveDisplayMode automatic(boolean gameLink, boolean optimized, int fallbackDpi,
                                     LiveDisplayMode preference, int rotation) {
        if (gameLink || swapsAxes(rotation)) {
            LiveDisplayMode quality = game(optimized, preference);
            return new LiveDisplayMode(quality.height, quality.width, quality.dpi);
        }
        // Some phones use the host density for the verification WebView. Keep at
        // least the 411dp that 1080px provides at SeaPhone's 420dpi fallback.
        return optimized && fallbackDpi > 0 && fallbackDpi <= 280 ? COMPACT_HOME : HOME;
    }

    LiveDisplayMode render(boolean eco) {
        if (!eco) return this;
        return width > height ? ECO_GAME : ECO_HOME;
    }

    boolean matches(LiveDisplayMode other) {
        return width == other.width && height == other.height && dpi == other.dpi;
    }

    static boolean swapsAxes(int rotation) {
        return (rotation & 1) != 0;
    }

    static int textureTurns(int rotation) {
        // Android rotates the pixels clockwise. Undo that inside the texture,
        // leaving the touch listener in Android's logical coordinate space.
        return (4 - rotation) & 3;
    }

    int logicalWidth(int rotation) {
        return swapsAxes(rotation) ? height : width;
    }

    int logicalHeight(int rotation) {
        return swapsAxes(rotation) ? width : height;
    }
}

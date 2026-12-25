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

    static LiveDisplayMode launch(boolean gameLink, boolean optimized, int fallbackDpi,
                                  LiveDisplayMode preference) {
        if (gameLink) return game(optimized, preference);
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

    boolean isLandscapeToggle(LiveDisplayMode request) {
        // The Live toolbar sends SD for the rotate button. From landscape
        // the same request is an explicit quality selection instead.
        return width < height && request.matches(SD);
    }
}

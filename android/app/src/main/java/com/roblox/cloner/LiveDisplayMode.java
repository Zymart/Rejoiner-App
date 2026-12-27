package com.roblox.cloner;

/** Resolution and density must travel together, including while Eco hides the full mode. */
final class LiveDisplayMode {
    // LITE and FAST have the same logical 853x480dp layout. Keeping density
    // proportional avoids changing button sizes just to save GPU work.
    static final LiveDisplayMode LITE = new LiveDisplayMode(512, 288, 96);
    static final LiveDisplayMode FAST = new LiveDisplayMode(640, 360, 120);
    static final LiveDisplayMode SD = new LiveDisplayMode(960, 540, 180);
    static final LiveDisplayMode HOME = new LiveDisplayMode(1080, 1920, 320);
    private static final LiveDisplayMode COMPACT_HOME = new LiveDisplayMode(720, 1280, 240);
    private static final LiveDisplayMode MEDIUM_HOME = new LiveDisplayMode(864, 1536, 256);
    private static final LiveDisplayMode LARGE_HOME = new LiveDisplayMode(1008, 1792, 300);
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

    static boolean lowRamDevice(boolean systemLowRam, long totalBytes) {
        return systemLowRam || (totalBytes > 0 && totalBytes <= 4L * 1024 * 1024 * 1024);
    }

    static long restartDelayMs(boolean lowRam, int staggerSeconds) {
        // The rejoin monitor uses the same 10–180 second range for cold launches.
        return lowRam ? Math.max(10, Math.min(180, staggerSeconds)) * 1000L : 900L;
    }

    static LiveDisplayMode game(boolean optimized, LiveDisplayMode preference, boolean lowRam) {
        if (preference != null && preference.width > preference.height) return preference;
        if (!optimized) return SD;
        return lowRam ? LITE : FAST;
    }

    // Keep a natural portrait panel for the entire automatic session. Android
    // can then rotate its contents in either direction without changing the
    // meaning of ROTATION_0. A game link selects quality, never orientation.
    static LiveDisplayMode automatic(boolean gameLink, boolean optimized, int fallbackDpi,
                                     LiveDisplayMode preference, int rotation, boolean lowRam) {
        if (gameLink || swapsAxes(rotation)) {
            LiveDisplayMode quality = game(optimized, preference, lowRam);
            return new LiveDisplayMode(quality.height, quality.width, quality.dpi);
        }
        // Some phones use the host density for the verification WebView. Keep at
        // least the 411dp that 1080px provides at SeaPhone's 420dpi fallback.
        if (!optimized || fallbackDpi <= 0) return HOME;
        if (fallbackDpi <= 280) return COMPACT_HOME;
        if (lowRam && fallbackDpi <= 336) return MEDIUM_HOME;
        if (lowRam && fallbackDpi <= 392) return LARGE_HOME;
        return HOME;
    }

    static boolean validResize(int width, int height, int dpi) {
        // Keep the original minimum, with a single exception for the LITE preset.
        return (width >= 320 && height >= 320)
                || (width == LITE.width && height == LITE.height && dpi == LITE.dpi);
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

    // VirtualDisplay.resize uses natural buffer dimensions, while Display
    // reports the logical viewport after applying the current rotation.
    boolean matchesViewport(int rotation, int logicalWidth, int logicalHeight) {
        return logicalWidth(rotation) == logicalWidth && logicalHeight(rotation) == logicalHeight;
    }
}

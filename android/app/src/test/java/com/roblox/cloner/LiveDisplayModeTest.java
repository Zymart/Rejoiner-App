package com.roblox.cloner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LiveDisplayModeTest {
    private static void assertMode(LiveDisplayMode mode, int width, int height, int dpi) {
        assertEquals(width, mode.width);
        assertEquals(height, mode.height);
        assertEquals(dpi, mode.dpi);
    }

    private static void assertView(LiveDisplayMode mode, int angle, int width, int height, int turns) {
        assertEquals(width, mode.logicalWidth(angle));
        assertEquals(height, mode.logicalHeight(angle));
        assertEquals(turns, LiveDisplayMode.textureTurns(angle));
    }

    @Test public void directLinkDoesNotAssumeALandscapeGame() {
        LiveDisplayMode fast = LiveDisplayMode.automatic(true, true, 420, null, 0);
        assertMode(fast, 360, 640, 120);
        assertView(fast, 0, 360, 640, 0);
        assertView(fast, 1, 640, 360, 3);
        assertView(fast, 2, 360, 640, 2);
        assertView(fast, 3, 640, 360, 1);
        assertMode(LiveDisplayMode.automatic(true, false, 420, null, 0), 540, 960, 180);
    }

    @Test public void lobbyGameLobbyAndAnotherGameKeepNaturalPortrait() {
        for (int angle : new int[] {0, 1, 0, 3, 1, 2, 0}) {
            LiveDisplayMode current = LiveDisplayMode.automatic(false, true, 420, null, angle);
            assertTrue(current.width < current.height);
            if (angle == 1 || angle == 3) {
                assertMode(current, 360, 640, 120);
                assertView(current, angle, 640, 360, angle == 1 ? 3 : 1);
            } else {
                assertMode(current, 1080, 1920, 320);
                assertView(current, angle, 1080, 1920, angle);
            }
        }
    }

    @Test public void homeKeepsVerificationReadableAtFallbackDensity() {
        assertMode(LiveDisplayMode.automatic(false, true, 420, LiveDisplayMode.FAST, 0), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 0, null, 0), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 281, null, 0), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 280, null, 0), 720, 1280, 240);
        assertMode(LiveDisplayMode.automatic(false, false, 240, null, 0), 1080, 1920, 320);
    }

    @Test public void ecoCanTurnWithoutResizingAndRestoresTheFullQuality() {
        LiveDisplayMode home = LiveDisplayMode.automatic(false, true, 420, null, 0);
        LiveDisplayMode fast = LiveDisplayMode.automatic(false, true, 420, null, 1);
        assertTrue(home.render(true).matches(fast.render(true)));
        assertMode(home.render(true), 180, 320, 100);
        assertMode(home.render(false), 1080, 1920, 320);
        assertView(fast.render(true), 1, 320, 180, 3);
        assertView(fast.render(false), 1, 640, 360, 3);
        assertView(fast.render(false), 3, 640, 360, 1);
        assertMode(LiveDisplayMode.FAST.render(true), 320, 180, 100);
        assertMode(LiveDisplayMode.FAST.render(false), 640, 360, 120);
    }

    @Test public void qualityChoicesNeverLockTheOrientation() {
        LiveDisplayMode hd = new LiveDisplayMode(1280, 720, 220);
        assertSame(hd, LiveDisplayMode.game(true, hd));
        assertMode(LiveDisplayMode.automatic(false, true, 420, hd, 0), 1080, 1920, 320);
        assertView(LiveDisplayMode.automatic(true, true, 420, hd, 0), 0, 720, 1280, 0);
        assertView(LiveDisplayMode.automatic(false, true, 420, hd, 1), 1, 1280, 720, 3);
        assertView(LiveDisplayMode.automatic(false, false, 420, null, 3), 3, 960, 540, 1);
        assertMode(hd.render(true), 320, 180, 100);
        assertMode(hd.render(false), 1280, 720, 220);
    }

    @Test public void skipOnlyEquivalentDisplayConfigurations() {
        assertTrue(LiveDisplayMode.FAST.matches(new LiveDisplayMode(640, 360, 120)));
        assertFalse(LiveDisplayMode.FAST.matches(new LiveDisplayMode(640, 360, 160)));
        assertFalse(LiveDisplayMode.FAST.matches(new LiveDisplayMode(640, 1920, 120)));
        assertTrue(LiveDisplayMode.FAST.render(true).matches(LiveDisplayMode.SD.render(true)));
    }
}

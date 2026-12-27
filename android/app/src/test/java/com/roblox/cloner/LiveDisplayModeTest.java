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
        LiveDisplayMode fast = LiveDisplayMode.automatic(true, true, 420, null, 0, false);
        assertMode(fast, 360, 640, 120);
        assertView(fast, 0, 360, 640, 0);
        assertView(fast, 1, 640, 360, 3);
        assertView(fast, 2, 360, 640, 2);
        assertView(fast, 3, 640, 360, 1);
        assertMode(LiveDisplayMode.automatic(true, false, 420, null, 0, false), 540, 960, 180);
    }

    @Test public void lobbyGameLobbyAndAnotherGameKeepNaturalPortrait() {
        for (int angle : new int[] {0, 1, 0, 3, 1, 2, 0}) {
            LiveDisplayMode current = LiveDisplayMode.automatic(false, true, 420, null, angle, false);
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
        assertMode(LiveDisplayMode.automatic(false, true, 420, LiveDisplayMode.FAST, 0, false), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 0, null, 0, false), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 281, null, 0, false), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 280, null, 0, false), 720, 1280, 240);
        assertMode(LiveDisplayMode.automatic(false, false, 240, null, 0, false), 1080, 1920, 320);
    }

    @Test public void ecoCanTurnWithoutResizingAndRestoresTheFullQuality() {
        LiveDisplayMode home = LiveDisplayMode.automatic(false, true, 420, null, 0, false);
        LiveDisplayMode fast = LiveDisplayMode.automatic(false, true, 420, null, 1, false);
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
        assertSame(hd, LiveDisplayMode.game(true, hd, false));
        assertMode(LiveDisplayMode.automatic(false, true, 420, hd, 0, false), 1080, 1920, 320);
        assertView(LiveDisplayMode.automatic(true, true, 420, hd, 0, false), 0, 720, 1280, 0);
        assertView(LiveDisplayMode.automatic(false, true, 420, hd, 1, false), 1, 1280, 720, 3);
        assertView(LiveDisplayMode.automatic(false, false, 420, null, 3, false), 3, 960, 540, 1);
        assertMode(hd.render(true), 320, 180, 100);
        assertMode(hd.render(false), 1280, 720, 220);
    }

    @Test public void skipOnlyEquivalentDisplayConfigurations() {
        assertTrue(LiveDisplayMode.FAST.matches(new LiveDisplayMode(640, 360, 120)));
        assertFalse(LiveDisplayMode.FAST.matches(new LiveDisplayMode(640, 360, 160)));
        assertFalse(LiveDisplayMode.FAST.matches(new LiveDisplayMode(640, 1920, 120)));
        assertTrue(LiveDisplayMode.FAST.render(true).matches(LiveDisplayMode.SD.render(true)));
    }

    @Test public void lobbyToLandscapeWaitsForTheRotatedGameViewport() {
        LiveDisplayMode lite = LiveDisplayMode.automatic(false, true, 420, null, 1, true);
        for (int angle : new int[]{1, 3}) {
            assertFalse(lite.matchesViewport(angle, 1080, 1920));
            assertFalse(lite.matchesViewport(angle, 1920, 1080));
            assertFalse(lite.matchesViewport(angle, 288, 512));
            assertFalse(lite.matchesViewport(angle, 320, 180));
            assertTrue(lite.matchesViewport(angle, 512, 288));
        }
    }

    @Test public void viewportMatchingCoversEcoLobbyAndPortraitExperiences() {
        LiveDisplayMode portraitGame = LiveDisplayMode.automatic(true, true, 420, null, 0, true);
        LiveDisplayMode eco = portraitGame.render(true);
        assertTrue(eco.matchesViewport(3, 320, 180));
        assertFalse(eco.matchesViewport(3, 512, 288));
        for (int angle : new int[]{0, 2}) {
            assertTrue(eco.matchesViewport(angle, 180, 320));
            assertTrue(portraitGame.matchesViewport(angle, 288, 512));
            assertFalse(portraitGame.matchesViewport(angle, 512, 288));
            assertFalse(LiveDisplayMode.HOME.matchesViewport(angle, 288, 512));
            assertTrue(LiveDisplayMode.HOME.matchesViewport(angle, 1080, 1920));
        }
    }

    @Test public void lowRamProfileUsesTheAndroidFlagOrKnownMemoryUpToFourGiB() {
        long fourGiB = 4L * 1024 * 1024 * 1024;
        assertTrue(LiveDisplayMode.lowRamDevice(false, fourGiB));
        assertTrue(LiveDisplayMode.lowRamDevice(false, fourGiB - 1));
        assertTrue(LiveDisplayMode.lowRamDevice(true, fourGiB * 2));
        assertFalse(LiveDisplayMode.lowRamDevice(false, fourGiB + 1));
        assertFalse(LiveDisplayMode.lowRamDevice(false, 0));
        assertFalse(LiveDisplayMode.lowRamDevice(false, -1));
    }

    @Test public void liteIsSmallerButKeepsFastLogicalSizeAndRestoresFromEco() {
        LiveDisplayMode lite = LiveDisplayMode.automatic(true, true, 420, null, 0, true);
        assertMode(lite, 288, 512, 96);
        assertView(lite, 0, 288, 512, 0);
        assertView(lite, 1, 512, 288, 3);
        assertView(lite, 3, 512, 288, 1);
        assertEquals(LiveDisplayMode.FAST.width * lite.dpi, lite.height * LiveDisplayMode.FAST.dpi);
        assertEquals(LiveDisplayMode.FAST.height * lite.dpi, lite.width * LiveDisplayMode.FAST.dpi);
        assertTrue(lite.matches(LiveDisplayMode.automatic(false, true, 420, null, 1, true)));
        assertMode(lite.render(true), 180, 320, 100);
        assertMode(lite.render(false), 288, 512, 96);
    }

    @Test public void lowRamKeepsManualQualityAndOptimizationOptOut() {
        assertSame(LiveDisplayMode.SD, LiveDisplayMode.game(false, null, true));
        assertSame(LiveDisplayMode.FAST, LiveDisplayMode.game(true, LiveDisplayMode.FAST, true));
        assertSame(LiveDisplayMode.LITE, LiveDisplayMode.game(true, LiveDisplayMode.LITE, false));
        assertMode(LiveDisplayMode.automatic(true, false, 420, null, 0, true), 540, 960, 180);
        LiveDisplayMode hd = new LiveDisplayMode(1280, 720, 220);
        assertView(LiveDisplayMode.automatic(false, true, 420, hd, 1, true), 1, 1280, 720, 3);
        assertTrue(LiveDisplayMode.validResize(512, 288, 96));
        assertTrue(LiveDisplayMode.validResize(640, 360, 120));
        assertFalse(LiveDisplayMode.validResize(512, 288, 120));
        assertFalse(LiveDisplayMode.validResize(512, 287, 96));
        assertFalse(LiveDisplayMode.validResize(320, 180, 100));
    }

    @Test public void lowerMemoryLobbyPreservesTheVerificationWidth() {
        assertMode(LiveDisplayMode.automatic(false, true, 280, null, 0, true), 720, 1280, 240);
        assertMode(LiveDisplayMode.automatic(false, true, 336, null, 0, true), 864, 1536, 256);
        assertMode(LiveDisplayMode.automatic(false, true, 392, null, 0, true), 1008, 1792, 300);
        assertMode(LiveDisplayMode.automatic(false, true, 420, null, 0, true), 1080, 1920, 320);
        assertMode(LiveDisplayMode.automatic(false, true, 0, null, 0, true), 1080, 1920, 320);
        for (int dpi = 120; dpi <= 420; dpi++) {
            LiveDisplayMode home = LiveDisplayMode.automatic(false, true, dpi, null, 0, true);
            assertTrue(home.width * 160 / dpi >= 411);
            assertTrue(home.width * 160 / home.dpi >= 480);
            assertEquals(home.width * 16, home.height * 9);
        }
    }

    @Test public void lowRamBatchRestartsUseTheConfiguredCooldown() {
        assertEquals(10000L, LiveDisplayMode.restartDelayMs(true, 5));
        assertEquals(45000L, LiveDisplayMode.restartDelayMs(true, 45));
        assertEquals(180000L, LiveDisplayMode.restartDelayMs(true, Integer.MAX_VALUE));
        assertEquals(900L, LiveDisplayMode.restartDelayMs(false, 45));
    }
}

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

    @Test public void directJoinAndHomeTransitionChooseTheSameGameSize() {
        assertMode(LiveDisplayMode.launch(true, true, 420, null), 640, 360, 120);
        assertMode(LiveDisplayMode.game(true, null), 640, 360, 120);
        assertMode(LiveDisplayMode.launch(true, false, 420, null), 960, 540, 180);
        assertMode(LiveDisplayMode.game(false, null), 960, 540, 180);
    }

    @Test public void homeKeepsVerificationReadableAtFallbackDensity() {
        assertMode(LiveDisplayMode.launch(false, true, 420, LiveDisplayMode.FAST), 1080, 1920, 320);
        assertMode(LiveDisplayMode.launch(false, true, 0, null), 1080, 1920, 320);
        assertMode(LiveDisplayMode.launch(false, true, 281, null), 1080, 1920, 320);
        assertMode(LiveDisplayMode.launch(false, true, 280, null), 720, 1280, 240);
        assertMode(LiveDisplayMode.launch(false, false, 240, null), 1080, 1920, 320);
    }

    @Test public void ecoPreservesOrientationAndRestoresFullTupleIncluding360Height() {
        LiveDisplayMode home = LiveDisplayMode.launch(false, true, 420, null);
        assertMode(home.render(true), 180, 320, 100);
        assertMode(home.render(false), 1080, 1920, 320);
        LiveDisplayMode fast = LiveDisplayMode.launch(true, true, 420, null);
        assertMode(fast.render(true), 320, 180, 100);
        assertMode(fast.render(false), 640, 360, 120);
    }

    @Test public void rotateButtonAndQualitySelectorHaveDifferentSemantics() {
        LiveDisplayMode sd = new LiveDisplayMode(960, 540, 180);
        assertTrue(LiveDisplayMode.HOME.isLandscapeToggle(sd));
        assertFalse(LiveDisplayMode.FAST.isLandscapeToggle(sd));
        assertSame(sd, LiveDisplayMode.game(true, sd));
        LiveDisplayMode hd = new LiveDisplayMode(1280, 720, 220);
        assertSame(hd, LiveDisplayMode.launch(true, true, 420, hd));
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

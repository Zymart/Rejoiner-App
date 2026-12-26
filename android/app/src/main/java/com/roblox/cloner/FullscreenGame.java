package com.roblox.cloner;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recognize the focused Roblox window on the phone, never a Live preview. */
public final class FullscreenGame {
    private FullscreenGame() {}
    private static final Pattern DISPLAY = Pattern.compile("^Display: mDisplayId=(\\d+)\\b.*");
    private static final Pattern FOCUS = Pattern.compile(
        "^mCurrentFocus=Window\\{[^}]*\\s(com\\.roblox\\.[A-Za-z0-9_.]+)/[^}]+}.*");

    public static String phonePackage(String lines) {
        boolean primary = false;
        for (String line : lines.split("\n")) {
            String trimmed = line.trim();
            Matcher display = DISPLAY.matcher(trimmed);
            if (display.matches()) {
                primary = "0".equals(display.group(1));
            } else if (primary) {
                Matcher focus = FOCUS.matcher(trimmed);
                if (focus.matches()) return focus.group(1);
            }
        }
        return null;
    }
}

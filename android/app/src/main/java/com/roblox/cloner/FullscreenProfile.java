package com.roblox.cloner;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Natural display dimensions, independent of the current game rotation. */
public final class FullscreenProfile {
    private static final Pattern REPORT = Pattern.compile(
        "Physical size: *(\\d{3,5})x(\\d{3,5})\\s+" +
        "(?:Override size: *(\\d{3,5})x(\\d{3,5})\\s+)?" +
        "Physical density: *(\\d{2,4})(?:\\s+Override density: *(\\d{2,4}))?");
    private final int physicalWidth, physicalHeight, physicalDpi;
    public final int width, height, dpi;

    private FullscreenProfile(int pw, int ph, int pd, int w, int h, int d) {
        physicalWidth = pw;
        physicalHeight = ph;
        physicalDpi = pd;
        width = w;
        height = h;
        dpi = d;
    }

    // Only accept complete reports. An unknown override must never become a "reset".
    public static FullscreenProfile parse(String report) {
        Matcher m = REPORT.matcher(report.trim());
        if (!m.matches()) return null;
        int pw = Integer.parseInt(m.group(1)), ph = Integer.parseInt(m.group(2));
        int pd = Integer.parseInt(m.group(5));
        int w = m.group(3) == null ? pw : Integer.parseInt(m.group(3));
        int h = m.group(4) == null ? ph : Integer.parseInt(m.group(4));
        int d = m.group(6) == null ? pd : Integer.parseInt(m.group(6));
        if (!valid(pw, ph, pd) || !valid(w, h, d)) return null;
        return new FullscreenProfile(pw, ph, pd, w, h, d);
    }

    private static boolean valid(int w, int h, int d) {
        return Math.min(w, h) >= 200 && Math.max(w, h) <= 16384 && d >= 72 && d <= 1440;
    }

    public FullscreenProfile lite() {
        // Preserve the current aspect ratio and dp layout, including any SeaPhone override.
        double scale = Math.max(.75, Math.max(480.0 / Math.min(width, height), 100.0 / dpi));
        if (scale > .90) return null;
        int w = 2 * (int) Math.round(width * scale / 2);
        int h = 2 * (int) Math.round(height * scale / 2);
        int d = (int) Math.round(dpi * scale);
        return new FullscreenProfile(physicalWidth, physicalHeight, physicalDpi, w, h, d);
    }

    public String label() {
        return width + " × " + height + " · " + dpi + " dpi";
    }

    public String report() {
        return "Physical size: " + physicalWidth + "x" + physicalHeight +
            "\nOverride size: " + width + "x" + height + "\nPhysical density: " + physicalDpi +
            "\nOverride density: " + dpi;
    }

    public boolean samePanel(FullscreenProfile other) {
        return physicalWidth == other.physicalWidth && physicalHeight == other.physicalHeight
            && physicalDpi == other.physicalDpi;
    }

    private boolean sameSize(FullscreenProfile other) {
        return width == other.width && height == other.height;
    }

    public boolean matches(FullscreenProfile other) {
        return samePanel(other) && sameSize(other) && dpi == other.dpi;
    }

    // A partial change is possible when only one of the two wm commands succeeds.
    // Do not overwrite a separate resolution or density chosen outside ReLife.
    public boolean canRestore(FullscreenProfile current, FullscreenProfile target) {
        return samePanel(current) && (sameSize(current) || target.sameSize(current))
            && (dpi == current.dpi || target.dpi == current.dpi);
    }

    // Only numeric settings parsed above ever reach the shell. Restore a missing
    // override with "reset", and a pre-existing override with its exact value.
    public String command() {
        String size = width == physicalWidth && height == physicalHeight ? "reset" : width + "x" + height;
        String density = dpi == physicalDpi ? "reset" : Integer.toString(dpi);
        return "wm size " + size + " && wm density " + density;
    }
}

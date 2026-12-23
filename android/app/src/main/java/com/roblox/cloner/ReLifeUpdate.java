package com.roblox.cloner;

import java.net.URL;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsing and preflight checks for the ReLife app update only. */
public final class ReLifeUpdate {
    private ReLifeUpdate() {}

    private static final Pattern ANCHOR = Pattern.compile("(?i)<a\\s+[^>]{1,8192}>");
    private static final Pattern BUTTON = Pattern.compile("(?i)\\sid\\s*=\\s*['\"]downloadButton['\"]");
    private static final Pattern HREF = Pattern.compile("(?i)\\shref\\s*=\\s*['\"]([^'\"]+)['\"]");

    public static boolean isMediaFire(URL url) {
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return url.getProtocol().equals("https") && url.getUserInfo() == null
                && (host.equals("mediafire.com") || host.endsWith(".mediafire.com"));
    }

    public static String downloadLink(String html) {
        Matcher anchors = ANCHOR.matcher(html);
        while (anchors.find()) {
            String tag = anchors.group();
            if (!BUTTON.matcher(tag).find()) continue;
            Matcher href = HREF.matcher(tag);
            if (!href.find()) continue;
            try {
                URL link = new URL(href.group(1).replace("&amp;", "&"));
                if (isMediaFire(link)) return link.toString();
            } catch (java.net.MalformedURLException ignored) {
                // A page with no public download button cannot be used as an APK.
            }
        }
        return null;
    }

    public static String check(String expected, String actual, boolean sameSigner,
                               long installed, long candidate, boolean behindTarget) {
        if (!expected.equals(actual)) return "The download is not a ReLife APK.";
        if (!sameSigner) return "This APK has a different signing certificate. Use an update signed like your installed ReLife.";
        if (candidate < installed) return "The downloaded APK is older than the installed ReLife.";
        if (behindTarget) return "The APK is behind the announced ReLife version. Try again after publication.";
        return "";
    }
}

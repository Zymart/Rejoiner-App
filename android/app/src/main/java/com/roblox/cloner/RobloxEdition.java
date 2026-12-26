package com.roblox.cloner;

import java.io.File;
import java.io.IOException;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Edition hints for routing. These do not authenticate an APK or establish trust. */
public final class RobloxEdition {
    private RobloxEdition() {}

    public static boolean hasDeltaMarker(File apk) throws IOException {
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String path = entries.nextElement().getName().toLowerCase(Locale.ROOT);
                if (path.startsWith("assets/delta/") || path.startsWith("assets/gloop/")
                        || path.endsWith("/gloop.so") || path.endsWith("/libgloop.so")
                        || path.endsWith("/delta.so") || path.endsWith("/libdelta.so")) return true;
            }
            return false;
        }
    }

    public static boolean matchesSource(String pkg, boolean hasMarker, boolean wantsDelta) {
        return "com.roblox.client".equals(pkg) && hasMarker == wantsDelta;
    }

    public static boolean canWriteSlot(boolean exists, boolean requestedUpdate,
                                       boolean managed, boolean existingDelta, boolean wantsDelta) {
        if (!exists) return !requestedUpdate;
        return requestedUpdate && managed && existingDelta == wantsDelta;
    }
}

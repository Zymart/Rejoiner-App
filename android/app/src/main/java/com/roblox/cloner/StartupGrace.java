package com.roblox.cloner;

/** Loading is not a failed health check. Keep startup and later freezes separate. */
public final class StartupGrace {
    public static final int DEFAULT_SECONDS = 360;
    public static final int MAX_SECONDS = 900;

    private StartupGrace() {}

    public static int fromSaved(int seconds, boolean currentFormat) {
        if (!currentFormat && seconds == 180) return DEFAULT_SECONDS;
        return Math.max(45, Math.min(MAX_SECONDS, seconds));
    }

    public static long elapsedSeconds(long startedAtMs, long nowMs) {
        return startedAtMs > 0 ? Math.max(0L, nowMs - startedAtMs) / 1000L : Long.MAX_VALUE;
    }

    public static boolean waitForProcess(boolean inGrace, boolean seenRunning, int missedChecks, long elapsedSeconds) {
        // One missed sample can simply be a slow Android process query during loading.
        return inGrace && (!seenRunning || elapsedSeconds < 15 || missedChecks < 2);
    }
}

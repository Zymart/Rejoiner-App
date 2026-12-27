package com.roblox.cloner;

/** Loading is not a failed health check. Keep startup and later freezes separate. */
public final class StartupGrace {
    public static final int DEFAULT_SECONDS = 360;
    public static final int MAX_SECONDS = 900;
    public static final long NEVER_STARTED_PROCESS_GRACE_SEC = 45L;
    public static final long POST_ONLINE_SETTLE_MS = 20_000L;
    public static final long NO_HEARTBEAT_GATE_MIN_MS = 75_000L;
    public static final long LOAD_FREEZE_MIN_ELAPSED_SEC = 60L;
    public static final int LOAD_FREEZE_STRIKES = 5;

    private StartupGrace() {}

    public static int fromSaved(int seconds, boolean currentFormat) {
        if (!currentFormat && seconds == 180) return DEFAULT_SECONDS;
        return Math.max(45, Math.min(MAX_SECONDS, seconds));
    }

    public static long elapsedSeconds(long startedAtMs, long nowMs) {
        return startedAtMs > 0 ? Math.max(0L, nowMs - startedAtMs) / 1000L : Long.MAX_VALUE;
    }

    public static boolean waitForProcess(boolean inGrace, boolean seenRunning, int missedChecks, long elapsedSeconds) {
        if (!inGrace) return false;
        // One missed sample can simply be a slow Android process query during loading.
        if (seenRunning) {
            return elapsedSeconds < 15 || missedChecks < 2;
        }
        // If Android still has no Linux process (pid=0) after 45s across 2+ verified checks,
        // the launch died on boot — release immediately instead of waiting 6 minutes on a black screen.
        return elapsedSeconds < NEVER_STARTED_PROCESS_GRACE_SEC || missedChecks < 2;
    }

    public static long remainingSettleSeconds(long firstOnlineAtMs, long nowMs) {
        if (firstOnlineAtMs <= 0L) return 0L;
        long elapsed = Math.max(0L, nowMs - firstOnlineAtMs);
        long rem = POST_ONLINE_SETTLE_MS - elapsed;
        return rem > 0L ? (rem + 999L) / 1000L : 0L;
    }

    /**
     * Sequential anti-freeze gate: wait until a launching clone actually comes online
     * (writes its in-game heartbeat + short map settle window) before launching the next clone.
     * Terminal states (LOGGED OUT, KEY NEEDED, CRASHED, etc.) and expired grace never deadlock the queue.
     */
    public static boolean isBlockingNextLaunch(
        long lastLaunchMs,
        long firstOnlineAtMs,
        boolean sawHeartbeat,
        boolean expectsHeartbeat,
        boolean activeLoadingState,
        long nowMs,
        int startupGraceSec,
        int staggerDelaySec
    ) {
        if (!activeLoadingState || lastLaunchMs <= 0L) return false;
        long elapsedMs = Math.max(0L, nowMs - lastLaunchMs);
        long graceCapMs = Math.max(45, Math.min(MAX_SECONDS, startupGraceSec)) * 1000L;
        if (elapsedMs >= graceCapMs) return false;
        if (expectsHeartbeat) {
            if (!sawHeartbeat) return true;
            return remainingSettleSeconds(firstOnlineAtMs, nowMs) > 0L;
        }
        long gateMs = Math.max(NO_HEARTBEAT_GATE_MIN_MS, Math.max(10, Math.min(180, staggerDelaySec)) * 1000L);
        return elapsedMs < gateMs;
    }

    /**
     * Detects a truly deadlocked clone during loading (0 CPU ticks for 5 consecutive polls after 60s),
     * while never killing a slow-loading clone whose CPU ticks are still advancing.
     */
    public static boolean isHardFrozenDuringLoad(
        boolean inGrace,
        boolean sawHeartbeat,
        boolean cpuAlive,
        long elapsedSeconds,
        int freezeStrikes
    ) {
        return inGrace && !sawHeartbeat && !cpuAlive &&
            elapsedSeconds >= LOAD_FREEZE_MIN_ELAPSED_SEC &&
            freezeStrikes >= LOAD_FREEZE_STRIKES;
    }
}

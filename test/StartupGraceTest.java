import com.roblox.cloner.StartupGrace;

public class StartupGraceTest {
    private static void check(boolean success) {
        if (!success) throw new AssertionError();
    }
    public static void main(String[] args) {
        check(StartupGrace.DEFAULT_SECONDS == 360);
        check(StartupGrace.fromSaved(180, false) == 360);
        check(StartupGrace.fromSaved(180, true) == 180);
        check(StartupGrace.fromSaved(300, false) == 300);
        check(StartupGrace.fromSaved(30, false) == 45);
        check(StartupGrace.fromSaved(940, true) == 900);
        check(StartupGrace.elapsedSeconds(0, 100) == Long.MAX_VALUE);
        long dispatched = 135_000L;
        check(StartupGrace.elapsedSeconds(dispatched, 100_000) == 0);
        check(StartupGrace.elapsedSeconds(dispatched, dispatched + 359_999) == 359);
        check(StartupGrace.elapsedSeconds(dispatched, dispatched + 360_000) == 360);
        check(StartupGrace.waitForProcess(true, false, 1, 30));
        check(StartupGrace.waitForProcess(true, false, 2, 44));
        check(StartupGrace.waitForProcess(true, false, 1, 60));
        check(!StartupGrace.waitForProcess(true, false, 2, 45));
        check(!StartupGrace.waitForProcess(true, false, 12, 340));
        check(StartupGrace.waitForProcess(true, true, 1, 70));
        check(StartupGrace.waitForProcess(true, true, 2, 10));
        check(!StartupGrace.waitForProcess(true, true, 2, 70));
        check(!StartupGrace.waitForProcess(false, false, 12, 360));
        // Sequential online launch gate: waits for Delta clone heartbeat + 20s map settle
        long t0 = 1_000_000L;
        check(StartupGrace.isBlockingNextLaunch(t0, 0L, false, true, true, t0 + 120_000L, 360, 45));
        check(StartupGrace.isBlockingNextLaunch(t0, t0 + 120_000L, true, true, true, t0 + 130_000L, 360, 45));
        check(StartupGrace.remainingSettleSeconds(t0 + 120_000L, t0 + 130_000L) == 10L);
        check(!StartupGrace.isBlockingNextLaunch(t0, t0 + 120_000L, true, true, true, t0 + 140_000L, 360, 45));
        // Never deadlocks past startup grace or when clone hits a non-loading state (KEY NEEDED / LOGGED OUT)
        check(!StartupGrace.isBlockingNextLaunch(t0, 0L, false, true, true, t0 + 360_000L, 360, 45));
        check(!StartupGrace.isBlockingNextLaunch(t0, 0L, false, true, false, t0 + 30_000L, 360, 45));
        // Non-heartbeat clone blocks for max(75s, staggerDelaySec)
        check(StartupGrace.isBlockingNextLaunch(t0, 0L, false, false, true, t0 + 74_000L, 360, 45));
        check(!StartupGrace.isBlockingNextLaunch(t0, 0L, false, false, true, t0 + 75_000L, 360, 45));
        check(StartupGrace.isBlockingNextLaunch(t0, 0L, false, false, true, t0 + 89_000L, 360, 90));
        check(!StartupGrace.isBlockingNextLaunch(t0, 0L, false, false, true, t0 + 90_000L, 360, 90));
        // Hard-frozen loading detection only triggers when CPU is 0-tick dead for 5 polls after 60s
        check(!StartupGrace.isHardFrozenDuringLoad(true, false, true, 120L, 5));
        check(!StartupGrace.isHardFrozenDuringLoad(true, false, false, 50L, 5));
        check(!StartupGrace.isHardFrozenDuringLoad(true, false, false, 90L, 4));
        check(StartupGrace.isHardFrozenDuringLoad(true, false, false, 90L, 5));
        check(!StartupGrace.isHardFrozenDuringLoad(true, true, false, 90L, 5));
        System.out.println("Startup grace, sequential online launch gate, and loading freeze checks passed.");
    }
}

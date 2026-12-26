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
        check(StartupGrace.waitForProcess(true, false, 12, 340));
        check(StartupGrace.waitForProcess(true, true, 1, 70));
        check(StartupGrace.waitForProcess(true, true, 2, 10));
        check(!StartupGrace.waitForProcess(true, true, 2, 70));
        check(!StartupGrace.waitForProcess(false, false, 12, 360));
        System.out.println("Startup grace settings, delayed dispatch and missed process samples passed.");
    }
}

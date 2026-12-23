import com.dsh.usageplus.ErrorLog;
import com.dsh.usageplus.ProviderWait;
import com.dsh.usageplus.UsageTracker;
import com.dsh.usageplus.proc.ProcInfo;

import java.util.HashMap;
import java.util.Map;

/** Plain JVM test for the usage timing state machine. */
public final class TrackerTest {

    private static final long BASE = 1_700_000_000_000L;
    private static long now = BASE;
    private static int failures;

    public static void main(String[] args) {
        basicSwitchAndScreenOff();
        latePauseOfPreviousActivity();
        duplicateResume();
        ignoreScreenGate();
        multiResumeOverlay();
        splitScreenParallel();
        displayAttribution();
        staleReplayIsClamped();
        packageGoneClosesActive();
        procInfoCopyDeep();
        errorLogRingAndDedupe();
        providerWaitDetection();
        if (failures > 0) {
            System.out.println("FAILED: " + failures + " assertion(s)");
            System.exit(1);
        }
        System.out.println("ALL TESTS PASSED");
    }

    private static void procInfoCopyDeep() {
        ProcInfo old = new ProcInfo();
        old.ppid = 100;
        old.threads = 12;
        old.rssKb = 34567;
        old.oomAdj = 200;
        old.startEpoch = 123456789L;
        old.state = "S";
        ProcInfo fresh = new ProcInfo();
        fresh.pid = 42;
        fresh.importance = 100;
        fresh.copyDeepFrom(old);
        expect("copyDeep ppid", 100, fresh.ppid);
        expect("copyDeep threads", 12, fresh.threads);
        expect("copyDeep rss", 34567, fresh.rssKb);
        expect("copyDeep start", 123456789L, fresh.startEpoch);
        expect("copyDeep keeps pid", 42, fresh.pid);
        expect("copyDeep keeps importance", 100, fresh.importance);
        fresh.copyDeepFrom(null);
        expect("copyDeep null is no-op", 100, fresh.ppid);
    }

    private static void providerWaitDetection() {
        expect("provider unknown authority", 1, ProviderWait.isNotReady(
                new IllegalArgumentException("Unknown authority com.dsh.usageplus.provider")) ? 1 : 0);
        expect("provider not found cause", 1, ProviderWait.isNotReady(
                new RuntimeException(new IllegalArgumentException(
                        "Failed to find provider info for com.dsh.usageplus.provider"))) ? 1 : 0);
        expect("other exception is not provider wait", 0,
                ProviderWait.isNotReady(new IllegalArgumentException("boom")) ? 1 : 0);
    }

    private static void errorLogRingAndDedupe() {
        ErrorLog.clear();
        ErrorLog.record("install", new IllegalStateException("boom"));
        ErrorLog.record("install", new IllegalStateException("boom2"));
        expect("errorlog dedupe size", 1, ErrorLog.size());
        expect("errorlog dedupe count", 2, ErrorLog.recent().get(0).count);
        for (int i = 0; i < ErrorLog.MAX_ENTRIES + 5; i++) {
            ErrorLog.record("x." + i, new RuntimeException("e" + i));
        }
        expect("errorlog capped", ErrorLog.MAX_ENTRIES, ErrorLog.size());
        ErrorLog.clear();
    }

    private static UsageTracker tracker() {
        UsageTracker tracker = new UsageTracker();
        tracker.setClock(new UsageTracker.Clock() {
            @Override
            public long now() {
                return now;
            }
        });
        return tracker;
    }

    private static void basicSwitchAndScreenOff() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "app.a", "A", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 10000;
        t.onActivity(0, "app.b", "B", 2, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        t.onScreen(false, now);
        now += 4000;
        t.onDeviceState(true, false, now);
        now += 20000;
        t.onActivity(0, "app.b", "B", 2, 0, UsageTracker.ACTIVITY_PAUSED, now);

        Map<String, Long> totals = drain(t);
        expect("A total (never paused)", 15000, value(totals, "app.a"));
        expect("B total (resumed again after unlock)", 25000, value(totals, "app.b"));
    }

    private static void packageGoneClosesActive() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "game.a", "Main", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        t.onActivity(0, "game.b", "Main", 2, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        t.onPackageGone("game.a", now);
        now += 10000;
        t.onPackageGone("game.b", now);
        Map<String, Long> totals = drain(t);
        expect("package gone closes only that package", 5000, value(totals, "game.a"));
        expect("other package keeps counting", 15000, value(totals, "game.b"));
    }

    private static void latePauseOfPreviousActivity() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);

        now += 1000;
        t.onActivity(0, "p", "MainActivity", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onActivity(0, "p", "DetailActivity", 2, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 100;
        t.onActivity(0, "p", "MainActivity", 1, 0, UsageTracker.ACTIVITY_PAUSED, now);
        now += 5000;
        t.onActivity(0, "p", "DetailActivity", 2, 0, UsageTracker.ACTIVITY_PAUSED, now);

        Map<String, Long> totals = drain(t);
        expect("p total (both activities counted until paused)", 7200, value(totals, "p"));
    }

    private static void duplicateResume() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "q", "Q", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 3000;
        t.onActivity(0, "q", "Q", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onActivity(0, "q", "Q", 1, 0, UsageTracker.ACTIVITY_PAUSED, now);
        expect("q total with duplicate resume", 5000, value(drain(t), "q"));
    }

    private static void ignoreScreenGate() {
        now = BASE;
        UsageTracker t = tracker();
        t.setRequireInteractive(false);
        t.onDeviceState(false, true, now);
        now += 1000;
        t.onActivity(0, "r", "R", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        t.onActivity(0, "r", "R", 1, 0, UsageTracker.ACTIVITY_PAUSED, now);
        expect("r total while locked (gate off)", 5000, value(drain(t), "r"));
    }

    private static void multiResumeOverlay() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "app.a", "A", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        t.onActivity(0, "overlay", "O", 2, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onActivity(0, "overlay", "O", 2, 0, UsageTracker.ACTIVITY_PAUSED, now);
        now += 3000;
        t.onActivity(0, "app.a", "A", 1, 0, UsageTracker.ACTIVITY_PAUSED, now);
        Map<String, Long> totals = drain(t);
        // parallel accounting: app.a keeps counting while the overlay is on top
expect("overlay does not interrupt app.a", 10000, value(totals, "app.a"));
        expect("overlay total", 2000, value(totals, "overlay"));
    }

    private static void splitScreenParallel() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "left", "L", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        // second pane resumes while the first one stays resumed
        t.onActivity(0, "right", "R", 2, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 3000;
        t.onActivity(0, "left", "L", 1, 0, UsageTracker.ACTIVITY_PAUSED, now);
        now += 4000;
        t.onActivity(0, "right", "R", 2, 0, UsageTracker.ACTIVITY_PAUSED, now);

        Map<String, Long> totals = drain(t);
        expect("split left pane counted while right focused", 5000, value(totals, "left"));
        expect("split right pane counted", 7000, value(totals, "right"));
    }

    private static void displayAttribution() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "phone", "P", 1, 0, UsageTracker.ACTIVITY_RESUMED, now);
        now += 1000;
        t.onActivity(0, "screen2", "S", 2, 3, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onScreen(false, now);
        Map<String, Integer> displays = new HashMap<>();
        for (UsageTracker.Segment segment : t.drainSegments()) {
            displays.put(segment.pkg, segment.display);
        }
        expect("main display segment", 0, displays.containsKey("phone") ? displays.get("phone") : -1);
        expect("secondary display segment", 3, displays.containsKey("screen2") ? displays.get("screen2") : -1);
    }

    private static void staleReplayIsClamped() {
        now = BASE + 7_200_000L;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        t.onActivity(0, "s", "S", 1, 0, UsageTracker.ACTIVITY_RESUMED, now - 7_200_000L);
        now += 5000;
        t.onActivity(0, "s", "S", 1, 0, UsageTracker.ACTIVITY_PAUSED, now);
        long total = value(drain(t), "s");
        if (total > 70_000L) {
            System.out.println("FAIL stale replay total=" + total);
            failures++;
        } else {
            System.out.println("ok   stale replay clamped to " + total + "ms");
        }
    }

    private static Map<String, Long> drain(UsageTracker tracker) {
        Map<String, Long> totals = new HashMap<>();
        for (UsageTracker.Segment segment : tracker.drainSegments()) {
            Long previous = totals.get(segment.pkg);
            totals.put(segment.pkg, (previous == null ? 0 : previous) + segment.duration());
        }
        return totals;
    }

    private static long value(Map<String, Long> totals, String pkg) {
        Long value = totals.get(pkg);
        return value == null ? 0 : value;
    }

    private static void expect(String name, long expected, long actual) {
        if (expected == actual) {
            System.out.println("ok   " + name + " = " + actual);
        } else {
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
            failures++;
        }
    }
}

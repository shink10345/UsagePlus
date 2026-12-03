import com.dsh.usageplus.UsageTracker;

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
        staleReplayIsClamped();
        if (failures > 0) {
            System.out.println("FAILED: " + failures + " assertion(s)");
            System.exit(1);
        }
        System.out.println("ALL TESTS PASSED");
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
        t.onActivity(0, "app.a", "A", 1, UsageTracker.ACTIVITY_RESUMED, now);
        now += 10000;
        t.onActivity(0, "app.b", "B", 2, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        t.onScreen(false, now);
        now += 4000;
        t.onDeviceState(true, false, now);
        now += 20000;
        t.onActivity(0, "app.b", "B", 2, UsageTracker.ACTIVITY_PAUSED, now);

        Map<String, Long> totals = drain(t);
        expect("A total", 10000, value(totals, "app.a"));
        expect("B total", 25000, value(totals, "app.b"));
        expect("no other package", 2, totals.size());
    }

    private static void latePauseOfPreviousActivity() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);

        now += 1000;
        t.onActivity(0, "p", "MainActivity", 1, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onActivity(0, "p", "DetailActivity", 2, UsageTracker.ACTIVITY_RESUMED, now);
        now += 100;
        t.onActivity(0, "p", "MainActivity", 1, UsageTracker.ACTIVITY_PAUSED, now);
        now += 5000;
        t.onActivity(0, "p", "DetailActivity", 2, UsageTracker.ACTIVITY_PAUSED, now);

        Map<String, Long> totals = drain(t);
        expect("p total (late pause ignored)", 7100, value(totals, "p"));
    }

    private static void duplicateResume() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "q", "Q", 1, UsageTracker.ACTIVITY_RESUMED, now);
        now += 3000;
        t.onActivity(0, "q", "Q", 1, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onActivity(0, "q", "Q", 1, UsageTracker.ACTIVITY_PAUSED, now);
        expect("q total with duplicate resume", 5000, value(drain(t), "q"));
    }

    private static void ignoreScreenGate() {
        now = BASE;
        UsageTracker t = tracker();
        t.setRequireInteractive(false);
        t.onDeviceState(false, true, now);
        now += 1000;
        t.onActivity(0, "r", "R", 1, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        t.onActivity(0, "r", "R", 1, UsageTracker.ACTIVITY_PAUSED, now);
        expect("r total while locked (gate off)", 5000, value(drain(t), "r"));
    }

    private static void multiResumeOverlay() {
        now = BASE;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        now += 1000;
        t.onActivity(0, "app.a", "A", 1, UsageTracker.ACTIVITY_RESUMED, now);
        now += 5000;
        // an overlay / secondary display activity resumes while A stays resumed
        t.onActivity(0, "overlay", "O", 2, UsageTracker.ACTIVITY_RESUMED, now);
        now += 2000;
        t.onActivity(0, "overlay", "O", 2, UsageTracker.ACTIVITY_PAUSED, now);
        now += 3000;
        t.onActivity(0, "app.a", "A", 1, UsageTracker.ACTIVITY_PAUSED, now);
        Map<String, Long> totals = drain(t);
        expect("multi-resume A total", 8000, value(totals, "app.a"));
        expect("multi-resume overlay total", 2000, value(totals, "overlay"));
    }

    private static void staleReplayIsClamped() {
        now = BASE + 7_200_000L;
        UsageTracker t = tracker();
        t.onDeviceState(true, false, now);
        t.onActivity(0, "s", "S", 1, UsageTracker.ACTIVITY_RESUMED, now - 7_200_000L);
        now += 5000;
        t.onActivity(0, "s", "S", 1, UsageTracker.ACTIVITY_PAUSED, now);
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

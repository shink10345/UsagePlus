package com.dsh.usageplus;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pure-Java state machine that turns raw system activity events into "real foreground time"
 * segments.
 *
 * Rules:
 * <ul>
 *   <li>Every resumed activity is tracked, so split-screen / floating windows can count at the
 *       same time (parallel segments, possibly overlapping).</li>
 *   <li>Each activity carries the display it lives on, so main display and secondary display
 *       time can be separated later.</li>
 *   <li>A segment is only open while the device is interactive and (optionally) unlocked; when
 *       the gate closes every open segment is closed, when it opens again the activities that
 *       are still resumed continue counting.</li>
 *   <li>Activity identity is package + class + instanceId, so a late PAUSED event of the
 *       previous activity can never close the segment of the activity that replaced it.</li>
 * </ul>
 *
 * This class intentionally has no Android dependencies so that it can be unit tested on a
 * plain JVM.
 */
public final class UsageTracker {

    public static final int ACTIVITY_RESUMED = 1;
    public static final int ACTIVITY_PAUSED = 2;
    public static final int SCREEN_INTERACTIVE = 15;
    public static final int SCREEN_NON_INTERACTIVE = 16;
    public static final int KEYGUARD_SHOWN = 17;
    public static final int KEYGUARD_HIDDEN = 18;
    public static final int ACTIVITY_STOPPED = 23;
    public static final int ACTIVITY_DESTROYED = 24;
    public static final int DEVICE_SHUTDOWN = 26;

    /** A completed piece of foreground time. */
    public static final class Segment {
        public final String id;
        public final String pkg;
        public final int user;
        public final int display;
        public final long start;
        public final long end;

        public Segment(String pkg, int user, int display, long start, long end) {
            this.id = UUID.randomUUID().toString();
            this.pkg = pkg;
            this.user = user;
            this.display = display;
            this.start = start;
            this.end = end;
        }

        public long duration() {
            return end - start;
        }

        @Override
        public String toString() {
            return pkg + "@d" + display + " " + start + ".." + end + " (" + duration() + "ms)";
        }
    }

    private static final class Active {
        final String key;
        final String pkg;
        final int user;
        final int display;
        long start;

        Active(String key, String pkg, int user, int display) {
            this.key = key;
            this.pkg = pkg;
            this.user = user;
            this.display = display;
        }
    }

    /** Injectable time source so the state machine can be tested on a plain JVM. */
    public interface Clock {
        long now();
    }

    private Clock clock = new Clock() {
        @Override
        public long now() {
            return System.currentTimeMillis();
        }
    };

    private final List<Segment> closed = new ArrayList<>();
    private final List<Active> active = new ArrayList<>();
    private boolean requireInteractive = true;
    private boolean screenOn = false;
    private boolean locked = true;
    private long lastTs;
    private long totalSegments;

    public synchronized void setClock(Clock clock) {
        if (clock != null) {
            this.clock = clock;
        }
    }

    public synchronized void setRequireInteractive(boolean value) {
        if (this.requireInteractive == value) {
            return;
        }
        this.requireInteractive = value;
        refresh(now());
    }

    public synchronized boolean isRequireInteractive() {
        return requireInteractive;
    }

    public synchronized void onScreen(boolean interactive, long ts) {
        long t = clamp(ts);
        screenOn = interactive;
        refresh(t);
    }

    public synchronized void onKeyguard(boolean shown, long ts) {
        long t = clamp(ts);
        locked = shown;
        refresh(t);
    }

    public synchronized void onDeviceState(boolean interactive, boolean keyguardShown, long ts) {
        long t = clamp(ts);
        screenOn = interactive;
        locked = keyguardShown;
        refresh(t);
    }

    /**
     * @param display display id the activity currently lives on (0 = default display)
     */
    public synchronized void onActivity(int user, String pkg, String cls, int instanceId,
                                        int display, int eventType, long ts) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        long t = clamp(ts);
        String key = pkg + '\u0000' + (cls == null ? "" : cls) + '#' + instanceId;
        Active existing = find(key);
        if (eventType == ACTIVITY_RESUMED) {
            if (existing != null) {
                close(existing, t);
                active.remove(existing);
            }
            Active entry = new Active(key, pkg, user, display);
            active.add(entry);
            refresh(t);
        } else if (eventType == ACTIVITY_PAUSED || eventType == ACTIVITY_STOPPED
                || eventType == ACTIVITY_DESTROYED) {
            if (existing != null) {
                close(existing, t);
                active.remove(existing);
            }
        }
    }

    /**
     * 包的所有进程都退出时调用：立刻关闭该包仍然打开的片段。
     *
     * <p>有些 ROM 杀进程/崩溃不会补发 ACTIVITY_STOPPED，仅靠 UsageStats 事件会把一段
     * 记录一直挂到下一次亮屏/切换。进程级死亡是更可靠的“应用真的没了”信号。</p>
     */
    public synchronized void onPackageGone(String pkg, long ts) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        long t = clamp(ts);
        for (int i = active.size() - 1; i >= 0; i--) {
            Active entry = active.get(i);
            if (pkg.equals(entry.pkg)) {
                close(entry, t);
                active.remove(i);
            }
        }
    }

    public synchronized void onShutdown(long ts) {
        long t = clamp(ts);
        for (int i = 0; i < active.size(); i++) {
            close(active.get(i), t);
        }
        active.clear();
        screenOn = false;
    }

    /** Returns and clears the completed segments. */
    public synchronized List<Segment> drainSegments() {
        if (closed.isEmpty()) {
            return new ArrayList<>();
        }
        ArrayList<Segment> out = new ArrayList<>(closed);
        closed.clear();
        return out;
    }

    public synchronized int bufferedCount() {
        return closed.size();
    }

    public synchronized long totalSegmentsCreated() {
        return totalSegments;
    }

    /** Currently counting entries as {pkg, startEpochMillis, userId, displayId}. */
    public synchronized List<String[]> liveSegments() {
        List<String[]> out = new ArrayList<>();
        for (Active entry : active) {
            if (entry.start != 0) {
                out.add(new String[]{entry.pkg, String.valueOf(entry.start),
                        String.valueOf(entry.user), String.valueOf(entry.display)});
            }
        }
        return out;
    }

    public synchronized int activeCount() {
        return active.size();
    }

    public synchronized boolean isCounting() {
        for (Active entry : active) {
            if (entry.start != 0) {
                return true;
            }
        }
        return false;
    }

    private Active find(String key) {
        for (Active entry : active) {
            if (entry.key.equals(key)) {
                return entry;
            }
        }
        return null;
    }

    private void refresh(long ts) {
        boolean gate = !requireInteractive || (screenOn && !locked);
        for (int i = 0; i < active.size(); i++) {
            Active entry = active.get(i);
            if (gate) {
                if (entry.start == 0) {
                    entry.start = ts;
                }
            } else if (entry.start != 0) {
                close(entry, ts);
            }
        }
    }

    private void close(Active entry, long ts) {
        if (entry.start != 0 && ts > entry.start) {
            closed.add(new Segment(entry.pkg, entry.user, entry.display, entry.start, ts));
            totalSegments++;
        }
        entry.start = 0;
    }

    private long clamp(long ts) {
        long now = clock.now();
        if (ts <= 0) {
            ts = now;
        }
        if (ts > now + 2000L) {
            ts = now;
        }
        // Usage events are queued while the user is locked and replayed later; never
        // backdate a segment by more than an hour, otherwise a stale replay could create
        // bogus history.
        if (ts < now - 3600_000L) {
            ts = now - 60_000L;
        }
        if (ts < lastTs) {
            ts = lastTs;
        }
        lastTs = ts;
        return ts;
    }

    private long now() {
        return clock.now();
    }
}

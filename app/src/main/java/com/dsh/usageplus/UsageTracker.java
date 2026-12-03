package com.dsh.usageplus;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pure-Java state machine that turns raw system usage events into "real foreground time"
 * segments.
 *
 * Rules:
 * <ul>
 *   <li>Only the most recently resumed activity is attributed (top of the stack).</li>
 *   <li>A segment is only open while the device is interactive and (optionally) unlocked.</li>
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
        public final long start;
        public final long end;

        public Segment(String pkg, int user, long start, long end) {
            this.id = UUID.randomUUID().toString();
            this.pkg = pkg;
            this.user = user;
            this.start = start;
            this.end = end;
        }

        public long duration() {
            return end - start;
        }

        @Override
        public String toString() {
            return pkg + " " + start + ".." + end + " (" + duration() + "ms)";
        }
    }

    private static final class Active {
        final String key;
        final String pkg;
        final int user;

        Active(String key, String pkg, int user) {
            this.key = key;
            this.pkg = pkg;
            this.user = user;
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
    private boolean requireInteractive = true;
    private boolean screenOn = false;
    private boolean locked = true;
    private final java.util.ArrayList<Active> stack = new java.util.ArrayList<>();
    private String openPkg;
    private int openUser;
    private long segmentStart;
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
        if (screenOn == interactive) {
            refresh(t);
            return;
        }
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

    public synchronized void onActivity(int user, String pkg, String cls, int instanceId,
                                        int eventType, long ts) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        long t = clamp(ts);
        String key = pkg + '\u0000' + (cls == null ? "" : cls) + '#' + instanceId;
        if (eventType == ACTIVITY_RESUMED) {
            removeKey(key);
            stack.add(new Active(key, pkg, user));
            while (stack.size() > 16) {
                stack.remove(0);
            }
            refresh(t);
        } else if (eventType == ACTIVITY_PAUSED || eventType == ACTIVITY_STOPPED
                || eventType == ACTIVITY_DESTROYED) {
            if (removeKey(key)) {
                refresh(t);
            }
        }
    }

    public synchronized void onShutdown(long ts) {
        long t = clamp(ts);
        closeActive(t);
        stack.clear();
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

    /** Completed segments that have not been drained yet. */
    public synchronized int bufferedCount() {
        return closed.size();
    }

    public synchronized long totalSegmentsCreated() {
        return totalSegments;
    }

    /**
     * Currently open segment as {pkg, startEpochMillis, userId}, or null.
     */
    public synchronized String[] liveSegment() {
        if (segmentStart == 0 || openPkg == null) {
            return null;
        }
        return new String[]{openPkg, String.valueOf(segmentStart), String.valueOf(openUser)};
    }

    public synchronized String currentPackage() {
        if (openPkg != null) {
            return openPkg;
        }
        return stack.isEmpty() ? null : stack.get(stack.size() - 1).pkg;
    }

    public synchronized boolean isCounting() {
        return segmentStart != 0;
    }

    private void refresh(long ts) {
        Active top = stack.isEmpty() ? null : stack.get(stack.size() - 1);
        boolean shouldCount = top != null && (!requireInteractive || (screenOn && !locked));
        if (shouldCount) {
            if (segmentStart == 0) {
                segmentStart = ts;
                openPkg = top.pkg;
                openUser = top.user;
            } else if (!top.pkg.equals(openPkg)) {
                closeActive(ts);
                segmentStart = ts;
                openPkg = top.pkg;
                openUser = top.user;
            }
        } else if (segmentStart != 0) {
            closeActive(ts);
        }
    }

    private boolean removeKey(String key) {
        for (int i = stack.size() - 1; i >= 0; i--) {
            if (stack.get(i).key.equals(key)) {
                stack.remove(i);
                return true;
            }
        }
        return false;
    }

    private void closeActive(long ts) {
        if (segmentStart != 0 && openPkg != null && ts > segmentStart) {
            closed.add(new Segment(openPkg, openUser, segmentStart, ts));
            totalSegments++;
        }
        segmentStart = 0;
        openPkg = null;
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

package com.dsh.usageplus;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;

import com.dsh.usageplus.proc.ProcEvent;
import com.dsh.usageplus.proc.ProcessMonitor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Runs inside system_server. Captures activity events from ActivityTaskManagerService (which
 * carries the display id) plus screen/keyguard events from UsageStatsService, converts them
 * into foreground-time segments and pushes them into the module app database.
 */
public final class HookRuntime {

    private static final String TAG = "UsagePlus";
    private static final String EVENT_CLASS = "android.app.usage.UsageEvents$Event";
    private static final String PROVIDER_URI = "content://" + Protocol.AUTHORITY;

    private static final UsageTracker TRACKER = new UsageTracker();
    private static final Object OUT_LOCK = new Object();
    private static final ArrayList<UsageTracker.Segment> OUTBOX = new ArrayList<>();
    private static final Object FLUSH_LOCK = new Object();

    private static volatile boolean installed;
    private static volatile Context appContext;
    private static volatile HandlerThread workerThread;
    private static volatile Handler worker;
    private static volatile boolean receiverRegistered;
    private static volatile boolean flushQueued;
    private static volatile long lastFlushAt;
    private static volatile long eventsSeen;
    private static volatile long hookInstallAt;
    private static volatile String hookError = "";
    private static volatile long lastDeviceCheck;
    private static volatile boolean firstEventLogged;
    private static volatile boolean activityHookInstalled;
    private static volatile int usageStatsHooks;
    private static volatile boolean badDisplayLogged;
    private static volatile boolean providerWaitLogged;

    /** 进程行为采集（3s 一次 AMS 快照 + /proc 深字段）。 */
    private static volatile ProcessMonitor processMonitor;
    private static final Object PROC_LOCK = new Object();
    private static final ArrayList<ProcEvent> PROC_OUTBOX = new ArrayList<>();
    private static volatile long procEventsSeen;
    private static volatile String procSnapshot = "";
    private static volatile long procSnapshotAt;
    private static volatile boolean procSnapshotDirty;

    private static Method mEventType;
    private static Method mTimestamp;
    private static Method mPackage;

    private static Field fRecordPackage;
    private static Field fRecordComponent;
    private static Field fRecordUserId;
    private static Field fRecordToken;
    private static Method mRecordDisplay;

    private HookRuntime() {
    }

    public static synchronized void install(ClassLoader cl) {
        if (installed) {
            return;
        }
        installed = true;
        hookInstallAt = System.currentTimeMillis();

        HandlerThread thread = new HandlerThread("usageplus-hook");
        thread.start();
        workerThread = thread;
        worker = new Handler(thread.getLooper());

        try {
            Class<?> eventClass = Class.forName(EVENT_CLASS, false, cl);
            mEventType = eventClass.getMethod("getEventType");
            mTimestamp = eventClass.getMethod("getTimeStamp");
            mPackage = eventClass.getMethod("getPackageName");

            // Activity events come from ActivityTaskManagerService: it has the ActivityRecord
            // (package, class, display id) and is the place ActivityRecord reports state changes.
            activityHookInstalled = installActivityHook(cl);

            // UsageStatsService still carries screen / keyguard / shutdown events.
            Class<?> service = loadClass("com.android.server.usage.UsageStatsService", cl);
            int hooked = 0;
            for (Method m : service.getDeclaredMethods()) {
                if (!"reportEventOrAddToQueue".equals(m.getName())) {
                    continue;
                }
                Class<?>[] types = m.getParameterTypes();
                if (types.length != 2 || !types[1].equals(eventClass)) {
                    continue;
                }
                XposedBridge.hookMethod(m, EVENT_HOOK);
                hooked++;
            }
            if (hooked == 0) {
                for (Method m : service.getDeclaredMethods()) {
                    if (!"reportEvent".equals(m.getName())) {
                        continue;
                    }
                    Class<?>[] types = m.getParameterTypes();
                    if (types.length != 2 || !types[0].equals(eventClass)) {
                        continue;
                    }
                    XposedBridge.hookMethod(m, EVENT_HOOK);
                    hooked++;
                }
            }
            usageStatsHooks = hooked;
            hookError = hooked == 0 ? "no UsageStatsService hook" : "";
            log("installed; usageStatsHooks=" + hooked + " activityHook=" + activityHookInstalled);
        } catch (Throwable t) {
            hookError = String.valueOf(t);
            log("install failed", t);
        }

        worker.postDelayed(new Runnable() {
            @Override
            public void run() {
                ensureReceiver();
                refreshDeviceState(System.currentTimeMillis(), true);
                startProcessMonitor();
                scheduleFlush(0);
            }
        }, 5000);

        worker.postDelayed(WATCHDOG, 20000);
    }

    // ------------------------------------------------------------ process behavior

    private static void startProcessMonitor() {
        if (processMonitor != null) {
            return;
        }
        Context context = ensureContext();
        Handler handler = worker;
        if (context == null || handler == null) {
            return;
        }
        ProcessMonitor monitor = new ProcessMonitor(context, handler, PROCESS_LISTENER);
        processMonitor = monitor;
        monitor.start();
        log("process monitor started");
    }

    private static final ProcessMonitor.Listener PROCESS_LISTENER =
            new ProcessMonitor.Listener() {
                @Override
                public void onEvent(ProcEvent event) {
                    synchronized (PROC_LOCK) {
                        PROC_OUTBOX.add(event);
                        while (PROC_OUTBOX.size() > 2000) {
                            PROC_OUTBOX.remove(0);
                        }
                        procEventsSeen++;
                    }
                    scheduleFlush(1500);
                }

                @Override
                public void onSnapshot(String json, long at, int count) {
                    procSnapshot = json;
                    procSnapshotAt = at;
                    procSnapshotDirty = true;
                }

                @Override
                public void onPackageGone(String pkg, long ts) {
                    TRACKER.onPackageGone(pkg, ts);
                    collect();
                    scheduleFlush(1500);
                }
            };

    private static void startProcessMonitorIfNeeded() {
        if (processMonitor == null) {
            startProcessMonitor();
        }
    }

    private static boolean installActivityHook(ClassLoader cl) {
        try {
            Class<?> atm = loadClass("com.android.server.wm.ActivityTaskManagerService", cl);
            int count = 0;
            for (Method m : atm.getDeclaredMethods()) {
                if (!"updateActivityUsageStats".equals(m.getName())) {
                    continue;
                }
                Class<?>[] types = m.getParameterTypes();
                if (types.length != 2 || types[1] != int.class) {
                    continue;
                }
                if (types[0] == null || !types[0].getName().endsWith("ActivityRecord")) {
                    continue;
                }
                prepareRecordAccessors(types[0]);
                if (fRecordPackage == null || mRecordDisplay == null) {
                    continue;
                }
                XposedBridge.hookMethod(m, ACTIVITY_HOOK);
                count++;
            }
            if (count == 0) {
                log("activity hook target not found, falling back to UsageStats activity events");
            }
            return count > 0;
        } catch (Throwable t) {
            log("installActivityHook failed", t);
            return false;
        }
    }

    private static void prepareRecordAccessors(Class<?> recordClass) {
        if (fRecordPackage != null) {
            return;
        }
        try {
            fRecordPackage = findField(recordClass, "packageName");
            fRecordComponent = findField(recordClass, "mActivityComponent");
            fRecordUserId = findField(recordClass, "mUserId");
            fRecordToken = findField(recordClass, "token");
            mRecordDisplay = recordClass.getDeclaredMethod("getDisplayId");
            mRecordDisplay.setAccessible(true);
            fRecordPackage.setAccessible(true);
            if (fRecordComponent != null) {
                fRecordComponent.setAccessible(true);
            }
            if (fRecordUserId != null) {
                fRecordUserId.setAccessible(true);
            }
            if (fRecordToken != null) {
                fRecordToken.setAccessible(true);
            }
            log("ActivityRecord accessors ready");
        } catch (Throwable t) {
            log("prepareRecordAccessors failed", t);
        }
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static Class<?> loadClass(String name, ClassLoader preferred) throws ClassNotFoundException {
        if (preferred != null) {
            try {
                return Class.forName(name, false, preferred);
            } catch (ClassNotFoundException ignored) {
                // fall through to the system class loader
            }
        }
        return Class.forName(name);
    }

    // ------------------------------------------------------------------ events

    private static final XC_MethodHook ACTIVITY_HOOK = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length < 2 || args[0] == null) {
                    return;
                }
                int event = args[1] instanceof Integer ? (Integer) args[1] : 0;
                handleActivityRecord(args[0], event, System.currentTimeMillis());
            } catch (Throwable t) {
                log("handleActivityRecord", t);
            }
        }
    };

    private static void handleActivityRecord(Object record, int event, long ts) {
        if (event != UsageTracker.ACTIVITY_RESUMED && event != UsageTracker.ACTIVITY_PAUSED
                && event != UsageTracker.ACTIVITY_STOPPED && event != UsageTracker.ACTIVITY_DESTROYED) {
            return;
        }
        String pkg = null;
        String cls = null;
        int user = 0;
        int display = 0;
        int token = 0;
        try {
            if (fRecordPackage != null) {
                Object value = fRecordPackage.get(record);
                if (value instanceof String) {
                    pkg = (String) value;
                }
            }
            if (fRecordComponent != null) {
                Object value = fRecordComponent.get(record);
                if (value instanceof android.content.ComponentName) {
                    cls = ((android.content.ComponentName) value).getClassName();
                }
            }
            if (fRecordUserId != null) {
                user = fRecordUserId.getInt(record);
            }
            if (fRecordToken != null) {
                Object value = fRecordToken.get(record);
                if (value != null) {
                    token = System.identityHashCode(value);
                }
            }
            if (mRecordDisplay != null) {
                Object value = mRecordDisplay.invoke(record);
                if (value instanceof Integer) {
                    display = (Integer) value;
                }
            }
        } catch (Throwable t) {
            log("read ActivityRecord", t);
        }
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        if (display < 0) {
            if (!badDisplayLogged) {
                badDisplayLogged = true;
                log("activity record without display id, treating as main: " + pkg);
            }
            display = 0;
        }
        if (token == 0) {
            token = System.identityHashCode(record);
        }
        eventsSeen++;
        if (!firstEventLogged) {
            firstEventLogged = true;
            log("first activity event type=" + event + " pkg=" + pkg + " display=" + display);
        }
        refreshDeviceState(ts, false);
        TRACKER.onActivity(user, pkg, cls, token, display, event, ts);
        collect();
        scheduleFlush(1500);
    }

    private static final XC_MethodHook EVENT_HOOK = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length < 2 || args[1] == null) {
                    return;
                }
                int user = args[0] instanceof Integer ? (Integer) args[0] : 0;
                if (!EVENT_CLASS.equals(args[1].getClass().getName())) {
                    return;
                }
                handleUsageEvent(user, args[1]);
            } catch (Throwable t) {
                log("handleEvent", t);
            }
        }
    };

    private static void handleUsageEvent(int user, Object event) throws Exception {
        int type = (Integer) mEventType.invoke(event);
        long raw = (Long) mTimestamp.invoke(event);
        long ts = System.currentTimeMillis() - SystemClock.elapsedRealtime() + raw;

        // Activity events are handled by the ActivityTaskManagerService hook (display aware).
        if (activityHookInstalled && (type == UsageTracker.ACTIVITY_RESUMED
                || type == UsageTracker.ACTIVITY_PAUSED || type == UsageTracker.ACTIVITY_STOPPED
                || type == UsageTracker.ACTIVITY_DESTROYED)) {
            return;
        }

        switch (type) {
            case UsageTracker.ACTIVITY_RESUMED:
            case UsageTracker.ACTIVITY_PAUSED:
            case UsageTracker.ACTIVITY_STOPPED:
            case UsageTracker.ACTIVITY_DESTROYED: {
                // Fallback path when the ActivityTaskManagerService hook is unavailable.
                String pkg = (String) mPackage.invoke(event);
                if (pkg == null || pkg.isEmpty()) {
                    return;
                }
                eventsSeen++;
                refreshDeviceState(ts, false);
                TRACKER.onActivity(user, pkg, null, pkg.hashCode(), 0, type, ts);
                break;
            }
            case UsageTracker.SCREEN_INTERACTIVE:
                TRACKER.onScreen(true, ts);
                break;
            case UsageTracker.SCREEN_NON_INTERACTIVE:
                TRACKER.onScreen(false, ts);
                break;
            case UsageTracker.KEYGUARD_SHOWN:
                TRACKER.onKeyguard(true, ts);
                break;
            case UsageTracker.KEYGUARD_HIDDEN:
                TRACKER.onKeyguard(false, ts);
                break;
            case UsageTracker.DEVICE_SHUTDOWN:
                TRACKER.onShutdown(ts);
                break;
            default:
                return;
        }
        collect();
        scheduleFlush(1500);
    }

    private static void collect() {
        List<UsageTracker.Segment> segments = TRACKER.drainSegments();
        if (segments.isEmpty()) {
            return;
        }
        synchronized (OUT_LOCK) {
            OUTBOX.addAll(segments);
            while (OUTBOX.size() > 5000) {
                OUTBOX.remove(0);
            }
        }
    }

    // --------------------------------------------------------------- delivery

    private static void scheduleFlush(long delay) {
        Handler h = worker;
        if (h == null || flushQueued) {
            return;
        }
        flushQueued = true;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                flushQueued = false;
                flush(false);
            }
        }, Math.max(0, delay));
    }

    private static void flush(boolean force) {
        synchronized (FLUSH_LOCK) {
            Context context = ensureContext();
            if (context == null) {
                scheduleFlush(15000);
                return;
            }
            List<UsageTracker.Segment> batch;
            List<ProcEvent> procBatch;
            boolean includeSnapshot;
            synchronized (OUT_LOCK) {
                batch = new ArrayList<>(OUTBOX);
            }
            synchronized (PROC_LOCK) {
                procBatch = new ArrayList<>(PROC_OUTBOX);
            }
            includeSnapshot = procSnapshotDirty;
            if (batch.isEmpty() && procBatch.isEmpty() && !includeSnapshot && !force) {
                return;
            }
            JSONObject payload = buildPayload(batch, procBatch, includeSnapshot);
            boolean ok = false;
            String settings = null;
            try {
                Bundle result = context.getContentResolver().call(Uri.parse(PROVIDER_URI),
                        Protocol.METHOD_INGEST, payload.toString(), null);
                ok = result != null && result.getBoolean(Protocol.KEY_OK, false);
                if (ok) {
                    settings = result.getString(Protocol.KEY_SETTINGS);
                }
            } catch (Throwable t) {
                if (ProviderWait.isNotReady(t)) {
                    if (!providerWaitLogged) {
                        providerWaitLogged = true;
                        log("provider not ready, will retry");
                    }
                } else {
                    log("flush failed", t);
                }
            }
            if (ok) {
                synchronized (OUT_LOCK) {
                    int remove = Math.min(batch.size(), OUTBOX.size());
                    if (remove > 0) {
                        OUTBOX.subList(0, remove).clear();
                    }
                }
                synchronized (PROC_LOCK) {
                    int remove = Math.min(procBatch.size(), PROC_OUTBOX.size());
                    if (remove > 0) {
                        PROC_OUTBOX.subList(0, remove).clear();
                    }
                }
                if (includeSnapshot) {
                    procSnapshotDirty = false;
                }
                lastFlushAt = System.currentTimeMillis();
                providerWaitLogged = false;
                applySettings(settings);
            } else {
                scheduleFlush(30000);
            }
        }
    }

    private static JSONObject buildPayload(List<UsageTracker.Segment> batch,
                                            List<ProcEvent> procBatch, boolean includeSnapshot) {
        JSONObject out = new JSONObject();
        try {
            out.put("v", Protocol.PAYLOAD_VERSION);
            out.put("now", System.currentTimeMillis());
            out.put("events", eventsSeen);
            out.put("installedAt", hookInstallAt);
            out.put("error", hookError);
            out.put("activityHook", activityHookInstalled);
            out.put("usageStatsHooks", usageStatsHooks);
            out.put("sdk", Build.VERSION.SDK_INT);
            out.put("fingerprint", Build.FINGERPRINT == null ? "" : Build.FINGERPRINT);
            StringBuilder errors = new StringBuilder();
            for (ErrorLog.Entry e : ErrorLog.recent()) {
                if (errors.length() > 0) errors.append('\n');
                errors.append(e.where).append(" · ").append(e.type);
                if (e.count > 1) errors.append(" ×").append(e.count);
                if (!e.message.isEmpty()) errors.append(" · ").append(e.message);
            }
            out.put("recentErrors", errors.toString());
            out.put("buffered", TRACKER.bufferedCount());
            out.put("tracked", TRACKER.totalSegmentsCreated());
            out.put("interactive", TRACKER.isRequireInteractive());
            out.put("pending", OUTBOX.size());
            out.put("procEvents", procEventsSeen);
            out.put("procPending", PROC_OUTBOX.size());
            out.put("procAt", procSnapshotAt);
            out.put("lastFlush", lastFlushAt);
            JSONArray array = new JSONArray();
            for (UsageTracker.Segment s : batch) {
                JSONObject item = new JSONObject();
                item.put("id", s.id);
                item.put("p", s.pkg);
                item.put("u", s.user);
                item.put("d", s.display);
                item.put("s", s.start);
                item.put("e", s.end);
                array.put(item);
            }
            out.put("segments", array);
            JSONArray lives = new JSONArray();
            for (String[] live : TRACKER.liveSegments()) {
                JSONObject entry = new JSONObject();
                entry.put("p", live[0]);
                entry.put("s", Long.parseLong(live[1]));
                entry.put("u", Integer.parseInt(live[2]));
                entry.put("d", Integer.parseInt(live[3]));
                lives.put(entry);
            }
            out.put("lives", lives);
            if (!procBatch.isEmpty()) {
                JSONArray procArray = new JSONArray();
                for (ProcEvent event : procBatch) {
                    procArray.put(event.toJson());
                }
                out.put("procEventList", procArray);
            }
            if (includeSnapshot && !procSnapshot.isEmpty()) {
                try {
                    out.put("procs", new JSONArray(procSnapshot));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("buildPayload", t);
        }
        return out;
    }

    private static void applySettings(String json) {
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            JSONObject object = new JSONObject(json);
            if (object.has("interactive")) {
                TRACKER.setRequireInteractive(object.optBoolean("interactive", true));
            }
            if (object.has("proc")) {
                boolean enabled = object.optBoolean("proc", true);
                ProcessMonitor monitor = processMonitor;
                if (monitor != null) {
                    monitor.setEnabled(enabled);
                } else if (enabled) {
                    startProcessMonitorIfNeeded();
                }
            }
        } catch (Throwable t) {
            log("applySettings", t);
        }
    }

    private static Context ensureContext() {
        Context context = appContext;
        if (context != null) {
            return context;
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            if (thread != null) {
                Object ctx = activityThread.getMethod("getSystemContext").invoke(thread);
                if (ctx instanceof Context) {
                    context = (Context) ctx;
                }
            }
        } catch (Throwable t) {
            log("getSystemContext", t);
        }
        if (context != null) {
            appContext = context;
        }
        return context;
    }

    // ---------------------------------------------------------------- device

    private static void refreshDeviceState(long ts, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastDeviceCheck < 8000) {
            return;
        }
        Context context = ensureContext();
        if (context == null) {
            return;
        }
        lastDeviceCheck = now;
        try {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            boolean interactive = power != null && power.isInteractive();
            KeyguardManager keyguard =
                    (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            boolean locked = keyguard != null && keyguard.isKeyguardLocked();
            TRACKER.onDeviceState(interactive, locked, ts);
        } catch (Throwable t) {
            log("refreshDeviceState", t);
        }
    }

    private static void ensureReceiver() {
        if (receiverRegistered) {
            return;
        }
        Context context = ensureContext();
        Handler handler = worker;
        if (context == null || handler == null) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Protocol.ACTION_SYNC);
            filter.addAction(Protocol.ACTION_SETTINGS);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_SHUTDOWN);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(RECEIVER, filter, Protocol.PERM_CMD, handler,
                        Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(RECEIVER, filter, Protocol.PERM_CMD, handler);
            }
            receiverRegistered = true;
            log("receiver registered");
        } catch (Throwable t) {
            log("registerReceiver", t);
        }
    }

    private static final BroadcastReceiver RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                String action = intent == null ? null : intent.getAction();
                if (action == null) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    refreshDeviceState(now, true);
                } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    TRACKER.onScreen(false, now);
                    collect();
                    flush(true);
                } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                    TRACKER.onDeviceState(true, false, now);
                    collect();
                } else if (Intent.ACTION_SHUTDOWN.equals(action)) {
                    TRACKER.onShutdown(now);
                    collect();
                    flush(true);
                } else if (Protocol.ACTION_SETTINGS.equals(action)) {
                    applySettings(intent.getStringExtra(Protocol.EXTRA_SETTINGS));
                    flush(true);
                } else if (Protocol.ACTION_SYNC.equals(action)) {
                    refreshDeviceState(now, true);
                    flush(true);
                }
            } catch (Throwable t) {
                log("receiver", t);
            }
        }
    };

    /** Periodically re-checks screen/keyguard state in case a broadcast was missed. */
    private static final Runnable WATCHDOG = new Runnable() {
        @Override
        public void run() {
            try {
                ensureReceiver();
                refreshDeviceState(System.currentTimeMillis(), false);
                if (procSnapshotDirty) {
                    scheduleFlush(0);
                }
            } catch (Throwable t) {
                log("watchdog", t);
            }
            Handler h = worker;
            if (h != null) {
                h.postDelayed(this, 15000);
            }
        }
    };

    // ------------------------------------------------------------------- log

    private static void log(String message) {
        try {
            XposedBridge.log(TAG + ": " + message);
            android.util.Log.i(TAG, message);
        } catch (Throwable ignored) {
        }
    }

    private static void log(String message, Throwable t) {
        ErrorLog.record(message, t);
        try {
            XposedBridge.log(TAG + ": " + message + ": " + t);
            XposedBridge.log(t);
            android.util.Log.w(TAG, message, t);
        } catch (Throwable ignored) {
        }
    }
}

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

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Runs inside system_server. Captures usage events reported by the platform, converts them
 * into foreground-time segments and pushes the segments into the module app database.
 *
 * Data path: UsageStatsService.reportEventOrAddToQueue(...) hook
 *            -> UsageTracker -> ContentResolver.call(module app provider)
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

    private static Method mEventType;
    private static Method mTimestamp;
    private static Method mPackage;
    private static Method mClass;
    private static Method mInstanceId;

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
            mClass = eventClass.getMethod("getClassName");
            try {
                mInstanceId = eventClass.getMethod("getInstanceId");
            } catch (Throwable ignored) {
                mInstanceId = null;
            }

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
                // Defensive fallback in case a ROM renamed the queue method.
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
            hookError = hooked == 0 ? "no reportEventOrAddToQueue/reportEvent found" : "";
            log("installed; hooks=" + hooked + " service=" + service.getName());
        } catch (Throwable t) {
            hookError = String.valueOf(t);
            log("install failed", t);
        }

        worker.postDelayed(new Runnable() {
            @Override
            public void run() {
                ensureReceiver();
                refreshDeviceState(System.currentTimeMillis(), true);
                scheduleFlush(0);
            }
        }, 5000);

        worker.postDelayed(WATCHDOG, 20000);
    }

    // ------------------------------------------------------------------ events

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
                handleEvent(user, args[1]);
            } catch (Throwable t) {
                log("handleEvent", t);
            }
        }
    };

    private static void handleEvent(int user, Object event) throws Exception {
        int type = (Integer) mEventType.invoke(event);
        long raw = (Long) mTimestamp.invoke(event);
        long ts = System.currentTimeMillis() - SystemClock.elapsedRealtime() + raw;
        eventsSeen++;
        if (!firstEventLogged) {
            firstEventLogged = true;
            log("first event type=" + type + " pkg=" + readPackage(event));
        }

        switch (type) {
            case UsageTracker.ACTIVITY_RESUMED:
            case UsageTracker.ACTIVITY_PAUSED:
            case UsageTracker.ACTIVITY_STOPPED:
            case UsageTracker.ACTIVITY_DESTROYED: {
                String pkg = (String) mPackage.invoke(event);
                if (pkg == null || pkg.isEmpty()) {
                    return;
                }
                String cls = (String) mClass.invoke(event);
                int instance = 0;
                if (mInstanceId != null) {
                    Object v = mInstanceId.invoke(event);
                    if (v instanceof Integer) {
                        instance = (Integer) v;
                    }
                }
                refreshDeviceState(ts, false);
                TRACKER.onActivity(user, pkg, cls, instance, type, ts);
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

    private static String readPackage(Object event) {
        try {
            Object value = mPackage.invoke(event);
            return value instanceof String ? (String) value : "?";
        } catch (Throwable t) {
            return "?";
        }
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
            synchronized (OUT_LOCK) {
                if (OUTBOX.isEmpty() && !force) {
                    return;
                }
                batch = new ArrayList<>(OUTBOX);
            }
            JSONObject payload = buildPayload(batch);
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
                log("flush failed", t);
            }
            if (ok) {
                synchronized (OUT_LOCK) {
                    int remove = Math.min(batch.size(), OUTBOX.size());
                    if (remove > 0) {
                        OUTBOX.subList(0, remove).clear();
                    }
                }
                lastFlushAt = System.currentTimeMillis();
                applySettings(settings);
            } else {
                scheduleFlush(30000);
            }
        }
    }

    private static JSONObject buildPayload(List<UsageTracker.Segment> batch) {
        JSONObject out = new JSONObject();
        try {
            out.put("v", Protocol.PAYLOAD_VERSION);
            out.put("now", System.currentTimeMillis());
            out.put("events", eventsSeen);
            out.put("installedAt", hookInstallAt);
            out.put("error", hookError);
            out.put("buffered", TRACKER.bufferedCount());
            out.put("tracked", TRACKER.totalSegmentsCreated());
            out.put("interactive", TRACKER.isRequireInteractive());
            out.put("pending", OUTBOX.size());
            out.put("lastFlush", lastFlushAt);
            JSONArray array = new JSONArray();
            for (UsageTracker.Segment s : batch) {
                JSONObject item = new JSONObject();
                item.put("id", s.id);
                item.put("p", s.pkg);
                item.put("u", s.user);
                item.put("s", s.start);
                item.put("e", s.end);
                array.put(item);
            }
            out.put("segments", array);
            String[] live = TRACKER.liveSegment();
            if (live != null) {
                JSONObject liveObject = new JSONObject();
                liveObject.put("p", live[0]);
                liveObject.put("s", Long.parseLong(live[1]));
                liveObject.put("u", Integer.parseInt(live[2]));
                out.put("live", liveObject);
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
        } catch (Throwable t) {
            log("applySettings", t);
        }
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
        try {
            XposedBridge.log(TAG + ": " + message + ": " + t);
            XposedBridge.log(t);
            android.util.Log.w(TAG, message, t);
        } catch (Throwable ignored) {
        }
    }
}

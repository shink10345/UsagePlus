package com.dsh.usageplus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Receives usage segments from the system_server hook and serves read-only summaries.
 *
 * The provider is exported because system_server (uid 1000) is the writer; ingest is gated on
 * caller uid (system/root/self), while {@code summary} is also readable by the GameDock app.
 */
public class IngestProvider extends ContentProvider {

    private static final String TAG = "UsagePlusProvider";

    /** 同工作区的游迹（GameDock）被允许直接读取汇总；写入仍然只限 system/root/自身。 */
    private static final String READER_PACKAGE = "com.dsh.gamedock";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        boolean readRequest = Protocol.METHOD_SUMMARY.equals(method)
                || Protocol.METHOD_PROCS.equals(method)
                || Protocol.METHOD_EVENTS.equals(method);
        boolean privileged = uid == Process.myUid() || uid == Process.SYSTEM_UID || uid == 0;
        if (!privileged && !(readRequest && isTrustedReader(uid))) {
            throw new SecurityException(method + " is restricted, caller=" + uid);
        }
        if (Protocol.METHOD_SUMMARY.equals(method)) {
            return summary(arg);
        }
        if (Protocol.METHOD_PROCS.equals(method)) {
            return procs();
        }
        if (Protocol.METHOD_EVENTS.equals(method)) {
            return events(arg);
        }
        if (!Protocol.METHOD_INGEST.equals(method)) {
            Bundle result = new Bundle();
            result.putBoolean(Protocol.KEY_OK, false);
            return result;
        }
        return ingest(arg);
    }

    /** 最近一次进程快照（system_server 每 3 秒采样；最多落后一个 flush 周期）。 */
    private Bundle procs() {
        Bundle result = new Bundle();
        try {
            SharedPreferences prefs = Settings.prefs(getContext());
            String json = prefs.getString(Protocol.PREF_PROC_SNAPSHOT, "");
            result.putString(Protocol.KEY_PROCS, json == null ? "" : json);
            result.putLong(Protocol.KEY_AT, prefs.getLong(Protocol.PREF_PROC_AT, 0));
            result.putInt("count", prefs.getInt(Protocol.PREF_PROC_COUNT, 0));
            result.putBoolean(Protocol.KEY_OK, true);
        } catch (Throwable t) {
            result.putBoolean(Protocol.KEY_OK, false);
        }
        return result;
    }

    /** 最近进程行为事件，arg = limit（默认 100，最大 500）。 */
    private Bundle events(String arg) {
        Bundle result = new Bundle();
        int limit = 100;
        try {
            if (arg != null && !arg.trim().isEmpty()) {
                limit = Integer.parseInt(arg.trim());
            }
        } catch (Throwable ignored) {
        }
        UsageStore store = new UsageStore(getContext());
        try {
            JSONArray events = store.recentProcEvents(limit);
            result.putString(Protocol.KEY_EVENTS, events.toString());
            result.putBoolean(Protocol.KEY_OK, true);
        } catch (Throwable t) {
            result.putBoolean(Protocol.KEY_OK, false);
        } finally {
            store.close();
        }
        return result;
    }

    // ---------------------------------------------------------------- summary

    /**
     * arg = "from:to" with an optional ";display=main|secondary|all" suffix (default all).
     * Returns Bundle{summary="pkg:ms|pkg:ms", ok=true}.
     */
    private Bundle summary(String arg) {
        Bundle result = new Bundle();
        long from = 0L;
        long to = System.currentTimeMillis();
        int displayFilter = UsageStore.DISPLAY_ALL;
        boolean valid = true;
        if (arg != null) {
            String[] parts = arg.split(";");
            String range = parts[0];
            String[] bounds = range.split(":");
            try {
                if (bounds.length >= 1) {
                    from = Long.parseLong(bounds[0].trim());
                }
                if (bounds.length >= 2) {
                    to = Long.parseLong(bounds[1].trim());
                }
            } catch (Throwable t) {
                valid = false;
            }
            for (int i = 1; i < parts.length; i++) {
                String option = parts[i].trim();
                if (option.startsWith("display=")) {
                    String value = option.substring("display=".length()).trim();
                    if ("main".equalsIgnoreCase(value)) {
                        displayFilter = UsageStore.DISPLAY_MAIN;
                    } else if ("secondary".equalsIgnoreCase(value)) {
                        displayFilter = UsageStore.DISPLAY_SECONDARY;
                    } else {
                        displayFilter = UsageStore.DISPLAY_ALL;
                    }
                }
            }
        }
        if (!valid || to <= from || from < 0) {
            result.putBoolean(Protocol.KEY_OK, false);
            return result;
        }
        UsageStore store = new UsageStore(getContext());
        try {
            java.util.LinkedHashMap<String, Long> map = store.summaryMap(from, to, displayFilter);
            addLiveSegments(map, store, from, to, displayFilter);
            result.putString(Protocol.KEY_SUMMARY, UsageStore.joinSummary(map));
            result.putBoolean(Protocol.KEY_OK, true);
        } catch (Throwable t) {
            result.putBoolean(Protocol.KEY_OK, false);
        } finally {
            store.close();
        }
        return result;
    }

    /**
     * Adds still-open segments when the requested range covers "now", so callers see the same
     * number as the module UI instead of waiting for the current session to be persisted.
     */
    private void addLiveSegments(java.util.LinkedHashMap<String, Long> map, UsageStore store,
                                 long from, long to, int displayFilter) {
        long now = System.currentTimeMillis();
        if (to < now - 120_000L) {
            return;
        }
        try {
            SharedPreferences prefs = Settings.prefs(getContext());
            long contact = prefs.getLong(Protocol.PREF_LAST_CONTACT, 0);
            if (contact == 0 || now - contact > 24L * 3600 * 1000) {
                return;
            }
            JSONObject status = new JSONObject(prefs.getString(Protocol.PREF_HOOK_STATUS, "{}"));
            JSONArray lives = status.optJSONArray("lives");
            if (lives == null) {
                return;
            }
            for (int i = 0; i < lives.length(); i++) {
                JSONObject live = lives.optJSONObject(i);
                if (live == null) {
                    continue;
                }
                String pkg = live.optString("p", "");
                long start = live.optLong("s", 0);
                int display = live.optInt("d", 0);
                if (pkg.isEmpty() || start <= 0 || start < from || start >= to) {
                    continue;
                }
                if (displayFilter == UsageStore.DISPLAY_MAIN && display != 0) {
                    continue;
                }
                if (displayFilter == UsageStore.DISPLAY_SECONDARY && display == 0) {
                    continue;
                }
                int scope = display == 0 ? UsageStore.DISPLAY_MAIN : UsageStore.DISPLAY_SECONDARY;
                if (start <= store.lastEnd(pkg, scope)) {
                    continue;
                }
                long extra = Math.min(now, to) - start;
                if (extra <= 0 || extra > 12L * 3600 * 1000) {
                    continue;
                }
                Long previous = map.get(pkg);
                map.put(pkg, (previous == null ? 0L : previous) + extra);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- ingest

    private Bundle ingest(String arg) {
        Bundle result = new Bundle();
        try {
            JSONObject payload = new JSONObject(arg == null ? "{}" : arg);
            JSONArray segments = payload.optJSONArray("segments");
            JSONArray procEvents = payload.optJSONArray("procEventList");
            UsageStore store = new UsageStore(getContext());
            try {
                if (segments != null || procEvents != null) {
                    store.ingest(segments, procEvents);
                }
                store.prune();
            } finally {
                store.close();
            }
            SharedPreferences prefs = Settings.prefs(getContext());
            SharedPreferences.Editor editor = prefs.edit();
            editor.putLong(Protocol.PREF_LAST_CONTACT, System.currentTimeMillis());
            JSONArray procSnapshot = payload.optJSONArray("procs");
            if (procSnapshot != null) {
                editor.putString(Protocol.PREF_PROC_SNAPSHOT, procSnapshot.toString());
                editor.putLong(Protocol.PREF_PROC_AT, payload.optLong("procAt",
                        System.currentTimeMillis()));
                editor.putInt(Protocol.PREF_PROC_COUNT, procSnapshot.length());
            }
            String statusJson = buildStatus(payload);
            if (procSnapshot == null) {
                try {
                    JSONObject status = new JSONObject(statusJson);
                    status.put("procCount", prefs.getInt(Protocol.PREF_PROC_COUNT, 0));
                    status.put("procAt", prefs.getLong(Protocol.PREF_PROC_AT, 0));
                    statusJson = status.toString();
                } catch (Throwable ignored) {
                }
            }
            editor.putString(Protocol.PREF_HOOK_STATUS, statusJson);
            editor.putString(Protocol.PREF_SETTINGS, Settings.toJson(getContext()));
            editor.commit();
            result.putBoolean(Protocol.KEY_OK, true);
            result.putString(Protocol.KEY_SETTINGS, Settings.toJson(getContext()));
        } catch (Throwable t) {
            Log.w(TAG, "ingest failed", t);
            result.putBoolean(Protocol.KEY_OK, false);
        }
        return result;
    }

    private static String buildStatus(JSONObject payload) {
        try {
            JSONObject status = new JSONObject();
            status.put("events", payload.optLong("events", 0));
            status.put("procEvents", payload.optLong("procEvents", 0));
            status.put("procPending", payload.optLong("procPending", 0));
            status.put("procAt", payload.optLong("procAt", 0));
            status.put("procCount", payload.optJSONArray("procs") == null
                    ? 0 : payload.optJSONArray("procs").length());
            status.put("tracked", payload.optLong("tracked", 0));
            status.put("buffered", payload.optLong("buffered", 0));
            status.put("pending", payload.optLong("pending", 0));
            status.put("installedAt", payload.optLong("installedAt", 0));
            status.put("error", payload.optString("error", ""));
            if (payload.has("activityHook")) {
                status.put("activityHook", payload.optBoolean("activityHook", false));
            }
            if (payload.has("usageStatsHooks")) {
                status.put("usageStatsHooks", payload.optInt("usageStatsHooks", 0));
            }
            if (payload.has("sdk")) {
                status.put("sdk", payload.optInt("sdk", 0));
            }
            if (payload.has("fingerprint")) {
                status.put("fingerprint", payload.optString("fingerprint", ""));
            }
            if (payload.has("recentErrors")) {
                status.put("recentErrors", payload.optString("recentErrors", ""));
            }
            status.put("interactive", payload.optBoolean("interactive", true));
            status.put("at", System.currentTimeMillis());
            JSONArray lives = payload.optJSONArray("lives");
            if (lives != null) {
                status.put("lives", lives);
            }
            return status.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    /** 允许同机的游迹读取只读汇总（不依赖 root 的备用通道）。 */
    private boolean isTrustedReader(int uid) {
        try {
            String[] packages = getContext().getPackageManager().getPackagesForUid(uid);
            if (packages != null) {
                for (String name : packages) {
                    if (READER_PACKAGE.equals(name)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}

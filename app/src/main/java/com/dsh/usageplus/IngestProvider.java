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
        boolean summaryRequest = Protocol.METHOD_SUMMARY.equals(method);
        boolean privileged = uid == Process.myUid() || uid == Process.SYSTEM_UID || uid == 0;
        if (!privileged && !(summaryRequest && isTrustedReader(uid))) {
            throw new SecurityException((summaryRequest ? "summary" : "ingest")
                    + " is restricted, caller=" + uid);
        }
        if (summaryRequest) {
            return summary(arg);
        }
        if (!Protocol.METHOD_INGEST.equals(method)) {
            Bundle result = new Bundle();
            result.putBoolean(Protocol.KEY_OK, false);
            return result;
        }
        return ingest(arg);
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
            UsageStore store = new UsageStore(getContext());
            try {
                if (segments != null) {
                    store.ingest(segments);
                }
                store.prune();
            } finally {
                store.close();
            }
            SharedPreferences prefs = Settings.prefs(getContext());
            SharedPreferences.Editor editor = prefs.edit();
            editor.putLong(Protocol.PREF_LAST_CONTACT, System.currentTimeMillis());
            editor.putString(Protocol.PREF_HOOK_STATUS, buildStatus(payload));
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
            status.put("tracked", payload.optLong("tracked", 0));
            status.put("buffered", payload.optLong("buffered", 0));
            status.put("pending", payload.optLong("pending", 0));
            status.put("installedAt", payload.optLong("installedAt", 0));
            status.put("error", payload.optString("error", ""));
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

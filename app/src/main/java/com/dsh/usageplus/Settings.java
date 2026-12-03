package com.dsh.usageplus;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/** App-side preference store (also the settings authority for the hook). */
public final class Settings {

    public static final String KEY_INTERACTIVE = "require_interactive";
    public static final String KEY_INCLUDE_SYSTEM = "include_system";
    public static final String KEY_LIVE_REFRESH = "live_refresh";
    public static final String KEY_SECONDARY_VIEW = "secondary_view";
    public static final String KEY_PROC_EVENTS = "proc_events";

    private Settings() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(Protocol.PREFS, Context.MODE_PRIVATE);
    }

    public static boolean requireInteractive(Context context) {
        return prefs(context).getBoolean(KEY_INTERACTIVE, true);
    }

    public static void setRequireInteractive(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_INTERACTIVE, value).apply();
    }

    public static boolean includeSystem(Context context) {
        return prefs(context).getBoolean(KEY_INCLUDE_SYSTEM, false);
    }

    public static void setIncludeSystem(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_INCLUDE_SYSTEM, value).apply();
    }

    public static boolean liveRefresh(Context context) {
        return prefs(context).getBoolean(KEY_LIVE_REFRESH, true);
    }

    public static void setLiveRefresh(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_LIVE_REFRESH, value).apply();
    }

    public static boolean secondaryView(Context context) {
        return prefs(context).getBoolean(KEY_SECONDARY_VIEW, false);
    }

    public static void setSecondaryView(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_SECONDARY_VIEW, value).apply();
    }

    public static boolean procEvents(Context context) {
        return prefs(context).getBoolean(KEY_PROC_EVENTS, true);
    }

    public static void setProcEvents(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_PROC_EVENTS, value).apply();
    }

    public static String toJson(Context context) {
        JSONObject object = new JSONObject();
        try {
            object.put("interactive", requireInteractive(context));
            object.put("proc", procEvents(context));
        } catch (Throwable ignored) {
        }
        return object.toString();
    }
}

package com.dsh.usageplus;

/** Shared contract between the system_server hook and the module app. */
public final class Protocol {

    public static final String AUTHORITY = "com.dsh.usageplus.provider";
    public static final String PERM_CMD = "com.dsh.usageplus.permission.HOOK_CMD";

    /** App -> hook: flush pending data / report status. */
    public static final String ACTION_SYNC = "com.dsh.usageplus.action.SYNC";
    /** App -> hook: settings changed, payload in {@link #EXTRA_SETTINGS}. */
    public static final String ACTION_SETTINGS = "com.dsh.usageplus.action.SETTINGS";
    public static final String EXTRA_SETTINGS = "settings";

    public static final String METHOD_INGEST = "ingest";
    /** 外部只读汇总：arg = "from:to"（毫秒），返回 KEY_SUMMARY。供同机其它应用经 root 查询。 */
    public static final String METHOD_SUMMARY = "summary";
    public static final String KEY_SUMMARY = "summary";
    /** 只读：最近一次进程快照（JSON 数组）。 */
    public static final String METHOD_PROCS = "procs";
    public static final String KEY_PROCS = "procs";
    /** 只读：最近进程行为事件（JSON 数组，arg = limit）。 */
    public static final String METHOD_EVENTS = "events";
    public static final String KEY_EVENTS = "events";
    public static final String KEY_AT = "at";

    public static final String KEY_OK = "ok";
    public static final String KEY_SETTINGS = "settings";

    public static final String PREFS = "usageplus";
    public static final String PREF_LAST_CONTACT = "last_contact";
    public static final String PREF_HOOK_STATUS = "hook_status";
    public static final String PREF_SETTINGS = "settings_json";
    public static final String PREF_INCLUDE_SYSTEM = "include_system";
    public static final String PREF_PROC_EVENTS = "proc_events";
    public static final String PREF_PROC_SNAPSHOT = "proc_snapshot";
    public static final String PREF_PROC_AT = "proc_at";
    public static final String PREF_PROC_COUNT = "proc_count";

    public static final int PAYLOAD_VERSION = 2;
    public static final String VERSION_NAME = "1.4.1";

    private Protocol() {
    }
}

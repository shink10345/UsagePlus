package com.dsh.usageplus.proc;

import android.app.ActivityManager;

import org.json.JSONObject;

/** 一条进程快照（AMS 可见的应用进程 + /proc 深字段）。 */
public final class ProcInfo {

    public int pid;
    public int uid;
    public int importance = -1;
    public int ppid = -1;
    public int threads = -1;
    public int rssKb = -1;
    public int oomAdj = 0;
    /** 进程启动时间（epoch millis，按 /proc/uptime 估算）。 */
    public long startEpoch;
    public String name = "";
    public String pkg = "";
    public String state = "";
    /** AMS 给出的全部包名（共享 uid/多包时用），用于包级存活判断；不进入 JSON。 */
    public String[] packages;

    /** 复用上一轮的 /proc 深字段（ppid/线程/RSS/oom/启动时间/状态），避免每轮重读。 */
    public void copyDeepFrom(ProcInfo old) {
        if (old == null) return;
        ppid = old.ppid;
        threads = old.threads;
        rssKb = old.rssKb;
        oomAdj = old.oomAdj;
        startEpoch = old.startEpoch;
        state = old.state;
    }

    public boolean isApp() {
        return uid >= 10000;
    }

    /** 0=前台/可见，1=服务/可感知，2=缓存，3=未知/其它。 */
    public int category() {
        if (importance <= 0) return 3;
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return 0;
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE) return 1;
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) return 2;
        return 3;
    }

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("pid", pid);
        o.put("u", uid);
        o.put("p", pkg);
        o.put("n", name);
        o.put("imp", importance);
        o.put("ppid", ppid);
        o.put("th", threads);
        o.put("rss", rssKb);
        o.put("oom", oomAdj);
        o.put("st", startEpoch);
        o.put("state", state);
        return o;
    }
}

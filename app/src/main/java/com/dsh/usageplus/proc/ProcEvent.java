package com.dsh.usageplus.proc;

import org.json.JSONObject;

import java.util.UUID;

/** 进程行为事件：启动 / 退出 / importance 类别变化。 */
public final class ProcEvent {

    public static final int TYPE_START = 1;
    public static final int TYPE_DIED = 2;
    public static final int TYPE_STATE = 3;

    public final String id = UUID.randomUUID().toString();
    public final int type;
    public final long ts;
    public final ProcInfo info;
    public final int oldImportance;

    public ProcEvent(int type, long ts, ProcInfo info, int oldImportance) {
        this.type = type;
        this.ts = ts;
        this.info = info;
        this.oldImportance = oldImportance;
    }

    public JSONObject toJson() throws Exception {
        JSONObject o = info.toJson();
        o.put("id", id);
        o.put("t", type);
        o.put("ts", ts);
        o.put("oimp", oldImportance);
        return o;
    }
}

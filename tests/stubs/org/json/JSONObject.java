package org.json;

import java.util.HashMap;
import java.util.Map;

/** JVM 测试桩：只提供 ProcInfo.toJson() 用到的 put。 */
public class JSONObject {
    private final Map<String, Object> map = new HashMap<>();

    public JSONObject put(String name, Object value) {
        map.put(name, value);
        return this;
    }

    public JSONObject put(String name, int value) {
        map.put(name, value);
        return this;
    }

    public JSONObject put(String name, long value) {
        map.put(name, value);
        return this;
    }
}

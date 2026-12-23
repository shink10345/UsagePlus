package com.dsh.usageplus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 最近异常留痕：关键路径的 catch 不再无声吞掉。
 *
 * <p>只保留最近 {@link #MAX_ENTRIES} 条、只存位置/类型/简短信息/时间，
 * 不存堆栈与用户数据；进程内环形缓冲，诊断页可看。相同位置+类型
 * 在短时间内重复出现只刷新时间，避免轮询类异常刷屏。</p>
 */
public final class ErrorLog {

    public static final int MAX_ENTRIES = 50;
    private static final long DEDUPE_MS = 60_000L;

    public static final class Entry {
        public final String where;
        public final String type;
        public final String message;
        public final long at;
        public int count;

        Entry(String where, String type, String message, long at) {
            this.where = where;
            this.type = type;
            this.message = message;
            this.at = at;
            this.count = 1;
        }
    }

    private static final ArrayDeque<Entry> ENTRIES = new ArrayDeque<>();

    private ErrorLog() {
    }

    public static void record(String where, Throwable t) {
        if (t == null) return;
        String type = t.getClass().getSimpleName();
        String message = t.getMessage() == null ? "" : t.getMessage();
        if (message.length() > 160) message = message.substring(0, 160);
        long now = System.currentTimeMillis();
        synchronized (ENTRIES) {
            Entry last = ENTRIES.peekLast();
            if (last != null && last.where.equals(where) && last.type.equals(type)
                    && now - last.at < DEDUPE_MS) {
                last.count++;
                return;
            }
            ENTRIES.addLast(new Entry(where, type, message, now));
            while (ENTRIES.size() > MAX_ENTRIES) ENTRIES.removeFirst();
        }
    }

    /** 最近异常，新的在前。 */
    public static List<Entry> recent() {
        synchronized (ENTRIES) {
            ArrayList<Entry> out = new ArrayList<>(ENTRIES);
            java.util.Collections.reverse(out);
            return out;
        }
    }

    public static int size() {
        synchronized (ENTRIES) {
            return ENTRIES.size();
        }
    }

    public static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }
}

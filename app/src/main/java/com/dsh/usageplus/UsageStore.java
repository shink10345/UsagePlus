package com.dsh.usageplus;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** SQLite storage for usage segments (with display attribution). */
public final class UsageStore {

    /** display filters */
    public static final int DISPLAY_ALL = -1;
    public static final int DISPLAY_MAIN = 0;
    public static final int DISPLAY_SECONDARY = 1;

    public static final class Row {
        public String pkg;
        public long ms;
        public int sessions;
        public long lastEnd;
        public boolean live;
    }

    private final Db helper;

    public UsageStore(Context context) {
        this.helper = new Db(context.getApplicationContext());
    }

    public void ingest(JSONArray segments) {
        if (segments == null || segments.length() == 0) {
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < segments.length(); i++) {
                JSONObject item = segments.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String id = item.optString("id", null);
                String pkg = item.optString("p", null);
                long start = item.optLong("s", 0);
                long end = item.optLong("e", 0);
                if (id == null || pkg == null || pkg.isEmpty() || end <= start) {
                    continue;
                }
                ContentValues values = new ContentValues();
                values.put("id", id);
                values.put("pkg", pkg);
                values.put("u", item.optInt("u", 0));
                values.put("d", item.optInt("d", 0));
                values.put("s", start);
                values.put("e", end);
                db.insertWithOnConflict("segments", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static String displayClause(int displayFilter) {
        if (displayFilter == DISPLAY_MAIN) {
            return " AND d = 0";
        }
        if (displayFilter == DISPLAY_SECONDARY) {
            return " AND d <> 0";
        }
        return "";
    }

    /** Rows overlapping [start, end), clamped and aggregated per package. */
    public List<Row> rows(long start, long end, int displayFilter) {
        List<Row> result = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.rawQuery(
                "SELECT pkg, SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER))) AS total,"
                        + " COUNT(*) AS cnt, MAX(e) AS last"
                        + " FROM segments WHERE e > ? AND s < ?" + displayClause(displayFilter)
                        + " GROUP BY pkg HAVING total > 0 ORDER BY total DESC",
                new String[]{String.valueOf(end), String.valueOf(start),
                        String.valueOf(start), String.valueOf(end)});
        try {
            while (cursor.moveToNext()) {
                Row row = new Row();
                row.pkg = cursor.getString(0);
                row.ms = cursor.getLong(1);
                row.sessions = cursor.getInt(2);
                row.lastEnd = cursor.getLong(3);
                result.add(row);
            }
        } finally {
            cursor.close();
        }
        return result;
    }

    /** Raw clamped intervals inside [start, end); used for wall-clock union totals. */
    public List<long[]> intervals(long start, long end, int displayFilter) {
        List<long[]> list = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.rawQuery(
                "SELECT MAX(s, CAST(? AS INTEGER)) AS a, MIN(e, CAST(? AS INTEGER)) AS b"
                        + " FROM segments WHERE e > ? AND s < ?" + displayClause(displayFilter),
                new String[]{String.valueOf(start), String.valueOf(end),
                        String.valueOf(start), String.valueOf(end)});
        try {
            while (cursor.moveToNext()) {
                long a = cursor.getLong(0);
                long b = cursor.getLong(1);
                if (b > a) {
                    list.add(new long[]{a, b});
                }
            }
        } finally {
            cursor.close();
        }
        return list;
    }

    /** Clamped intervals with their package: each entry is {pkg, start, end}. */
    public List<String[]> intervalRows(long start, long end, int displayFilter) {
        List<String[]> list = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.rawQuery(
                "SELECT pkg, MAX(s, CAST(? AS INTEGER)) AS a, MIN(e, CAST(? AS INTEGER)) AS b"
                        + " FROM segments WHERE e > ? AND s < ?" + displayClause(displayFilter),
                new String[]{String.valueOf(start), String.valueOf(end),
                        String.valueOf(start), String.valueOf(end)});
        try {
            while (cursor.moveToNext()) {
                long a = cursor.getLong(1);
                long b = cursor.getLong(2);
                if (b > a) {
                    list.add(new String[]{cursor.getString(0),
                            String.valueOf(a), String.valueOf(b)});
                }
            }
        } finally {
            cursor.close();
        }
        return list;
    }

    /** Milliseconds covered by at least one interval (no double counting). */
    public static long unionMs(List<long[]> intervals) {
        if (intervals == null || intervals.isEmpty()) {
            return 0L;
        }
        List<long[]> sorted = new ArrayList<>(intervals);
        Collections.sort(sorted, new Comparator<long[]>() {
            @Override
            public int compare(long[] a, long[] b) {
                return Long.compare(a[0], b[0]);
            }
        });
        long total = 0;
        long curStart = -1;
        long curEnd = -1;
        for (long[] interval : sorted) {
            long s = interval[0];
            long e = interval[1];
            if (e <= s) {
                continue;
            }
            if (curStart < 0) {
                curStart = s;
                curEnd = e;
            } else if (s > curEnd) {
                total += curEnd - curStart;
                curStart = s;
                curEnd = e;
            } else if (e > curEnd) {
                curEnd = e;
            }
        }
        if (curStart >= 0) {
            total += curEnd - curStart;
        }
        return total;
    }

    public long unionMs(long start, long end, int displayFilter) {
        return unionMs(intervals(start, end, displayFilter));
    }

    /** Milliseconds per day for the 7 days ending at {@code todayStart}; index 6 is today. */
    public long[] weekSeries(String pkg, long todayStart, int displayFilter) {
        long[] series = new long[7];
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = null;
        try {
            for (int i = 0; i < 7; i++) {
                long dayStart = Format.addDays(todayStart, i - 6);
                long dayEnd = Format.addDays(dayStart, 1);
                cursor = db.rawQuery(
                        "SELECT SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER)))"
                                + " FROM segments WHERE pkg = ? AND e > ? AND s < ?"
                                + displayClause(displayFilter),
                        new String[]{String.valueOf(dayEnd), String.valueOf(dayStart), pkg,
                                String.valueOf(dayStart), String.valueOf(dayEnd)});
                if (cursor.moveToFirst()) {
                    series[i] = cursor.getLong(0);
                }
                cursor.close();
                cursor = null;
            }
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return series;
    }

    /** Last stored segment end for a package/display scope (0 when unknown). */
    public long lastEnd(String pkg, int displayFilter) {
        Cursor c = null;
        try {
            c = helper.getReadableDatabase().rawQuery(
                    "SELECT MAX(e) FROM segments WHERE pkg = ?" + displayClause(displayFilter),
                    new String[]{pkg});
            return c.moveToFirst() ? c.getLong(0) : 0L;
        } catch (Throwable t) {
            return 0L;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * pkg -> foreground ms inside [from, to], clamped to the range.
     */
    public LinkedHashMap<String, Long> summaryMap(long from, long to, int displayFilter) {
        LinkedHashMap<String, Long> out = new LinkedHashMap<>();
        if (to <= from) {
            return out;
        }
        Cursor c = null;
        try {
            c = helper.getReadableDatabase().rawQuery(
                    "SELECT pkg, SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER))) AS total"
                            + " FROM segments WHERE e > ? AND s < ?" + displayClause(displayFilter)
                            + " GROUP BY pkg ORDER BY total DESC",
                    new String[]{String.valueOf(to), String.valueOf(from),
                            String.valueOf(from), String.valueOf(to)});
            while (c.moveToNext()) {
                long ms = Math.max(0L, c.getLong(1));
                if (ms > 0) {
                    out.put(c.getString(0), ms);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    /** Compact "pkg:ms|pkg:ms" string, biggest first. */
    public static String joinSummary(Map<String, Long> map) {
        List<Map.Entry<String, Long>> entries = new ArrayList<>(map.entrySet());
        entries.sort(new Comparator<Map.Entry<String, Long>>() {
            @Override
            public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                return Long.compare(b.getValue(), a.getValue());
            }
        });
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Long> entry : entries) {
            if (entry.getValue() == null || entry.getValue() <= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(entry.getKey()).append(':').append(entry.getValue());
        }
        return sb.toString();
    }

    public String summaryText(long from, long to) {
        return joinSummary(summaryMap(from, to, DISPLAY_ALL));
    }

    public void clearAll() {
        helper.getWritableDatabase().delete("segments", null, null);
    }

    public void prune() {
        long cutoff = System.currentTimeMillis() - 120L * 24 * 3600 * 1000;
        helper.getWritableDatabase().delete("segments", "e < ?",
                new String[]{String.valueOf(cutoff)});
    }

    public void close() {
        helper.close();
    }

    private static final class Db extends SQLiteOpenHelper {

        Db(Context context) {
            super(context, "usage.db", null, 2);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE segments ("
                    + "id TEXT PRIMARY KEY,"
                    + "pkg TEXT NOT NULL,"
                    + "u INTEGER NOT NULL DEFAULT 0,"
                    + "d INTEGER NOT NULL DEFAULT 0,"
                    + "s INTEGER NOT NULL,"
                    + "e INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX idx_segments_e ON segments(e)");
            db.execSQL("CREATE INDEX idx_segments_pkg ON segments(pkg, e)");
            db.execSQL("CREATE INDEX idx_segments_d ON segments(d, e)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE segments ADD COLUMN d INTEGER NOT NULL DEFAULT 0");
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_segments_d ON segments(d, e)");
            }
        }
    }
}

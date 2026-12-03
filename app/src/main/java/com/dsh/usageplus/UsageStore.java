package com.dsh.usageplus;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** SQLite storage for usage segments. */
public final class UsageStore {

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
                values.put("s", start);
                values.put("e", end);
                db.insertWithOnConflict("segments", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Rows overlapping [start, end), clamped to that window and aggregated per package. */
    public List<Row> rows(long start, long end) {
        List<Row> result = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.rawQuery(
                "SELECT pkg, SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER))) AS total, COUNT(*) AS cnt, MAX(e) AS last"
                        + " FROM segments WHERE e > ? AND s < ? GROUP BY pkg"
                        + " HAVING total > 0 ORDER BY total DESC",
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

    /** Milliseconds per day for the 7 days ending at {@code todayStart}; index 6 is today. */
    public long[] weekSeries(String pkg, long todayStart) {
        long[] series = new long[7];
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = null;
        try {
            for (int i = 0; i < 7; i++) {
                long dayStart = Format.addDays(todayStart, i - 6);
                long dayEnd = Format.addDays(dayStart, 1);
                cursor = db.rawQuery(
                        "SELECT SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER))) FROM segments"
                                + " WHERE pkg = ? AND e > ? AND s < ?",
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

    public long total(long start, long end) {
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.rawQuery(
                "SELECT SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER))) FROM segments WHERE e > ? AND s < ?",
                new String[]{String.valueOf(end), String.valueOf(start),
                        String.valueOf(start), String.valueOf(end)});
        try {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0L;
        } finally {
            cursor.close();
        }
    }

    public void clearAll() {
        helper.getWritableDatabase().delete("segments", null, null);
    }

    public void prune() {
        long cutoff = System.currentTimeMillis() - 120L * 24 * 3600 * 1000;
        helper.getWritableDatabase().delete("segments", "e < ?",
                new String[]{String.valueOf(cutoff)});
    }

    /**
     * 按包名汇总 [from,to) 内的时长，返回 {@code pkg:ms} 用竖线拼接的紧凑串。
     * 给 ContentProvider 的 summary 方法用，避免外部应用解析复杂 JSON。
     */
    /**
     * pkg -> foreground ms inside [from, to], clamped to the range (a segment that starts
     * before {@code from} or ends after {@code to} only contributes the overlapping part).
     */
    public java.util.LinkedHashMap<String, Long> summaryMap(long from, long to) {
        java.util.LinkedHashMap<String, Long> out = new java.util.LinkedHashMap<>();
        if (to <= from) {
            return out;
        }
        Cursor c = null;
        try {
            c = helper.getReadableDatabase().rawQuery(
                    "SELECT pkg, SUM(MIN(e, CAST(? AS INTEGER)) - MAX(s, CAST(? AS INTEGER))) AS total"
                            + " FROM segments WHERE e > ? AND s < ? GROUP BY pkg ORDER BY total DESC",
                    new String[]{String.valueOf(to), String.valueOf(from),
                            String.valueOf(from), String.valueOf(to)});
            while (c.moveToNext()) {
                long ms = Math.max(0L, c.getLong(1));
                if (ms <= 0) {
                    continue;
                }
                out.put(c.getString(0), ms);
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

    /** Last stored segment end for a package (0 when unknown). */
    public long lastEnd(String pkg) {
        Cursor c = null;
        try {
            c = helper.getReadableDatabase().rawQuery(
                    "SELECT MAX(e) FROM segments WHERE pkg = ?", new String[]{pkg});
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

    /** Compact "pkg:ms|pkg:ms" string, biggest first. */
    public static String joinSummary(java.util.Map<String, Long> map) {
        java.util.List<java.util.Map.Entry<String, Long>> entries =
                new java.util.ArrayList<>(map.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, Long> entry : entries) {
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
        return joinSummary(summaryMap(from, to));
    }

    public void close() {
        helper.close();
    }

    private static final class Db extends SQLiteOpenHelper {

        Db(Context context) {
            super(context, "usage.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE segments ("
                    + "id TEXT PRIMARY KEY,"
                    + "pkg TEXT NOT NULL,"
                    + "u INTEGER NOT NULL DEFAULT 0,"
                    + "s INTEGER NOT NULL,"
                    + "e INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX idx_segments_e ON segments(e)");
            db.execSQL("CREATE INDEX idx_segments_pkg ON segments(pkg, e)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            db.execSQL("DROP TABLE IF EXISTS segments");
            onCreate(db);
        }
    }
}

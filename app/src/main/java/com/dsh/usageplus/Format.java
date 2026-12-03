package com.dsh.usageplus;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** Time formatting and calendar helpers. */
public final class Format {

    private static final String[] WEEK = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};

    private Format() {
    }

    public static String duration(long ms) {
        if (ms < 1000) {
            return "0 秒";
        }
        long seconds = ms / 1000;
        if (seconds < 60) {
            return seconds + " 秒";
        }
        long minutes = seconds / 60;
        if (minutes < 60) {
            long s = seconds % 60;
            return s == 0 ? minutes + " 分钟" : minutes + " 分 " + s + " 秒";
        }
        long hours = minutes / 60;
        long m = minutes % 60;
        return m == 0 ? hours + " 小时" : hours + " 小时 " + m + " 分";
    }

    /** Same as {@link #duration(long)} but always keeps the seconds part (for live ticking). */
    public static String durationSeconds(long ms) {
        long total = Math.max(0, ms) / 1000;
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long seconds = total % 60;
        if (hours > 0) {
            return hours + " 小时 " + minutes + " 分 " + seconds + " 秒";
        }
        if (minutes > 0) {
            return minutes + " 分 " + seconds + " 秒";
        }
        return seconds + " 秒";
    }

    public static String clock(long ts) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ts));
    }

    public static String clockSeconds(long ts) {
        return new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ts));
    }

    public static String date(long ts) {
        return new SimpleDateFormat("M 月 d 日", Locale.getDefault()).format(new Date(ts));
    }

    public static String dateShort(long ts) {
        return new SimpleDateFormat("M/d", Locale.getDefault()).format(new Date(ts));
    }

    public static String weekday(long ts) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(ts);
        return WEEK[calendar.get(Calendar.DAY_OF_WEEK) - 1];
    }

    public static long startOfDay(long ts) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(ts);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar.getTimeInMillis();
    }

    public static long addDays(long ts, int days) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(ts);
        calendar.add(Calendar.DAY_OF_YEAR, days);
        return calendar.getTimeInMillis();
    }
}

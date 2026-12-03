package com.dsh.usageplus;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small programmatic-UI helpers (no AndroidX dependency). */
public final class Ui {

    public static final int BG = 0xFFF2F3F7;
    public static final int CARD = 0xFFFFFFFF;
    public static final int TEXT = 0xFF1B1D22;
    public static final int SUB = 0xFF8A8F99;
    public static final int FAINT = 0xFFB7BCC7;
    public static final int ACCENT = 0xFF4C6FFF;
    public static final int ACCENT_DARK = 0xFF3A5AE0;
    public static final int ACCENT_SOFT = 0xFF6C86FF;
    public static final int TRACK = 0xFFEDEFF5;
    public static final int GREEN = 0xFF23B26D;
    public static final int ORANGE = 0xFFF08A24;
    public static final int LINE = 0xFFEDEFF4;

    private Ui() {
    }

    public static int dp(Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static float sp(Context context, float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                context.getResources().getDisplayMetrics());
    }

    public static TextView text(Context context, CharSequence value, float sizeSp, int color,
                                boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (bold) {
            view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return view;
    }

    public static GradientDrawable rounded(Context context, int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radiusDp));
        return drawable;
    }

    public static GradientDrawable gradient(Context context, int start, int end, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        drawable.setCornerRadius(dp(context, radiusDp));
        return drawable;
    }

    public static GradientDrawable stroke(Context context, int fill, int strokeColor,
                                          float radiusDp, float strokeDp) {
        GradientDrawable drawable = rounded(context, fill, radiusDp);
        drawable.setStroke(dp(context, strokeDp), strokeColor);
        return drawable;
    }

    public static View space(Context context, int heightDp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, heightDp)));
        return view;
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}

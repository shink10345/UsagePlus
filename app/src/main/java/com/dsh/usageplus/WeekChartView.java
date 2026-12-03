package com.dsh.usageplus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Seven day bar chart used in the per-app detail dialog. */
public class WeekChartView extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillToday = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;

    private long[] values = new long[7];
    private String[] labels = new String[7];

    public WeekChartView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        track.setColor(Ui.TRACK);
        fill.setColor(Ui.withAlpha(Ui.ACCENT, 110));
        fillToday.setColor(Ui.ACCENT);
        labelPaint.setColor(Ui.SUB);
        labelPaint.setTextSize(10 * density);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        valuePaint.setColor(Ui.SUB);
        valuePaint.setTextSize(9 * density);
        valuePaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setData(long[] data, String[] dayLabels) {
        if (data != null && data.length == 7) {
            values = data;
        }
        if (dayLabels != null && dayLabels.length == 7) {
            labels = dayLabels;
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        float labelArea = 18 * density;
        float valueArea = 14 * density;
        float chartTop = valueArea;
        float chartBottom = height - labelArea;
        float chartHeight = Math.max(1, chartBottom - chartTop);
        float slot = width / 7f;
        float barWidth = Math.min(slot * 0.46f, 22 * density);
        float radius = barWidth / 2f;

        long max = 1;
        for (long value : values) {
            max = Math.max(max, value);
        }

        for (int i = 0; i < 7; i++) {
            float centerX = slot * i + slot / 2f;
            rect.set(centerX - barWidth / 2f, chartTop, centerX + barWidth / 2f, chartBottom);
            canvas.drawRoundRect(rect, radius, radius, track);

            long value = values[i];
            if (value > 0) {
                float ratio = value / (float) max;
                float barHeight = Math.max(barWidth, chartHeight * ratio);
                rect.set(centerX - barWidth / 2f, chartBottom - barHeight,
                        centerX + barWidth / 2f, chartBottom);
                canvas.drawRoundRect(rect, radius, radius, i == 6 ? fillToday : fill);
                canvas.drawText(shortDuration(value), centerX, chartBottom - barHeight - 4 * density,
                        valuePaint);
            }
            if (labels[i] != null) {
                canvas.drawText(labels[i], centerX, height - 4 * density, labelPaint);
            }
        }
    }

    private static String shortDuration(long ms) {
        long minutes = ms / 60000;
        if (minutes < 60) {
            return minutes + "m";
        }
        long hours = minutes / 60;
        long rest = minutes % 60;
        return rest == 0 ? hours + "h" : hours + "h" + rest;
    }
}

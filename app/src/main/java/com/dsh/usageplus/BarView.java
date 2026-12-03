package com.dsh.usageplus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Thin proportional bar drawn under an app row. */
public class BarView extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float fraction;
    private final float height;

    public BarView(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        height = 3f * density;
        track.setColor(Ui.TRACK);
        fill.setColor(Ui.ACCENT_SOFT);
    }

    public void setFraction(float value) {
        fraction = Math.max(0f, Math.min(1f, value));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (int) Math.ceil(height));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float radius = h / 2f;
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, radius, radius, track);
        if (fraction > 0f) {
            rect.set(0, 0, Math.max(h, w * fraction), h);
            canvas.drawRoundRect(rect, radius, radius, fill);
        }
    }
}

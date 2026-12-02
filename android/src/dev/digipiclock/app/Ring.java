package dev.digipiclock.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/** How full something is: an arc that sweeps up, with the percentage inside. */
final class Ring extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float percent = 0;
    private String center = "–";

    Ring(Context context) {
        super(context);
    }

    void set(float value, String description) {
        center = Math.round(value) + "%";
        setContentDescription(description);
        ValueAnimator sweep = ValueAnimator.ofFloat(percent, value);
        sweep.setDuration(800);
        sweep.setInterpolator(Ui.EASE);
        sweep.addUpdateListener(a -> {
            percent = (float) a.getAnimatedValue();
            invalidate();
        });
        sweep.start();
    }

    @Override
    protected void onMeasure(int width, int height) {
        int side = Math.round(108 * getResources().getDisplayMetrics().density);
        setMeasuredDimension(resolveSize(side, width), side);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density, stroke = 10 * d, r = (getHeight() - stroke) / 2;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(stroke);
        paint.setColor(Ui.RAISE);
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 135, 270, false, paint);
        paint.setColor(percent >= 90 ? Ui.WARN : Ui.ACCENT);
        if (percent > 0) canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 135, 270 * Math.min(100, percent) / 100, false, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Ui.INK);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        paint.setTextSize(24 * d);
        canvas.drawText(center, cx, cy + 8 * d, paint);
    }
}

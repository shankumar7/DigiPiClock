package dev.digipiclock.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** The logo, running: a screen with clock hands going round. Shown only while waiting for the Pi. */
final class Loader extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator spin = ValueAnimator.ofFloat(0f, 1f);

    Loader(Context context) {
        super(context);
        paint.setColor(Ui.ACCENT);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        spin.setDuration(1600);
        spin.setRepeatCount(ValueAnimator.INFINITE);
        spin.setInterpolator(new LinearInterpolator());
        spin.addUpdateListener(a -> invalidate());
        setContentDescription("Loading");
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        spin.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        spin.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onMeasure(int width, int height) {
        float d = getResources().getDisplayMetrics().density;
        setMeasuredDimension(MeasureSpec.getSize(width), Math.round(96 * d));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f, cy = getHeight() / 2f, w = 62 * d, h = 42 * d;
        paint.setStrokeWidth(5 * d);
        canvas.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, 12 * d, 12 * d, paint);
        float turn = (float) spin.getAnimatedValue();
        hand(canvas, cx, cy, turn * 360f * 2, 13 * d, 4 * d);
        hand(canvas, cx, cy, turn * 360f / 2 + 120, 9 * d, 4 * d);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, 3.5f * d, paint);
        paint.setStyle(Paint.Style.STROKE);
    }

    private void hand(Canvas canvas, float cx, float cy, float degrees, float length, float width) {
        double angle = Math.toRadians(degrees - 90);
        paint.setStrokeWidth(width);
        canvas.drawLine(cx, cy, cx + (float) Math.cos(angle) * length, cy + (float) Math.sin(angle) * length, paint);
    }
}

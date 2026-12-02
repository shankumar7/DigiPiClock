package dev.digipiclock.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.function.IntConsumer;

/** Six rising columns, as on the clock: the height says the speed. Tap or slide to choose. */
final class FanBars extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final IntConsumer onChoose;
    private float shown = 0;
    private int speed = 0;
    private ValueAnimator move;

    FanBars(Context context, IntConsumer onChoose) {
        super(context);
        this.onChoose = onChoose;
        setContentDescription("Fan speed, six levels");
        setFocusable(true);
    }

    void setSpeed(int value) {
        speed = value;
        if (move != null) move.cancel();
        move = ValueAnimator.ofFloat(shown, value);
        move.setDuration(320);
        move.setInterpolator(Ui.EASE);
        move.addUpdateListener(a -> {
            shown = (float) a.getAnimatedValue();
            invalidate();
        });
        move.start();
    }

    @Override
    protected void onMeasure(int width, int height) {
        float d = getResources().getDisplayMetrics().density;
        setMeasuredDimension(MeasureSpec.getSize(width), Math.round(150 * d));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density, gap = 8 * d, column = (getWidth() - gap * 5) / 6f;
        for (int i = 0; i < 6; i++) {
            float left = i * (column + gap), top = getHeight() * (1 - (.4f + i * .12f)), fill = Math.max(0, Math.min(1, shown - i));
            paint.setColor(Ui.RAISE);
            canvas.drawRoundRect(left, top, left + column, getHeight(), 12 * d, 12 * d, paint);
            if (fill > 0) {
                paint.setColor(Ui.ACCENT);
                canvas.drawRoundRect(left, getHeight() - (getHeight() - top) * fill, left + column, getHeight(), 12 * d, 12 * d, paint);
            }
            paint.setColor(fill > .5f ? Ui.ON_ACCENT : Ui.INK);
            paint.setTextSize(17 * d);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            canvas.drawText(String.valueOf(i + 1), left + column / 2, getHeight() - 12 * d, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int at = Math.max(1, Math.min(6, (int) (e.getX() / (getWidth() / 6f)) + 1));
        if (e.getAction() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        if (e.getAction() == MotionEvent.ACTION_DOWN || e.getAction() == MotionEvent.ACTION_MOVE) {
            if (at != speed) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                setSpeed(at);
            }
        } else if (e.getAction() == MotionEvent.ACTION_UP) {
            onChoose.accept(speed);
        }
        return true;
    }
}

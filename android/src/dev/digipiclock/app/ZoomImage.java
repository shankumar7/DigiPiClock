package dev.digipiclock.app;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

import java.util.function.IntConsumer;

/** A picture that can be pinched, dragged and double-tapped; a flick at normal size asks for the next one. */
final class ZoomImage extends ImageView {
    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final ScaleGestureDetector pinch;
    private final GestureDetector touch;
    private float fit = 1;

    ZoomImage(Context context, IntConsumer step) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoom(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        touch = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (scale() > fit * 1.05f) reset();
                else zoom(2.5f, e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent from, MotionEvent to, float dx, float dy) {
                if (scale() <= fit * 1.05f) return false;
                matrix.postTranslate(-dx, -dy);
                settle();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent from, MotionEvent to, float vx, float vy) {
                if (from == null || step == null || scale() > fit * 1.05f || Math.abs(vx) < Math.abs(vy) * 1.5f || Math.abs(vx) < 800) return false;
                step.accept(vx < 0 ? 1 : -1);
                return true;
            }
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        pinch.onTouchEvent(e);
        if (!pinch.isInProgress()) touch.onTouchEvent(e);
        return true;
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        post(this::reset);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        post(this::reset);
    }

    private float scale() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private void reset() {
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0 || d.getIntrinsicWidth() <= 0) return;
        fit = Math.min(getWidth() / (float) d.getIntrinsicWidth(), getHeight() / (float) d.getIntrinsicHeight());
        matrix.setScale(fit, fit);
        settle();
    }

    private void zoom(float by, float x, float y) {
        float now = scale(), next = Math.max(fit, Math.min(fit * 8, now * by));
        matrix.postScale(next / now, next / now, x, y);
        settle();
    }

    /** Keep the picture centred while it is smaller than the screen, and its edges on screen when larger. */
    private void settle() {
        Drawable d = getDrawable();
        if (d == null) return;
        matrix.getValues(values);
        float w = d.getIntrinsicWidth() * values[Matrix.MSCALE_X], h = d.getIntrinsicHeight() * values[Matrix.MSCALE_Y];
        float x = values[Matrix.MTRANS_X], y = values[Matrix.MTRANS_Y];
        float toX = w <= getWidth() ? (getWidth() - w) / 2 : Math.min(0, Math.max(getWidth() - w, x));
        float toY = h <= getHeight() ? (getHeight() - h) / 2 : Math.min(0, Math.max(getHeight() - h, y));
        matrix.postTranslate(toX - x, toY - y);
        setImageMatrix(matrix);
    }
}

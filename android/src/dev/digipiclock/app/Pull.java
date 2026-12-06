package dev.digipiclock.app;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Pull the top of a list down to load it again. Does nothing while {@link #pulled} is null. */
final class Pull extends FrameLayout {
    Runnable pulled;
    private final ScrollView scroll;
    private final TextView hint;
    private final float far;
    private final int slop;
    private float x, y;
    private boolean armed, pulling, held;

    Pull(Context context, Ui ui, ScrollView scroll) {
        super(context);
        this.scroll = scroll;
        far = ui.dp(72);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        hint = ui.text("", 13, Ui.ACCENT, true);
        hint.setGravity(Gravity.CENTER);
        hint.setAlpha(0f);
        addView(hint, new LayoutParams(-1, ui.dp(48)));
        addView(scroll, new LayoutParams(-1, -1));
    }

    /** Something inside, a drag to select, wants the rest of this gesture to itself. */
    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallow) {
        held = disallow;
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            x = e.getX();
            y = e.getY();
            held = pulling = false;
            armed = pulled != null && scroll.getScrollY() == 0;
        } else if (action == MotionEvent.ACTION_MOVE && armed && !held) {
            float down = e.getY() - y;
            if (!pulling && down > slop * 2 && down > Math.abs(e.getX() - x) * 1.5f && scroll.getScrollY() == 0) {
                pulling = true;
                MotionEvent cancel = MotionEvent.obtain(e); // so lifting the finger does not also tap a row
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (pulling) {
                float moved = Math.max(0, Math.min(far * 1.4f, down * .45f));
                scroll.setTranslationY(moved);
                hint.setAlpha(Math.min(1f, moved / far));
                hint.setText(moved >= far ? "Release to refresh" : "Pull to refresh");
                return true;
            }
        }
        if (pulling) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean go = action == MotionEvent.ACTION_UP && scroll.getTranslationY() >= far;
                pulling = false;
                scroll.animate().translationY(0).setDuration(220).setInterpolator(Ui.EASE).start();
                hint.animate().alpha(0f).setDuration(220).start();
                if (go && pulled != null) pulled.run();
            }
            return true;
        }
        return super.dispatchTouchEvent(e);
    }
}

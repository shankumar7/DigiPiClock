package dev.digipiclock.app;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.function.IntConsumer;

/** The look of the app: one palette, one radius scale, one motion curve. Matches the clock. */
final class Ui {
    // Bottle green, ivory and brass: quiet, warm, and one metal used sparingly.
    static final int GROUND = 0xFF0C1310, SURFACE = 0xFF131C18, RAISE = 0xFF1C2822, LINE = 0xFF2B3A32,
            INK = 0xFFF2EDE1, SOFT = 0xFFA5ADA3, ACCENT = 0xFFC9AA71, ON_ACCENT = 0xFF171207, DEEP = 0xFF2A2C1F,
            HAIR = 0x33C9AA71, OK = 0xFF93BF9C, WARN = 0xFFDFA35A, BAD = 0xFFD9806B;
    static final PathInterpolator EASE = new PathInterpolator(.23f, 1f, .32f, 1f);
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT, FILL = ViewGroup.LayoutParams.MATCH_PARENT;

    final Context context;

    Ui(Context context) {
        this.context = context;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    /** A surface with a fine brass edge. */
    GradientDrawable framed(int color, float radius) {
        GradientDrawable d = shape(color, radius);
        d.setStroke(Math.max(1, dp(.7f)), HAIR);
        return d;
    }

    /** Headings and large numbers are set in a serif. */
    TextView serif(String value, float size) {
        TextView t = text(value, size, INK, false);
        t.setTypeface(Typeface.SERIF);
        return t;
    }

    RippleDrawable pressable(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x2AFFFFFF), shape(color, radius), shape(0xFFFFFFFF, radius));
    }

    /** Shrinks a little under the finger and springs back; a short haptic confirms the tap. */
    void tap(View v, Runnable action) {
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener((view, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(.96f).scaleY(.96f).setStartDelay(0).setDuration(90).setInterpolator(EASE).start();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(240).setInterpolator(EASE).start();
            }
            return false;
        });
        v.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
    }

    TextView text(String value, float size, int color, boolean strong) {
        TextView t = new TextView(context);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (strong) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    TextView button(String label, boolean primary, Runnable action) {
        TextView b = text(label, 15, primary ? ON_ACCENT : INK, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(52));
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        b.setBackground(pressable(primary ? ACCENT : RAISE, 14));
        tap(b, action);
        return b;
    }

    LinearLayout column() {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }

    LinearLayout card() {
        LinearLayout box = column();
        box.setPadding(dp(18), dp(18), dp(18), dp(18));
        box.setBackground(framed(SURFACE, 18));
        return box;
    }

    /** A small heading above a group. */
    TextView label(String value) {
        TextView t = text(value, 13, SOFT, true);
        t.setPadding(dp(6), dp(12), dp(6), dp(4));
        t.setAccessibilityHeading(true);
        return t;
    }

    /** A row of equally wide things with even gaps. */
    LinearLayout row(View... items) {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < items.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, WRAP, 1);
            p.setMargins(i == 0 ? 0 : dp(5), 0, i == items.length - 1 ? 0 : dp(5), 0);
            line.addView(items[i], p);
        }
        return line;
    }

    /** `view` with a gap above it. */
    <T extends View> T gap(LinearLayout into, T view, float above) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(FILL, WRAP);
        p.topMargin = dp(above);
        into.addView(view, p);
        return view;
    }

    ImageView bubble(int icon, int tint, int ground) {
        ImageView image = new ImageView(context);
        image.setImageResource(icon);
        image.setColorFilter(tint);
        image.setPadding(dp(10), dp(10), dp(10), dp(10));
        image.setBackground(shape(ground, 14));
        image.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return image;
    }

    LinearLayout listRow(int icon, String title, String detail, Runnable action) {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(14), dp(12), dp(14), dp(12));
        line.setBackground(pressable(SURFACE, 16));
        boolean folder = icon == R.drawable.ic_folder;
        line.addView(bubble(icon, folder ? ACCENT : SOFT, folder ? DEEP : RAISE));
        LinearLayout words = column();
        words.setPadding(dp(14), 0, 0, 0);
        TextView name = text(title, 15.5f, INK, true);
        name.setMaxLines(2);
        words.addView(name);
        if (!detail.isEmpty()) words.addView(text(detail, 13, SOFT, false));
        line.addView(words, new LinearLayout.LayoutParams(0, WRAP, 1));
        if (action != null) tap(line, action);
        return line;
    }

    /** A square-ish shortcut: icon, name, one line of state. */
    static final class Tile {
        final LinearLayout view;
        private final Ui ui;
        private final ImageView icon;
        private final TextView detail;

        private Tile(Ui ui, int image, String name) {
            this.ui = ui;
            view = ui.column();
            view.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
            view.setBackground(ui.pressable(SURFACE, 18));
            icon = ui.bubble(image, SOFT, RAISE);
            view.addView(icon);
            ui.gap(view, ui.text(name, 16, INK, true), 10);
            detail = ui.text("…", 13, SOFT, false);
            detail.setSingleLine(true);
            detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            view.addView(detail);
        }

        void state(String value, boolean on) {
            detail.setText(value);
            icon.setColorFilter(on ? ON_ACCENT : SOFT);
            icon.setBackground(ui.shape(on ? ACCENT : RAISE, 14));
            view.setContentDescription(null);
        }
    }

    Tile tile(int image, String name, Runnable action) {
        Tile t = new Tile(this, image, name);
        tap(t.view, action);
        return t;
    }

    /** One choice out of a few, with a highlight that slides to it. */
    View segments(String[] labels, int selected, IntConsumer chosen) {
        FrameLayout box = new FrameLayout(context);
        box.setBackground(shape(RAISE, 14));
        box.setPadding(dp(4), dp(4), dp(4), dp(4));
        View pill = new View(context);
        pill.setBackground(shape(ACCENT, 11));
        box.addView(pill, new FrameLayout.LayoutParams(0, dp(40)));
        LinearLayout line = new LinearLayout(context);
        TextView[] items = new TextView[labels.length];
        int[] now = {selected};
        Runnable paint = () -> {
            for (int i = 0; i < items.length; i++) {
                items[i].setTextColor(i == now[0] ? ON_ACCENT : INK);
                items[i].setSelected(i == now[0]);
            }
        };
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView t = text(labels[i], labels.length > 4 ? 13 : 14, INK, true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            items[i] = t;
            tap(t, () -> {
                if (now[0] == index) return;
                now[0] = index;
                paint.run();
                pill.setVisibility(View.VISIBLE);
                pill.animate().translationX(index * (line.getWidth() / (float) labels.length)).setDuration(280).setInterpolator(EASE).start();
                chosen.accept(index);
            });
            line.addView(t, new LinearLayout.LayoutParams(0, dp(40), 1));
        }
        box.addView(line, new FrameLayout.LayoutParams(FILL, dp(40)));
        line.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l == or - ol) return;
            int width = (r - l) / labels.length;
            v.post(() -> {
                pill.getLayoutParams().width = width;
                pill.setTranslationX(Math.max(0, now[0]) * width);
                pill.setVisibility(now[0] < 0 ? View.INVISIBLE : View.VISIBLE);
                pill.requestLayout();
            });
        });
        paint.run();
        return box;
    }

    /** A thick slider whose fill is the value; a SeekBar underneath, so it stays accessible. */
    View fill(String name, int value, IntConsumer set) {
        FrameLayout box = new FrameLayout(context);
        SeekBar bar = new SeekBar(context);
        bar.setMax(100);
        LayerDrawable track = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                shape(RAISE, 14), new ClipDrawable(shape(0xFF5A4D30, 14), Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        bar.setProgressDrawable(track);
        bar.setThumb(new ColorDrawable(0));
        bar.setSplitTrack(false);
        bar.setPadding(0, 0, 0, 0);
        bar.setMinHeight(dp(60));
        bar.setMaxHeight(dp(60));
        bar.setProgress(value);
        bar.setContentDescription(name);
        TextView title = text(name, 15, INK, true), amount = text(value + "%", 15, INK, true);
        title.setPadding(dp(18), 0, 0, 0);
        amount.setPadding(0, 0, dp(18), 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                amount.setText(v + "%");
            }

            public void onStartTrackingTouch(SeekBar s) { }

            public void onStopTrackingTouch(SeekBar s) {
                set.accept(s.getProgress());
            }
        });
        box.addView(bar, new FrameLayout.LayoutParams(FILL, dp(60)));
        box.addView(title, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_VERTICAL | Gravity.START));
        box.addView(amount, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_VERTICAL | Gravity.END));
        return box;
    }

    /** A panel that rises from the bottom to ask one thing. */
    void sheet(String question, View extra, String yes, Runnable action) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(22), dp(20), dp(20));
        box.setBackground(framed(0xFF18231E, 22));
        box.addView(text(question, 18, INK, true));
        if (extra != null) gap(box, extra, 14);
        gap(box, row(button("Cancel", false, dialog::dismiss), button(yes, true, () -> {
            dialog.dismiss();
            action.run();
        })), 20);
        FrameLayout frame = new FrameLayout(context);
        frame.setPadding(dp(10), 0, dp(10), dp(10));
        frame.addView(box);
        dialog.setContentView(frame);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(FILL, WRAP);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        box.setTranslationY(dp(60));
        box.setAlpha(0f);
        box.animate().translationY(0).alpha(1f).setDuration(300).setInterpolator(EASE).start();
    }

    /** A panel of choices about one thing. */
    void menu(String title, String[] labels, Runnable[] actions) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(22), dp(20), dp(20));
        box.setBackground(framed(0xFF18231E, 22));
        TextView head = text(title, 17, INK, true);
        head.setMaxLines(2);
        box.addView(head);
        for (int i = 0; i < labels.length; i++) {
            final Runnable action = actions[i];
            gap(box, button(labels[i], false, () -> {
                dialog.dismiss();
                action.run();
            }), i == 0 ? 14 : 8);
        }
        FrameLayout frame = new FrameLayout(context);
        frame.setPadding(dp(10), 0, dp(10), dp(10));
        frame.addView(box);
        android.widget.ScrollView scroll = new android.widget.ScrollView(context); // short or sideways screens
        scroll.addView(frame);
        dialog.setContentView(scroll);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(FILL, WRAP);
        dialog.show();
    }

    /** Content arrives in reading order; only the first few are staggered. */
    static void arrive(View v, int index) {
        float rise = 18 * v.getResources().getDisplayMetrics().density;
        v.setAlpha(0f);
        v.setTranslationY(rise);
        v.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(index, 6) * 40L).setDuration(360).setInterpolator(EASE).start();
    }
}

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
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.function.IntConsumer;

/** The look of the app: one palette, one radius scale, one motion curve. Matches the clock. */
final class Ui {
    // Bottle green, ivory and brass: quiet, warm, and one metal used sparingly.
    // The colours are set by Theme.apply before anything is drawn; these are the original ones.
    static int GROUND = 0xFF0C1310, SURFACE = 0xFF131C18, RAISE = 0xFF1C2822, LINE = 0xFF2B3A32,
            INK = 0xFFF2EDE1, SOFT = 0xFFA5ADA3, ACCENT = 0xFFC9AA71, ON_ACCENT = 0xFF171207, DEEP = 0xFF2A2C1F,
            HAIR = 0x33C9AA71, OK = 0xFF93BF9C, WARN = 0xFFDFA35A, BAD = 0xFFD9806B,
            SELECT = 0xFF3D3522, SHEET = 0xFF18231E, DIM = 0xFF5A4D30, SCRIM = 0xCC0C1310, RIPPLE = 0x2AFFFFFF,
            GROUND2 = 0, INDEX = 0, STYLE = 0;
    static boolean LIGHT = false;
    static final PathInterpolator EASE = new PathInterpolator(.23f, 1f, .32f, 1f);
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT, FILL = ViewGroup.LayoutParams.MATCH_PARENT;

    final Context context;

    Ui(Context context) {
        this.context = context;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static int lighten(int color, float by) {
        return Theme.mix(0xFFFFFFFF, color, by);
    }

    static int darken(int color, float by) {
        return Theme.mix(0xFF000000, color, by);
    }

    /** The page behind everything: a flat colour, or a slow gradient for the glass looks. */
    static android.graphics.drawable.Drawable ground() {
        if (GROUND2 == 0) return new ColorDrawable(GROUND);
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{GROUND, GROUND2});
    }

    GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radius * (STYLE == Theme.CLAY ? 1.35f : STYLE == Theme.OUTLINE ? .3f : STYLE == Theme.SKEU ? .8f : 1f)));
        if ((STYLE == Theme.CLAY || STYLE == Theme.SKEU) && (color >>> 24) == 0xFF) { // lit from above
            d.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            d.setColors(STYLE == Theme.SKEU ? new int[]{lighten(color, .16f), darken(color, .14f)}
                    : new int[]{lighten(color, .12f), darken(color, .05f)});
        } else {
            d.setColor(color);
        }
        return d;
    }

    /** Raised styles lift their panels and buttons off the page with a soft shadow. */
    <T extends View> T lift(T view, float height) {
        if (STYLE == Theme.CLAY || STYLE == Theme.SKEU || STYLE == Theme.NEU) view.setElevation(dp(height));
        return view;
    }

    // Shape scale: controls are round, panels 20, pictures 12.
    static final int PANEL = 14;

    /** A surface with an edge that suits the style: a fine brass line, glass rim, bevel or heavy outline. */
    GradientDrawable framed(int color, float radius) {
        GradientDrawable d = shape(color, radius);
        switch (STYLE) {
            case Theme.CLAY:
                break;
            case Theme.GLASS:
                d.setColor((color & 0x00FFFFFF) | 0x66000000);
                d.setStroke(Math.max(1, dp(1f)), (INK & 0x00FFFFFF) | 0x33000000);
                break;
            case Theme.SKEU:
                d.setStroke(Math.max(1, dp(1.2f)), LINE);
                break;
            case Theme.NEU:
                d.setStroke(Math.max(1, dp(1f)), lighten(color, LIGHT ? .7f : .12f));
                break;
            case Theme.OUTLINE:
                d.setStroke(dp(2f), LINE);
                break;
            default:
                d.setStroke(Math.max(1, dp(.5f)), (LINE & 0x00FFFFFF) | 0x99000000);
        }
        return d;
    }

    /** Headings and large numbers are set in a serif. */
    TextView serif(String value, float size) {
        TextView t = text(value, size, INK, false);
        t.setTypeface(Typeface.create(size >= 30 ? "sans-serif-light" : "sans-serif-medium", Typeface.NORMAL));
        t.setLetterSpacing(size >= 30 ? -.02f : 0f);
        return t;
    }

    RippleDrawable pressable(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), shape(color, radius), shape(0xFFFFFFFF, radius));
    }

    /** Shrinks a little under the finger and springs back; a short haptic confirms the tap. */
    void tap(View v, Runnable action) {
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener((view, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                float down = view.getWidth() > dp(240) ? .985f : .96f; // a wide row moves less
                view.animate().scaleX(down).scaleY(down).setStartDelay(0).setDuration(90).setInterpolator(EASE).start();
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
        b.setMinHeight(dp(48));
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        b.setBackground(pressable(primary ? ACCENT : RAISE, 12));
        tap(b, action);
        return lift(b, 0);
    }

    LinearLayout column() {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }

    LinearLayout card() {
        LinearLayout box = column();
        box.setPadding(dp(18), dp(18), dp(18), dp(18));
        box.setBackground(framed(SURFACE, PANEL));
        return lift(box, 0);
    }

    /** The name of a group of things: small, quiet capitals. */
    TextView label(String value) {
        TextView t = text(value.toUpperCase(java.util.Locale.ROOT), 12, SOFT, true);
        t.setLetterSpacing(.1f);
        t.setPadding(dp(6), dp(26), dp(6), dp(8));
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

    /** One panel holding several rows, with a fine line between them. */
    LinearLayout group() {
        LinearLayout box = column();
        box.setBackground(framed(SURFACE, PANEL));
        box.setClipToOutline(true);
        return lift(box, 0);
    }

    <T extends View> T into(LinearLayout group, T row) {
        if (group.getChildCount() > 0) {
            View line = new View(context);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(FILL, Math.max(1, dp(.7f)));
            p.setMargins(dp(16), 0, dp(16), 0);
            group.addView(line, p);
        }
        group.addView(row);
        return row;
    }

    /** A thin bar showing how full something is; it fills as it appears. */
    ProgressBar meter(int percent, int color) {
        ProgressBar bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        LayerDrawable track = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                shape(LINE, 3), new ClipDrawable(shape(color, 3), Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        bar.setProgressDrawable(track);
        bar.setMax(1000);
        bar.setMinHeight(dp(6));
        bar.setMaxHeight(dp(6));
        android.animation.ObjectAnimator fill = android.animation.ObjectAnimator.ofInt(bar, "progress", 0, percent * 10);
        fill.setDuration(600);
        fill.setInterpolator(EASE);
        fill.start();
        return bar;
    }

    ImageView icon(int image, int tint) {
        ImageView view = new ImageView(context);
        view.setImageResource(image);
        view.setColorFilter(tint);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    LinearLayout listRow(int image, String title, String detail, Runnable action) {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(64));
        line.setPadding(dp(18), dp(12), dp(14), dp(12));
        line.setBackground(pressable(0, 0));
        line.addView(icon(image, ACCENT), new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout words = column();
        words.setPadding(dp(16), 0, dp(8), 0);
        TextView name = text(title, 15.5f, INK, true);
        name.setMaxLines(2);
        words.addView(name);
        if (!detail.isEmpty()) words.addView(text(detail, 13, SOFT, false));
        line.addView(words, new LinearLayout.LayoutParams(0, WRAP, 1));
        if (action != null) {
            line.addView(icon(R.drawable.ic_chevron, SOFT), new LinearLayout.LayoutParams(dp(18), dp(18)));
            tap(line, action);
        }
        return line;
    }

    /** Something the Pi controls: what it is on the left, how it is on the right. */
    static final class Control {
        final LinearLayout view;
        private final ImageView icon;
        private final TextView detail;

        private Control(Ui ui, int image, String name) {
            view = new LinearLayout(ui.context);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setMinimumHeight(ui.dp(60));
            view.setPadding(ui.dp(18), ui.dp(10), ui.dp(14), ui.dp(10));
            view.setBackground(ui.pressable(0, 0));
            icon = ui.icon(image, SOFT);
            view.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
            TextView title = ui.text(name, 16, INK, true);
            title.setPadding(ui.dp(16), 0, ui.dp(12), 0);
            view.addView(title);
            detail = ui.text("", 14.5f, SOFT, false);
            detail.setGravity(Gravity.END);
            detail.setSingleLine(true);
            detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            view.addView(detail, new LinearLayout.LayoutParams(0, WRAP, 1));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
            p.leftMargin = ui.dp(8);
            view.addView(ui.icon(R.drawable.ic_chevron, SOFT), p);
        }

        void state(String value, boolean on) {
            detail.setText(value);
            detail.setTextColor(on ? ACCENT : SOFT);
            icon.setColorFilter(on ? ACCENT : SOFT);
        }
    }

    Control control(int image, String name, Runnable action) {
        Control c = new Control(this, image, name);
        tap(c.view, action);
        return c;
    }

    /** One choice out of a few, with a highlight that slides to it. */
    View segments(String[] labels, int selected, IntConsumer chosen) {
        FrameLayout box = new FrameLayout(context);
        box.setBackground(shape(RAISE, 14));
        box.setPadding(dp(4), dp(4), dp(4), dp(4));
        View pill = new View(context);
        pill.setBackground(shape(ACCENT, 10));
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
                shape(RAISE, 14), new ClipDrawable(shape(DIM, 14), Gravity.START, ClipDrawable.HORIZONTAL)});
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
        sheet(question, extra, "Cancel", null, yes, action);
    }

    /** Back or a tap outside only closes. With yes null there is just the other button. */
    Dialog sheet(String question, View extra, String no, Runnable otherwise, String yes, Runnable action) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(22), dp(20), dp(20));
        box.setBackground(framed(SHEET, 22));
        box.addView(text(question, 18, INK, true));
        if (extra != null) gap(box, extra, 14);
        View refuse = button(no, false, () -> {
            dialog.dismiss();
            if (otherwise != null) otherwise.run();
        });
        gap(box, yes == null ? refuse : row(refuse, button(yes, true, () -> {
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
        return dialog;
    }

    /** A panel of choices about one thing. */
    void menu(String title, String[] labels, Runnable[] actions) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(22), dp(20), dp(20));
        box.setBackground(framed(SHEET, 22));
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

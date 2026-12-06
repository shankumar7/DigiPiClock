package dev.digipiclock.app;

import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

/** Choosing the app's theme, and sending it to the clock when the clock is to match. */
final class Look {
    private Look() { }

    private static String hex(int color) {
        return String.format("#%06X", color & 0xFFFFFF);
    }

    /** What the clock needs to wear this theme. The phone's choice wins whenever Match is on. */
    static JSONObject payload(boolean match) throws org.json.JSONException {
        JSONObject colors = new JSONObject().put("ground", hex(Ui.GROUND)).put("surface", hex(Ui.SURFACE))
                .put("raise", hex(Ui.RAISE)).put("line", hex(Ui.LINE)).put("ink", hex(Ui.INK)).put("soft", hex(Ui.SOFT))
                .put("accent", hex(Ui.ACCENT)).put("on_accent", hex(Ui.ON_ACCENT)).put("ground2", hex(Ui.GROUND2 == 0 ? Ui.GROUND : Ui.GROUND2));
        return new JSONObject().put("match", match).put("name", Theme.name(Ui.INDEX)).put("light", Ui.LIGHT)
                .put("style", new String[]{"flat", "clay", "glass", "skeuo", "neu", "outline"}[Ui.STYLE]).put("colors", colors);
    }

    /** Tells the Pi which theme to wear (or that it should wear its own). Quiet when the Pi is out of reach. */
    static void push(MainActivity app) {
        if (app.api == null) return;
        final Api to = app.api;
        final boolean match = app.prefs.getBoolean("match", false);
        app.work(() -> to.post("/api/theme", payload(match)), r -> { }, why -> { });
    }

    static void picker(MainActivity app) {
        Ui ui = app.ui;
        Dialog dialog = new Dialog(app);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(16));
        box.setBackground(ui.framed(Ui.SHEET, 22));
        box.addView(ui.text("Choose a theme", 18, Ui.INK, true));
        ui.gap(box, ui.text("The first is the original. Everything changes at once.", 13.5f, Ui.SOFT, false), 4);
        LinearLayout grid = ui.column();
        LinearLayout line = null;
        for (int i = 0; i < Theme.TABLE.length; i++) {
            if (i % 3 == 0) {
                line = new LinearLayout(app);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
                p.topMargin = ui.dp(12);
                grid.addView(line, p);
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
            p.setMargins(ui.dp(4), 0, ui.dp(4), 0);
            final int index = i;
            line.addView(swatch(app, i, () -> {
                dialog.dismiss();
                if (index == Ui.INDEX) return;
                app.prefs.edit().putInt("theme", index).apply();
                app.recreate();
            }), p);
        }
        ScrollView scroll = new ScrollView(app);
        scroll.addView(grid);
        box.addView(scroll, new LinearLayout.LayoutParams(-1, ui.dp(430)));
        FrameLayout frame = new FrameLayout(app);
        frame.setPadding(ui.dp(10), 0, ui.dp(10), ui.dp(10));
        frame.addView(box);
        dialog.setContentView(frame);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(-1, -2);
        dialog.show();
    }

    /** A small picture of a theme: its page, a panel on it, and its accent. */
    private static View swatch(MainActivity app, int index, Runnable pick) {
        Ui ui = app.ui;
        int[] c = Theme.swatch(index);
        LinearLayout cell = ui.column();
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout art = new FrameLayout(app);
        GradientDrawable page = new GradientDrawable();
        page.setColor(c[0]);
        page.setCornerRadius(ui.dp(Theme.style(index) == Theme.OUTLINE ? 4 : Theme.style(index) == Theme.CLAY ? 20 : 14));
        page.setStroke(ui.dp(index == Ui.INDEX ? 2.5f : 1f), index == Ui.INDEX ? Ui.ACCENT : Ui.LINE);
        art.setBackground(page);
        View panel = new View(app);
        GradientDrawable p = new GradientDrawable();
        p.setColor(c[1]);
        p.setCornerRadius(ui.dp(Theme.style(index) == Theme.OUTLINE ? 2 : 8));
        if (Theme.style(index) == Theme.OUTLINE || Theme.style(index) == Theme.GLASS) p.setStroke(ui.dp(1.2f), Theme.mix(c[2], c[0], .5f));
        panel.setBackground(p);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, ui.dp(26), Gravity.TOP);
        pl.setMargins(ui.dp(10), ui.dp(12), ui.dp(10), 0);
        art.addView(panel, pl);
        View dot = new View(app);
        GradientDrawable d = new GradientDrawable();
        d.setColor(c[2]);
        d.setCornerRadius(ui.dp(7));
        dot.setBackground(d);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(ui.dp(34), ui.dp(12), Gravity.BOTTOM | Gravity.START);
        dl.setMargins(ui.dp(10), 0, 0, ui.dp(10));
        art.addView(dot, dl);
        cell.addView(art, new LinearLayout.LayoutParams(-1, ui.dp(76)));
        TextView name = ui.text(Theme.name(index), 12.5f, index == Ui.INDEX ? Ui.ACCENT : Ui.INK, true);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setPadding(0, ui.dp(6), 0, 0);
        cell.addView(name);
        ui.tap(cell, pick);
        cell.setContentDescription(Theme.name(index));
        return cell;
    }
}

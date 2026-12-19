package dev.digipiclock.app;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;

/** One thing at a time: the fan, the TV, the monitor, or what is shown on the Pi itself. */
final class RemoteScreen {
    private final MainActivity app;
    private int device = 0;
    private LinearLayout panel;
    private int shown = 0; // answers for a device no longer shown are ignored

    RemoteScreen(MainActivity app) {
        this.app = app;
    }

    void show() {
        app.subtitle("Fan, TV, monitor and the Pi's screen");
        app.add(app.ui.segments(new String[]{"Fan", "TV", "Monitor", "Cast"}, device, i -> {
            device = i;
            fill();
        }));
        panel = app.add(app.ui.column());
        fill();
    }

    private void fill() {
        panel.removeAllViews();
        shown++;
        if (device == 0) fan();
        else if (device == 1) tv();
        else if (device == 2) monitor();
        else cast();
        for (int i = 0; i < panel.getChildCount(); i++) Ui.arrive(panel.getChildAt(i), i);
    }

    /** The next visit to Remote shows what the Pi is playing. */
    void openCast() {
        device = 3;
        app.show(MainActivity.REMOTE);
    }

    private void cast() {
        Ui ui = app.ui;
        LinearLayout box = ui.card();
        TextView title = ui.serif("Looking…", 22);
        title.setMaxLines(2);
        TextView where = ui.text("", 13.5f, Ui.SOFT, false);
        box.addView(title);
        ui.gap(box, where, 4);
        final boolean[] paused = {false};
        final int[] at = {0}, length = {0};
        TextView play = ui.button("Pause", true, () -> send(paused[0] ? "resume" : "pause", null));
        LinearLayout keys = ui.row(ui.button("Back 10 s", false, () -> send("seek", Math.max(0, at[0] - 10))), play,
                ui.button("On 10 s", false, () -> send("seek", length[0] > 0 ? Math.min(length[0], at[0] + 10) : at[0] + 10)));
        ui.gap(box, keys, 14);
        LinearLayout volume = ui.column();
        ui.gap(box, volume, 10);
        View stop = ui.button("Stop", false, () -> send("stop", null));
        ui.gap(box, stop, 10);
        ui.gap(panel, box, 6);
        keys.setVisibility(View.GONE);
        stop.setVisibility(View.GONE);

        ui.gap(panel, ui.button("Send a video from this phone", false, () -> app.pick(MainActivity.PICK_CAST)), 16);
        TextView mirror = ui.button(Mirror.running ? "Stop mirroring" : "Mirror my screen", Mirror.running, () -> {
            if (Mirror.running) Mirror.stop(app);
            else app.askToMirror();
        });
        ui.gap(panel, mirror, 10);
        ui.gap(panel, ui.text("A video keeps playing with this phone locked. Mirroring shows whatever is on this screen, "
                + "without sound, and shows nothing while the screen is off. A tap on the Pi ends either one.", 13, Ui.SOFT, false), 12);

        final int mine = shown;
        Runnable poll = () -> {
            if (mine != shown) return;
            app.work(() -> app.api.get("/api/cast"), state -> {
                if (mine != shown) return;
                boolean on = state.optBoolean("playing");
                boolean file = on && "file".equals(state.optString("kind"));
                paused[0] = state.optBoolean("paused");
                at[0] = state.optInt("position");
                length[0] = state.optInt("duration");
                title.setText(on ? state.optString("name") : "Nothing is on the Pi's screen");
                where.setText(file ? clock(at[0]) + " of " + clock(length[0]) + (paused[0] ? " · paused" : "") : "");
                play.setText(paused[0] ? "Play" : "Pause");
                keys.setVisibility(file ? View.VISIBLE : View.GONE);
                stop.setVisibility(on ? View.VISIBLE : View.GONE);
                if (file && volume.getChildCount() == 0) {
                    volume.addView(ui.fill("Volume", state.optInt("volume", 100), v -> send("volume", v)));
                } else if (!file) {
                    volume.removeAllViews();
                }
            }, why -> {
                if (mine == shown) title.setText(why.startsWith("Not found") ? "Update the Pi in Settings" : why);
            });
        };
        Mirror.changed = () -> {
            if (mine != shown || app.tab != MainActivity.REMOTE) return;
            mirror.setText(Mirror.running ? "Stop mirroring" : "Mirror my screen");
            poll.run();
        };
        poll.run();
        app.every(2000, poll);
    }

    private static String clock(int seconds) {
        return seconds >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    private void send(String action, Integer value) {
        app.work(() -> app.api.post("/api/cast", new org.json.JSONObject().put("action", action).put("value", value)), r -> { }, app::toast);
    }

    private TextView key(String label, String path, String name, Object value) {
        return app.ui.button(label, false, () -> app.command(path, name, value));
    }

    private void fan() {
        Ui ui = app.ui;
        LinearLayout box = ui.card();
        TextView state = ui.serif("Fan", 24);
        box.addView(state);
        FanBars bars = new FanBars(app, speed -> {
            state.setText("Speed " + speed);
            app.command("/api/fan", "speed", speed);
        });
        ui.gap(box, bars, 18);
        ui.gap(box, ui.row(key("On", "/api/fan", "power", true), key("Off", "/api/fan", "power", false), key("Sleep", "/api/fan", "sleep", true)), 16);
        ui.gap(panel, box, 6);
        int mine = shown;
        app.work(() -> app.api.get("/api/fan"), f -> {
            if (mine != shown || f.isNull("power")) return;
            boolean on = f.getBoolean("power");
            bars.setSpeed(on ? f.optInt("speed") : 0);
            state.setText(on ? "Speed " + f.optInt("speed") : "Off");
        }, why -> state.setText("Not reachable"));
    }

    private void tv() {
        Ui ui = app.ui;
        ui.gap(panel, ui.row(key("Power", "/api/tv", "key", "POWER"), key("Home", "/api/tv", "key", "HOME"), key("Back", "/api/tv", "key", "BACK")), 6);

        // a round direction pad: four arrows around OK
        FrameLayout pad = new FrameLayout(app);
        GradientDrawable disc = ui.framed(Ui.SURFACE, 0);
        disc.setShape(GradientDrawable.OVAL);
        pad.setBackground(disc);
        arrow(pad, R.drawable.ic_up, "Up", "DPAD_UP", Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        arrow(pad, R.drawable.ic_down, "Down", "DPAD_DOWN", Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        arrow(pad, R.drawable.ic_left, "Left", "DPAD_LEFT", Gravity.START | Gravity.CENTER_VERTICAL);
        arrow(pad, R.drawable.ic_right, "Right", "DPAD_RIGHT", Gravity.END | Gravity.CENTER_VERTICAL);
        TextView ok = ui.button("OK", true, () -> app.command("/api/tv", "key", "DPAD_CENTER"));
        ok.setTextSize(18);
        ok.setBackground(ui.pressable(Ui.ACCENT, 48));
        ok.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        pad.addView(ok, new FrameLayout.LayoutParams(ui.dp(96), ui.dp(96), Gravity.CENTER));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ui.dp(256), ui.dp(256));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = p.bottomMargin = ui.dp(20);
        panel.addView(pad, p);

        ui.gap(panel, ui.row(key("Vol −", "/api/tv", "key", "VOLUME_DOWN"), key("Mute", "/api/tv", "key", "VOLUME_MUTE"), key("Vol +", "/api/tv", "key", "VOLUME_UP")), 0);
        ui.gap(panel, ui.label("Apps"), 4);
        ui.gap(panel, ui.row(key("YouTube", "/api/tv", "app", "youtube"), key("Netflix", "/api/tv", "app", "netflix"), key("Prime", "/api/tv", "app", "prime")), 4);
    }

    private void arrow(FrameLayout pad, int image, String name, String code, int where) {
        android.widget.ImageView t = app.ui.icon(image, Ui.INK);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        t.setPadding(app.dp(20), app.dp(20), app.dp(20), app.dp(20));
        t.setContentDescription(name);
        t.setBackground(app.ui.pressable(0, 36));
        app.ui.tap(t, () -> app.command("/api/tv", "key", code));
        pad.addView(t, new FrameLayout.LayoutParams(app.dp(72), app.dp(72), where));
    }

    private void monitor() {
        Ui ui = app.ui;
        LinearLayout box = ui.card();
        Loader waiting = new Loader(app);
        box.addView(waiting);
        ui.gap(panel, box, 6);
        int mine = shown;
        app.work(() -> app.api.get("/api/desk"), d -> {
            if (mine != shown) return;
            box.removeView(waiting);
            if (!d.optBoolean("configured") || !d.optBoolean("online")) {
                box.addView(ui.text(d.optBoolean("configured") ? "The computer wired to the monitor is off." : "The monitor is not set up.", 15, Ui.SOFT, false));
                return;
            }
            JSONArray inputs = d.getJSONArray("inputs");
            String[] names = new String[inputs.length()];
            int current = -1;
            for (int i = 0; i < names.length; i++) {
                names[i] = inputs.getString(i);
                if (names[i].equals(d.optString("current"))) current = i;
            }
            box.addView(ui.text("Show", 16, Ui.INK, true));
            View choose = ui.segments(names, current, i -> app.command("/api/desk", "input", names[i]));
            ui.gap(box, choose, 12);
            if (!d.isNull("brightness")) ui.gap(box, ui.fill("Brightness", d.getInt("brightness"), v -> app.command("/api/desk", "brightness", v)), 18);
            if (!d.isNull("volume")) ui.gap(box, ui.fill("Volume", d.getInt("volume"), v -> app.command("/api/desk", "volume", v)), 12);
        }, why -> {
            box.removeView(waiting);
            box.addView(ui.text(why, 15, Ui.SOFT, false));
        });
    }
}

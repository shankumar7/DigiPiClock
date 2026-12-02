package dev.digipiclock.app;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** The Pi at a glance: time, drives, and a shortcut to everything it controls. */
final class HomeScreen {
    private final MainActivity app;

    HomeScreen(MainActivity app) {
        this.app = app;
    }

    void show() {
        Ui ui = app.ui;
        app.subtitle(app.prefs.getString("address", ""));

        LinearLayout hero = ui.column();
        hero.setPadding(ui.dp(22), ui.dp(18), ui.dp(22), ui.dp(20));
        GradientDrawable sky = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF17405A, 0xFF101A28});
        sky.setCornerRadius(ui.dp(30));
        hero.setBackground(sky);
        TextClock time = new TextClock(app);
        time.setFormat12Hour("h:mm");
        time.setFormat24Hour("HH:mm");
        time.setTextSize(64);
        time.setTextColor(Ui.INK);
        time.setTypeface(Typeface.create("sans-serif-thin", Typeface.NORMAL));
        time.setIncludeFontPadding(false);
        hero.addView(time);
        TextClock date = new TextClock(app);
        date.setFormat12Hour("EEEE, d MMMM");
        date.setFormat24Hour("EEEE, d MMMM");
        date.setTextSize(15);
        date.setTextColor(0xFFC4D6E5);
        ui.gap(hero, date, 6);
        TextView link = ui.text("●  Reaching the Pi…", 13.5f, Ui.SOFT, true);
        ui.gap(hero, link, 18);
        app.add(hero);

        LinearLayout drives = new LinearLayout(app);
        app.add(drives);

        Ui.Tile fan = ui.tile(R.drawable.ic_fan, "Fan", () -> app.show(MainActivity.REMOTE));
        Ui.Tile tv = ui.tile(R.drawable.ic_tv, "TV", () -> app.show(MainActivity.REMOTE));
        Ui.Tile monitor = ui.tile(R.drawable.ic_monitor, "Monitor", () -> app.show(MainActivity.REMOTE));
        Ui.Tile printer = ui.tile(R.drawable.ic_print, "Printer", () -> app.show(MainActivity.PRINT));
        app.add(ui.row(fan.view, tv.view));
        app.add(ui.row(monitor.view, printer.view));

        LinearLayout health = ui.card();
        app.add(health);

        app.work(() -> app.api.get("/api/status"), s -> {
            link.setText("●  Pi online" + (s.isNull("temp") ? "" : " · " + Math.round(s.getDouble("temp")) + " °C"));
            link.setTextColor(Ui.OK);
            fillDrives(drives, s.getJSONArray("drives"));
            fillHealth(health, s);
        }, why -> {
            link.setText("●  " + why);
            link.setTextColor(Ui.WARN);
            ui.gap(hero, ui.button("Try again", true, () -> app.show(MainActivity.HOME)), 14);
            health.addView(ui.text("No details while the Pi is unreachable.", 14, Ui.SOFT, false));
        });
        app.work(() -> app.api.get("/api/fan"), f -> {
            boolean on = f.optBoolean("power");
            fan.state(f.isNull("power") ? "Not reachable" : on ? "Speed " + f.optInt("speed") : "Off", on);
        }, why -> fan.state("Not reachable", false));
        app.work(() -> app.api.get("/api/tv"), t -> {
            boolean on = t.optBoolean("on");
            tv.state(!t.optBoolean("configured") ? "Not set up" : t.isNull("on") ? "Not reachable" : on ? "On" : "Standby", on);
        }, why -> tv.state("Not reachable", false));
        app.work(() -> app.api.get("/api/desk"), d -> monitor.state(!d.optBoolean("configured") ? "Not set up"
                : !d.optBoolean("online") ? "Computer off" : d.isNull("current") ? "On" : d.getString("current"), d.optBoolean("online")),
                why -> monitor.state("Not reachable", false));
        app.work(() -> app.api.get("/api/printer"), p -> {
            String state = p.getString("state");
            int jobs = p.getJSONArray("jobs").length();
            printer.state(state.equals("ready") ? "Ready" : state.equals("printing") ? jobs + (jobs == 1 ? " job" : " jobs")
                    : state.equals("offline") ? "Offline" : state.equals("stopped") ? "Paused" : "Not set up", state.equals("ready") || state.equals("printing"));
        }, why -> printer.state("Tap to print", false));
    }

    private void fillDrives(LinearLayout into, JSONArray drives) throws org.json.JSONException {
        Ui ui = app.ui;
        LinearLayout[] boxes = new LinearLayout[drives.length()];
        for (int i = 0; i < boxes.length; i++) {
            JSONObject d = drives.getJSONObject(i);
            String name = d.getString("name");
            LinearLayout box = ui.card();
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            Ring ring = new Ring(app);
            box.addView(ring, new LinearLayout.LayoutParams(-1, -2));
            TextView title = ui.text(name, 15.5f, Ui.INK, true), detail;
            boolean mounted = d.optBoolean("mounted");
            if (mounted) {
                ring.set((float) d.getDouble("percent"), name + " " + Math.round(d.getDouble("percent")) + " percent full");
                detail = ui.text(FilesScreen.size(d.getLong("free")) + " free", 13, Ui.SOFT, false);
                ui.tap(box, () -> {
                    app.files.folder = name.toLowerCase(java.util.Locale.ROOT);
                    app.show(MainActivity.FILES);
                });
            } else {
                detail = ui.text("Not mounted", 13, Ui.BAD, true);
            }
            title.setGravity(Gravity.CENTER);
            detail.setGravity(Gravity.CENTER);
            ui.gap(box, title, 6);
            box.addView(detail, new LinearLayout.LayoutParams(-1, -2));
            boxes[i] = box;
        }
        into.addView(ui.row(boxes), new LinearLayout.LayoutParams(-1, -2));
        Ui.arrive(into, 0);
    }

    private void fillHealth(LinearLayout into, JSONObject s) throws org.json.JSONException {
        Ui ui = app.ui;
        into.addView(ui.text("Health", 16, Ui.INK, true));
        JSONArray services = s.getJSONArray("services");
        for (int i = 0; i < services.length(); i++) {
            JSONObject v = services.getJSONObject(i);
            boolean ok = "ok".equals(v.getString("level"));
            line(into, v.getString("name"), ok ? "Running" : v.getString("state"), ok ? Ui.OK : Ui.WARN);
        }
        boolean power = s.optInt("throttled") == 0;
        line(into, "Power", power ? "OK" : "Check the supply", power ? Ui.OK : Ui.WARN);
        long up = s.getLong("uptime");
        line(into, "Up for", up / 86400 + " d " + up / 3600 % 24 + " h", Ui.INK);
    }

    private void line(LinearLayout into, String name, String value, int color) {
        TextView right = app.ui.text(value, 14.5f, color, true);
        right.setGravity(Gravity.END);
        app.ui.gap(into, app.ui.row(app.ui.text(name, 14.5f, Ui.SOFT, false), right), 12);
    }
}

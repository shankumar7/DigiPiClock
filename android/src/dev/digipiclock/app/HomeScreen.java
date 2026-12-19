package dev.digipiclock.app;

import android.graphics.Typeface;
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
        app.subtitle("");

        // the time stands on the page itself: no box around the one thing every screen starts from
        LinearLayout hero = ui.column();
        hero.setPadding(ui.dp(6), 0, ui.dp(6), ui.dp(6));
        TextClock time = new TextClock(app);
        time.setFormat12Hour("h:mm");
        time.setFormat24Hour("HH:mm");
        time.setTextSize(80);
        time.setTextColor(Ui.INK);
        time.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        time.setIncludeFontPadding(false);
        hero.addView(time);
        TextClock date = new TextClock(app);
        date.setFormat12Hour("EEEE, d MMMM");
        date.setFormat24Hour("EEEE, d MMMM");
        date.setTextSize(17);
        date.setTextColor(Ui.INK);
        ui.gap(hero, date, 4);
        TextView link = ui.text("Reaching the Pi…", 14, Ui.SOFT, false);
        ui.gap(hero, link, 4);
        app.add(hero);

        LinearLayout storage = app.add(ui.column());

        Ui.Control leet = ui.control(R.drawable.ic_check, "LeetCode", () -> app.startActivity(
                new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Nag.PAGE))));
        leet.view.setVisibility(android.view.View.GONE);
        ui.into(app.add(ui.group()), leet.view);
        app.work(() -> app.api.get("/api/leetcode"), l -> {
            if (!l.optBoolean("configured")) return;
            leet.view.setVisibility(android.view.View.VISIBLE);
            leet.state(l.optBoolean("done") ? "Done today" : !l.isNull("error") ? l.getString("error") : "Not done yet today", l.optBoolean("done"));
            if (l.optBoolean("done")) app.getSystemService(android.app.NotificationManager.class).cancel(3);
        }, why -> { });

        app.add(ui.label("Controls"));
        LinearLayout controls = app.add(ui.group());
        Ui.Control fan = ui.control(R.drawable.ic_fan, "Fan", () -> app.show(MainActivity.REMOTE));
        Ui.Control tv = ui.control(R.drawable.ic_tv, "TV", () -> app.show(MainActivity.REMOTE));
        Ui.Control monitor = ui.control(R.drawable.ic_monitor, "Monitor", () -> app.show(MainActivity.REMOTE));
        Ui.Control printer = ui.control(R.drawable.ic_print, "Printer", () -> app.show(MainActivity.PRINT));
        for (Ui.Control c : new Ui.Control[]{fan, tv, monitor, printer}) ui.into(controls, c.view);

        LinearLayout health = app.add(ui.column());

        app.work(() -> app.api.get("/api/status"), s -> {
            link.setText("Pi online" + (s.isNull("temp") ? "" : ", " + Math.round(s.getDouble("temp")) + " °C"));
            link.setTextColor(Ui.OK);
            fillDrives(storage, s.getJSONArray("drives"));
            fillHealth(health, s);
        }, why -> {
            link.setText(why);
            link.setTextColor(Ui.WARN);
            ui.gap(hero, ui.button("Try again", true, () -> app.show(MainActivity.HOME)), 14);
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
        }, why -> printer.state("", false));
    }

    private void fillDrives(LinearLayout into, JSONArray drives) throws org.json.JSONException {
        Ui ui = app.ui;
        into.addView(ui.label("Storage"));
        LinearLayout group = ui.group();
        for (int i = 0; i < drives.length(); i++) {
            JSONObject d = drives.getJSONObject(i);
            String name = d.getString("name");
            boolean mounted = d.optBoolean("mounted");
            int percent = (int) Math.round(d.optDouble("percent", 0));
            LinearLayout box = ui.column();
            box.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(16));
            box.setBackground(ui.pressable(0, 0));
            TextView free = ui.text(mounted ? FilesScreen.size(d.getLong("free")) + " free" : "Not mounted", 14,
                    mounted ? Ui.SOFT : Ui.BAD, !mounted);
            free.setGravity(Gravity.END);
            box.addView(ui.row(ui.text(name, 16, Ui.INK, true), free));
            if (mounted) {
                ui.gap(box, ui.meter(percent, percent >= 90 ? Ui.WARN : Ui.ACCENT), 10);
                box.setContentDescription(name + ", " + percent + " percent full, " + free.getText());
                ui.tap(box, () -> {
                    app.files.folder = name.toLowerCase(java.util.Locale.ROOT);
                    app.show(MainActivity.FILES);
                });
            }
            ui.into(group, box);
        }
        into.addView(group);
        Ui.arrive(into, 0);
    }

    private void fillHealth(LinearLayout into, JSONObject s) throws org.json.JSONException {
        Ui ui = app.ui;
        into.addView(ui.label("Health"));
        LinearLayout group = ui.group();
        JSONArray services = s.getJSONArray("services");
        for (int i = 0; i < services.length(); i++) {
            JSONObject v = services.getJSONObject(i);
            boolean ok = "ok".equals(v.getString("level"));
            line(group, v.getString("name"), ok ? "Running" : v.getString("state"), ok ? Ui.OK : Ui.WARN);
        }
        boolean power = s.optInt("throttled") == 0;
        line(group, "Power", power ? "OK" : "Check the supply", power ? Ui.OK : Ui.WARN);
        long up = s.getLong("uptime");
        line(group, "Up for", up / 86400 + " d " + up / 3600 % 24 + " h", Ui.INK);
        into.addView(group);
        Ui.arrive(into, 1);
    }

    private void line(LinearLayout group, String name, String value, int color) {
        TextView right = app.ui.text(value, 14.5f, color, true);
        right.setGravity(Gravity.END);
        LinearLayout row = app.ui.row(app.ui.text(name, 14.5f, Ui.SOFT, false), right);
        row.setPadding(app.dp(18), app.dp(14), app.dp(18), app.dp(14));
        app.ui.into(group, row);
    }
}

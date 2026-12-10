package dev.digipiclock.app;

import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** App updates, how the app behaves, the clock's screen, pairing, and the Pi itself. */
final class SettingsScreen {
    private final MainActivity app;
    private Updater.Release available;
    private boolean updating = false;
    private int part = 0; // this app, the clock, the Pi

    SettingsScreen(MainActivity app) {
        this.app = app;
    }

    void show() {
        Ui ui = app.ui;
        app.subtitle("This app, the clock and the Pi");
        app.add(ui.segments(new String[]{"App", "Clock", "Pi"}, part, i -> {
            part = i;
            app.show(MainActivity.SETTINGS);
        }));
        if (part == 1) clockScreen();
        else if (part == 2) pi();
        else thisApp();
    }

    private void thisApp() {
        Ui ui = app.ui;
        LinearLayout update = ui.card();
        update.addView(ui.serif("DigiPi " + Updater.installed(app), 22));
        TextView state = ui.text(available == null ? "Updates come from this project's GitHub releases."
                : "Version " + available.version + " is available (" + FilesScreen.size(available.size) + ").", 14, available == null ? Ui.SOFT : Ui.ACCENT, false);
        ui.gap(update, state, 6);
        if (available != null && !available.notes.trim().isEmpty()) {
            TextView notes = ui.text(available.notes.trim(), 13, Ui.SOFT, false);
            notes.setMaxLines(12);
            ui.gap(update, notes, 10);
        }
        ui.gap(update, available == null
                ? ui.button("Check for updates", true, () -> {
                    state.setText("Checking…");
                    checkForUpdate(true);
                })
                : ui.button("Download and install", true, this::install), 16);
        app.add(update);

        appearance();
        preferences();

        LinearLayout phone = ui.card();
        phone.addView(ui.serif("This phone", 19));
        ui.gap(phone, ui.text("Paired with " + app.prefs.getString("address", ""), 14, Ui.SOFT, false), 6);
        ui.gap(phone, ui.button("Forget this Pi", false, () -> ui.sheet("Sign this phone out?", null, "Sign out", () -> {
            app.prefs.edit().remove("token").apply();
            Find.sync(app);
            app.connect();
            app.files.folder = "";
            app.files.forget();
            app.show(MainActivity.HOME);
        })), 16);
        app.add(phone);
    }

    private void pi() {
        Ui ui = app.ui;
        LinearLayout pi = ui.card();
        pi.addView(ui.serif("Raspberry Pi", 19));
        software(pi);
        ui.gap(pi, ui.text("File shares stop for about a minute while it restarts.", 14, Ui.SOFT, false), 18);
        ui.gap(pi, ui.button("Restart the Pi", false, () -> ui.sheet("Restart the Pi?", null, "Restart",
                () -> app.command("/api/restart", "confirm", true))), 16);
        app.add(pi);
    }

    private void appearance() {
        Ui ui = app.ui;
        LinearLayout card = ui.card();
        card.addView(ui.serif("Appearance", 19));
        ui.gap(card, ui.text("Theme", 14, Ui.SOFT, false), 14);
        ui.gap(card, ui.button(Theme.name(Ui.INDEX), false, () -> Look.picker(app)), 6);
        toggle(card, "Match the clock to this theme", app.prefs.getBoolean("match", false), on -> {
            app.prefs.edit().putBoolean("match", on).apply();
            Look.push(app);
        });
        ui.gap(card, ui.text("When on, the clock on the Pi wears the same colours as this app. Its photo and time stay as they are.",
                13, Ui.SOFT, false), 2);
        app.add(card);
    }

    private void preferences() {
        Ui ui = app.ui;
        LinearLayout card = ui.card();
        card.addView(ui.serif("Preferences", 19));
        choice(card, "Open the app on", "start", new String[]{"Home", "Files", "Remote", "Print"});
        choice(card, "Show folders as", "view", new String[]{"Automatic", "List", "Grid"});
        choice(card, "Sort files by", "sort", new String[]{"Name", "Date", "Size", "Type"});
        toggle(card, "Picture previews", app.prefs.getBoolean("thumbs", true),
                on -> app.prefs.edit().putBoolean("thumbs", on).apply());
        toggle(card, "Look for app updates daily", app.prefs.getBoolean("auto", true),
                on -> app.prefs.edit().putBoolean("auto", on).apply());
        toggle(card, "LeetCode reminder every 2 hours", app.prefs.getBoolean("leetcode", true), on -> {
            app.prefs.edit().putBoolean("leetcode", on).apply();
            Nag.schedule(app);
        });
        toggle(card, "Let the clock ring this phone", app.prefs.getBoolean("find", false), on -> {
            app.prefs.edit().putBoolean("find", on).apply();
            if (on) app.askToNotify();
            Find.sync(app);
        });
        ui.gap(card, ui.text("Tap Find phone on the clock and this phone rings, even on silent. Works while it is on Wi-Fi "
                + "with Tailscale on. Uses a little battery.", 13, Ui.SOFT, false), 2);
        long kept = folderSize(app.getCacheDir());
        ui.gap(card, ui.button("Clear cached files (" + FilesScreen.size(kept) + ")", false, () -> {
            app.files.forget();
            Viewer.wipe(app);
            app.show(MainActivity.SETTINGS);
        }), 16);
        app.add(card);
    }

    private static long folderSize(File at) {
        File[] inside = at.listFiles();
        if (inside == null) return at.length();
        long total = 0;
        for (File f : inside) total += folderSize(f);
        return total;
    }

    private void choice(LinearLayout card, String name, String key, String[] options) {
        app.ui.gap(card, app.ui.text(name, 14, Ui.SOFT, false), 14);
        app.ui.gap(card, app.ui.segments(options, app.prefs.getInt(key, 0), i -> app.prefs.edit().putInt(key, i).apply()), 6);
    }

    private void toggle(LinearLayout card, String name, boolean on, java.util.function.Consumer<Boolean> set) {
        android.widget.Switch s = new android.widget.Switch(app);
        s.setText(name);
        s.setTextSize(15);
        s.setTextColor(Ui.INK);
        s.setMinHeight(app.dp(52));
        s.setChecked(on);
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new android.content.res.ColorStateList(states, new int[]{Ui.ACCENT, Ui.SOFT}));
        s.setTrackTintList(new android.content.res.ColorStateList(states, new int[]{Ui.DIM, Ui.RAISE}));
        s.setOnCheckedChangeListener((v, now) -> set.accept(now));
        app.ui.gap(card, s, 8);
    }

    /** The Pi's own display: brightness, its night times, and switching off when the phone leaves. */
    private void clockScreen() {
        Ui ui = app.ui;
        LinearLayout card = ui.card();
        card.addView(ui.serif("Clock screen", 19));
        TextView state = ui.text("Reading its settings…", 14, Ui.SOFT, false);
        ui.gap(card, state, 6);
        app.add(card);
        app.work(() -> app.api.get("/api/screen"), s -> {
            card.removeView(state);
            ui.gap(card, ui.fill("Day", s.getInt("day"), v -> app.command("/api/screen", "day", v)), 12);
            toggle(card, "Dim at night", s.getBoolean("schedule"), on -> app.command("/api/screen", "schedule", on));
            ui.gap(card, ui.fill("Night", s.getInt("night"), v -> app.command("/api/screen", "night", v)), 12);
            ui.gap(card, ui.row(time("Night from", "start", s.getInt("start")), time("until", "end", s.getInt("end"))), 12);
            toggle(card, "Screen off when your phone leaves", s.getBoolean("away_off"),
                    on -> app.command("/api/screen", "away_off", on));
        }, why -> state.setText(why.startsWith("Not found") ? "Update the Pi first (below) to change these." : why));
    }

    private TextView time(String label, String key, int minutes) {
        int[] now = {minutes};
        TextView[] button = new TextView[1];
        button[0] = app.ui.button(label + " " + clock(minutes), false, () -> new android.app.TimePickerDialog(app, (v, h, m) -> {
            now[0] = h * 60 + m;
            button[0].setText(label + " " + clock(now[0]));
            app.command("/api/screen", key, now[0]);
        }, now[0] / 60, now[0] % 60, true).show());
        return button[0];
    }

    private static String clock(int minutes) {
        return String.format(java.util.Locale.US, "%02d:%02d", minutes / 60, minutes % 60);
    }

    private boolean piUpdating = false;

    /** The Pi's own program: whether GitHub has a newer one, and a button that installs it. */
    private void software(LinearLayout card) {
        Ui ui = app.ui;
        TextView state = ui.text(piUpdating ? "Updating the Pi. This takes up to a minute." : "Checking its software…", 14, Ui.SOFT, false);
        ui.gap(card, state, 6);
        LinearLayout action = ui.column();
        card.addView(action);
        if (piUpdating) return;
        app.work(() -> app.api.get("/api/update"), reply -> {
            if (!reply.isNull("error")) {
                state.setText(reply.getString("error"));
            } else if (!reply.getBoolean("available")) {
                state.setText("Software is up to date (" + reply.getString("latest") + ").");
            } else {
                state.setText("New software: " + reply.getString("subject"));
                state.setTextColor(Ui.ACCENT);
                ui.gap(action, ui.button("Update the Pi", true, () -> ui.sheet("Update the Pi?",
                        ui.text("It downloads the latest version from this project on GitHub, tests it, then restarts its service. "
                                + "Transfers in progress will stop.", 14, Ui.SOFT, false),
                        "Update", this::updatePi)), 12);
            }
        }, why -> state.setText(why.startsWith("Not found")
                ? "Its software is too old to update from here. Update it once by hand."
                : why));
    }

    private void updatePi() {
        if (piUpdating) return;
        piUpdating = true;
        app.show(MainActivity.SETTINGS);
        final Api api = app.api;
        app.background(() -> {
            String done;
            try {
                org.json.JSONObject reply = api.post("/api/update", new org.json.JSONObject().put("confirm", true));
                if (!reply.isNull("error")) {
                    done = reply.getString("error");
                } else {
                    String changed = reply.getJSONArray("changed").toString();
                    done = changed.length() > 2 && !cameBack(api)
                            ? "The update was installed but the Pi has not answered since. The old files are in ~/.cache/digipi/previous on the Pi."
                            : changed.contains("index.html") ? "Pi updated. Restart the Pi to refresh its own screen." : "Pi updated.";
                }
            } catch (Exception e) {
                done = "Update not confirmed: " + MainActivity.reason(e);
            }
            final String message = done;
            app.runOnUiThread(() -> {
                piUpdating = false;
                if (app.isDestroyed()) return;
                app.toast(message);
                if (app.tab == MainActivity.SETTINGS && app.api != null) app.show(MainActivity.SETTINGS);
            });
        });
    }

    /** Waits for the restarted service to answer: "updated" is only said if it does. */
    private static boolean cameBack(Api api) throws InterruptedException {
        Thread.sleep(6_000); // it is told to restart two seconds after answering
        for (long until = System.currentTimeMillis() + 60_000; System.currentTimeMillis() < until; Thread.sleep(3_000)) {
            try {
                api.get("/api/status");
                return true;
            } catch (java.io.IOException stillRestarting) {
                // try again
            }
        }
        return false;
    }

    /** Asks GitHub at most once a day by itself, or whenever the button is pressed. */
    void checkForUpdate(boolean asked) {
        if (!asked && !app.prefs.getBoolean("auto", true)) return;
        if (!asked && System.currentTimeMillis() - app.prefs.getLong("checked", 0) < 24 * 3600_000L) return;
        app.background(() -> {
            try {
                Updater.Release latest = Updater.latest();
                app.runOnUiThread(() -> {
                    if (app.isDestroyed()) return;
                    app.prefs.edit().putLong("checked", System.currentTimeMillis()).apply();
                    available = latest != null && Updater.newer(latest.version, Updater.installed(app)) ? latest : null;
                    app.badge(available != null);
                    if (asked && available == null) app.toast("You have the latest version.");
                    if (app.tab == MainActivity.SETTINGS && app.api != null) app.show(MainActivity.SETTINGS);
                });
            } catch (Exception e) {
                if (asked) app.runOnUiThread(() -> {
                    if (app.isDestroyed()) return;
                    app.toast("Could not check for updates: " + e.getMessage());
                    if (app.tab == MainActivity.SETTINGS && app.api != null) app.show(MainActivity.SETTINGS);
                });
            }
        });
    }

    private void install() {
        if (updating || available == null) return;
        if (!app.getPackageManager().canRequestPackageInstalls()) {
            app.toast("Allow DigiPi to install updates, then tap Download again.");
            app.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.getPackageName())));
            return;
        }
        updating = true;
        final Updater.Release release = available;
        final MainActivity.Transfer shown = app.new Transfer("Downloading version " + release.version);
        app.background(() -> {
            try {
                File apk = Updater.download(app, release, percent -> shown.at(percent, 100));
                Updater.install(app, apk);
                shown.finish("Ready to install. Confirm in the Android prompt.", null);
            } catch (Exception e) {
                shown.finish("Update failed: " + e.getMessage(), null);
            }
            app.runOnUiThread(() -> updating = false);
        });
    }
}

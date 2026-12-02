package dev.digipiclock.app;

import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** App updates, this phone's pairing, and restarting the Pi. */
final class SettingsScreen {
    private final MainActivity app;
    private Updater.Release available;
    private boolean updating = false;

    SettingsScreen(MainActivity app) {
        this.app = app;
    }

    void show() {
        Ui ui = app.ui;
        app.subtitle("App, pairing and the Pi");
        LinearLayout update = ui.card();
        update.addView(ui.text("DigiPi " + Updater.installed(app), 20, Ui.INK, true));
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

        LinearLayout phone = ui.card();
        phone.addView(ui.text("This phone", 16, Ui.INK, true));
        ui.gap(phone, ui.text("Paired with " + app.prefs.getString("address", ""), 14, Ui.SOFT, false), 6);
        ui.gap(phone, ui.button("Forget this Pi", false, () -> ui.sheet("Sign this phone out?", null, "Sign out", () -> {
            app.prefs.edit().remove("token").apply();
            app.connect();
            app.files.folder = "";
            app.show(MainActivity.HOME);
        })), 16);
        app.add(phone);

        LinearLayout pi = ui.card();
        pi.addView(ui.text("Raspberry Pi", 16, Ui.INK, true));
        ui.gap(pi, ui.text("File shares stop for about a minute while it restarts.", 14, Ui.SOFT, false), 6);
        ui.gap(pi, ui.button("Restart the Pi", false, () -> ui.sheet("Restart the Pi?", null, "Restart",
                () -> app.command("/api/restart", "confirm", true))), 16);
        app.add(pi);
    }

    /** Asks GitHub at most once a day by itself, or whenever the button is pressed. */
    void checkForUpdate(boolean asked) {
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

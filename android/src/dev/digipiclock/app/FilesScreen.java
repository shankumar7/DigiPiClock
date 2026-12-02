package dev.digipiclock.app;

import android.content.ContentValues;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.webkit.MimeTypeMap;
import android.widget.EditText;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** Browse the NAS drives, download, upload and make folders. */
final class FilesScreen {
    private final MainActivity app;
    String folder = "";

    FilesScreen(MainActivity app) {
        this.app = app;
    }

    static String size(long b) {
        if (b >= 1_000_000_000L) return String.format(Locale.US, "%.1f GB", b / 1e9);
        if (b >= 1_000_000L) return String.format(Locale.US, "%.1f MB", b / 1e6);
        return Math.max(1, b / 1000) + " KB";
    }

    void show() {
        Ui ui = app.ui;
        final String here = folder;
        app.subtitle(here.isEmpty() ? "The drives on your Pi" : here.replace("/", "  ›  "));
        if (!here.isEmpty()) {
            app.add(ui.row(ui.button("Back", false, this::up), ui.button("New folder", false, this::newFolder),
                    ui.button("Upload", true, () -> app.pick(MainActivity.PICK_UPLOAD))));
        }
        app.load(() -> app.api.get("/api/files?path=" + Api.encode(here)), reply -> {
            JSONArray entries = reply.getJSONArray("entries");
            if (entries.length() == 0) app.note(here.isEmpty() ? "No drive is mounted on the Pi." : "This folder is empty.");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject e = entries.getJSONObject(i);
                String name = e.getString("name");
                boolean dir = e.getBoolean("dir");
                long bytes = e.optLong("size");
                String path = here.isEmpty() ? name : here + "/" + name;
                app.add(ui.listRow(dir ? R.drawable.ic_folder : R.drawable.ic_file, here.isEmpty() ? name.toUpperCase(Locale.ROOT) : name,
                        dir ? (here.isEmpty() ? "Drive" : "Folder") : size(bytes), () -> {
                            if (dir) {
                                folder = path;
                                app.show(MainActivity.FILES);
                            } else {
                                ui.sheet(name, ui.text(size(bytes) + " · saved to Downloads/DigiPi", 14, Ui.SOFT, false),
                                        "Download", () -> download(path, name, bytes));
                            }
                        }));
            }
        });
    }

    /** One level up; false if already at the top. */
    boolean up() {
        if (folder.isEmpty()) return false;
        int cut = folder.lastIndexOf('/');
        folder = cut < 0 ? "" : folder.substring(0, cut);
        app.show(MainActivity.FILES);
        return true;
    }

    private void newFolder() {
        EditText name = app.field("Folder name", "", InputType.TYPE_CLASS_TEXT);
        String into = folder;
        app.ui.sheet("New folder", name, "Create", () -> {
            String typed = name.getText().toString().trim();
            if (typed.isEmpty() || typed.contains("/")) return;
            app.work(() -> app.api.post("/api/mkdir", new JSONObject().put("path", into + "/" + typed)),
                    r -> app.show(MainActivity.FILES), app::toast);
        });
    }

    private void download(String path, String name, long bytes) {
        final Api from = app.api;
        final MainActivity.Transfer shown = app.new Transfer("Downloading " + name);
        app.background(() -> {
            Uri target = null;
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DigiPi");
                values.put(MediaStore.Downloads.IS_PENDING, 1);
                target = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                try (OutputStream out = app.getContentResolver().openOutputStream(target)) {
                    from.download(path, out, done -> shown.at(done, bytes));
                }
                values.clear();
                values.put(MediaStore.Downloads.IS_PENDING, 0);
                app.getContentResolver().update(target, values, null, null);
                Uri saved = target;
                shown.finish("Saved " + name + ". Tap to open.", () -> open(saved, name));
            } catch (Exception e) {
                if (target != null) app.getContentResolver().delete(target, null, null);
                shown.finish("Download failed: " + MainActivity.reason(e), null);
            }
        });
    }

    private void open(Uri uri, String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        // Never hand an installable file to the installer from here: it came from a shared drive.
        if ("application/vnd.android.package-archive".equals(type)) type = "application/octet-stream";
        try {
            app.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type == null ? "*/*" : type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (Exception e) {
            app.toast("No app on this phone opens that file.");
        }
    }

    void upload(Uri uri) {
        String name = app.nameOf(uri), into = folder;
        final Api to = app.api;
        final MainActivity.Transfer shown = app.new Transfer("Uploading " + name);
        app.background(() -> {
            try (AssetFileDescriptor file = app.getContentResolver().openAssetFileDescriptor(uri, "r");
                 InputStream in = file.createInputStream()) {
                long length = file.getLength();
                if (length < 0) throw new java.io.IOException("This app does not say how large the file is. Save it to the phone first.");
                to.send("PUT", "/api/file?path=" + Api.encode(into + "/" + name), in, length, sent -> shown.at(sent, length));
                shown.finish("Uploaded " + name, null);
                app.runOnUiThread(() -> {
                    if (app.tab == MainActivity.FILES && folder.equals(into)) app.show(MainActivity.FILES);
                });
            } catch (Exception e) {
                shown.finish(MainActivity.reason(e), null);
            }
        });
    }
}

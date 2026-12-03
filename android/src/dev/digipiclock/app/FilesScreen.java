package dev.digipiclock.app;

import android.content.ContentValues;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Browse the NAS drives and look at what is on them; save, upload and make folders. */
final class FilesScreen {
    private static final int PAGE = 60;

    private static final class Entry {
        String name, path;
        boolean dir;
        long size, time;
    }

    private final MainActivity app;
    String folder = "";
    private int sort = 0; // name, newest, largest
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final ExecutorService thumbWorker = Executors.newFixedThreadPool(4);
    private volatile int misses = 0; // several in a row: the Pi cannot make them here, stop asking
    private final java.util.Map<String, JSONObject> seen = new java.util.HashMap<>(); // last list of each folder
    private List<Entry> entries = new ArrayList<>();
    private LinearLayout list;
    private String search = "";
    private int shown = PAGE;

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
        misses = 0;
        search = "";
        shown = PAGE;
        app.subtitle(here.isEmpty() ? "Tap a file to view it" : "Hold a file to save it");
        if (!here.isEmpty()) {
            app.add(trail(here));
            app.add(ui.row(ui.button("New folder", false, this::newFolder),
                    ui.button("Upload", true, () -> app.pick(MainActivity.PICK_UPLOAD))));
        }
        final LinearLayout page = app.add(app.ui.column());
        final JSONObject before = seen.get(here);
        Loader waiting = null;
        if (before != null) {
            try {
                render(page, here, before);
            } catch (org.json.JSONException e) {
                seen.remove(here);
            }
        } else {
            page.addView(waiting = new Loader(app));
        }
        final Loader loader = waiting;
        app.work(() -> app.api.get("/api/files?path=" + Api.encode(here)), reply -> {
            if (loader != null) page.removeView(loader);
            seen.put(here, reply);
            if (before == null || !before.toString().equals(reply.toString())) render(page, here, reply);
        }, why -> {
            if (loader != null) page.removeView(loader);
            if (before != null) app.toast("Showing the last list. " + why);
            else page.addView(app.ui.text(why, 14.5f, Ui.WARN, false));
        });
    }

    void forget() {
        seen.clear();
        thumbs.evictAll();
        File[] old = new File(app.getCacheDir(), "thumbs").listFiles();
        if (old != null) for (File f : old) f.delete();
    }

    private void render(LinearLayout page, String here, JSONObject reply) throws org.json.JSONException {
        page.removeAllViews();
        JSONArray found = reply.getJSONArray("entries");
        entries = new ArrayList<>();
        for (int i = 0; i < found.length(); i++) {
            JSONObject o = found.getJSONObject(i);
            Entry e = new Entry();
            e.name = o.getString("name");
            e.dir = o.getBoolean("dir");
            e.size = o.optLong("size");
            e.time = o.optLong("time");
            e.path = here.isEmpty() ? e.name : here + "/" + e.name;
            entries.add(e);
        }
        if (entries.isEmpty()) {
            app.ui.gap(page, app.ui.text(here.isEmpty() ? "No drive is mounted on the Pi." : "This folder is empty.", 14.5f, Ui.SOFT, false), 8);
            return;
        }
        if (!here.isEmpty() && entries.size() > 6) finder(page);
        list = app.ui.column();
        page.addView(list);
        fill();
    }

    /** Where you are: every step is a way back. */
    private View trail(String here) {
        Ui ui = app.ui;
        LinearLayout line = new LinearLayout(app);
        line.setGravity(Gravity.CENTER_VERTICAL);
        String[] parts = here.split("/");
        line.addView(crumb("Drives", "", false));
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            path.append(i == 0 ? "" : "/").append(parts[i]);
            line.addView(ui.text("›", 18, Ui.SOFT, false));
            line.addView(crumb(i == 0 ? parts[i].toUpperCase(Locale.ROOT) : parts[i], path.toString(), i == parts.length - 1));
        }
        HorizontalScrollView scroll = new HorizontalScrollView(app);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(line);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_RIGHT));
        return scroll;
    }

    private View crumb(String label, String target, boolean current) {
        TextView t = app.ui.text(label, 15, current ? Ui.ACCENT : Ui.INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(app.dp(48));
        t.setPadding(app.dp(8), 0, app.dp(8), 0);
        if (!current) app.ui.tap(t, () -> {
            folder = target;
            app.show(MainActivity.FILES);
        });
        return t;
    }

    private void finder(LinearLayout page) {
        EditText box = app.field("Search this folder", "", InputType.TYPE_CLASS_TEXT);
        box.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }

            public void onTextChanged(CharSequence s, int a, int b, int c) { }

            public void afterTextChanged(Editable s) {
                search = s.toString().toLowerCase(Locale.ROOT).trim();
                shown = PAGE;
                fill();
            }
        });
        app.ui.gap(page, box, 8);
        boolean dated = entries.get(0).time > 0; // an older Pi does not send dates
        app.ui.gap(page, app.ui.segments(dated ? new String[]{"Name", "Newest", "Largest"} : new String[]{"Name", "Largest"},
                dated ? sort : (sort == 2 ? 1 : 0), i -> {
                    sort = dated || i == 0 ? i : 2;
                    fill();
                }), 8);
    }

    private void fill() {
        Ui ui = app.ui;
        list.removeAllViews();
        List<Entry> wanted = new ArrayList<>();
        int pictures = 0, files = 0;
        for (Entry e : entries) {
            if (!search.isEmpty() && !e.name.toLowerCase(Locale.ROOT).contains(search)) continue;
            wanted.add(e);
            if (!e.dir) {
                files++;
                Kind k = Kind.of(e.name);
                if (k == Kind.IMAGE || k == Kind.VIDEO) pictures++;
            }
        }
        if (sort == 1) wanted.sort((a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : Long.compare(b.time, a.time));
        else if (sort == 2) wanted.sort((a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : Long.compare(b.size, a.size));
        if (wanted.isEmpty()) {
            ui.gap(list, ui.text("Nothing here matches.", 14.5f, Ui.SOFT, false), 8);
            return;
        }
        // folders and documents read best as rows; a folder of photos as a grid
        boolean grid = !folder.isEmpty() && files > 0 && pictures * 3 >= files * 2;
        List<Entry> tiles = new ArrayList<>();
        int count = Math.min(shown, wanted.size());
        for (int i = 0; i < count; i++) {
            Entry e = wanted.get(i);
            if (grid && !e.dir) tiles.add(e);
            else ui.gap(list, row(e, wanted), 8);
        }
        for (int i = 0; i < tiles.size(); i += 3) {
            View[] three = new View[3];
            for (int j = 0; j < 3; j++) three[j] = i + j < tiles.size() ? tile(tiles.get(i + j), wanted) : new View(app);
            ui.gap(list, ui.row(three), i == 0 ? 12 : 10);
        }
        if (count < wanted.size()) {
            ui.gap(list, ui.button("Show more (" + (wanted.size() - count) + " left)", false, () -> {
                shown += PAGE;
                fill();
            }), 12);
        }
    }

    private View row(Entry e, List<Entry> around) {
        Ui ui = app.ui;
        LinearLayout line = new LinearLayout(app);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(app.dp(12), app.dp(10), app.dp(14), app.dp(10));
        line.setBackground(ui.pressable(Ui.SURFACE, 16));
        line.addView(face(e, 48), new LinearLayout.LayoutParams(app.dp(48), app.dp(48)));
        LinearLayout words = ui.column();
        words.setPadding(app.dp(14), 0, 0, 0);
        TextView name = ui.text(folder.isEmpty() ? e.name.toUpperCase(Locale.ROOT) : e.name, 15.5f, Ui.INK, true);
        name.setMaxLines(2);
        words.addView(name);
        words.addView(ui.text(e.dir ? (folder.isEmpty() ? "Drive" : "Folder") : size(e.size), 13, Ui.SOFT, false));
        line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        act(line, e, around);
        return line;
    }

    private View tile(Entry e, List<Entry> around) {
        FrameLayout box = new FrameLayout(app) {
            @Override
            protected void onMeasure(int width, int height) {
                super.onMeasure(width, width); // square
            }
        };
        box.addView(face(e, 0), new FrameLayout.LayoutParams(-1, -1));
        if (Kind.of(e.name) == Kind.VIDEO) {
            TextView mark = app.ui.text("▶  " + size(e.size), 11.5f, Ui.INK, true);
            mark.setBackground(app.ui.shape(0xCC0C1310, 8));
            mark.setPadding(app.dp(8), app.dp(3), app.dp(8), app.dp(3));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            p.setMargins(app.dp(6), 0, 0, app.dp(6));
            box.addView(mark, p);
        }
        box.setContentDescription(e.name + ", " + size(e.size));
        act(box, e, around);
        return box;
    }

    /** A picture's own thumbnail where the Pi can make one; otherwise a folder or the file's type. */
    private View face(Entry e, int side) {
        Ui ui = app.ui;
        FrameLayout box = new FrameLayout(app);
        box.setBackground(ui.shape(e.dir ? Ui.DEEP : Ui.RAISE, 12));
        box.setClipToOutline(true);
        if (e.dir) {
            ImageView icon = new ImageView(app);
            icon.setImageResource(R.drawable.ic_folder);
            icon.setColorFilter(Ui.ACCENT);
            box.addView(icon, new FrameLayout.LayoutParams(app.dp(24), app.dp(24), Gravity.CENTER));
            return box;
        }
        String type = Kind.extension(e.name).toUpperCase(Locale.ROOT);
        // a grid tile has no caption, so until (unless) its picture arrives it says which file it is
        TextView label = ui.text(side == 0 ? e.name : type.isEmpty() || type.length() > 4 ? "FILE" : type, side == 0 ? 12 : 11, Ui.ACCENT, true);
        label.setGravity(Gravity.CENTER);
        label.setPadding(app.dp(4), 0, app.dp(4), 0);
        label.setMaxLines(3);
        box.addView(label, new FrameLayout.LayoutParams(-1, -1));
        if (Kind.of(e.name) == Kind.IMAGE) {
            ImageView picture = new ImageView(app);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(picture, new FrameLayout.LayoutParams(-1, -1));
            thumbnail(e, picture);
        }
        return box;
    }

    private void thumbnail(Entry e, ImageView into) {
        final String key = e.path + "|" + e.size + "|" + e.time;
        Bitmap ready = thumbs.get(key);
        if (ready != null) {
            into.setImageBitmap(ready);
            return;
        }
        final Api from = app.api;
        final String where = folder;
        thumbWorker.execute(() -> {
            if (!where.equals(folder) || app.tab != MainActivity.FILES) return;
            try {
                File folderOnPhone = new File(app.getCacheDir(), "thumbs");
                File kept = new File(folderOnPhone, Integer.toHexString(key.hashCode()) + "-" + e.size + "-" + e.time);
                Bitmap bitmap = BitmapFactory.decodeFile(kept.getPath());
                if (bitmap == null) {
                    if (misses >= 3) return;
                    byte[] data = from.picture(e.path, "small");
                    if (data == null) {
                        misses++;
                        return;
                    }
                    misses = 0;
                    bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (bitmap == null) return;
                    folderOnPhone.mkdirs();
                    try (OutputStream out = new FileOutputStream(kept)) {
                        out.write(data);
                    }
                }
                final Bitmap ready2 = bitmap;
                app.runOnUiThread(() -> {
                    thumbs.put(key, ready2);
                    into.setImageBitmap(ready2);
                    into.setAlpha(0f);
                    into.animate().alpha(1f).setDuration(220).start();
                });
            } catch (Exception ignored) {
                // the type label stays
            }
        });
    }

    private void act(View v, Entry e, List<Entry> around) {
        app.ui.tap(v, () -> {
            if (e.dir) {
                folder = e.path;
                app.show(MainActivity.FILES);
                return;
            }
            // swiping moves between the files of the same sort as the one opened
            List<Viewer.Item> items = new ArrayList<>();
            int at = 0;
            for (Entry other : around) {
                if (other.dir || Kind.of(other.name) != Kind.of(e.name)) continue;
                if (other == e) at = items.size();
                items.add(new Viewer.Item(other.path, other.name, other.size));
            }
            app.openViewer(items, at);
        });
        if (!e.dir) v.setOnLongClickListener(view -> {
            app.ui.sheet(e.name, app.ui.text(size(e.size) + " · saved to Downloads/DigiPi", 14, Ui.SOFT, false),
                    "Save to phone", () -> download(e.path, e.name, e.size));
            return true;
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

    void download(String path, String name, long bytes) {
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

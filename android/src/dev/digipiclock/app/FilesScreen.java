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

/** Browse the NAS drives: look at, save, upload, rename, move, copy and delete what is on them. */
final class FilesScreen {
    private static final int PAGE = 60;

    private static final class Entry {
        String name, path;
        boolean dir;
        long size, time;
    }

    private final MainActivity app;
    String folder = "";
    private int sort; // name, newest, largest, type
    private boolean reversed, searching = false;
    private ImageView viewSwitch;
    private List<Entry> ordered = new ArrayList<>(); // as shown, for selecting a run of them
    private boolean dragging;
    private int anchor, reached;
    private float fingerX, fingerY;
    private java.util.Set<String> before = new java.util.HashSet<>();
    private boolean bin = false; // looking at what was deleted
    private String dupes; // the folder being searched for identical files, while that is on show
    private JSONObject twins; // what the search found
    private int twinsShown;
    private boolean selecting = false;
    private final java.util.LinkedHashSet<String> selected = new java.util.LinkedHashSet<>();
    private final List<String> carried = new ArrayList<>(); // waiting to be moved or copied somewhere
    private boolean copying;
    private final List<Uri> waiting = new ArrayList<>(); // shared from another app, to be uploaded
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

    /** Settings may have changed how folders are shown. */
    private int preference(String key) {
        return app.prefs.getInt(key, 0);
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
        sort = preference("sort");
        reversed = app.prefs.getBoolean("reversed", false);
        searching = false;
        viewSwitch = null;
        list = null;
        if (bin) {
            showBin();
            return;
        }
        if (dupes != null) {
            showDuplicates();
            return;
        }
        app.subtitle(!waiting.isEmpty() ? "Open the folder to upload into"
                : !carried.isEmpty() ? "Open the folder it should go into"
                : here.isEmpty() ? "Tap a file to view it" : "");
        bars(here);
        footer(here);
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
        if (here.isEmpty()) {
            remembered("favourites", "Favourites");
            remembered("recents", "Recent");
            LinearLayout more = app.add(ui.group());
            ui.into(more, ui.listRow(R.drawable.ic_bin, "Recycle bin", "Restore or remove deleted files", () -> {
                bin = true;
                app.show(MainActivity.FILES);
            }));
        }
        app.work(() -> app.api.get("/api/files?path=" + Api.encode(here)), reply -> {
            if (loader != null) page.removeView(loader);
            seen.put(here, reply);
            if (before == null || !before.toString().equals(reply.toString())) render(page, here, reply);
        }, why -> {
            if (loader != null) page.removeView(loader);
            if (why.startsWith("Not found") && (kept("favourites", here) || kept("recents", here))) {
                page.removeAllViews();
                page.addView(app.ui.button("Remove from favourites and recent", false, () -> {
                    keep("favourites", here, false, 0, false);
                    keep("recents", here, false, 0, false);
                    folder = "";
                    app.show(MainActivity.FILES);
                }));
            }
            if (before != null) app.toast("Showing the last list. " + why);
            else page.addView(app.ui.text(why, 14.5f, Ui.WARN, false));
        });
    }

    /** Pulled down: ask the Pi again and show that it is doing so. */
    void refresh() {
        seen.remove(folder);
        app.show(MainActivity.FILES);
    }

    void forget() {
        bin = false;
        dupes = null;
        twins = null;
        app.prefs.edit().remove("favourites").remove("recents").apply();
        selecting = false;
        selected.clear();
        carried.clear();
        waiting.clear();
        seen.clear();
        thumbs.evictAll();
        File[] batches = Share.root(app).listFiles();
        if (batches != null) for (File batch : batches) {
            File[] copies = batch.listFiles();
            if (copies != null) for (File f : copies) f.delete();
            batch.delete();
        }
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
        selected.retainAll(paths(entries));
        list = app.ui.column();
        page.addView(list);
        fill();
        if (selecting) bars(here); // what was selected may be gone
        if (here.isEmpty()) space();
    }

    /** Under each drive's name: a bar and what is free. */
    private void space() {
        final LinearLayout drives = list;
        app.work(() -> app.api.get("/api/status"), status -> {
            JSONArray all = status.optJSONArray("drives");
            for (int i = 0; all != null && i < all.length(); i++) {
                JSONObject d = all.getJSONObject(i);
                View line = drives.findViewWithTag(d.getString("name").toLowerCase(Locale.ROOT));
                if (line == null || d.optLong("total") == 0) continue;
                LinearLayout words = line.findViewWithTag("words");
                app.ui.gap(words, app.ui.meter((int) Math.round(d.optDouble("percent")), Ui.ACCENT), 8);
                words.setPadding(app.dp(14), 0, 0, 0);
                words.addView(app.ui.text(size(d.optLong("free")) + " free of " + size(d.optLong("total")), 12.5f, Ui.SOFT, false));
            }
        }, why -> { });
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
            line.addView(ui.icon(R.drawable.ic_chevron, Ui.SOFT), new LinearLayout.LayoutParams(app.dp(16), app.dp(16)));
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
            selecting = false;
            selected.clear();
            folder = target;
            app.show(MainActivity.FILES);
        });
        return t;
    }

    // ---------------- the header ----------------

    /** Where you are and what can be done here; while selecting, how many are selected. */
    private void bars(String here) {
        int tall = app.tools.getHeight();
        app.tools.removeAllViews();
        viewSwitch = null;
        if (here.isEmpty() || bin) return;
        LinearLayout line = new LinearLayout(app);
        line.setGravity(Gravity.CENTER_VERTICAL);
        if (selecting) {
            line.addView(tool(R.drawable.ic_close, "Stop selecting", Ui.INK, () -> select(false)));
            TextView count = app.ui.text(selected.size() + " selected", 17, Ui.INK, true);
            count.setPadding(app.dp(8), 0, 0, 0);
            line.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
            line.setMinimumHeight(tall);
            line.addView(word("Select all", () -> {
                for (Entry e : entries) if (matches(e)) selected.add(e.path);
                redraw();
            }));
            app.tools.addView(line);
            return;
        }
        app.tools.addView(trail(here));
        String[] by = {"Name", "Date", "Size", "Type"};
        TextView order = word(by[sort], this::sortMenu);
        android.graphics.drawable.Drawable way = app.getDrawable((sort == 0 || sort == 3) != reversed ? R.drawable.ic_up : R.drawable.ic_down);
        way.setTint(Ui.ACCENT);
        way.setBounds(0, 0, app.dp(16), app.dp(16));
        order.setCompoundDrawables(null, null, way, null);
        order.setCompoundDrawablePadding(app.dp(4));
        order.setContentDescription("Sorted by " + by[sort] + ". Change");
        line.addView(order);
        line.addView(new View(app), new LinearLayout.LayoutParams(0, 1, 1));
        line.addView(tool(R.drawable.ic_search, "Search this folder", Ui.INK, () -> {
            searching = !searching;
            search = "";
            bars(folder);
            if (list != null) fill();
        }));
        viewSwitch = tool(R.drawable.ic_grid, "Grid view", Ui.INK, () -> {
            app.prefs.edit().putInt("view", grid() ? 1 : 2).apply();
            if (list != null) fill();
        });
        line.addView(viewSwitch);
        line.addView(tool(R.drawable.ic_upload, "Upload", Ui.ACCENT, () -> app.pick(MainActivity.PICK_UPLOAD)));
        line.addView(tool(R.drawable.ic_more, "More", Ui.INK, () -> app.ui.menu("This folder",
                new String[]{"New folder", "Select", kept("favourites", folder) ? "Remove from favourites" : "Add to favourites",
                        "Find duplicates here", "Refresh"}, new Runnable[]{this::newFolder, () -> select(true),
                        () -> keep("favourites", folder, true, 0, !kept("favourites", folder)),
                        () -> findDuplicates(folder), this::refresh})));
        app.tools.addView(line);
        showSwitch();
        if (searching) {
            EditText box = app.field("Search this folder", search, InputType.TYPE_CLASS_TEXT);
            box.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) { }

                public void onTextChanged(CharSequence s, int a, int b, int c) { }

                public void afterTextChanged(Editable s) {
                    search = s.toString().toLowerCase(Locale.ROOT).trim();
                    shown = PAGE;
                    if (list != null) fill();
                }
            });
            app.ui.gap(app.tools, box, 4);
            box.requestFocus();
        }
    }

    private ImageView tool(int image, String name, int tint, Runnable action) {
        ImageView v = app.ui.icon(image, tint);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        v.setContentDescription(name);
        v.setPadding(app.dp(12), app.dp(12), app.dp(12), app.dp(12));
        v.setBackground(app.ui.pressable(0, 24));
        v.setLayoutParams(new LinearLayout.LayoutParams(app.dp(48), app.dp(48)));
        app.ui.tap(v, action);
        return v;
    }

    private TextView word(String label, Runnable action) {
        TextView t = app.ui.text(label, 14.5f, Ui.ACCENT, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(app.dp(48));
        t.setPadding(app.dp(8), 0, app.dp(8), 0);
        t.setBackground(app.ui.pressable(0, 12));
        app.ui.tap(t, action);
        return t;
    }

    private void sortMenu() {
        String[] labels = {"Name", "Date", "Size", "Type"};
        Runnable[] does = new Runnable[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int chosen = i;
            if (i == sort) labels[i] += " · reverse the order";
            does[i] = () -> {
                reversed = chosen == sort && !reversed;
                sort = chosen;
                app.prefs.edit().putInt("sort", sort).putBoolean("reversed", reversed).apply();
                bars(folder);
                if (list != null) fill();
            };
        }
        app.ui.menu("Sort by", labels, does);
    }

    /** Chosen by hand, or automatically: documents read best as rows, a folder of photos as a grid. */
    private boolean grid() {
        int view = preference("view"); // automatic, list, grid
        if (folder.isEmpty() || view == 1) return false;
        if (view == 2) return true;
        int pictures = 0, files = 0;
        for (Entry e : entries) {
            if (e.dir) continue;
            files++;
            Kind k = Kind.of(e.name);
            if (k == Kind.IMAGE || k == Kind.VIDEO) pictures++;
        }
        return files > 0 && pictures * 3 >= files * 2;
    }

    /** The button shows the view it would change to. */
    private void showSwitch() {
        if (viewSwitch == null) return;
        boolean now = grid();
        viewSwitch.setImageResource(now ? R.drawable.ic_list : R.drawable.ic_grid);
        viewSwitch.setContentDescription(now ? "List view" : "Grid view");
    }

    private boolean matches(Entry e) {
        return search.isEmpty() || e.name.toLowerCase(Locale.ROOT).contains(search);
    }

    private void redraw() {
        bars(folder);
        footer(folder);
        if (list != null) fill();
    }

    private void toggle(Entry e) {
        if (!selected.remove(e.path)) selected.add(e.path);
        redraw();
    }

    private void fill() {
        Ui ui = app.ui;
        list.removeAllViews();
        showSwitch();
        List<Entry> wanted = new ArrayList<>();
        for (Entry e : entries) if (matches(e)) wanted.add(e);
        if (wanted.isEmpty()) {
            ui.gap(list, ui.text("Nothing here matches.", 14.5f, Ui.SOFT, false), 8);
            return;
        }
        if (!folder.isEmpty()) {
            java.util.Comparator<Entry> order = (a, b) -> a.name.compareToIgnoreCase(b.name);
            if (sort == 1) order = ((java.util.Comparator<Entry>) (a, b) -> Long.compare(b.time, a.time)).thenComparing(order);
            else if (sort == 2) order = ((java.util.Comparator<Entry>) (a, b) -> Long.compare(b.size, a.size)).thenComparing(order);
            else if (sort == 3) order = java.util.Comparator.<Entry, String>comparing(e -> Kind.extension(e.name)).thenComparing(order);
            if (reversed) order = order.reversed();
            final java.util.Comparator<Entry> within = order;
            wanted.sort((a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : within.compare(a, b)); // folders stay on top
        }
        ordered = wanted;
        int count = Math.min(shown, wanted.size());
        if (grid()) {
            for (int i = 0; i < count; i += 3) {
                View[] three = new View[3];
                for (int j = 0; j < 3; j++) three[j] = i + j < count ? tile(wanted.get(i + j), wanted) : new View(app);
                LinearLayout line = ui.row(three);
                line.setGravity(Gravity.TOP);
                ui.gap(list, line, 12);
            }
        } else {
            LinearLayout rows = ui.group();
            for (int i = 0; i < count; i++) ui.into(rows, row(wanted.get(i), wanted));
            ui.gap(list, rows, 12);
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
        line.setBackground(ui.pressable(selected.contains(e.path) ? Ui.SELECT : 0, 0));
        line.setSelected(selected.contains(e.path));
        line.addView(face(e, 48), new LinearLayout.LayoutParams(app.dp(48), app.dp(48)));
        LinearLayout words = ui.column();
        words.setPadding(app.dp(14), 0, 0, 0);
        TextView name = ui.text(folder.isEmpty() ? e.name.toUpperCase(Locale.ROOT) : e.name, 15.5f, Ui.INK, true);
        name.setMaxLines(2);
        words.addView(name);
        words.addView(ui.text(e.dir ? (folder.isEmpty() ? "Drive" : "Folder")
                : size(e.size) + (e.time > 0 ? " · " + day(e.time) : ""), 13, Ui.SOFT, false));
        line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (!folder.isEmpty() && !selecting) {
            ImageView more = ui.icon(R.drawable.ic_more, Ui.SOFT);
            more.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            more.setPadding(app.dp(12), app.dp(14), app.dp(12), app.dp(14));
            more.setContentDescription("Actions for " + e.name);
            more.setBackground(ui.pressable(0, 24));
            ui.tap(more, () -> actions(e));
            line.addView(more, new LinearLayout.LayoutParams(app.dp(48), app.dp(48)));
        }
        if (selecting) line.addView(mark(e), new LinearLayout.LayoutParams(app.dp(28), app.dp(28)));
        if (folder.isEmpty()) {
            line.setTag(e.name);
            words.setTag("words");
        }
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
            TextView mark = app.ui.text(size(e.size), 11.5f, Ui.INK, true);
            android.graphics.drawable.Drawable play = app.getDrawable(R.drawable.ic_play);
            play.setTint(Ui.INK);
            play.setBounds(0, 0, app.dp(12), app.dp(12));
            mark.setCompoundDrawables(play, null, null, null);
            mark.setCompoundDrawablePadding(app.dp(4));
            mark.setBackground(app.ui.shape(Ui.SCRIM, 8));
            mark.setPadding(app.dp(8), app.dp(3), app.dp(8), app.dp(3));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            p.setMargins(app.dp(6), 0, 0, app.dp(6));
            box.addView(mark, p);
        }
        if (selecting) box.addView(mark(e), new FrameLayout.LayoutParams(app.dp(28), app.dp(28), Gravity.TOP | Gravity.END));
        LinearLayout whole = app.ui.column();
        whole.addView(box, new LinearLayout.LayoutParams(-1, -2));
        TextView name = app.ui.text(e.name, 12, selected.contains(e.path) ? Ui.ACCENT : Ui.INK, false);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        name.setPadding(app.dp(2), app.dp(5), app.dp(2), app.dp(2));
        whole.addView(name);
        whole.setBackground(app.ui.pressable(selected.contains(e.path) ? Ui.SELECT : 0, 12));
        whole.setSelected(selected.contains(e.path));
        whole.setContentDescription(e.name + (e.dir ? ", folder" : ", " + size(e.size)));
        act(whole, e, around);
        return whole;
    }

    /** A filled tick when selected, an empty circle when not. */
    private View mark(Entry e) {
        boolean on = selected.contains(e.path);
        ImageView v = app.ui.icon(on ? R.drawable.ic_check : R.drawable.ic_circle, on ? Ui.ON_ACCENT : Ui.INK);
        v.setPadding(app.dp(5), app.dp(5), app.dp(5), app.dp(5));
        v.setBackground(app.ui.shape(on ? Ui.ACCENT : (Ui.SCRIM & 0x00FFFFFF) | 0x88000000, 14));
        return v;
    }

    private static String day(long seconds) {
        return new java.text.SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new java.util.Date(seconds * 1000));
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
            box.addView(icon, new FrameLayout.LayoutParams(app.dp(side == 0 ? 44 : 24), app.dp(side == 0 ? 44 : 24), Gravity.CENTER));
            return box;
        }
        String type = Kind.extension(e.name).toUpperCase(Locale.ROOT);
        TextView label = ui.text(type.isEmpty() || type.length() > 4 ? "FILE" : type, side == 0 ? 15 : 11, Ui.ACCENT, true);
        label.setGravity(Gravity.CENTER);
        label.setPadding(app.dp(4), 0, app.dp(4), 0);
        label.setMaxLines(3);
        box.addView(label, new FrameLayout.LayoutParams(-1, -1));
        if (Kind.of(e.name) == Kind.IMAGE && app.prefs.getBoolean("thumbs", true)) {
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
        if (!folder.isEmpty()) v.setTag(e);
        app.ui.tap(v, () -> {
            if (selecting) {
                toggle(e);
                return;
            }
            if (!folder.isEmpty()) keep("recents", e.path, e.dir, e.size, true);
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
        if (!folder.isEmpty()) v.setOnLongClickListener(view -> { // a drive itself cannot be changed
            if (!waiting.isEmpty() || !carried.isEmpty()) return true; // choosing a destination
            if (selecting) {
                selected.add(e.path);
                redraw(); // even if it was selected: rebuilding the held row lets the list follow the finger
            } else {
                selected.add(e.path);
                select(true);
            }
            startDrag(e);
            return true;
        });
    }

    // ---------------- drag to select ----------------

    /**
     * After a hold, the finger can be dragged on to select everything between. The row that was held is
     * rebuilt meanwhile, so the list itself, which stays, takes over the rest of the gesture.
     */
    private void startDrag(Entry from) {
        anchor = reached = ordered.indexOf(from);
        if (anchor < 0 || list == null) return;
        before = new java.util.HashSet<>(selected);
        dragging = true;
        fingerY = -1;
        list.getParent().requestDisallowInterceptTouchEvent(true);
        list.setOnTouchListener((v, event) -> {
            if (!dragging) return false;
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
                dragging = false;
            } else if (action == android.view.MotionEvent.ACTION_MOVE) {
                boolean idle = fingerY < 0;
                fingerX = event.getRawX();
                fingerY = event.getRawY();
                reach();
                if (idle) creep();
            }
            return true;
        });
    }

    private void reach() {
        Entry under = under(list, Math.round(fingerX), Math.round(fingerY));
        int to = under == null ? -1 : ordered.indexOf(under);
        if (to < 0 || to == reached) return;
        reached = to;
        selected.clear();
        selected.addAll(before);
        for (int i = Math.min(anchor, to); i <= Math.max(anchor, to); i++) selected.add(ordered.get(i).path);
        redraw();
    }

    private Entry under(View v, int x, int y) {
        android.graphics.Rect box = new android.graphics.Rect();
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        box.set(at[0], at[1], at[0] + v.getWidth(), at[1] + v.getHeight());
        if (!box.contains(x, y)) return null;
        if (v.getTag() instanceof Entry) return (Entry) v.getTag();
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                Entry found = under(group.getChildAt(i), x, y);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Held near the top or bottom edge, the list scrolls and the selection follows. */
    private void creep() {
        if (!dragging || app.isDestroyed() || !app.scroll.isAttachedToWindow()) return;
        int[] at = new int[2];
        app.scroll.getLocationOnScreen(at);
        int edge = app.dp(56);
        int step = fingerY < at[1] + edge ? -app.dp(7) : fingerY > at[1] + app.scroll.getHeight() - edge ? app.dp(7) : 0;
        if (step != 0) {
            app.scroll.scrollBy(0, step);
            reach();
        }
        app.scroll.postOnAnimation(this::creep);
    }

    // ---------------- changing things ----------------

    private static List<String> paths(List<Entry> of) {
        List<String> all = new ArrayList<>();
        for (Entry e : of) all.add(e.path);
        return all;
    }

    private void actions(Entry e) {
        List<String> labels = new ArrayList<>();
        List<Runnable> does = new ArrayList<>();
        if (!e.dir && playable(e.name)) {
            labels.add("Play on Pi");
            does.add(() -> playOnPi(e.path));
        }
        if (!e.dir) {
            labels.add("Share");
            does.add(() -> share(java.util.Collections.singletonList(e)));
            labels.add("Save to phone");
            does.add(() -> download(e.path, e.name, e.size));
        }
        List<String> one = java.util.Collections.singletonList(e.path);
        labels.add("Rename");
        does.add(() -> rename(e));
        if (!e.dir) {
            labels.add("Suggest a name");
            does.add(() -> suggest(java.util.Collections.singletonList(e.path), false));
            if (Kind.of(e.name) == Kind.IMAGE) {
                labels.add("Name by what is in it");
                does.add(() -> suggest(java.util.Collections.singletonList(e.path), true));
            }
        }
        labels.add("Move to…");
        does.add(() -> carry(one, false));
        labels.add("Copy to…");
        does.add(() -> carry(one, true));
        labels.add("Delete");
        does.add(() -> delete(one, e.name));
        labels.add("Details");
        does.add(() -> details(one));
        star(e, labels, does);
        labels.add("Compress to zip");
        does.add(() -> zip(java.util.Collections.singletonList(e)));
        if (!e.dir && Kind.extension(e.name).equals("zip")) {
            labels.add("Extract here");
            does.add(() -> unzip(e));
        }
        labels.add("Select several");
        does.add(() -> {
            selected.add(e.path);
            select(true);
        });
        app.ui.menu(e.dir ? e.name : e.name + "  ·  " + size(e.size), labels.toArray(new String[0]), does.toArray(new Runnable[0]));
    }

    private void select(boolean on) {
        selecting = on;
        if (!on) selected.clear();
        if (on) { // the box goes away, so its filter must too
            searching = false;
            search = "";
        }
        redraw();
    }

    private List<Entry> chosen(List<String> paths) {
        List<Entry> all = new ArrayList<>();
        for (Entry e : entries) if (paths.contains(e.path)) all.add(e);
        return all;
    }

    private static String counted(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    private void details(List<String> paths) {
        List<Entry> of = chosen(paths);
        if (of.isEmpty()) return;
        Entry first = of.get(0);
        long bytes = 0;
        int folders = 0;
        for (Entry e : of) {
            if (e.dir) folders++;
            else bytes += e.size;
        }
        String where = first.path.substring(0, first.path.lastIndexOf('/'));
        String words = of.size() == 1
                ? first.name + "\n\nIn: " + where + (first.dir ? "\nFolder" : "\nSize: " + size(first.size) + " (" + first.size + " bytes)")
                + (first.time > 0 ? "\nChanged: " + new java.text.SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
                .format(new java.util.Date(first.time * 1000)) : "")
                : counted(of.size() - folders, "file") + ", " + counted(folders, "folder") + "\nFiles total " + size(bytes)
                + (folders > 0 ? " (what is inside folders is not counted)" : "") + "\nIn: " + where;
        app.ui.sheet("Details", app.ui.text(words, 14, Ui.SOFT, false), "Close", null, null, null);
    }

    /** What can be done with the selection besides moving, copying and deleting it. */
    private void others(List<String> paths) {
        List<Entry> of = chosen(paths);
        if (of.isEmpty()) return;
        List<Entry> files = new ArrayList<>();
        List<String> filePaths = new ArrayList<>();
        for (Entry e : of) {
            if (e.dir) continue;
            files.add(e);
            filePaths.add(e.path);
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> does = new ArrayList<>();
        if (of.size() == 1) {
            labels.add("Rename");
            does.add(() -> rename(of.get(0)));
        }
        if (of.size() == 1 && files.size() == 1 && playable(files.get(0).name)) {
            labels.add("Play on Pi");
            does.add(() -> playOnPi(files.get(0).path));
        }
        if (!files.isEmpty()) {
            labels.add("Share");
            does.add(() -> share(files));
            labels.add("Save to phone");
            does.add(() -> {
                if (files.size() == 1) download(files.get(0).path, files.get(0).name, files.get(0).size);
                else downloadAll(files);
            });
            labels.add(files.size() == 1 ? "Suggest a name" : "Suggest names");
            does.add(() -> suggest(filePaths, false));
            if (of.size() == 1 && Kind.of(of.get(0).name) == Kind.IMAGE) {
                labels.add("Name by what is in it");
                does.add(() -> suggest(filePaths, true));
            }
        }
        labels.add("Compress to zip");
        does.add(() -> zip(of));
        if (of.size() == 1) {
            Entry only = of.get(0);
            if (!only.dir && Kind.extension(only.name).equals("zip")) {
                labels.add("Extract here");
                does.add(() -> unzip(only));
            }
            star(only, labels, does);
        }
        labels.add("Details");
        does.add(() -> details(paths));
        Runnable[] done = new Runnable[does.size()];
        for (int i = 0; i < done.length; i++) {
            final Runnable action = does.get(i);
            done[i] = () -> {
                select(false);
                action.run();
            };
        }
        app.ui.menu(of.size() == 1 ? of.get(0).name : of.size() + " selected", labels.toArray(new String[0]), done);
    }

    /** The buttons under the list while something is selected or waiting to be put somewhere. */
    private void footer(String here) {
        Ui ui = app.ui;
        app.footer.removeAllViews();
        if (!waiting.isEmpty()) {
            View stop = ui.button("Cancel", false, () -> {
                waiting.clear();
                app.show(MainActivity.FILES);
            });
            if (here.isEmpty()) app.footer.addView(stop);
            else app.footer.addView(ui.row(stop, ui.button("Upload " + (waiting.size() == 1 ? "here" : waiting.size() + " here"), true, () -> {
                List<Uri> now = new ArrayList<>(waiting);
                waiting.clear();
                app.show(MainActivity.FILES);
                upload(now);
            })));
        } else if (!carried.isEmpty()) {
            View stop = ui.button("Cancel", false, () -> {
                carried.clear();
                app.show(MainActivity.FILES);
            });
            if (here.isEmpty()) app.footer.addView(stop);
            else app.footer.addView(ui.row(stop, ui.button((copying ? "Copy " : "Move ")
                    + (carried.size() == 1 ? "here" : carried.size() + " here"), true, () -> put(here))));
        } else if (selecting && !here.isEmpty()) {
            app.footer.addView(ui.row(
                    ui.button("Move", false, () -> picked(p -> carry(p, false))),
                    ui.button("Copy", false, () -> picked(p -> carry(p, true))),
                    ui.button("Delete", true, () -> picked(p -> delete(p, p.size() == 1 ? "1 item" : p.size() + " items"))),
                    ui.button("More", false, () -> picked(this::others))));
        }
    }

    private void picked(java.util.function.Consumer<List<String>> then) {
        if (selected.isEmpty()) app.toast("Tap what you want first.");
        else then.accept(new ArrayList<>(selected));
    }

    private void carry(List<String> what, boolean copy) {
        waiting.clear();
        carried.clear();
        carried.addAll(what);
        copying = copy;
        selecting = false;
        selected.clear();
        app.show(MainActivity.FILES);
    }

    private void put(String into) {
        List<JSONObject> asks = new ArrayList<>();
        for (String path : carried) asks.add(ask(copying ? "copy" : "move", "path", path, "to", into));
        String doing = copying ? "Copying" : "Moving";
        carried.clear();
        app.show(MainActivity.FILES);
        change(asks, doing);
    }

    private void rename(Entry e) {
        EditText name = app.field("New name", e.name, InputType.TYPE_CLASS_TEXT);
        int dot = e.dir ? -1 : e.name.lastIndexOf('.');
        name.setSelection(0, dot > 0 ? dot : e.name.length()); // typing replaces the name, not the type
        app.ui.sheet("Rename", name, "Rename", () -> {
            String typed = name.getText().toString().trim();
            if (typed.equals(e.name)) return;
            if (typed.isEmpty() || typed.contains("/") || typed.startsWith(".")) {
                app.toast("A name cannot be empty, contain / or start with a dot.");
                return;
            }
            change(java.util.Collections.singletonList(ask("rename", "path", e.path, "name", typed)), "Renaming");
        });
    }

    // ---------------- suggested names ----------------

    /** Asks the Pi about one file after another. Nothing is renamed without a tap on Rename. */
    private void suggest(List<String> files, boolean look) {
        boolean leaves = look;
        for (String path : files) {
            Kind kind = Kind.of(path);
            leaves |= kind != Kind.IMAGE && kind != Kind.VIDEO;
        }
        if (!leaves || app.prefs.getBoolean("allowNaming", false)) {
            next(new ArrayList<>(files), look);
            return;
        }
        app.ui.sheet("Send to OpenRouter?", app.ui.text("To name a document, the Pi sends the start of its text to a free AI "
                + "model, and to name a picture by what is in it, a smaller copy. Free models may keep or learn from what they "
                + "get. Dates of photos and videos are read on the Pi.", 14, Ui.SOFT, false), "Allow", () -> {
            app.prefs.edit().putBoolean("allowNaming", true).apply();
            next(new ArrayList<>(files), look);
        });
    }

    private void next(List<String> left, boolean look) {
        if (left.isEmpty() || app.isDestroyed()) return;
        String path = left.remove(0);
        String old = path.substring(path.lastIndexOf('/') + 1);
        final boolean[] stopped = {false};
        android.app.Dialog waiting = app.ui.sheet("Reading " + old + "…",
                app.ui.text("This can take up to a minute.", 14, Ui.SOFT, false), "Stop", () -> stopped[0] = true, null, null);
        waiting.setOnCancelListener(d -> stopped[0] = true);
        final Api to = app.api;
        new Thread(() -> {
            String name = null, note;
            try {
                JSONObject answer = to.post("/api/suggest", new JSONObject().put("path", path).put("look", look));
                if (!answer.isNull("name")) name = answer.getString("name");
                note = answer.optString("note");
            } catch (Exception e) {
                note = MainActivity.reason(e);
                if (note.startsWith("Not found")) note = "Not found. Update the Pi in Settings, then try again.";
            }
            final String found = name, why = note;
            app.runOnUiThread(() -> {
                if (stopped[0] || app.isDestroyed()) return;
                waiting.dismiss();
                review(path, old, found, why, left, look);
            });
        }).start();
    }

    private void review(String path, String old, String found, String why, List<String> left, boolean look) {
        Runnable on = () -> next(left, look);
        if (found == null || found.equals(old)) {
            app.ui.sheet(found == null ? "No suggestion for " + old : old + " already has that name",
                    app.ui.text(why, 14, Ui.SOFT, false), left.isEmpty() ? "Close" : "Next", on, null, null);
            return;
        }
        EditText name = app.field("New name", found, InputType.TYPE_CLASS_TEXT);
        android.widget.LinearLayout box = app.ui.column();
        box.addView(app.ui.text("Now: " + old, 13, Ui.SOFT, false));
        box.addView(name);
        box.addView(app.ui.text(why, 13, Ui.SOFT, false));
        app.ui.sheet("Rename to this?", box, "Skip", on, "Rename", () -> {
            String typed = name.getText().toString().trim();
            if (typed.isEmpty() || typed.contains("/") || typed.startsWith(".")) {
                app.toast("A name cannot be empty, contain / or start with a dot.");
            } else if (!typed.equals(old)) {
                change(java.util.Collections.singletonList(ask("rename", "path", path, "name", typed)), "Renaming");
            }
            on.run();
        });
    }

    private void delete(List<String> what, String name) {
        app.ui.sheet("Delete " + name + "?",
                app.ui.text("It moves to the Recycle bin on the same drive, where you can restore it.", 14, Ui.SOFT, false),
                "Delete", () -> {
                    List<JSONObject> asks = new ArrayList<>();
                    for (String path : what) asks.add(ask("trash", "path", path));
                    selecting = false;
                    selected.clear();
                    change(asks, "Deleting");
                });
    }

    private static JSONObject ask(String action, String... pairs) {
        try {
            JSONObject o = new JSONObject().put("action", action);
            for (int i = 0; i < pairs.length; i += 2) o.put(pairs[i], pairs[i + 1]);
            return o;
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One request at a time; a copy runs on the Pi, so it is followed until the Pi says it ended. */
    private void change(List<JSONObject> asks, String doing) {
        final Api to = app.api;
        final MainActivity.Transfer shown = app.new Transfer(doing + (asks.size() > 1 ? " " + asks.size() + " items" : ""));
        app.background(() -> {
            String problem = null;
            int failed = 0;
            for (int i = 0; i < asks.size(); i++) {
                try {
                    to.post("/api/manage", asks.get(i));
                    String action = asks.get(i).getString("action");
                    if (action.equals("copy") || action.equals("zip") || action.equals("unzip")) follow(to, shown);
                    else shown.at(i + 1, asks.size());
                } catch (Exception e) {
                    failed++;
                    problem = MainActivity.reason(e);
                    if (problem.startsWith("Not found")) problem = "Not found. If this always happens, update the Pi in Settings.";
                }
            }
            shown.finish(problem == null ? "Done" : (asks.size() > 1 ? failed + " failed. " : "") + problem, null);
            app.runOnUiThread(() -> {
                seen.clear();
                if (!app.isDestroyed() && app.api != null && app.tab == MainActivity.FILES) app.show(MainActivity.FILES);
            });
        });
    }

    private static void follow(Api api, MainActivity.Transfer shown) throws Exception {
        for (int lost = 0; ; ) {
            Thread.sleep(700);
            try {
                JSONObject job = api.get("/api/job");
                lost = 0;
                shown.at(job.optLong("done"), job.optLong("total"));
                if (!job.optBoolean("running")) {
                    if (!job.isNull("error")) throw new java.io.IOException(job.getString("error"));
                    return;
                }
            } catch (java.net.SocketException | java.net.SocketTimeoutException away) {
                if (++lost > 20) throw new java.io.IOException("Lost touch with the Pi; the copy may still be running");
            }
        }
    }

    // ---------------- favourites and recent ----------------

    private JSONArray list(String key) {
        try {
            return new JSONArray(app.prefs.getString(key, "[]"));
        } catch (org.json.JSONException e) {
            return new JSONArray();
        }
    }

    private boolean kept(String key, String path) {
        JSONArray all = list(key);
        for (int i = 0; i < all.length(); i++) {
            if (all.optJSONObject(i) != null && path.equals(all.optJSONObject(i).optString("path"))) return true;
        }
        return false;
    }

    /** Puts path at the top of a list, or takes it out. */
    private void keep(String key, String path, boolean dir, long size, boolean in) {
        try {
            JSONArray all = list(key), now = new JSONArray();
            if (in) now.put(new JSONObject().put("path", path).put("dir", dir).put("size", size));
            int most = key.equals("recents") ? 20 : 50;
            for (int i = 0; i < all.length() && now.length() < most; i++) {
                if (!path.equals(all.getJSONObject(i).optString("path"))) now.put(all.getJSONObject(i));
            }
            app.prefs.edit().putString(key, now.toString()).apply();
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void star(Entry e, List<String> labels, List<Runnable> does) {
        boolean on = kept("favourites", e.path);
        labels.add(on ? "Remove from favourites" : "Add to favourites");
        does.add(() -> keep("favourites", e.path, e.dir, e.size, !on));
    }

    /** Favourites and recent on the first page: tap to open, hold to take off the list. */
    private void remembered(String key, String title) {
        JSONArray all = list(key);
        int most = key.equals("recents") ? 6 : all.length();
        if (all.length() == 0) return;
        Ui ui = app.ui;
        app.add(ui.label(title));
        LinearLayout rows = app.add(ui.group());
        for (int i = 0; i < Math.min(most, all.length()); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null) continue;
            String path = o.optString("path");
            boolean dir = o.optBoolean("dir");
            long size = o.optLong("size");
            String name = path.substring(path.lastIndexOf('/') + 1);
            LinearLayout line = ui.listRow(dir ? R.drawable.ic_folder : R.drawable.ic_file, name,
                    path.substring(0, Math.max(0, path.lastIndexOf('/'))), () -> {
                        if (dir) {
                            folder = path;
                            app.show(MainActivity.FILES);
                        } else {
                            app.openViewer(new ArrayList<>(java.util.Collections.singletonList(new Viewer.Item(path, name, size))), 0);
                        }
                    });
            line.setOnLongClickListener(v -> {
                ui.menu(name, new String[]{"Show in its folder", "Remove from " + title.toLowerCase(Locale.ROOT)}, new Runnable[]{() -> {
                    folder = path.substring(0, Math.max(0, path.lastIndexOf('/')));
                    app.show(MainActivity.FILES);
                }, () -> {
                    keep(key, path, dir, size, false);
                    app.show(MainActivity.FILES);
                }});
                return true;
            });
            ui.into(rows, line);
        }
    }

    // ---------------- zip ----------------

    private void zip(List<Entry> of) {
        String into = folder;
        Entry first = of.get(0);
        int dot = first.dir ? -1 : first.name.lastIndexOf('.');
        String guess = of.size() > 1 ? into.substring(into.lastIndexOf('/') + 1) : dot > 0 ? first.name.substring(0, dot) : first.name;
        JSONArray names = new JSONArray();
        for (Entry e : of) names.put(e.name);
        EditText name = app.field("Name of the zip", guess, InputType.TYPE_CLASS_TEXT);
        app.ui.sheet("Compress to zip", name, "Compress", () -> {
            String typed = name.getText().toString().trim();
            if (typed.isEmpty() || typed.contains("/") || typed.startsWith(".")) {
                app.toast("A name cannot be empty, contain / or start with a dot.");
                return;
            }
            try {
                change(java.util.Collections.singletonList(ask("zip", "folder", into, "name", typed).put("names", names)), "Compressing");
            } catch (org.json.JSONException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private void unzip(Entry e) {
        change(java.util.Collections.singletonList(ask("unzip", "path", e.path)), "Extracting " + e.name);
    }

    // ---------------- duplicates ----------------

    private void findDuplicates(String where) {
        final Api to = app.api;
        app.work(() -> to.post("/api/manage", ask("duplicates", "path", where)), r -> {
            dupes = where;
            twins = null;
            selected.clear();
            selecting = false;
            app.show(MainActivity.FILES);
        }, why -> app.toast(why.startsWith("Not found") || why.startsWith("That request") ? "Update the Pi in Settings, then try again." : why));
    }

    private void showDuplicates() {
        Ui ui = app.ui;
        app.subtitle("Identical files in " + dupes);
        app.add(ui.button("Back to the folder", false, this::up));
        LinearLayout page = app.add(ui.column());
        if (twins != null) {
            drawDuplicates(page);
            return;
        }
        TextView progress = ui.text("Looking…", 14.5f, Ui.SOFT, false);
        ui.gap(page, progress, 12);
        final boolean[] asking = {false};
        Runnable poll = () -> {
            if (asking[0] || twins != null || dupes == null) return;
            asking[0] = true;
            app.work(() -> app.api.get("/api/duplicates"), found -> {
                asking[0] = false;
                if (found.optBoolean("running")) {
                    long total = found.optLong("total");
                    progress.setText(total == 0 ? "Comparing sizes…"
                            : "Comparing contents… " + found.optLong("done") * 100 / total + "% of " + size(total));
                } else if (!found.isNull("error") || !found.has("groups")) {
                    progress.setText(found.optString("error", "The search did not finish. Try it again."));
                } else if (found.optString("path").equals(dupes) && twins == null) {
                    twins = found;
                    twinsShown = 30;
                    page.removeAllViews();
                    drawDuplicates(page);
                }
            }, why -> {
                asking[0] = false;
                progress.setText(why);
            });
        };
        poll.run();
        app.every(1500, poll);
    }

    private void drawDuplicates(LinearLayout page) {
        Ui ui = app.ui;
        page.removeAllViews();
        app.footer.removeAllViews();
        JSONArray groups = twins.optJSONArray("groups");
        if (groups.length() == 0) {
            ui.gap(page, ui.text("No identical files here.", 14.5f, Ui.SOFT, false), 12);
            return;
        }
        ui.gap(page, ui.text(size(twins.optLong("waste")) + " is taken by extra copies. Tap the ones to delete; one of each stays."
                + (twins.optInt("unread") > 0 ? " " + counted(twins.optInt("unread"), "file") + " could not be read." : ""),
                13.5f, Ui.SOFT, false), 12);
        ui.gap(page, ui.button("Select all extra copies", false, () -> {
            selected.clear();
            for (int g = 0; g < groups.length(); g++) {
                JSONArray paths = groups.optJSONObject(g).optJSONArray("paths");
                for (int i = 1; i < paths.length(); i++) selected.add(dupes + "/" + paths.optString(i));
            }
            drawDuplicates(page);
        }), 10);
        long freed = 0;
        for (int g = 0; g < groups.length(); g++) {
            JSONObject group = groups.optJSONObject(g);
            JSONArray paths = group.optJSONArray("paths");
            for (int i = 0; i < paths.length(); i++) {
                if (selected.contains(dupes + "/" + paths.optString(i))) freed += group.optLong("size");
            }
            if (g >= twinsShown) continue;
            ui.gap(page, ui.text(paths.length() + " copies · " + size(group.optLong("size")) + " each", 13, Ui.ACCENT, true), 16);
            LinearLayout rows = ui.group();
            ui.gap(page, rows, 6);
            for (int i = 0; i < paths.length(); i++) {
                String relative = paths.optString(i), path = dupes + "/" + relative;
                boolean on = selected.contains(path);
                TextView line = ui.text((on ? "Delete · " : "Keep · ") + relative, 14, on ? Ui.WARN : Ui.INK, false);
                line.setPadding(app.dp(14), app.dp(14), app.dp(14), app.dp(14));
                line.setBackground(ui.pressable(on ? Ui.SELECT : 0, 0));
                ui.tap(line, () -> {
                    if (!selected.remove(path)) {
                        int left = 0;
                        for (int j = 0; j < paths.length(); j++) if (!selected.contains(dupes + "/" + paths.optString(j))) left++;
                        if (left <= 1) {
                            app.toast("One copy has to stay.");
                            return;
                        }
                        selected.add(path);
                    }
                    drawDuplicates(page);
                });
                ui.into(rows, line);
            }
        }
        if (groups.length() > twinsShown) {
            ui.gap(page, ui.button("Show more (" + (groups.length() - twinsShown) + " left)", false, () -> {
                twinsShown += 30;
                drawDuplicates(page);
            }), 12);
        }
        if (twins.optInt("more") > 0) ui.gap(page, ui.text("Only the largest 200 sets are listed. Delete some and search again.", 13, Ui.SOFT, false), 10);
        if (selected.isEmpty()) return;
        long bytes = freed;
        app.footer.addView(ui.button("Delete " + counted(selected.size(), "copy").replace("copys", "copies") + " (" + size(bytes) + ")", true,
                () -> ui.sheet("Delete the selected copies?", ui.text("They move to the Recycle bin on the same drive. "
                        + "The space is freed when you empty it.", 14, Ui.SOFT, false), "Delete", this::deleteCopies)));
    }

    private void deleteCopies() {
        List<JSONObject> asks = new ArrayList<>();
        for (String path : selected) asks.add(ask("trash", "path", path));
        JSONArray groups = twins.optJSONArray("groups"), remaining = new JSONArray();
        long waste = 0;
        try {
            for (int g = 0; g < groups.length(); g++) {
                JSONObject group = groups.getJSONObject(g);
                JSONArray paths = group.getJSONArray("paths"), left = new JSONArray();
                for (int i = 0; i < paths.length(); i++) {
                    if (!selected.contains(dupes + "/" + paths.getString(i))) left.put(paths.getString(i));
                }
                if (left.length() < 2) continue;
                remaining.put(new JSONObject().put("size", group.getLong("size")).put("paths", left));
                waste += group.getLong("size") * (left.length() - 1);
            }
            twins.put("groups", remaining).put("waste", waste);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
        selected.clear();
        change(asks, "Deleting");
    }

    // ---------------- recycle bin ----------------

    private void showBin() {
        Ui ui = app.ui;
        app.subtitle("Recycle bin: files use space until emptied");
        app.add(ui.button("Back to drives", false, () -> up()));
        app.load(() -> app.api.get("/api/trash"), reply -> {
            JSONArray found = reply.getJSONArray("entries");
            if (found.length() == 0) {
                app.add(ui.text("The Recycle bin is empty.", 14.5f, Ui.SOFT, false));
                return;
            }
            long total = 0;
            for (int i = 0; i < found.length(); i++) total += found.getJSONObject(i).optLong("size");
            app.add(ui.button("Empty (" + size(total) + ")", false, () -> ui.sheet("Delete all of this for ever?",
                    ui.text("This cannot be undone.", 14, Ui.WARN, false), "Delete for ever",
                    () -> erase(ask("erase")))));
            LinearLayout rows = ui.group();
            ui.gap(app.add(ui.column()), rows, 6);
            for (int i = 0; i < found.length(); i++) {
                JSONObject o = found.getJSONObject(i);
                String path = o.getString("path"), id = o.getString("id");
                String name = path.substring(path.lastIndexOf('/') + 1);
                LinearLayout line = ui.column();
                line.setPadding(app.dp(14), app.dp(12), app.dp(14), app.dp(12));
                line.setBackground(ui.pressable(0, 0));
                line.addView(ui.text(name, 15.5f, Ui.INK, true));
                line.addView(ui.text((o.getBoolean("dir") ? "Folder · " : "") + size(o.optLong("size")) + " · from "
                        + path.substring(0, path.lastIndexOf('/')), 13, Ui.SOFT, false));
                ui.tap(line, () -> ui.menu(name, new String[]{"Restore", "Delete for ever"}, new Runnable[]{
                        () -> change(java.util.Collections.singletonList(ask("restore", "id", id)), "Restoring"),
                        () -> ui.sheet("Delete " + name + " for ever?", ui.text("This cannot be undone.", 14, Ui.WARN, false),
                                "Delete for ever", () -> erase(ask("erase", "id", id)))}));
                ui.into(rows, line);
            }
        });
    }

    private void erase(JSONObject request) {
        try {
            request.put("confirm", true);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
        change(java.util.Collections.singletonList(request), "Deleting for ever");
    }

    /** One level up; false if already at the top. */
    boolean up() {
        if (dupes != null) {
            dupes = null;
            twins = null;
            selected.clear();
            app.show(MainActivity.FILES);
            return true;
        }
        if (bin) {
            bin = false;
            app.show(MainActivity.FILES);
            return true;
        }
        if (selecting) {
            select(false);
            return true;
        }
        if (searching) {
            searching = false;
            search = "";
            redraw();
            return true;
        }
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
        final MainActivity.Transfer shown = app.new Transfer("Downloading " + name).cancellable();
        app.background(() -> {
            try {
                Uri saved = save(from, path, name, done -> shown.at(done, bytes));
                shown.finish("Saved " + name + ". Tap to open.", () -> open(saved, name));
            } catch (Exception e) {
                shown.finish(e instanceof MainActivity.Cancelled ? "Download stopped" : "Download failed: " + MainActivity.reason(e), null);
            }
        });
    }

    /** One after another, behind one progress card. */
    private void downloadAll(List<Entry> files) {
        final Api from = app.api;
        final MainActivity.Transfer shown = app.new Transfer("Downloading " + files.size() + " files").cancellable();
        long sum = 0;
        for (Entry e : files) sum += e.size;
        final long everything = sum;
        app.background(() -> {
            int saved = 0;
            long before = 0;
            String problem = null;
            try {
                for (Entry e : files) {
                    final long done = before;
                    try {
                        save(from, e.path, e.name, n -> shown.at(done + n, everything));
                        saved++;
                    } catch (MainActivity.Cancelled stopped) {
                        throw stopped;
                    } catch (Exception failed) {
                        problem = e.name + ": " + MainActivity.reason(failed);
                    }
                    before += e.size;
                }
                shown.finish(problem == null ? "Saved " + saved + " files to Downloads/DigiPi"
                        : saved + " of " + files.size() + " saved. " + problem, null);
            } catch (MainActivity.Cancelled stopped) {
                shown.finish("Stopped after " + saved + " of " + files.size(), null);
            }
        });
    }

    // ---------------- on the Pi's own screen ----------------

    private static boolean playable(String name) {
        Kind kind = Kind.of(name);
        return kind == Kind.VIDEO || kind == Kind.AUDIO || Kind.extension(name).equals("avi");
    }

    private void playOnPi(String path) {
        final Api to = app.api;
        app.work(() -> to.post("/api/cast", new JSONObject().put("action", "play").put("path", path)), r -> app.remote.openCast(),
                why -> app.toast(why.startsWith("Not found") ? "Update the Pi in Settings, then try again." : why));
    }

    /**
     * A video on the phone is first copied to the Pi, into a folder of its own on the emptier drive, so that
     * it can play with the phone locked or gone. The Pi removes it when another one is played.
     */
    void castFromPhone(Uri uri) {
        final Api to = app.api;
        final long bytes = lengthOf(uri);
        String offered = app.nameOf(uri).replace('/', ' ').trim();
        while (offered.startsWith(".")) offered = offered.substring(1);
        if (!playable(offered)) {
            String type = app.getContentResolver().getType(uri);
            offered = offered + (type != null && type.startsWith("audio/") ? ".mp3" : ".mp4");
        }
        final String wanted = offered;
        if (bytes < 0) {
            app.toast("This app does not say how large the file is. Save it to the phone first.");
            return;
        }
        final MainActivity.Transfer shown = app.new Transfer("Sending " + wanted + " to the Pi's screen").cancellable();
        app.background(() -> {
            try {
                JSONArray drives = to.get("/api/status").optJSONArray("drives");
                String drive = null;
                long most = -1;
                for (int i = 0; drives != null && i < drives.length(); i++) {
                    JSONObject d = drives.getJSONObject(i);
                    if (d.optLong("free") > most) {
                        most = d.optLong("free");
                        drive = d.getString("name").toLowerCase(Locale.ROOT);
                    }
                }
                if (drive == null) throw new java.io.IOException("No drive is mounted on the Pi");
                String folder = drive + "/.digipi-cast";
                try {
                    to.post("/api/mkdir", new JSONObject().put("path", folder));
                } catch (Api.Refused there) {
                    if (there.code != 409) throw there;
                }
                String name = wanted;
                boolean present = false;
                JSONArray held = to.get("/api/files?path=" + Api.encode(folder)).getJSONArray("entries");
                for (int i = 0; i < held.length(); i++) {
                    JSONObject o = held.getJSONObject(i);
                    if (!o.getString("name").equals(name)) continue;
                    if (o.optLong("size") == bytes) present = true;
                    else name = bytes + " " + name;
                }
                String path = folder + "/" + name;
                if (!present) {
                    to.upload(path, () -> {
                        InputStream in = app.getContentResolver().openInputStream(uri);
                        if (in == null) throw new java.io.IOException("The file cannot be opened");
                        return in;
                    }, bytes, n -> shown.at(n, bytes));
                }
                to.post("/api/cast", new JSONObject().put("action", "play").put("path", path));
                shown.finish("Playing on the Pi", null);
                app.runOnUiThread(() -> {
                    if (!app.isDestroyed()) app.remote.openCast();
                });
            } catch (Exception e) {
                shown.finish(e instanceof MainActivity.Cancelled ? "Stopped" : "Could not play: " + MainActivity.reason(e), null);
            }
        });
        app.remote.openCast();
    }

    // ---------------- sharing to other apps ----------------

    /** Fetches the files into the app's own cache, then lets the user choose where they go. */
    private void share(List<Entry> files) {
        final Api from = app.api;
        Share.sweep(app);
        long sum = 0;
        for (Entry e : files) sum += e.size;
        final long everything = sum;
        if (everything > app.getCacheDir().getUsableSpace() - 100_000_000L) {
            app.toast("Not enough free space on the phone to share that.");
            return;
        }
        final List<Entry> all = new ArrayList<>(files);
        final MainActivity.Transfer shown = app.new Transfer("Getting " + (all.size() == 1 ? all.get(0).name
                : all.size() + " files") + " to share").cancellable();
        app.background(() -> {
            File batch = new File(Share.root(app), Long.toString(System.nanoTime(), 36));
            ArrayList<Uri> ready = new ArrayList<>();
            try {
                long before = 0;
                for (Entry e : all) {
                    final long done = before;
                    File into = new File(batch, e.name);
                    // the Pi's listing is not trusted to choose where on the phone this goes
                    if (!into.getCanonicalFile().getParentFile().equals(batch.getCanonicalFile())) {
                        throw new java.io.IOException("That file name cannot be shared");
                    }
                    batch.mkdirs();
                    try (OutputStream out = new FileOutputStream(into)) {
                        from.download(e.path, out, n -> shown.at(done + n, everything));
                    }
                    ready.add(Share.address(into));
                    before += e.size;
                }
                Runnable send = () -> send(ready, all);
                shown.finish("Ready to share. Tap if nothing opens.", send);
                app.runOnUiThread(() -> app.whenSeen(send));
            } catch (Exception e) {
                File[] partly = batch.listFiles();
                if (partly != null) for (File f : partly) f.delete();
                batch.delete();
                shown.finish(e instanceof MainActivity.Cancelled ? "Sharing stopped" : "Could not share: " + MainActivity.reason(e), null);
            }
        });
    }

    private void send(ArrayList<Uri> ready, List<Entry> of) {
        String type = Share.type(of.get(0).name);
        for (Entry e : of) {
            String other = Share.type(e.name);
            if (other.equals(type)) continue;
            String group = type.substring(0, type.indexOf('/'));
            type = other.startsWith(group + "/") ? group + "/*" : "*/*";
        }
        // never offered to the package installer as an app: it came from a shared drive
        if ("application/vnd.android.package-archive".equals(type)) type = "application/octet-stream";
        android.content.ClipData clip = android.content.ClipData.newRawUri("", ready.get(0));
        for (int i = 1; i < ready.size(); i++) clip.addItem(new android.content.ClipData.Item(ready.get(i)));
        Intent intent = new Intent(ready.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType(type);
        if (ready.size() == 1) intent.putExtra(Intent.EXTRA_STREAM, ready.get(0));
        else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ready);
        intent.setClipData(clip);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            app.startActivity(Intent.createChooser(intent, "Share"));
        } catch (Exception e) {
            app.toast("No app on this phone can take that.");
        }
    }

    /** Into Downloads/DigiPi; a file that does not arrive whole is removed. */
    private Uri save(Api from, String path, String name, java.util.function.LongConsumer progress) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DigiPi");
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri target = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        try {
            try (OutputStream out = app.getContentResolver().openOutputStream(target)) {
                from.download(path, out, progress);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            app.getContentResolver().update(target, values, null, null);
            return target;
        } catch (Exception e) {
            if (target != null) app.getContentResolver().delete(target, null, null);
            throw e;
        }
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

    /** Files shared from another app, waiting for a folder to be chosen. */
    void incoming(List<Uri> shared) {
        bin = false;
        selecting = false;
        selected.clear();
        carried.clear();
        waiting.clear();
        waiting.addAll(shared);
        app.show(MainActivity.FILES);
    }

    /** Into the folder on show, one after another. A name already taken is skipped, never replaced. */
    void upload(List<Uri> all) {
        if (all.isEmpty() || folder.isEmpty()) return;
        String into = folder;
        final Api to = app.api;
        final MainActivity.Transfer shown = app.new Transfer(all.size() == 1 ? "Uploading " + app.nameOf(all.get(0))
                : "Uploading " + all.size() + " files").cancellable();
        app.background(() -> {
            int sent = 0;
            String problem = null;
            List<String> arrived = new ArrayList<>();
            long[] sizes = new long[all.size()];
            long everything = 0, before = 0;
            for (int i = 0; i < sizes.length; i++) {
                sizes[i] = lengthOf(all.get(i));
                everything += Math.max(0, sizes[i]);
            }
            try {
                for (int i = 0; i < all.size(); i++) {
                    Uri uri = all.get(i);
                    String name = app.nameOf(uri);
                    final long done = before, whole = everything;
                    try {
                        if (sizes[i] < 0) throw new java.io.IOException("This app does not say how large the file is. Save it to the phone first.");
                        to.upload(into + "/" + name, () -> {
                            InputStream in = app.getContentResolver().openInputStream(uri);
                            if (in == null) throw new java.io.IOException("The file cannot be opened");
                            return in;
                        }, sizes[i], n -> shown.at(done + n, whole));
                        sent++;
                        arrived.add(into + "/" + name);
                    } catch (MainActivity.Cancelled stopped) {
                        throw stopped;
                    } catch (Exception e) {
                        problem = name + ": " + MainActivity.reason(e);
                    }
                    before += Math.max(0, sizes[i]);
                }
                shown.finish(problem == null ? "Uploaded " + (sent == 1 ? "1 file" : sent + " files")
                        : sent + " of " + all.size() + " uploaded. " + problem, null);
            } catch (MainActivity.Cancelled stopped) {
                shown.finish("Stopped after " + sent + " of " + all.size() + ". Send again to carry on from here.", null);
            }
            app.runOnUiThread(() -> {
                seen.remove(into);
                if (!app.isDestroyed() && app.tab == MainActivity.FILES && folder.equals(into)) app.show(MainActivity.FILES);
                if (!app.isDestroyed() && !arrived.isEmpty()) {
                    app.ui.sheet(arrived.size() == 1 ? "Suggest a better name?" : "Suggest better names for " + arrived.size() + " files?",
                            null, "Not now", null, "Suggest", () -> suggest(arrived, false));
                }
            });
        });
    }

    private long lengthOf(Uri uri) {
        try (AssetFileDescriptor file = app.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (file != null && file.getLength() >= 0) return file.getLength();
        } catch (Exception ignored) {
            // cloud galleries: ask for the size instead
        }
        return app.sizeOf(uri);
    }
}

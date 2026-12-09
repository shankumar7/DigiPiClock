package dev.digipiclock.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.MediaController;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Shows a file from a drive over the whole screen: nothing is saved to the phone. Pictures, PDFs and text are
 * fetched into the app's cache and removed again on closing; video and sound are streamed.
 */
final class Viewer {
    private static final long FETCH_LIMIT = 100L * 1024 * 1024;
    private static final int TEXT_LIMIT = 200_000;

    static final class Item {
        final String path, name;
        final long size;

        Item(String path, String name, long size) {
            this.path = path;
            this.name = name;
            this.size = size;
        }
    }

    private final MainActivity app;
    private final Ui ui;
    private final List<Item> items;
    private int at;
    private final FrameLayout layer;
    private final FrameLayout stage;
    private final TextView title, detail;
    private final LinearLayout steps;
    private volatile int showing = 0; // work for a file that is no longer shown stops or is ignored
    private ParcelFileDescriptor pdfFile;
    private PdfRenderer pdf;
    private ExecutorService pdfThread;
    private VideoView video;
    private Stream stream; // reads ahead for the player
    private android.net.wifi.WifiManager.WifiLock awake; // no Wi-Fi power saving while a video plays
    private MediaController controls;
    private View zoomed;
    private volatile boolean closed = false;
    private final java.util.concurrent.ConcurrentHashMap<String, Object> locks = new java.util.concurrent.ConcurrentHashMap<>();

    Viewer(MainActivity app, List<Item> items, int at) {
        this.app = app;
        this.ui = app.ui;
        this.items = items;
        this.at = at;
        layer = new FrameLayout(app);
        layer.setBackgroundColor(Ui.GROUND);
        layer.setClickable(true);
        LinearLayout column = ui.column();
        layer.addView(column);

        LinearLayout bar = new LinearLayout(app);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        ImageView close = ui.icon(R.drawable.ic_close, Ui.INK);
        close.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        close.setContentDescription("Close");
        close.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        close.setBackground(ui.pressable(Ui.RAISE, 26));
        ui.tap(close, app::closeViewer);
        bar.addView(close, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)));
        LinearLayout words = ui.column();
        words.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        title = ui.serif("", 18);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        detail = ui.text("", 12.5f, Ui.SOFT, false);
        words.addView(title);
        words.addView(detail);
        bar.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        TextView save = ui.button("Save", false, () -> {
            Item item = items.get(this.at);
            app.files.download(item.path, item.name, item.size);
        });
        save.setContentDescription("Save to phone");
        bar.addView(save, new LinearLayout.LayoutParams(ui.dp(76), ui.dp(52)));
        column.addView(bar);

        stage = new FrameLayout(app);
        column.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        steps = ui.row(ui.button("Previous", false, () -> step(-1)), ui.button("Next", false, () -> step(1)));
        steps.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        steps.setVisibility(items.size() > 1 ? View.VISIBLE : View.GONE);
        column.addView(steps);
        show();
    }

    View view() {
        return layer;
    }

    /** Back first leaves a zoomed page. */
    boolean back() {
        if (zoomed == null) return false;
        stage.removeView(zoomed);
        zoomed = null;
        return true;
    }

    void pause() {
        if (video != null && video.isPlaying()) video.pause();
    }

    void close() {
        closed = true;
        showing++;
        release();
        wipe(app);
    }

    /** Nothing viewed stays on the phone. */
    static void wipe(MainActivity app) {
        File[] old = new File(app.getCacheDir(), "view").listFiles();
        if (old != null) for (File f : old) f.delete();
    }

    private void step(int by) {
        int to = at + by;
        if (to < 0 || to >= items.size()) return;
        at = to;
        show();
        stage.setTranslationX(ui.dp(40) * by);
        stage.setAlpha(0f);
        stage.animate().translationX(0).alpha(1f).setDuration(220).setInterpolator(Ui.EASE).start();
    }

    private void release() {
        if (video != null) {
            controls.hide(); // it lives in a window of its own
            video.stopPlayback();
            video = null;
        }
        if (stream != null) {
            stream.close();
            stream = null;
        }
        if (awake != null) {
            awake.release();
            awake = null;
        }
        if (pdfThread != null) {
            final PdfRenderer renderer = pdf;
            final ParcelFileDescriptor fd = pdfFile;
            pdfThread.execute(() -> { // after any page still being drawn
                try {
                    if (renderer != null) renderer.close();
                    if (fd != null) fd.close();
                } catch (IOException ignored) {
                    // closing a file we are done with
                }
            });
            pdfThread.shutdown();
            pdfThread = null;
            pdf = null;
            pdfFile = null;
        }
        stage.removeAllViews();
        zoomed = null;
    }

    private void show() {
        release();
        final int mine = ++showing;
        final Item item = items.get(at);
        title.setText(item.name);
        detail.setText(FilesScreen.size(item.size) + (items.size() > 1 ? "  ·  " + (at + 1) + " of " + items.size() : ""));
        Kind kind = Kind.of(item.name);
        if (kind == Kind.VIDEO || kind == Kind.AUDIO) {
            play(item, kind == Kind.AUDIO);
        } else if (kind == Kind.OTHER) {
            message("This type of file cannot be shown here.", "Save it to the phone to open it with another app.");
        } else if (item.size > FETCH_LIMIT) {
            message("Too large to show.", "Save it to the phone instead.");
        } else {
            fetch(item, kind, mine);
        }
    }

    private void message(String head, String more) {
        stage.removeAllViews();
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER);
        box.setPadding(ui.dp(32), 0, ui.dp(32), 0);
        TextView h = ui.serif(head, 20), m = ui.text(more, 14, Ui.SOFT, false);
        h.setGravity(Gravity.CENTER);
        m.setGravity(Gravity.CENTER);
        box.addView(h);
        ui.gap(box, m, 8);
        stage.addView(box, new FrameLayout.LayoutParams(-1, -1));
    }

    private void fetch(Item item, Kind kind, int mine) {
        LinearLayout waiting = ui.column();
        waiting.setGravity(Gravity.CENTER);
        waiting.addView(new Loader(app));
        TextView percent = ui.text("Opening…", 13.5f, Ui.SOFT, false);
        percent.setGravity(Gravity.CENTER);
        waiting.addView(percent);
        stage.addView(waiting, new FrameLayout.LayoutParams(-1, -1));
        app.background(() -> {
            try {
                File local = local(item, done -> {
                    if (showing != mine) throw new IllegalStateException("closed");
                    int now = (int) (done * 100 / Math.max(1, item.size));
                    app.runOnUiThread(() -> percent.setText("Opening…  " + Math.min(100, now) + "%"));
                });
                Object ready = prepare(local, kind);
                app.runOnUiThread(() -> {
                    if (showing != mine || app.isDestroyed()) return;
                    stage.removeAllViews();
                    try {
                        present(local, kind, ready);
                        ahead(mine);
                    } catch (Exception e) {
                        message("Could not show this file.", "It may be damaged. You can still save it to the phone.");
                    }
                });
            } catch (Exception e) {
                app.runOnUiThread(() -> {
                    if (showing != mine || app.isDestroyed()) return;
                    message("Could not open it.", MainActivity.reason(e));
                });
            }
        });
    }

    /**
     * The file in the app's cache, fetched if it is not there yet. A large photo comes as a screen-sized copy
     * made by the Pi (Save still keeps the original). Everything is removed when the viewer closes.
     */
    private File local(Item item, java.util.function.LongConsumer progress) throws IOException {
        String key = Integer.toHexString(item.path.hashCode()) + "-" + item.size;
        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            File folder = new File(app.getCacheDir(), "view");
            folder.mkdirs();
            File done = new File(folder, key + "." + Kind.extension(item.name));
            if (done.exists()) return done;
            File part = new File(folder, key + ".part");
            byte[] smaller = item.size > 1_500_000 && Kind.of(item.name) == Kind.IMAGE && !Kind.extension(item.name).equals("gif")
                    ? screenSized(item) : null;
            try (OutputStream out = new FileOutputStream(part)) {
                if (smaller != null) out.write(smaller);
                else app.api.download(item.path, out, progress);
            }
            if (closed || !part.renameTo(done)) {
                part.delete();
                throw new IOException("Closed");
            }
            return done;
        }
    }

    /** The Pi's smaller copy, or null to fetch the original. */
    private byte[] screenSized(Item item) {
        try {
            byte[] data = app.api.picture(item.path, "large");
            if (data == null) return null;
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            // a Pi not yet updated ignores the size and sends its 320 px thumbnail
            return Math.max(bounds.outWidth, bounds.outHeight) > 1000 ? data : null;
        } catch (IOException | IllegalStateException e) {
            return null;
        }
    }

    /** Fetch the next picture while this one is being looked at, so a swipe is immediate. */
    private void ahead(int mine) {
        if (at + 1 >= items.size()) return;
        Item next = items.get(at + 1);
        if (Kind.of(next.name) != Kind.IMAGE || next.size > 30_000_000L) return;
        app.background(() -> {
            try {
                local(next, done -> {
                    if (closed) throw new IllegalStateException("closed");
                });
            } catch (Exception ignored) {
                // it will be fetched again, with its error shown, if swiped to
            }
        });
    }

    /** The slow half of showing a file, off the main thread. */
    private Object prepare(File file, Kind kind) throws IOException {
        if (kind == Kind.IMAGE) {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(file), (decoder, info, source) -> {
                int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, longest / 3000));
            });
        }
        if (kind == Kind.TEXT) {
            try (InputStream in = new FileInputStream(file)) {
                String text = new String(read(in, TEXT_LIMIT), StandardCharsets.UTF_8);
                return file.length() > TEXT_LIMIT ? text + "\n\n… only the beginning is shown." : text;
            }
        }
        if (kind == Kind.DOCUMENT) return words(file);
        return null;
    }

    private static byte[] read(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        for (int n; out.size() < limit && (n = in.read(block, 0, Math.min(block.length, limit - out.size()))) > 0; ) out.write(block, 0, n);
        return out.toByteArray();
    }

    /** The words of a Word, PowerPoint or OpenDocument file: no layout or pictures. */
    private static String words(File file) throws IOException {
        StringBuilder text = new StringBuilder();
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null && text.length() < TEXT_LIMIT; ) {
                String name = e.getName();
                if (!name.equals("word/document.xml") && !name.equals("content.xml") && !name.matches("ppt/slides/slide\\d+\\.xml")) continue;
                String xml = new String(read(zip, 4_000_000), StandardCharsets.UTF_8); // capped: a zip can expand enormously
                text.append(xml.replaceAll("</(w:p|a:p|text:p|text:h)>", "\n").replaceAll("<(w:tab|text:tab)[^>]*>", "\t")
                        .replaceAll("<[^>]*>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                        .replace("&apos;", "'").replace("&amp;", "&")).append('\n');
            }
        }
        if (text.toString().trim().isEmpty()) throw new IOException("No text found");
        return "Text only: layout and pictures are not shown.\n\n" + text;
    }

    private void present(File file, Kind kind, Object ready) throws IOException {
        if (kind == Kind.IMAGE) {
            ZoomImage image = new ZoomImage(app, this::step);
            image.setContentDescription(items.get(at).name);
            image.setImageDrawable((Drawable) ready);
            if (ready instanceof Animatable) ((Animatable) ready).start();
            stage.addView(image, new FrameLayout.LayoutParams(-1, -1));
        } else if (kind == Kind.PDF) {
            pages(file);
        } else {
            ScrollView scroll = new ScrollView(app);
            TextView text = ui.text((String) ready, 13.5f, Ui.INK, false);
            if (kind == Kind.TEXT) text.setTypeface(Typeface.MONOSPACE);
            text.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(24));
            text.setTextIsSelectable(true);
            text.setLineSpacing(ui.dp(3), 1);
            scroll.addView(text);
            stage.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        }
        stage.setAlpha(0f);
        stage.animate().alpha(1f).setDuration(200).setInterpolator(Ui.EASE).start();
    }

    // ---------------- PDF: pages one below another, drawn as they come into view ----------------

    private void pages(File file) throws IOException {
        pdfFile = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        pdf = new PdfRenderer(pdfFile);
        pdfThread = Executors.newSingleThreadExecutor(); // PdfRenderer allows one page open at a time
        final PdfRenderer renderer = pdf;
        final ExecutorService thread = pdfThread;
        final int count = renderer.getPageCount(), width = app.getResources().getDisplayMetrics().widthPixels;
        detail.setText(detail.getText() + "  ·  " + count + (count == 1 ? " page" : " pages"));
        final LruCache<Integer, Bitmap> drawn = new LruCache<Integer, Bitmap>(48 * 1024 * 1024) {
            @Override
            protected int sizeOf(Integer page, Bitmap value) {
                return value.getByteCount();
            }
        };
        ListView list = new ListView(app);
        list.setDivider(null);
        list.setDividerHeight(ui.dp(10));
        list.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        list.setSelector(android.R.color.transparent);
        list.setAdapter(new BaseAdapter() {
            public int getCount() {
                return count;
            }

            public Object getItem(int i) {
                return i;
            }

            public long getItemId(int i) {
                return i;
            }

            public View getView(int i, View old, ViewGroup parent) {
                ImageView page = old instanceof ImageView ? (ImageView) old : new ImageView(app);
                page.setAdjustViewBounds(true);
                page.setMinimumHeight(ui.dp(300));
                page.setContentDescription("Page " + (i + 1));
                page.setTag(i);
                Bitmap ready = drawn.get(i);
                page.setImageBitmap(ready);
                if (ready == null) {
                    thread.execute(() -> {
                        if (!Integer.valueOf(i).equals(page.getTag())) return; // scrolled away already
                        try {
                            Bitmap bitmap = draw(renderer, i, width);
                            app.runOnUiThread(() -> {
                                drawn.put(i, bitmap);
                                if (Integer.valueOf(i).equals(page.getTag())) page.setImageBitmap(bitmap);
                            });
                        } catch (Exception ignored) {
                            // a page that cannot be drawn stays blank
                        }
                    });
                }
                return page;
            }
        });
        list.setOnItemClickListener((parent, view, i, id) -> thread.execute(() -> {
            try {
                Bitmap large = draw(renderer, i, width * 2);
                app.runOnUiThread(() -> {
                    if (pdf != renderer || zoomed != null) return;
                    ZoomImage image = new ZoomImage(app, null);
                    image.setBackgroundColor(Ui.GROUND);
                    image.setImageDrawable(new BitmapDrawable(app.getResources(), large));
                    zoomed = image;
                    stage.addView(image, new FrameLayout.LayoutParams(-1, -1));
                    image.setAlpha(0f);
                    image.animate().alpha(1f).setDuration(180).start();
                });
            } catch (Exception ignored) {
                // stay on the list
            }
        }));
        stage.addView(list, new FrameLayout.LayoutParams(-1, -1));
    }

    private static Bitmap draw(PdfRenderer renderer, int index, int width) {
        try (PdfRenderer.Page page = renderer.openPage(index)) {
            int height = Math.max(1, Math.min(width * 4, width * page.getHeight() / Math.max(1, page.getWidth())));
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.WHITE);
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return bitmap;
        }
    }

    // ---------------- video and sound, streamed ----------------

    private void play(Item item, boolean soundOnly) {
        video = new VideoView(app);
        controls = new MediaController(app);
        final MediaController bar = controls;
        controls.setAnchorView(video);
        video.setMediaController(bar);
        Loader waiting = new Loader(app);
        video.setOnPreparedListener(player -> {
            stage.removeView(waiting);
            video.start();
            if (video != null) bar.show(soundOnly ? 0 : 3000);
        });
        video.setOnErrorListener((player, what, extra) -> {
            message("Cannot play this here.", "The phone may not support its format. If seeking or opening fails for videos, update the software on the Pi.");
            return true;
        });
        stage.addView(video, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        if (soundOnly) { // above the player's empty picture
            ImageView note = ui.icon(R.drawable.ic_play, Ui.ACCENT);
            note.setScaleType(ImageView.ScaleType.CENTER);
            note.setBackgroundColor(Ui.GROUND);
            stage.addView(note, new FrameLayout.LayoutParams(-1, -1));
        }
        stage.addView(waiting, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        video.setOnInfoListener((player, what, extra) -> { // say so when it has to wait, instead of freezing
            if (what == android.media.MediaPlayer.MEDIA_INFO_BUFFERING_START && waiting.getParent() == null) {
                stage.addView(waiting, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            } else if (what == android.media.MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                stage.removeView(waiting);
            }
            return false;
        });
        video.setKeepScreenOn(!soundOnly);
        awake = app.getApplicationContext().getSystemService(android.net.wifi.WifiManager.class)
                .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "digipi:video");
        awake.setReferenceCounted(false);
        awake.acquire();
        try {
            stream = new Stream(app.api.fileAddress(item.path), app.api.headers());
            video.setVideoURI(Uri.parse(stream.address()));
        } catch (IOException noBuffer) {
            video.setVideoURI(Uri.parse(app.api.fileAddress(item.path)), app.api.headers());
        }
        video.requestFocus();
    }
}

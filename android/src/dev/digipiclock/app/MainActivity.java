package dev.digipiclock.app;

import android.animation.LayoutTransition;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The frame every screen sits in: header, content, transfers and navigation. */
public class MainActivity extends Activity {
    static final int PICK_UPLOAD = 1, PICK_PRINT = 2;
    static final int HOME = 0, FILES = 1, REMOTE = 2, PRINT = 3, SETTINGS = 4;
    private static final String[] TITLES = {"Home", "Files", "Remote", "Print", "Settings"};
    private static final int[] ICONS = {R.drawable.ic_home, R.drawable.ic_files, R.drawable.ic_control,
            R.drawable.ic_print, R.drawable.ic_settings};

    private final ExecutorService worker = Executors.newFixedThreadPool(6);
    private int moving = 0; // transfers under way: the screen stays on so the phone does not suspend them
    SharedPreferences prefs;
    Ui ui;
    Api api;

    private TextView title, subtitle;
    private ScrollView scroll;
    private LinearLayout content, bar, transfers;
    /** Below the content and above the navigation, for a screen's main action. */
    LinearLayout footer;
    private View pill;
    private final ImageView[] icons = new ImageView[5];
    private final TextView[] labels = new TextView[5];
    private View updateDot;

    int tab = HOME;
    private int generation = 0; // answers for a screen that has been left are ignored
    private boolean visible = false;

    private FrameLayout frame;
    private Viewer viewer;
    private View screen; // the app itself, under the viewer

    final FilesScreen files = new FilesScreen(this);
    final PrintScreen print = new PrintScreen(this);
    private final HomeScreen home = new HomeScreen(this);
    private final RemoteScreen remote = new RemoteScreen(this);
    final SettingsScreen settings = new SettingsScreen(this);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        prefs = getSharedPreferences("digipi", MODE_PRIVATE);
        connect();
        build();
        Viewer.wipe(this);
        trimThumbnails();
        if (!accept(getIntent())) show(prefs.getInt("start", HOME));
        settings.checkForUpdate(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        accept(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
    }

    @Override
    protected void onStop() {
        visible = false;
        if (viewer != null) viewer.pause();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (viewer != null) viewer.close();
        worker.shutdown();
        super.onDestroy();
    }

    /** Only content other apps hand over; a file:// address could name this app's own private files. */
    private static java.util.List<Uri> contentOf(java.util.List<Uri> offered) {
        java.util.List<Uri> safe = new java.util.ArrayList<>();
        if (offered != null) for (Uri u : offered) if (u != null && "content".equals(u.getScheme())) safe.add(u);
        return safe;
    }

    /** Files shared to be uploaded, a shared file to print, or the result of installing an update. */
    private boolean accept(Intent intent) {
        if (intent == null) return false;
        if (Updater.INSTALL_STATUS.equals(intent.getAction())) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) startActivity(confirm);
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                toast("The update was not installed. " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            }
            return false;
        }
        boolean several = Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction());
        if (intent.getComponent() != null && intent.getComponent().getClassName().endsWith(".SaveToPi")
                && (several || Intent.ACTION_SEND.equals(intent.getAction()))) {
            java.util.List<Uri> shared = contentOf(several ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    : java.util.Collections.singletonList(intent.getParcelableExtra(Intent.EXTRA_STREAM)));
            if (shared.isEmpty()) toast("There is no file in what was shared.");
            else if (api == null) toast("Pair this phone with the Pi first, then share again.");
            else {
                files.incoming(shared);
                return true;
            }
            return false;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri shared = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (shared != null && "content".equals(shared.getScheme())) {
                print.choose(shared);
                return true;
            }
        }
        return false;
    }

    void connect() {
        api = null;
        String token = prefs.getString("token", null);
        if (token == null) return;
        try {
            api = new Api(prefs.getString("address", null), token);
        } catch (java.io.IOException e) {
            toast(e.getMessage());
        }
    }

    int dp(float value) {
        return ui.dp(value);
    }

    void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    // ---------------- frame ----------------

    private void build() {
        LinearLayout root = ui.column();
        root.setBackgroundColor(Ui.GROUND);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(22), dp(18), dp(18), dp(12));
        LinearLayout words = ui.column();
        title = ui.serif("", 32);
        title.setAccessibilityHeading(true);
        subtitle = ui.text("", 13.5f, Ui.SOFT, false);
        words.addView(title);
        words.addView(subtitle);
        header.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.icon);
        mark.setClipToOutline(true);
        mark.setBackground(ui.shape(Ui.GROUND, 12));
        header.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        root.addView(header);

        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        content = ui.column();
        content.setPadding(dp(16), dp(4), dp(16), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        transfers = ui.column();
        transfers.setPadding(dp(16), 0, dp(16), 0);
        transfers.setLayoutTransition(new LayoutTransition());
        root.addView(transfers);
        footer = ui.column();
        footer.setPadding(dp(16), 0, dp(16), 0);
        root.addView(footer);

        // navigation with a highlight that slides to the chosen tab
        FrameLayout nav = new FrameLayout(this);
        nav.setBackground(ui.framed(Ui.SURFACE, 22));
        LinearLayout.LayoutParams around = new LinearLayout.LayoutParams(-1, dp(70));
        around.setMargins(dp(12), dp(8), dp(12), dp(10));
        pill = new View(this);
        pill.setBackground(ui.shape(Ui.ACCENT, 11));
        nav.addView(pill, new FrameLayout.LayoutParams(dp(54), dp(34)));
        bar = new LinearLayout(this);
        for (int i = 0; i < TITLES.length; i++) {
            final int index = i;
            LinearLayout item = ui.column();
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(12), 0, 0);
            FrameLayout holder = new FrameLayout(this);
            icons[i] = new ImageView(this);
            icons[i].setImageResource(ICONS[i]);
            holder.addView(icons[i], new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
            if (i == SETTINGS) {
                updateDot = new View(this);
                updateDot.setBackground(ui.shape(Ui.WARN, 5));
                updateDot.setVisibility(View.GONE);
                holder.addView(updateDot, new FrameLayout.LayoutParams(dp(9), dp(9), Gravity.END | Gravity.TOP));
            }
            item.addView(holder, new LinearLayout.LayoutParams(dp(32), dp(26)));
            labels[i] = ui.text(TITLES[i], 11.5f, Ui.SOFT, true);
            labels[i].setPadding(0, dp(7), 0, 0);
            // default params would stretch the label across the item and leave it left-aligned
            item.addView(labels[i], new LinearLayout.LayoutParams(-2, -2));
            item.setContentDescription(TITLES[i]);
            ui.tap(item, () -> {
                if (api != null && tab != index) show(index);
            });
            bar.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        nav.addView(bar, new FrameLayout.LayoutParams(-1, -1));
        nav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placePill(false));
        root.addView(nav, around);
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.GROUND);
        screen = root;
        frame.addView(root);
        frame.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(frame);
    }

    private void trimThumbnails() {
        java.io.File[] kept = new java.io.File(getCacheDir(), "thumbs").listFiles();
        if (kept == null) return;
        long bytes = 0;
        for (java.io.File f : kept) bytes += f.length();
        if (bytes > 100_000_000L) for (java.io.File f : kept) f.delete();
    }

    // ---------------- the file viewer, over everything ----------------

    void openViewer(java.util.List<Viewer.Item> items, int at) {
        if (viewer != null) return;
        viewer = new Viewer(this, items, at);
        View layer = viewer.view();
        frame.addView(layer);
        screen.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        layer.setAlpha(0f);
        layer.setScaleX(.94f);
        layer.setScaleY(.94f);
        layer.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(Ui.EASE).start();
    }

    void closeViewer() {
        if (viewer == null) return;
        Viewer closing = viewer;
        viewer = null;
        screen.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        View layer = closing.view();
        closing.close();
        layer.animate().alpha(0f).scaleX(.96f).scaleY(.96f).setDuration(160).setInterpolator(Ui.EASE)
                .withEndAction(() -> frame.removeView(layer)).start();
        // transfers started inside the viewer were hidden behind it
    }

    private void placePill(boolean animate) {
        if (bar.getWidth() == 0) return;
        float x = bar.getWidth() / (float) TITLES.length * (tab + .5f) - dp(27);
        pill.setTranslationY(dp(8));
        if (animate) pill.animate().translationX(x).setDuration(360).setInterpolator(Ui.EASE).start();
        else pill.setTranslationX(x);
    }

    void badge(boolean on) {
        updateDot.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    void show(int index) {
        boolean moved = index != tab;
        int from = Integer.compare(index, tab);
        tab = index;
        generation++;
        content.removeAllViews();
        footer.removeAllViews();
        scroll.scrollTo(0, 0);
        boolean paired = api != null;
        title.setText(paired ? TITLES[tab] : "DigiPi");
        subtitle.setText(paired ? "Over Tailscale" : "Your Pi, from anywhere");
        for (int i = 0; i < TITLES.length; i++) {
            icons[i].setColorFilter(i == tab ? Ui.ON_ACCENT : Ui.SOFT);
            labels[i].setTextColor(i == tab ? Ui.INK : Ui.SOFT);
            labels[i].setSelected(i == tab);
        }
        if (moved) icons[tab].animate().scaleX(1.18f).scaleY(1.18f).setDuration(130).setInterpolator(Ui.EASE)
                .withEndAction(() -> icons[tab].animate().scaleX(1f).scaleY(1f).setDuration(200).start()).start();
        ((View) bar.getParent()).setVisibility(paired ? View.VISIBLE : View.GONE);
        placePill(moved);
        if (!paired) pairing();
        else if (tab == HOME) home.show();
        else if (tab == FILES) files.show();
        else if (tab == REMOTE) remote.show();
        else if (tab == PRINT) print.show();
        else settings.show();
        for (int i = 0; i < content.getChildCount(); i++) Ui.arrive(content.getChildAt(i), i);
        if (moved) {
            content.setTranslationX(dp(28) * from);
            content.animate().translationX(0).setDuration(300).setInterpolator(Ui.EASE).start();
        }
    }

    void subtitle(String value) {
        subtitle.setText(value);
    }

    <T extends View> T add(T v) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(5), 0, dp(5));
        content.addView(v, p);
        return v;
    }

    void note(String value) {
        TextView t = ui.text(value, 14.5f, Ui.SOFT, false);
        t.setPadding(dp(6), dp(8), dp(6), dp(8));
        add(t);
    }

    // ---------------- background work ----------------

    interface Job<T> {
        T run() throws Exception;
    }

    interface Then<T> {
        void run(T result) throws Exception;
    }

    static String reason(Exception e) {
        return e instanceof java.net.SocketTimeoutException || e instanceof java.net.ConnectException
                ? "Cannot reach the Pi. Is Tailscale switched on?" : String.valueOf(e.getMessage());
    }

    void background(Runnable job) {
        worker.execute(job);
    }

    <T> void work(Job<T> job, Then<T> then, java.util.function.Consumer<String> failed) {
        final int mine = generation;
        worker.execute(() -> {
            try {
                T result = job.run();
                runOnUiThread(() -> {
                    if (mine != generation || isDestroyed()) return;
                    try {
                        then.run(result);
                    } catch (Exception e) {
                        toast("Unexpected answer from the Pi");
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && mine == generation) failed.accept(reason(e));
                });
            }
        });
    }

    /** Ask the Pi for something while the loader runs; offer to try again if it fails. */
    <T> void load(Job<T> job, Then<T> then) {
        Loader loader = add(new Loader(this));
        work(job, result -> {
            content.removeView(loader);
            int before = content.getChildCount();
            then.run(result);
            for (int i = before; i < content.getChildCount(); i++) Ui.arrive(content.getChildAt(i), i - before);
        }, why -> {
            content.removeView(loader);
            note(why);
            add(ui.button("Try again", true, () -> show(tab)));
        });
    }

    /** Repeat while this screen is the one on show. */
    void every(long millis, Runnable action) {
        final int mine = generation;
        content.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mine != generation || isDestroyed()) return;
                if (visible) action.run();
                content.postDelayed(this, millis);
            }
        }, millis);
    }

    void command(String path, String key, Object value) {
        work(() -> api.post(path, new JSONObject().put(key, value)), r -> { }, this::toast);
    }

    // ---------------- transfers with progress ----------------

    final class Transfer {
        private final LinearLayout box = ui.card();
        private final TextView label;
        private final ProgressBar progress = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
        private final String what;
        private int last = -1;

        Transfer(String what) {
            this.what = what;
            if (moving++ == 0) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            label = ui.text(what, 14, Ui.INK, true);
            box.setBackground(ui.framed(Ui.RAISE, 16));
            box.addView(label);
            progress.setMax(100);
            progress.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.LINE));
            box.addView(progress, new LinearLayout.LayoutParams(-1, dp(16)));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(0, dp(4), 0, dp(4));
            transfers.addView(box, p);
            if (viewer != null) toast(what);
        }

        /** Safe to call from the worker thread. */
        void at(long done, long total) {
            int percent = total > 0 ? (int) (done * 100 / total) : 0;
            if (percent == last) return;
            last = percent;
            runOnUiThread(() -> {
                progress.setProgress(percent); // animating each step makes the bar trail far behind
                label.setText(what + "  " + percent + "%");
            });
        }

        void finish(String message, Runnable open) {
            runOnUiThread(() -> {
                if (--moving == 0) getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (isDestroyed()) return;
                label.setText(message);
                if (viewer != null) toast(message);
                label.setTextColor(open == null ? Ui.INK : Ui.ACCENT);
                progress.setVisibility(View.GONE);
                if (open != null) ui.tap(box, open);
                box.postDelayed(() -> transfers.removeView(box), open == null ? 3500 : 7000);
            });
        }
    }

    // ---------------- pairing ----------------

    EditText field(String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setTextSize(17);
        e.setTextColor(Ui.INK);
        e.setHintTextColor(0xFF7E877D);
        e.setPadding(dp(18), dp(15), dp(18), dp(15));
        e.setBackground(ui.shape(Ui.RAISE, 14));
        return e;
    }

    private void pairing() {
        LinearLayout box = ui.card();
        box.addView(ui.serif("Connect to your Pi", 22));
        ui.gap(box, ui.text("1. Switch Tailscale on in this phone.\n2. On the Pi run  python3 DigiPiClock/remote.py pair\n3. Type what it shows.", 14, Ui.SOFT, false), 10);
        EditText address = field("Address, 100.x.y.z", prefs.getString("address", ""), InputType.TYPE_CLASS_PHONE);
        EditText code = field("8-digit code", "", InputType.TYPE_CLASS_NUMBER);
        ui.gap(box, address, 16);
        ui.gap(box, code, 10);
        ui.gap(box, ui.button("Pair this phone", true, () -> {
            String where = address.getText().toString().trim(), typed = code.getText().toString().trim();
            toast("Pairing…");
            work(() -> new Api(where, null).post("/pair", new JSONObject().put("code", typed)), reply -> {
                prefs.edit().putString("address", where).putString("token", reply.getString("token")).apply();
                connect();
                show(HOME);
            }, this::toast);
        }), 16);
        add(box);
    }

    // ---------------- picking files ----------------

    void pick(int request) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        if (request == PICK_PRINT) {
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/jpeg", "image/png", "text/plain"});
        }
        if (request == PICK_UPLOAD) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, request);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_PRINT && data.getData() != null) print.choose(data.getData());
        else if (request == PICK_UPLOAD) {
            java.util.List<Uri> chosen = new java.util.ArrayList<>();
            android.content.ClipData many = data.getClipData();
            if (many != null) for (int i = 0; i < many.getItemCount(); i++) chosen.add(many.getItemAt(i).getUri());
            else chosen.add(data.getData());
            files.upload(contentOf(chosen));
        }
    }

    long sizeOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
            // unknown
        }
        return -1;
    }

    String nameOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0).replace('/', '_');
        } catch (Exception ignored) {
            // fall through to a plain name
        }
        return "file";
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (viewer != null) {
            if (!viewer.back()) closeViewer();
            return;
        }
        if (api != null && tab == FILES && files.up()) return;
        if (api != null && tab != HOME) show(HOME);
        else super.onBackPressed();
    }
}

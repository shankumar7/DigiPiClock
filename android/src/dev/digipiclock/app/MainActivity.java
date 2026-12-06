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
    static final int PICK_UPLOAD = 1, PICK_PRINT = 2, PICK_CAST = 3;
    private static final int CAPTURE = 4;
    static final int HOME = 0, FILES = 1, REMOTE = 2, PRINT = 3, SETTINGS = 4;
    private static final String[] TITLES = {"Home", "Files", "Remote", "Print", "Settings"};
    private static final int[] ICONS = {R.drawable.ic_home, R.drawable.ic_files, R.drawable.ic_control,
            R.drawable.ic_print, R.drawable.ic_settings};

    private final ExecutorService worker = Executors.newFixedThreadPool(6); // what screens ask for
    // transfers wait in their own line, so a long upload never makes a screen wait; they outlive a rebuilt activity
    private static final ExecutorService mover = Executors.newFixedThreadPool(2);
    SharedPreferences prefs;
    Ui ui;
    Api api;

    private TextView title, subtitle;
    ScrollView scroll;
    private Pull pull;
    private Runnable onSeen; // waits until the app is on screen again
    private LinearLayout content, bar, transfers;
    /** Below the content and above the navigation, for a screen's main action. */
    LinearLayout footer;
    LinearLayout tools; // a screen's own header, which stays put while it scrolls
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
    final RemoteScreen remote = new RemoteScreen(this);
    final SettingsScreen settings = new SettingsScreen(this);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("digipi", MODE_PRIVATE);
        Theme.apply(prefs.getInt("theme", 0));
        ui = new Ui(this);
        paintWindow();
        connect();
        build();
        barIcons();
        Viewer.wipe(this);
        trimThumbnails();
        Share.sweep(this);
        // a rebuilt screen, or one reopened from recents, must not repeat an old share
        boolean again = state != null || (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        if (again || !accept(getIntent())) show(prefs.getInt("start", HOME));
        settings.checkForUpdate(false);
        Nag.schedule(this);
        if (!again && prefs.getBoolean("match", false)) Look.push(this);
        if (!again) opening();
    }

    /** A brass line is drawn under the name, then the name lifts away and the app is revealed. */
    private void opening() {
        FrameLayout cover = new FrameLayout(this);
        cover.setBackgroundColor(Ui.GROUND);
        cover.setClickable(true);
        LinearLayout mark = new LinearLayout(this);
        mark.setOrientation(LinearLayout.VERTICAL);
        mark.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView name = ui.serif("DigiPi", 44);
        name.setAlpha(0);
        name.setTranslationY(ui.dp(12));
        View line = new View(this);
        line.setBackgroundColor(Ui.ACCENT);
        line.setPivotX(0);
        line.setScaleX(0);
        mark.addView(name, new LinearLayout.LayoutParams(-2, -2)); // match-parent would wrap the name to the line's width
        mark.addView(line, new LinearLayout.LayoutParams(ui.dp(72), ui.dp(2)));
        cover.addView(mark, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        addContentView(cover, new FrameLayout.LayoutParams(-1, -1));
        android.view.animation.Interpolator out = new android.view.animation.PathInterpolator(.2f, 0, 0, 1);
        name.animate().alpha(1).translationY(0).setDuration(450).setInterpolator(out).start();
        line.animate().scaleX(1).setStartDelay(200).setDuration(500).setInterpolator(out).start();
        cover.animate().alpha(0).setStartDelay(900).setDuration(350).withEndAction(() -> {
            if (cover.getParent() instanceof ViewGroup) ((ViewGroup) cover.getParent()).removeView(cover);
        }).start();
        mark.animate().translationY(-ui.dp(10)).setStartDelay(900).setDuration(350).start();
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
        Runnable waiting = onSeen;
        onSeen = null;
        if (waiting != null) waiting.run();
    }

    /** Now, or when the app is next on screen: Android does not let it open anything while it is not. */
    void whenSeen(Runnable action) {
        if (visible) action.run();
        else onSeen = action;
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
            String nonce = prefs.getString(Updater.NONCE, null);
            if (nonce == null || !nonce.equals(intent.getStringExtra(Updater.NONCE))) return false;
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
        if (intent.getComponent() != null && intent.getComponent().getClassName().endsWith(".PlayOnPi")
                && Intent.ACTION_SEND.equals(intent.getAction())) {
            java.util.List<Uri> shared = contentOf(java.util.Collections.singletonList(intent.getParcelableExtra(Intent.EXTRA_STREAM)));
            if (shared.isEmpty()) toast("There is no file in what was shared.");
            else if (api == null) toast("Pair this phone with the Pi first, then share again.");
            else {
                files.castFromPhone(shared.get(0));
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

    /** The window behind the app, and dark or light icons in the status and navigation bars. */
    private void paintWindow() {
        getWindow().setBackgroundDrawable(Ui.ground());
        getWindow().setStatusBarColor(Ui.GROUND);
        getWindow().setNavigationBarColor(Ui.GROUND);
    }

    /** Dark icons on light themes; needs the content to be set first. */
    private void barIcons() {
        int icons = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(Ui.LIGHT ? icons : 0, icons);
    }

    private void build() {
        LinearLayout root = ui.column();
        root.setBackground(Ui.ground());

        LinearLayout header = ui.column();
        header.setPadding(dp(22), dp(16), dp(22), dp(8));
        title = ui.serif("", 30);
        title.setAccessibilityHeading(true);
        subtitle = ui.text("", 13.5f, Ui.SOFT, false);
        header.addView(title);
        header.addView(subtitle);
        root.addView(header);
        tools = ui.column();
        tools.setPadding(dp(16), 0, dp(16), 0);
        root.addView(tools);

        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true); // a short list can be pulled from anywhere under it
        content = ui.column();
        content.setPadding(dp(16), dp(4), dp(16), dp(24));
        scroll.addView(content);
        pull = new Pull(this, ui, scroll);
        root.addView(pull, new LinearLayout.LayoutParams(-1, 0, 1));

        transfers = ui.column();
        transfers.setPadding(dp(16), 0, dp(16), 0);
        transfers.setLayoutTransition(new LayoutTransition());
        root.addView(transfers);
        footer = ui.column();
        footer.setPadding(dp(16), 0, dp(16), 0);
        root.addView(footer);

        // navigation with a highlight that slides to the chosen tab
        FrameLayout nav = new FrameLayout(this);
        nav.setBackgroundColor(Ui.SURFACE);
        View edge = new View(this);
        edge.setBackgroundColor(Ui.HAIR);
        LinearLayout.LayoutParams around = new LinearLayout.LayoutParams(-1, dp(68));
        around.topMargin = dp(6);
        pill = new View(this);
        pill.setBackground(ui.shape(Ui.ACCENT, 16));
        nav.addView(pill, new FrameLayout.LayoutParams(dp(56), dp(30)));
        nav.addView(edge, new FrameLayout.LayoutParams(-1, Math.max(1, dp(1))));
        bar = new LinearLayout(this);
        for (int i = 0; i < TITLES.length; i++) {
            final int index = i;
            LinearLayout item = ui.column();
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(10), 0, 0);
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
        frame.setBackground(Ui.ground());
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
        float x = bar.getWidth() / (float) TITLES.length * (tab + .5f) - dp(28);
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
        tools.removeAllViews();
        scroll.scrollTo(0, 0);
        boolean paired = api != null;
        title.setText(paired ? TITLES[tab] : "DigiPi");
        subtitle(paired ? "" : "Your Pi, from anywhere");
        for (int i = 0; i < TITLES.length; i++) {
            icons[i].setColorFilter(i == tab ? Ui.ON_ACCENT : Ui.SOFT);
            labels[i].setTextColor(i == tab ? Ui.INK : Ui.SOFT);
            labels[i].setSelected(i == tab);
        }
        if (moved) icons[tab].animate().scaleX(1.18f).scaleY(1.18f).setDuration(130).setInterpolator(Ui.EASE)
                .withEndAction(() -> icons[tab].animate().scaleX(1f).scaleY(1f).setDuration(200).start()).start();
        ((View) bar.getParent()).setVisibility(paired ? View.VISIBLE : View.GONE);
        placePill(moved);
        pull.pulled = !paired ? null : tab == FILES ? files::refresh : tab == HOME ? () -> show(HOME) : null;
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
        subtitle.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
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

    /** A transfer or a change to the drives. */
    void background(Runnable job) {
        mover.execute(job);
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

    static final class Cancelled extends RuntimeException { }

    final class Transfer {
        private final LinearLayout box = ui.card();
        private final TextView label, detail;
        private final ProgressBar progress = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
        private final String what;
        private volatile boolean cancelled = false;
        private boolean cancellable = false;
        private TextView stopButton;
        private long drawn = 0, since = 0, from = 0;
        private double speed = 0;

        Transfer(String what) {
            this.what = what;
            if (Keep.moving == 0) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Keep.began(MainActivity.this);
            // Android itself stops asking after the second refusal
            if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 3);
            }
            label = ui.text(what, 14, Ui.INK, true);
            label.setMaxLines(3);
            detail = ui.text("", 12.5f, Ui.SOFT, false);
            box.setBackground(ui.framed(Ui.RAISE, 16));
            box.setPadding(dp(16), dp(12), dp(8), dp(12));
            LinearLayout line = new LinearLayout(MainActivity.this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout words = ui.column();
            words.addView(label);
            words.addView(detail);
            line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            box.addView(line);
            progress.setMax(1000);
            progress.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.LINE));
            LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, dp(12));
            under.rightMargin = dp(8);
            box.addView(progress, under);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(0, dp(4), 0, dp(4));
            transfers.addView(box, p);
            if (viewer != null) toast(what);
        }

        /** For a transfer of bytes: shows speed and time left, and can be stopped. */
        Transfer cancellable() {
            cancellable = true;
            TextView stop = ui.text("Cancel", 14, Ui.ACCENT, true);
            stop.setGravity(Gravity.CENTER);
            stop.setBackground(ui.pressable(0, 12));
            stopButton = stop;
            ui.tap(stop, this::stop);
            ((LinearLayout) label.getParent().getParent()).addView(stop, new LinearLayout.LayoutParams(dp(72), dp(48)));
            return this;
        }

        private void stop() {
            cancelled = true;
            detail.setText("Stopping…");
            if (stopButton != null) stopButton.setVisibility(View.GONE);
        }

        /** Safe to call from the worker thread. Throws Cancelled once the user has stopped it. */
        void at(long done, long total) {
            if (cancelled) throw new Cancelled();
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - drawn < 250 && done < total) return;
            drawn = now;
            if (since == 0 || done < from) {
                since = now;
                from = done;
            } else if (now - since >= 1000) {
                double latest = (done - from) * 1000.0 / (now - since);
                speed = speed == 0 ? latest : speed * .7 + latest * .3;
                since = now;
                from = done;
            }
            int part = total > 0 ? (int) Math.min(1000, done * 1000 / total) : 0;
            String words = part / 10 + "%";
            if (cancellable && total > 0) {
                words += " · " + FilesScreen.size(done) + " of " + FilesScreen.size(total);
                if (speed > 1000) words += " · " + FilesScreen.size((long) speed) + "/s · " + left((long) ((total - done) / speed));
            }
            final String shown = words;
            runOnUiThread(() -> {
                progress.setProgress(part); // animating each step makes the bar trail far behind
                if (!cancelled) {
                    detail.setText(shown);
                    Keep.progress(this, what, shown, part, cancellable ? this::stop : null);
                }
            });
        }

        private String left(long seconds) {
            return seconds < 60 ? seconds + " s left" : seconds < 3600 ? seconds / 60 + " min left"
                    : seconds / 3600 + " h " + seconds / 60 % 60 + " min left";
        }

        void finish(String message, Runnable open) {
            runOnUiThread(() -> {
                Keep.ended(this);
                if (!visible) Keep.done(getApplicationContext(), message);
                if (Keep.moving == 0) getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (isDestroyed()) return;
                label.setText(message);
                if (viewer != null) toast(message);
                label.setTextColor(open == null ? Ui.INK : Ui.ACCENT);
                progress.setVisibility(View.GONE);
                detail.setVisibility(View.GONE);
                View stop = ((LinearLayout) label.getParent().getParent()).getChildAt(1);
                if (stop != null) stop.setVisibility(View.GONE);
                if (open != null) ui.tap(box, open);
                box.postDelayed(() -> transfers.removeView(box), open == null ? 4500 : 7000);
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
        e.setHintTextColor((Ui.SOFT & 0x00FFFFFF) | 0xAA000000);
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
        if (request == PICK_CAST) intent.setType("video/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*"});
        startActivityForResult(intent, request);
    }

    /** Android asks the user each time before any app may see the screen. */
    void askToMirror() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 3);
        }
        android.media.projection.MediaProjectionManager capture = getSystemService(android.media.projection.MediaProjectionManager.class);
        // the whole screen, not one app: only that follows you from app to app
        startActivityForResult(android.os.Build.VERSION.SDK_INT >= 34 ? capture.createScreenCaptureIntent(
                android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) : capture.createScreenCaptureIntent(), CAPTURE);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        if (request == CAPTURE) Mirror.start(this, result, data);
        else if (request == PICK_CAST && data.getData() != null) files.castFromPhone(data.getData());
        else if (request == PICK_PRINT && data.getData() != null) print.choose(data.getData());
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

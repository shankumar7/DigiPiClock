package dev.digipiclock.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int INK = 0xFFF4F6F8, SOFT = 0xFFB6C0CC, SURFACE = 0xFF151B23, RAISE = 0xFF232C38,
            ACCENT = 0xFF8FD6FF, ON_ACCENT = 0xFF06131C, GROUND = 0xFF090C10;
    private static final int PICK_UPLOAD = 1, PICK_PRINT = 2;

    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private SharedPreferences prefs;
    private Api api;
    private LinearLayout content;
    private final Button[] tabs = new Button[4];
    private int tab = 0;
    private String folder = "";
    private Uri toPrint;
    private int copies = 1;
    private boolean gray = false;
    private int generation = 0; // answers for a screen that has been left are ignored

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("digipi", MODE_PRIVATE);
        connect();
        build();
        accept(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        accept(intent);
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void accept(Intent intent) {
        if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri shared = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (shared != null && "content".equals(shared.getScheme())) {
                toPrint = shared;
                show(2);
                return;
            }
        }
        show(tab);
    }

    private void connect() {
        api = null;
        String address = prefs.getString("address", null), token = prefs.getString("token", null);
        if (token == null) return;
        try {
            api = new Api(address, token);
        } catch (java.io.IOException e) {
            toast(e.getMessage());
        }
    }

    // ---- layout ----
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(14));
        return d;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(GROUND);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(8), dp(6), dp(8), dp(8));
        String[] names = {"Files", "Control", "Print", "Status"};
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            tabs[i] = button(names[i], () -> show(index));
            bar.addView(tabs[i], weighted());
        }
        root.addView(bar);
        setContentView(root);
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(52), 1);
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        return p;
    }

    private Button button(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(INK);
        b.setBackground(round(RAISE));
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void primary(Button b) {
        b.setBackground(round(ACCENT));
        b.setTextColor(ON_ACCENT);
    }

    private void row(Button... buttons) {
        LinearLayout line = new LinearLayout(this);
        for (Button b : buttons) line.addView(b, weighted());
        content.addView(line);
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        content.addView(t);
        return t;
    }

    private void heading(String value) {
        text(value, 20, INK);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void show(int index) {
        tab = index;
        generation++;
        content.removeAllViews();
        if (api == null) {
            pairing();
        } else if (index == 0) {
            files();
        } else if (index == 1) {
            control();
        } else if (index == 2) {
            printing();
        } else {
            status();
        }
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setVisibility(api == null ? View.INVISIBLE : View.VISIBLE);
            tabs[i].setBackground(round(i == tab ? ACCENT : SURFACE));
            tabs[i].setTextColor(i == tab ? ON_ACCENT : SOFT);
        }
    }

    // ---- background work ----
    private interface Job<T> {
        T run() throws Exception;
    }

    private interface Then<T> {
        void run(T result) throws Exception;
    }

    private <T> void work(Job<T> job, Then<T> then) {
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
                String why = e instanceof java.net.SocketTimeoutException || e instanceof java.net.ConnectException
                        ? "Cannot reach the Pi. Is Tailscale switched on?" : e.getMessage();
                runOnUiThread(() -> {
                    if (!isDestroyed()) toast(why);
                });
            }
        });
    }

    private void command(String path, String key, Object value) {
        work(() -> api.post(path, new JSONObject().put(key, value)), r -> { });
    }

    // ---- pairing ----
    private EditText field(String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setTextColor(INK);
        e.setHintTextColor(SOFT);
        content.addView(e);
        return e;
    }

    private void pairing() {
        heading("Connect to your Pi");
        text("1. Switch Tailscale on in this phone.\n2. On the Pi run:  python3 DigiPiClock/remote.py pair\n3. Type what it shows.", 15, SOFT);
        EditText address = field("Address, 100.x.y.z", prefs.getString("address", ""), InputType.TYPE_CLASS_TEXT);
        EditText code = field("8-digit code", "", InputType.TYPE_CLASS_NUMBER);
        Button go = button("Pair this phone", () -> {
            String where = address.getText().toString().trim(), typed = code.getText().toString().trim();
            work(() -> new Api(where, null).send("POST", "/pair", bytes(new JSONObject().put("code", typed)),
                    new JSONObject().put("code", typed).toString().length()), reply -> {
                prefs.edit().putString("address", where).putString("token", reply.getString("token")).apply();
                connect();
                show(0);
            });
        });
        primary(go);
        row(go);
    }

    private static InputStream bytes(JSONObject json) {
        return new java.io.ByteArrayInputStream(json.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // ---- files ----
    private static String size(long b) {
        if (b >= 1_000_000_000L) return String.format(Locale.US, "%.1f GB", b / 1e9);
        if (b >= 1_000_000L) return String.format(Locale.US, "%.1f MB", b / 1e6);
        return Math.max(1, b / 1000) + " KB";
    }

    private void files() {
        final String here = folder;
        heading(here.isEmpty() ? "Drives" : here);
        if (!here.isEmpty()) {
            row(button("Up", this::up), button("Upload", () -> pick(PICK_UPLOAD, "*/*")), button("New folder", this::newFolder));
        }
        TextView loading = text("Loading…", 15, SOFT);
        work(() -> api.get("/api/files?path=" + Api.encode(here)), reply -> {
            content.removeView(loading);
            JSONArray entries = reply.getJSONArray("entries");
            if (entries.length() == 0) text(here.isEmpty() ? "No drive is mounted." : "This folder is empty.", 15, SOFT);
            for (int i = 0; i < entries.length(); i++) {
                JSONObject e = entries.getJSONObject(i);
                String name = e.getString("name");
                boolean dir = e.getBoolean("dir");
                String path = here.isEmpty() ? name : here + "/" + name;
                Button b = button((dir ? "📁  " : "📄  ") + name + (dir ? "" : "   ·   " + size(e.getLong("size"))), () -> {
                    if (dir) {
                        folder = path;
                        show(0);
                    } else {
                        confirm("Download " + name + " to this phone?", () -> download(path, name));
                    }
                });
                b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                b.setPadding(dp(14), dp(10), dp(14), dp(10));
                b.setBackground(round(SURFACE));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
                p.setMargins(0, dp(3), 0, dp(3));
                content.addView(b, p);
            }
        });
    }

    private void up() {
        int cut = folder.lastIndexOf('/');
        folder = cut < 0 ? "" : folder.substring(0, cut);
        show(0);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (api != null && tab == 0 && !folder.isEmpty()) up();
        else super.onBackPressed();
    }

    private void newFolder() {
        EditText name = new EditText(this);
        new AlertDialog.Builder(this).setTitle("New folder").setView(name)
                .setPositiveButton("Create", (d, w) -> {
                    String typed = name.getText().toString().trim();
                    if (typed.isEmpty() || typed.contains("/")) return;
                    work(() -> api.post("/api/mkdir", new JSONObject().put("path", folder + "/" + typed)), r -> show(0));
                }).setNegativeButton("Cancel", null).show();
    }

    private void download(String path, String name) {
        toast("Downloading " + name);
        final Api from = api;
        worker.execute(() -> {
            Uri target = null;
            String message;
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DigiPi");
                values.put(MediaStore.Downloads.IS_PENDING, 1);
                target = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                try (OutputStream out = getContentResolver().openOutputStream(target)) {
                    from.download(path, out);
                }
                values.clear();
                values.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(target, values, null, null);
                message = "Saved to Downloads/DigiPi";
            } catch (Exception e) {
                if (target != null) getContentResolver().delete(target, null, null);
                message = "Download failed: " + e.getMessage();
            }
            String say = message;
            runOnUiThread(() -> {
                if (!isDestroyed()) toast(say);
            });
        });
    }

    private void pick(int request, String type) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type);
        if (request == PICK_PRINT) {
            intent.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/jpeg", "image/png", "text/plain"});
        }
        startActivityForResult(intent, request);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == PICK_PRINT) {
            toPrint = uri;
            show(2);
        } else if (request == PICK_UPLOAD) {
            String name = nameOf(uri), into = folder;
            toast("Uploading " + name);
            transfer("PUT", "/api/file?path=" + Api.encode(into + "/" + name), uri, "Uploaded " + name, () -> show(0));
        }
    }

    private String nameOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0).replace('/', '_');
        } catch (Exception ignored) {
            // fall through to a plain name
        }
        return "file";
    }

    private void transfer(String method, String path, Uri uri, String done, Runnable after) {
        final Api to = api;
        worker.execute(() -> {
            String message;
            try (AssetFileDescriptor file = getContentResolver().openAssetFileDescriptor(uri, "r");
                 InputStream in = file.createInputStream()) {
                long length = file.getLength();
                if (length < 0) throw new java.io.IOException("This app does not say how large the file is. Save it to the phone first.");
                to.send(method, path, in, length);
                message = done;
            } catch (Exception e) {
                message = e.getMessage();
            }
            String say = message;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                toast(say);
                if (say.equals(done) && after != null) after.run();
            });
        });
    }

    private void confirm(String question, Runnable yes) {
        new AlertDialog.Builder(this).setMessage(question)
                .setPositiveButton("Yes", (d, w) -> yes.run()).setNegativeButton("No", null).show();
    }

    // ---- control ----
    private void slider(String label, int value, java.util.function.IntConsumer set) {
        TextView t = text(label + "  " + value + "%", 15, SOFT);
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(value);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                t.setText(label + "  " + v + "%");
            }

            public void onStartTrackingTouch(SeekBar s) { }

            public void onStopTrackingTouch(SeekBar s) {
                set.accept(s.getProgress());
            }
        });
        content.addView(bar, new LinearLayout.LayoutParams(-1, dp(44)));
    }

    private Button key(String label, String path, String name, Object value) {
        return button(label, () -> command(path, name, value));
    }

    private void control() {
        heading("Fan");
        row(key("On", "/api/fan", "power", true), key("Off", "/api/fan", "power", false), key("Sleep", "/api/fan", "sleep", true));
        row(key("1", "/api/fan", "speed", 1), key("2", "/api/fan", "speed", 2), key("3", "/api/fan", "speed", 3),
                key("4", "/api/fan", "speed", 4), key("5", "/api/fan", "speed", 5), key("6", "/api/fan", "speed", 6));
        heading("TV");
        row(key("Power", "/api/tv", "key", "POWER"), key("Home", "/api/tv", "key", "HOME"), key("Back", "/api/tv", "key", "BACK"));
        row(key("Vol −", "/api/tv", "key", "VOLUME_DOWN"), key("Mute", "/api/tv", "key", "VOLUME_MUTE"), key("Vol +", "/api/tv", "key", "VOLUME_UP"));
        row(key("◀", "/api/tv", "key", "DPAD_LEFT"), key("▲", "/api/tv", "key", "DPAD_UP"), key("OK", "/api/tv", "key", "DPAD_CENTER"),
                key("▼", "/api/tv", "key", "DPAD_DOWN"), key("▶", "/api/tv", "key", "DPAD_RIGHT"));
        heading("Monitor");
        TextView waiting = text("Asking the monitor…", 15, SOFT);
        work(() -> api.get("/api/desk"), d -> {
            if (!d.optBoolean("configured") || !d.optBoolean("online")) {
                waiting.setText(d.optBoolean("configured") ? "The monitor's computer is off." : "Not set up.");
                return;
            }
            int at = content.indexOfChild(waiting);
            content.removeView(waiting);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            content.addView(box, at);
            LinearLayout outer = content;
            content = box; // the helpers add to "content"
            JSONArray inputs = d.getJSONArray("inputs");
            Button[] choices = new Button[inputs.length()];
            for (int i = 0; i < choices.length; i++) choices[i] = key(inputs.getString(i), "/api/desk", "input", inputs.getString(i));
            row(choices);
            if (!d.isNull("brightness")) slider("Brightness", d.getInt("brightness"), v -> command("/api/desk", "brightness", v));
            if (!d.isNull("volume")) slider("Volume", d.getInt("volume"), v -> command("/api/desk", "volume", v));
            content = outer;
        });
        heading("Pi");
        Button restart = button("Restart the Pi", () -> confirm("Restart the Pi? File shares stop for about a minute.",
                () -> command("/api/restart", "confirm", true)));
        row(restart);
    }

    // ---- print ----
    private void printing() {
        heading("Print");
        text(toPrint == null ? "Choose a PDF or a picture, or share one to DigiPi from another app." : "Ready: " + nameOf(toPrint), 16, SOFT);
        row(button(toPrint == null ? "Choose a file" : "Choose another", () -> pick(PICK_PRINT, "*/*")));
        TextView count = text("Copies: " + copies, 16, INK);
        row(button("−", () -> count.setText("Copies: " + (copies = Math.max(1, copies - 1)))),
                button("+", () -> count.setText("Copies: " + (copies = Math.min(10, copies + 1)))));
        CheckBox mono = new CheckBox(this);
        mono.setText("Black and white");
        mono.setTextColor(INK);
        mono.setChecked(gray);
        mono.setOnCheckedChangeListener((v, on) -> gray = on);
        content.addView(mono);
        if (toPrint != null) {
            Button go = button("Print", () -> confirm("Print " + copies + (copies == 1 ? " copy?" : " copies?"), () -> {
                String path = "/api/print?name=" + Api.encode(nameOf(toPrint)) + "&copies=" + copies + (gray ? "&gray=1" : "");
                toast("Sending to the printer");
                transfer("POST", path, toPrint, "Sent to the printer", null);
            }));
            primary(go);
            row(go);
        }
    }

    // ---- status ----
    private void status() {
        heading("Status");
        TextView loading = text("Loading…", 15, SOFT);
        work(() -> api.get("/api/status"), s -> {
            content.removeView(loading);
            JSONArray drives = s.getJSONArray("drives");
            for (int i = 0; i < drives.length(); i++) {
                JSONObject d = drives.getJSONObject(i);
                text(d.getString("name") + "\n" + (d.optBoolean("mounted")
                        ? size(d.getLong("free")) + " free of " + size(d.getLong("total")) : "Not mounted"), 16, INK);
            }
            JSONArray services = s.getJSONArray("services");
            for (int i = 0; i < services.length(); i++) {
                JSONObject v = services.getJSONObject(i);
                text(v.getString("name") + ": " + ("ok".equals(v.getString("level")) ? "running" : v.getString("state")), 16, INK);
            }
            text("Temperature: " + (s.isNull("temp") ? "unknown" : s.getDouble("temp") + " °C"), 16, INK);
            text("Power: " + (s.optInt("throttled") == 0 ? "OK" : "check the power supply"), 16, INK);
            long up = s.getLong("uptime");
            text("Up " + up / 86400 + " d " + up / 3600 % 24 + " h", 16, SOFT);
        });
        row(button("Refresh", () -> show(3)), button("Forget this Pi", () -> confirm("Sign this phone out?", () -> {
            prefs.edit().remove("token").apply();
            connect();
            show(0);
        })));
    }
}

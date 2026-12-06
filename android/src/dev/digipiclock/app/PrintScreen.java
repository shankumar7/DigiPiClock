package dev.digipiclock.app;

import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Printer state and queue, a preview of the document, and every option the printer offers. */
final class PrintScreen {
    private static final Pattern PAGES = Pattern.compile("[1-9]\\d{0,3}(-[1-9]\\d{0,3})?(,[1-9]\\d{0,3}(-[1-9]\\d{0,3})?){0,19}");

    private final MainActivity app;
    private Uri file;
    private int page = 0, pageCount = 0;
    private String pages = "";
    private int copies = 1;
    private ImageView sheetImage;
    private TextView sheetText;
    private LinearLayout printer, queue, options, choosers, finder;
    private TextView summary;
    private String last = ""; // the last printer answer drawn, to redraw only on change
    private boolean optionsKnown = false;

    PrintScreen(MainActivity app) {
        this.app = app;
    }

    /** A file picked or shared: show it, ready to print. */
    void choose(Uri uri) {
        file = uri;
        page = 0;
        pageCount = 0;
        pages = "";
        copies = 1;
        app.show(MainActivity.PRINT);
    }

    private String get(String name, String fallback) {
        return app.prefs.getString("print." + name, fallback);
    }

    private void set(String name, String value) {
        app.prefs.edit().putString("print." + name, value).apply();
        describe();
        tint();
    }

    void show() {
        Ui ui = app.ui;
        app.subtitle("To the printer at home");
        choosers = app.add(ui.column());
        finder = app.add(ui.column());
        printer = app.add(ui.card());
        printer.addView(ui.text("Looking for the printer…", 15, Ui.SOFT, false));
        queue = app.add(ui.column());
        document();
        options = app.add(ui.column());
        optionsKnown = false;
        last = "";
        printers();
        refresh();
        app.every(5000, this::refresh);

        if (file == null) return;
        LinearLayout foot = app.footer;
        summary = ui.text("", 13, Ui.SOFT, false);
        summary.setGravity(Gravity.CENTER);
        ui.gap(foot, summary, 4);
        ui.gap(foot, ui.button("Print", true, this::confirm), 8);
        describe();
    }

    // ---------------- printer and queue ----------------

    private void refresh() {
        app.work(() -> app.api.get("/api/printer" + (chosen().isEmpty() ? "" : "?queue=" + Api.encode(chosen()))), p -> {
            if (p.toString().equals(last)) return;
            last = p.toString();
            printerCard(p);
            jobs(p.getJSONArray("jobs"));
            if (!optionsKnown) {
                optionsKnown = true;
                options(p.getJSONObject("options"));
            }
        }, why -> {
            printer.removeAllViews();
            boolean old = why.startsWith("Not found");
            printer.addView(app.ui.text(old ? "Update the Pi" : "Printer status unknown", 18, Ui.WARN, true));
            app.ui.gap(printer, app.ui.text(old ? "The software on the Pi is older than this app, so only copies and black and white work." : why, 14, Ui.SOFT, false), 6);
            last = "";
            if (!optionsKnown) {
                optionsKnown = true;
                try {
                    options(new JSONObject());
                } catch (org.json.JSONException impossible) {
                    throw new AssertionError(impossible);
                }
            }
        });
    }

    private void printerCard(JSONObject p) throws org.json.JSONException {
        Ui ui = app.ui;
        String state = p.getString("state");
        int color = state.equals("ready") ? Ui.OK : state.equals("printing") ? Ui.ACCENT : Ui.WARN;
        printer.removeAllViews();
        printer.addView(ui.text((state.equals("ready") ? "Ready" : state.equals("printing") ? "Printing"
                : state.equals("offline") ? "Printer offline" : state.equals("stopped") ? "Paused" : "Not set up"), 18, color, true));
        ui.gap(printer, ui.text(p.optString("message"), 14, Ui.SOFT, false), 4);
        JSONArray ink = p.getJSONArray("ink");
        for (int i = 0; i < ink.length(); i++) {
            JSONObject m = ink.getJSONObject(i);
            ProgressBar level = ui.meter(m.getInt("level"), inkColor(m.getString("name")));
            level.setContentDescription(m.getString("name") + " ink " + m.getInt("level") + " percent");
            ui.gap(printer, ui.text(m.getString("name") + "  " + m.getInt("level") + "%", 12.5f, Ui.SOFT, false), i == 0 ? 14 : 4);
            ui.gap(printer, level, 4);
        }
    }

    private static int inkColor(String name) {
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.contains("cyan")) return 0xFF5FA8BC;
        if (n.contains("magenta")) return 0xFFB5658C;
        if (n.contains("yellow")) return 0xFFD9BC5C;
        return n.contains("black") ? (Ui.LIGHT ? 0xFF2B2B2B : 0xFFD8D3C7) : Ui.ACCENT;
    }

    private void jobs(JSONArray jobs) throws org.json.JSONException {
        Ui ui = app.ui;
        queue.removeAllViews();
        if (jobs.length() == 0) return;
        queue.addView(ui.label("Waiting to print"));
        LinearLayout waitingJobs = ui.group();
        queue.addView(waitingJobs);
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject j = jobs.getJSONObject(i);
            String id = j.getString("id"), name = j.getString("name");
            LinearLayout row = ui.listRow(R.drawable.ic_print, name,
                    j.optString("note").isEmpty() ? FilesScreen.size(j.optLong("size")) : j.getString("note"), null);
            TextView cancel = ui.button("Cancel", false, () -> ui.sheet("Remove " + name + " from the queue?", null, "Remove job", () ->
                    app.work(() -> app.api.post("/api/print/cancel", new JSONObject().put("job", id).put("queue", chosen())), r -> {
                        app.toast("Removed from the queue");
                        refresh();
                    }, app::toast)));
            cancel.setMinHeight(ui.dp(44));
            row.addView(cancel, new LinearLayout.LayoutParams(ui.dp(84), -2));
            ui.into(waitingJobs, row);
        }
    }

    // ---------------- more than one printer ----------------

    private String chosen() {
        return get("queue", "");
    }

    private void printers() {
        app.work(() -> app.api.get("/api/printers"), p -> {
            JSONArray all = p.getJSONArray("printers");
            Ui ui = app.ui;
            choosers.removeAllViews();
            boolean known = chosen().isEmpty();
            for (int i = 0; i < all.length(); i++) known |= all.getJSONObject(i).getString("queue").equals(chosen());
            if (!known) { // that printer was removed on the Pi
                app.prefs.edit().remove("print.queue").apply();
                last = "";
                optionsKnown = false;
                refresh();
            }
            if (all.length() > 1) {
                choosers.addView(ui.label("Printer"));
                LinearLayout group = ui.group();
                choosers.addView(group);
                for (int i = 0; i < all.length(); i++) {
                    String queueName = all.getJSONObject(i).getString("queue"), shown = all.getJSONObject(i).getString("name");
                    boolean first = i == 0, on = first ? chosen().isEmpty() || chosen().equals(queueName) : chosen().equals(queueName);
                    ui.into(group, ui.listRow(R.drawable.ic_print, shown, on ? "Printing here" : "", () -> {
                        app.prefs.edit().putString("print.queue", first ? "" : queueName).apply();
                        last = "";
                        optionsKnown = false;
                        options.removeAllViews();
                        printers();
                        refresh();
                    }));
                }
            }
            TextView find = ui.button("Find another printer", false, this::find);
            ui.gap(choosers, find, 10);
        }, why -> { });
    }

    private void find() {
        finder.removeAllViews();
        finder.addView(app.ui.text("Searching the network. This can take up to a minute.", 14, Ui.SOFT, false));
        app.work(() -> app.api.post("/api/printers/find", new JSONObject()), r -> poll(0), why -> {
            finder.removeAllViews();
            app.toast(why.startsWith("Not found") ? "Update the Pi first" : why);
        });
    }

    private void poll(int tries) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (app.tab != MainActivity.PRINT) return;
            app.work(() -> app.api.get("/api/printers/find"), r -> {
                if (r.getString("state").equals("searching") && tries < 40) poll(tries + 1);
                else found(r);
            }, why -> {
                finder.removeAllViews();
                app.toast(why);
            });
        }, 2000);
    }

    private void found(JSONObject r) throws org.json.JSONException {
        Ui ui = app.ui;
        finder.removeAllViews();
        JSONArray list = r.getJSONArray("found");
        if (list.length() == 0) {
            finder.addView(ui.text(r.isNull("error") ? "No printers found. It must be on, on the same Wi-Fi, and support AirPrint (IPP Everywhere)."
                    : r.getString("error"), 14, Ui.SOFT, false));
            return;
        }
        finder.addView(ui.label("Found on the network"));
        LinearLayout group = ui.group();
        finder.addView(group);
        for (int i = 0; i < list.length(); i++) {
            JSONObject f = list.getJSONObject(i);
            String id = f.getString("id"), model = f.getString("name");
            boolean added = f.getBoolean("added");
            ui.into(group, ui.listRow(R.drawable.ic_print, model, added ? "Already added" : "Tap to add", added ? null : () -> {
                EditText name = app.field("Name, for example Study", "", InputType.TYPE_CLASS_TEXT);
                ui.sheet("Add " + model + "?", name, "Add", () -> {
                    String typed = name.getText().toString().trim();
                    app.work(() -> app.api.post("/api/printers/add", new JSONObject().put("id", id).put("name", typed)), a -> {
                        app.toast("Printer added");
                        finder.removeAllViews();
                        printers();
                    }, app::toast);
                });
            }));
        }
    }

    // ---------------- the document ----------------

    private void document() {
        Ui ui = app.ui;
        LinearLayout box = app.add(ui.card());
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        if (file == null) {
            box.addView(ui.bubble(R.drawable.ic_file, Ui.ACCENT, Ui.DEEP));
            TextView head = ui.text("Choose something to print", 18, Ui.INK, true);
            head.setGravity(Gravity.CENTER);
            ui.gap(box, head, 12);
            TextView hint = ui.text("A PDF, picture or text file. You can also share one to DigiPi from another app.", 14, Ui.SOFT, false);
            hint.setGravity(Gravity.CENTER);
            ui.gap(box, hint, 6);
            ui.gap(box, ui.button("Choose a file", true, () -> app.pick(MainActivity.PICK_PRINT)), 18);
            return;
        }
        TextView name = ui.text(app.nameOf(file), 16, Ui.INK, true);
        name.setMaxLines(2);
        name.setGravity(Gravity.CENTER);
        box.addView(name);
        sheetImage = new ImageView(app);
        sheetImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        sheetImage.setContentDescription("Preview of the document");
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, ui.dp(280));
        p.topMargin = ui.dp(14);
        box.addView(sheetImage, p);
        sheetText = ui.text("Preparing the preview…", 12.5f, Ui.SOFT, false);
        sheetText.setGravity(Gravity.CENTER);
        sheetText.setMaxLines(14);
        ui.gap(box, sheetText, 8);
        LinearLayout turn = ui.row(ui.button("Previous page", false, () -> turn(-1)), ui.button("Next page", false, () -> turn(1)));
        turn.setVisibility(View.GONE);
        turn.setTag("turn");
        ui.gap(box, turn, 10);
        ui.gap(box, ui.button("Choose another", false, () -> app.pick(MainActivity.PICK_PRINT)), 10);
        preview(box);
        tint();
    }

    private void turn(int by) {
        int to = Math.max(0, Math.min(pageCount - 1, page + by));
        if (to == page) return;
        page = to;
        preview((LinearLayout) sheetImage.getParent());
    }

    private static final class Preview {
        Bitmap image;
        String words;
        int pages;
    }

    private void preview(LinearLayout box) {
        final Uri uri = file;
        final int at = page;
        final ImageView image = sheetImage;
        final TextView words = sheetText;
        app.work(() -> render(uri, at), shown -> {
            pageCount = shown.pages;
            image.setImageBitmap(shown.image);
            image.setVisibility(shown.image == null ? View.GONE : View.VISIBLE);
            image.setAlpha(0f);
            image.animate().alpha(1f).setDuration(220).setInterpolator(Ui.EASE).start();
            words.setText(shown.words);
            box.findViewWithTag("turn").setVisibility(shown.pages > 1 ? View.VISIBLE : View.GONE);
        }, why -> {
            image.setVisibility(View.GONE);
            words.setText("No preview for this file. It can still be printed.");
        });
    }

    private Preview render(Uri uri, int at) throws Exception {
        Preview out = new Preview();
        String type = String.valueOf(app.getContentResolver().getType(uri));
        String name = app.nameOf(uri).toLowerCase(java.util.Locale.ROOT);
        if (type.equals("application/pdf") || name.endsWith(".pdf")) {
            try (ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(uri, "r");
                 PdfRenderer pdf = new PdfRenderer(fd); PdfRenderer.Page one = pdf.openPage(at)) {
                float scale = 900f / Math.max(one.getWidth(), one.getHeight());
                out.image = Bitmap.createBitmap(Math.max(1, (int) (one.getWidth() * scale)), Math.max(1, (int) (one.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                out.image.eraseColor(Color.WHITE);
                one.render(out.image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                out.pages = pdf.getPageCount();
                out.words = "Page " + (at + 1) + " of " + out.pages;
            }
        } else if (type.startsWith("image/") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")) {
            out.image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.getContentResolver(), uri), (decoder, info, source) -> {
                int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, longest / 900));
            });
            out.words = "Picture";
        } else {
            try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                byte[] block = new byte[900];
                int n = in.read(block);
                out.words = n <= 0 ? "The file is empty." : new String(block, 0, n, StandardCharsets.UTF_8);
            }
        }
        return out;
    }

    /** The preview turns grey when black and white is chosen. */
    private void tint() {
        if (sheetImage == null) return;
        ColorMatrix grey = new ColorMatrix();
        grey.setSaturation(0);
        sheetImage.setColorFilter(get("gray", "0").equals("1") ? new ColorMatrixColorFilter(grey) : null);
    }

    // ---------------- options ----------------

    /** A titled row of choices; `values` are what the Pi is sent. */
    private void choice(LinearLayout into, String title, String key, String[] labels, String[] values, String fallback) {
        String now = get(key, fallback);
        int selected = 0;
        for (int i = 0; i < values.length; i++) if (values[i].equals(now)) selected = i;
        app.prefs.edit().putString("print." + key, values[selected]).apply(); // what is shown is what gets sent
        app.ui.gap(into, app.ui.text(title, 13, Ui.SOFT, true), into.getChildCount() == 0 ? 0 : 16);
        app.ui.gap(into, app.ui.segments(labels, selected, i -> set(key, values[i])), 8);
    }

    /** Offers only what the printer says it has. */
    private void offered(LinearLayout into, String title, String key, JSONObject has, String[][] all, String fallback) throws org.json.JSONException {
        JSONArray list = has.optJSONArray(key);
        if (list == null || list.length() < 2) {
            app.prefs.edit().remove("print." + key).apply(); // never send what is not on offer
            return;
        }
        java.util.List<String> labels = new java.util.ArrayList<>(), values = new java.util.ArrayList<>();
        for (String[] pair : all) {
            for (int i = 0; i < list.length(); i++) {
                if (list.getString(i).equals(pair[0])) {
                    values.add(pair[0]);
                    labels.add(pair[1]);
                }
            }
        }
        choice(into, title, key, labels.toArray(new String[0]), values.toArray(new String[0]), fallback);
    }

    private void options(JSONObject has) throws org.json.JSONException {
        Ui ui = app.ui;
        options.removeAllViews();
        options.addView(ui.label("Print settings"));
        LinearLayout main = ui.card();
        TextView count = ui.serif(String.valueOf(copies), 30);
        count.setGravity(Gravity.CENTER);
        count.setContentDescription("Copies");
        TextView less = ui.button("−", false, () -> {
            count.setText(String.valueOf(copies = Math.max(1, copies - 1)));
            describe();
        });
        less.setContentDescription("One copy fewer");
        TextView more = ui.button("+", false, () -> {
            count.setText(String.valueOf(copies = Math.min(20, copies + 1)));
            describe();
        });
        more.setContentDescription("One copy more");
        main.addView(ui.text("Copies", 13, Ui.SOFT, true));
        ui.gap(main, ui.row(less, count, more), 8);
        choice(main, "Colour", "gray", new String[]{"Colour", "Black and white"}, new String[]{"0", "1"}, "0");
        offered(main, "Two-sided", "sides", has, new String[][]{{"one", "Off"}, {"long", "Long edge"}, {"short", "Short edge"}}, "one");
        offered(main, "Paper size", "paper", has, new String[][]{{"A4", "A4"}, {"A5", "A5"}, {"Letter", "Letter"}, {"Legal", "Legal"}, {"4x6", "4×6"}, {"5x7", "5×7"}}, "A4");
        offered(main, "Paper type", "media", has, new String[][]{{"plain", "Plain"}, {"glossy", "Glossy photo"}, {"matte", "Matte"}}, "plain");
        offered(main, "Quality", "quality", has, new String[][]{{"draft", "Draft"}, {"normal", "Normal"}, {"high", "Best"}}, "normal");
        ui.gap(options, main, 4);

        if (has.length() == 0) return; // an older Pi understands nothing more
        options.addView(ui.label("Layout"));
        LinearLayout layout = ui.card();
        layout.addView(ui.text("Pages", 13, Ui.SOFT, true));
        EditText which = app.field("All, or for example 1-3,5", pages, InputType.TYPE_CLASS_PHONE);
        which.setContentDescription("Pages to print");
        which.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }

            public void onTextChanged(CharSequence s, int a, int b, int c) { }

            public void afterTextChanged(Editable s) {
                pages = s.toString().replace(" ", "");
                which.setTextColor(pages.isEmpty() || PAGES.matcher(pages).matches() ? Ui.INK : Ui.BAD);
                describe();
            }
        });
        ui.gap(layout, which, 8);
        choice(layout, "Pages per sheet", "per_sheet", new String[]{"1", "2", "4"}, new String[]{"1", "2", "4"}, "1");
        choice(layout, "Orientation", "orientation", new String[]{"Auto", "Portrait", "Landscape"}, new String[]{"", "portrait", "landscape"}, "");
        choice(layout, "Size", "scale", new String[]{"Fit to page", "Actual size"}, new String[]{"", "actual"}, "");
        Switch reverse = new Switch(app);
        reverse.setText("Last page first");
        reverse.setTextColor(Ui.INK);
        reverse.setTextSize(15);
        reverse.setMinHeight(ui.dp(48));
        reverse.setChecked(get("reverse", "0").equals("1"));
        reverse.setOnCheckedChangeListener((v, on) -> set("reverse", on ? "1" : "0"));
        ui.gap(layout, reverse, 12);
        ui.gap(options, layout, 4);
        describe();
        tint();
        Ui.arrive(options, 1);
    }

    private void describe() {
        if (summary == null) return;
        String sides = get("sides", "one");
        summary.setText(copies + (copies == 1 ? " copy" : " copies")
                + " · " + (get("gray", "0").equals("1") ? "black and white" : "colour")
                + " · " + get("paper", "A4")
                + (sides.equals("one") ? "" : " · two-sided")
                + (pages.isEmpty() ? "" : " · pages " + pages));
    }

    private String query(String name) {
        StringBuilder q = new StringBuilder("name=").append(Api.encode(name)).append("&copies=").append(copies);
        for (String key : new String[]{"gray", "sides", "paper", "media", "quality", "per_sheet", "orientation", "scale", "reverse"}) {
            String value = get(key, "");
            if (!value.isEmpty()) q.append('&').append(key).append('=').append(Api.encode(value));
        }
        if (!chosen().isEmpty()) q.append("&queue=").append(Api.encode(chosen()));
        if (!pages.isEmpty()) q.append("&pages=").append(Api.encode(pages));
        return q.toString();
    }

    private void confirm() {
        if (!pages.isEmpty() && !PAGES.matcher(pages).matches()) {
            app.toast("Write pages like 1-3,5");
            return;
        }
        final Uri uri = file;
        final String name = app.nameOf(uri), query = query(name);
        final Api to = app.api;
        app.ui.sheet("Print " + name + "?", app.ui.text(String.valueOf(summary.getText()), 14, Ui.SOFT, false), "Print", () -> {
            MainActivity.Transfer shown = app.new Transfer("Sending " + name);
            app.background(() -> {
                try (AssetFileDescriptor source = app.getContentResolver().openAssetFileDescriptor(uri, "r");
                     InputStream in = source.createInputStream()) {
                    long length = source.getLength();
                    if (length < 0) throw new java.io.IOException("This app does not say how large the file is. Save it to the phone first.");
                    to.send("POST", "/api/print?" + query, in, length, sent -> shown.at(sent, length));
                    shown.finish("Added to the print queue", null);
                    app.runOnUiThread(() -> {
                        if (app.tab == MainActivity.PRINT) refresh();
                    });
                } catch (Exception e) {
                    shown.finish(MainActivity.reason(e), null);
                }
            });
        });
    }
}

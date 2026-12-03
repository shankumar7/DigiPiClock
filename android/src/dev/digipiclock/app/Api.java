package dev.digipiclock.app;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/** Talks to remote.py on the Pi. Call from a background thread only. */
final class Api {
    /** Tailscale hands out addresses in 100.64.0.0/10; nothing else is ever contacted. */
    private static final Pattern TAILNET =
            Pattern.compile("100\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])(\\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){2}");

    private final String base;
    private final String token;

    Api(String address, String token) throws IOException {
        if (!isTailnet(address)) throw new IOException("Enter the Pi's Tailscale address (it starts with 100.)");
        this.base = "http://" + address + ":8787";
        this.token = token;
    }

    static boolean isTailnet(String address) {
        return address != null && TAILNET.matcher(address).matches();
    }

    static String encode(String text) {
        try {
            return URLEncoder.encode(text, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    private HttpURLConnection open(String method, String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(8000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(false);
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        for (int n; (n = in.read(block)) > 0; ) out.write(block, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONObject answer(HttpURLConnection c) throws IOException {
        try {
            int code = c.getResponseCode();
            String text = read(code < 400 ? c.getInputStream() : c.getErrorStream());
            JSONObject json = new JSONObject(text);
            if (code >= 400) throw new IOException(json.optString("error", "Error " + code));
            return json; // read to the end and not disconnected, so the next request reuses the connection
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from the Pi");
        }
    }

    JSONObject get(String path) throws IOException {
        return answer(open("GET", path));
    }

    /** Returns normally on success; throws with the Pi's message otherwise. */
    JSONObject post(String path, JSONObject body) throws IOException {
        HttpURLConnection c = open("POST", path);
        byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Connection", "close"); // a command must not be lost on a connection that went stale
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(data.length);
        try (OutputStream out = c.getOutputStream()) {
            out.write(data);
        }
        return check(answer(c));
    }

    JSONObject send(String method, String path, InputStream source, long length, LongConsumer progress) throws IOException {
        HttpURLConnection c = open(method, path);
        c.setRequestProperty("Connection", "close");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(length);
        try (OutputStream out = c.getOutputStream()) {
            copy(source, out, progress);
        }
        return check(answer(c));
    }

    /** Where a file can be streamed from, for the media player. The token goes in a header, never in the address. */
    String fileAddress(String path) {
        return base + "/api/file?path=" + encode(path);
    }

    java.util.Map<String, String> headers() {
        return java.util.Collections.singletonMap("Authorization", "Bearer " + token);
    }

    /** A smaller copy of an image on a drive ("small" or "large"), or null if the Pi cannot make one. */
    byte[] picture(String path, String size) throws IOException {
        HttpURLConnection c = open("GET", "/api/thumb?size=" + size + "&path=" + encode(path));
        if (c.getResponseCode() != 200) {
            read(c.getErrorStream());
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = c.getInputStream()) {
            copy(in, out, total -> {
                if (total > 4_000_000) throw new IllegalStateException("not a preview");
            });
        }
        if (out.size() != c.getContentLengthLong()) throw new IOException("The picture was cut off");
        return out.toByteArray();
    }

    /**
     * Copies a file from a drive. A dropped connection is picked up where it stopped, up to five tries in a row
     * without any progress. Failing to write on the phone is not retried.
     */
    void download(String path, OutputStream out, LongConsumer progress) throws IOException {
        byte[] block = new byte[1 << 17];
        long done = 0, total = -1;
        for (int failures = 0; ; ) {
            HttpURLConnection c = null;
            try {
                int code;
                InputStream in;
                try {
                    c = open("GET", "/api/file?path=" + encode(path));
                    c.setReadTimeout(20000);
                    if (done > 0) c.setRequestProperty("Range", "bytes=" + done + "-");
                    code = c.getResponseCode();
                    in = code < 400 ? c.getInputStream() : null;
                } catch (IOException unreachable) {
                    code = 0;
                    in = null;
                }
                if (code != 0) {
                    if (code != (done > 0 ? 206 : 200)) throw new IOException("Could not download (" + code + ")");
                    long length = c.getContentLengthLong();
                    if (total < 0) total = length;
                    else if (length != total - done) throw new IOException("The file changed while downloading");
                    try (InputStream body = in) {
                        while (done < total) {
                            int n;
                            try {
                                n = body.read(block);
                            } catch (IOException dropped) {
                                break;
                            }
                            if (n < 0) break;
                            out.write(block, 0, n);
                            done += n;
                            failures = 0;
                            if (progress != null) progress.accept(done);
                        }
                    }
                }
            } finally {
                if (c != null) c.disconnect();
            }
            if (total >= 0 && done >= total) return;
            if (++failures > 5) {
                throw new IOException(done == 0 && total < 0 ? "The Pi cannot be reached"
                        : "It kept stopping. If this file always fails, the drive may not be able to read it");
            }
            if (progress != null) progress.accept(done); // lets a cancelled transfer stop here
            try {
                Thread.sleep(Math.min(8000, 500L << failures));
            } catch (InterruptedException e) {
                throw new IOException("Stopped");
            }
        }
    }

    private static long copy(InputStream in, OutputStream out, LongConsumer progress) throws IOException {
        byte[] block = new byte[65536];
        long total = 0;
        for (int n; (n = in.read(block)) > 0; ) {
            out.write(block, 0, n);
            total += n;
            if (progress != null) progress.accept(total);
        }
        return total;
    }

    private static JSONObject check(JSONObject json) throws IOException {
        if (!json.isNull("error")) throw new IOException(json.optString("error"));
        return json;
    }
}

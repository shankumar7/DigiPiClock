package dev.digipiclock.app;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A read-ahead buffer between the media player and the Pi.
 *
 * <p>Android's player keeps only a little of a video ahead, so every dip in the Wi-Fi shows. The player reads from
 * this instead (on the phone only, behind a random address), while it fetches far ahead and, if the line drops,
 * carries on from where it stopped. The original file is streamed; nothing is kept on the phone.
 */
final class Stream implements Closeable {
    private static final int BLOCK = 64 * 1024;
    private static final int AHEAD = 128;      // blocks: 8 MB per connection, on top of what the player holds itself
    private static final int PLAYERS = 2;      // so 16 MB at most; the older one goes when a third arrives
    private static final int TRIES = 6;        // in a row without a single byte
    private static final byte[] END = new byte[0];

    private final String source;
    private final Map<String, String> headers;
    private final ServerSocket server;
    private final String path;
    private final List<Socket> open = new ArrayList<>();
    private volatile boolean closed;

    Stream(String source, Map<String, String> headers) throws IOException {
        this.source = source;
        this.headers = headers;
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        StringBuilder name = new StringBuilder("/");
        for (byte b : secret) name.append(String.format("%02x", b & 0xff));
        path = name.toString(); // other apps on the phone can reach 127.0.0.1, but cannot guess this
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        start(() -> {
            while (!closed) {
                try {
                    Socket player = server.accept();
                    start(() -> serve(player));
                } catch (IOException stopped) {
                    return;
                }
            }
        });
    }

    String address() {
        return "http://127.0.0.1:" + server.getLocalPort() + path;
    }

    @Override
    public void close() {
        closed = true;
        quietly(server);
        synchronized (open) {
            for (Socket s : open) quietly(s);
            open.clear();
        }
    }

    private void serve(Socket player) {
        try (Socket p = player) {
            BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.ISO_8859_1));
            String first = in.readLine(), range = null, line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.regionMatches(true, 0, "Range:", 0, 6)) range = line.substring(6).trim();
            }
            if (first == null || !first.startsWith("GET " + path + " ")) return;
            synchronized (open) { // only now: a stranger on the phone cannot push the player off
                if (open.size() >= PLAYERS) quietly(open.remove(0));
                open.add(p);
            }
            relay(range, p.getOutputStream());
        } catch (IOException gone) {
            // the player closed it (seeking, or leaving the video)
        } finally {
            synchronized (open) {
                open.remove(player);
            }
        }
    }

    private HttpURLConnection ask(String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(source).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setInstanceFollowRedirects(false); // the token goes to the Pi and nowhere else
        for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
        c.setRequestProperty("Accept-Encoding", "identity");
        if (range != null) c.setRequestProperty("Range", range);
        return c;
    }

    private void relay(String range, OutputStream out) throws IOException {
        HttpURLConnection c = ask(range);
        int code = c.getResponseCode();
        long length = c.getContentLengthLong();
        String where = c.getHeaderField("Content-Range"); // "bytes first-last/size"
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(" OK\r\nConnection: close\r\n");
        if (code != 200 && code != 206) {
            c.disconnect();
            out.write(head.append("Content-Length: 0\r\n\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
            return;
        }
        long start = code == 206 && where != null ? Long.parseLong(where.substring(6, where.indexOf('-'))) : 0;
        head.append("Accept-Ranges: bytes\r\nContent-Length: ").append(length).append("\r\n");
        if (c.getContentType() != null) head.append("Content-Type: ").append(c.getContentType()).append("\r\n");
        if (where != null) head.append("Content-Range: ").append(where).append("\r\n");
        out.write(head.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));

        BlockingQueue<byte[]> ahead = new ArrayBlockingQueue<>(AHEAD);
        final boolean[] stop = {false};
        start(() -> fill(c, start, start + length, ahead, stop));
        try {
            while (!closed) {
                byte[] block = ahead.poll(1, TimeUnit.SECONDS);
                if (block == null) continue;
                if (block == END) break;
                out.write(block);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (stop) {
                stop[0] = true;
            }
        }
    }

    /** Reads bytes [at, end) from the Pi into the queue, reconnecting where it left off. */
    private void fill(HttpURLConnection c, long at, long end, BlockingQueue<byte[]> ahead, boolean[] stop) {
        int failures = 0;
        try {
            while (at < end && failures < TRIES && !stopped(stop)) {
                try {
                    if (c == null) {
                        c = ask("bytes=" + at + "-" + (end - 1));
                        if (c.getResponseCode() != 206) break; // gone, or no longer allowed
                    }
                    InputStream in = c.getInputStream();
                    byte[] buffer = new byte[BLOCK];
                    int n;
                    while (at < end && (n = in.read(buffer, 0, (int) Math.min(BLOCK, end - at))) > 0) {
                        byte[] block = java.util.Arrays.copyOf(buffer, n);
                        while (!ahead.offer(block, 500, TimeUnit.MILLISECONDS)) {
                            if (stopped(stop)) return;
                        }
                        at += n;
                        failures = 0;
                        if (stopped(stop)) return;
                    }
                    if (at < end) throw new IOException("cut off");
                } catch (IOException dropped) {
                    failures++;
                    if (c != null) c.disconnect();
                    c = null;
                    Thread.sleep(500L * failures);
                }
            }
            while (!ahead.offer(END, 500, TimeUnit.MILLISECONDS)) {
                if (stopped(stop)) return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private boolean stopped(boolean[] stop) {
        synchronized (stop) {
            return stop[0] || closed;
        }
    }

    private static void start(Runnable r) {
        Thread t = new Thread(r, "stream");
        t.setDaemon(true);
        t.start();
    }

    private static void quietly(Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
            // closing something we are done with
        }
    }
}

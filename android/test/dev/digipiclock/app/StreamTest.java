package dev.digipiclock.app;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

/** Runs on any computer with a JDK: sh android/test.sh */
public class StreamTest {
    static final byte[] FILE = new byte[3 * 1024 * 1024 + 17];
    static volatile int asked;

    public static void main(String[] args) throws Exception {
        new Random(1).nextBytes(FILE);
        HttpServer pi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pi.createContext("/", x -> {
            asked++;
            if (!"Bearer t".equals(x.getRequestHeaders().getFirst("Authorization"))) {
                x.sendResponseHeaders(401, -1);
                return;
            }
            String range = x.getRequestHeaders().getFirst("Range");
            int first = 0, last = FILE.length - 1;
            if (range != null) {
                String[] ends = range.substring(6).split("-", -1);
                first = Integer.parseInt(ends[0]);
                if (!ends[1].isEmpty()) last = Integer.parseInt(ends[1]);
                x.getResponseHeaders().set("Content-Range", "bytes " + first + "-" + last + "/" + FILE.length);
            }
            x.sendResponseHeaders(range == null ? 200 : 206, last - first + 1);
            OutputStream out = x.getResponseBody();
            int send = asked <= 2 ? (last - first + 1) / 3 : last - first + 1; // the line drops twice
            out.write(FILE, first, send);
            out.flush();
            x.close();
        });
        pi.start();
        String url = "http://127.0.0.1:" + pi.getAddress().getPort() + "/v";
        try (Stream s = new Stream(url, Collections.singletonMap("Authorization", "Bearer t"))) {
            check(Arrays.equals(read(s.address(), null), FILE), "whole file, through two dropped connections");
            check(asked >= 3, "it reconnected");
            check(Arrays.equals(read(s.address(), "bytes=1000-"), Arrays.copyOfRange(FILE, 1000, FILE.length)), "seeking");
            check(Arrays.equals(read(s.address(), "bytes=5-9"), Arrays.copyOfRange(FILE, 5, 10)), "a part");
            int before = asked;
            try {
                read(s.address().substring(0, s.address().lastIndexOf('/')) + "/wrong", null);
                throw new AssertionError("a wrong address was served");
            } catch (IOException refused) {
                check(asked == before, "a wrong address never reaches the Pi");
            }
        }
        try (Stream s = new Stream(url, Collections.singletonMap("Authorization", "Bearer no"))) {
            HttpURLConnection c = (HttpURLConnection) new URL(s.address()).openConnection();
            check(c.getResponseCode() == 401, "a refusal is passed on");
        }
        pi.stop(0);
        System.out.println("stream test ok");
    }

    static byte[] read(String address, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setReadTimeout(20_000);
        if (range != null) c.setRequestProperty("Range", range);
        try (InputStream in = c.getInputStream()) {
            return in.readAllBytes();
        }
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}

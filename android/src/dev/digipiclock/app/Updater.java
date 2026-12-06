package dev.digipiclock.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.function.IntConsumer;

/**
 * Updates from this project's GitHub releases, over HTTPS only. A download resumes after a drop, and is
 * checked (checksum, app name, version, signing key) before Android is asked to install it.
 */
final class Updater {
    static final String LATEST = "https://api.github.com/repos/shankumar7/DigiPiClock/releases/latest";
    static final String INSTALL_STATUS = "dev.digipiclock.app.INSTALL_STATUS";
    static final String NONCE = "installNonce";

    static final class Release {
        final String version, notes, url, sha256;
        final long size;

        Release(String version, String notes, String url, long size, String sha256) {
            this.sha256 = sha256;
            this.version = version;
            this.notes = notes;
            this.url = url;
            this.size = size;
        }
    }

    static String installed(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** "1.10.0" is newer than "1.9.2". */
    static boolean newer(String candidate, String current) {
        String[] a = candidate.split("\\."), b = current.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? number(a[i]) : 0, y = i < b.length ? number(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static HttpURLConnection open(String address) throws IOException {
        if (!address.startsWith("https://api.github.com/") && !address.startsWith("https://github.com/"))
            throw new IOException("Unexpected update address");
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "DigiPi-app");
        return c;
    }

    /** The latest release with an APK, or null if there is none. */
    static Release latest() throws IOException {
        HttpURLConnection c = open(LATEST);
        try {
            if (c.getResponseCode() == 404) return null;
            if (c.getResponseCode() != 200) throw new IOException("GitHub answered " + c.getResponseCode());
            StringBuilder text = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] block = new byte[16384];
                for (int n; (n = in.read(block)) > 0; ) text.append(new String(block, 0, n, StandardCharsets.ISO_8859_1));
            }
            JSONObject json = new JSONObject(new String(text.toString().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
            JSONArray assets = json.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.getString("name").equals("DigiPi.apk"))
                    return new Release(json.getString("tag_name").replaceFirst("^v", ""), json.optString("body"),
                            a.getString("browser_download_url"), a.getLong("size"),
                            a.optString("digest").startsWith("sha256:") ? a.getString("digest").substring(7) : null);
            }
            return null;
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from GitHub");
        } finally {
            c.disconnect();
        }
    }

    static File download(Context context, Release release, IntConsumer percent) throws IOException {
        // named by version and size, so a part-download is only ever continued into the same release
        File target = new File(context.getCacheDir(), "update-" + release.version.replaceAll("[^0-9.]", "") + "-" + release.size + ".apk");
        File[] kept = context.getCacheDir().listFiles();
        if (kept != null) for (File old : kept)
            if (old.getName().startsWith("update-") && old.getName().endsWith(".apk") && !old.equals(target)) old.delete();
        for (int tries = 0; target.length() < release.size; tries++) {
            if (tries == 5) throw new IOException("The download keeps stopping. Tap again to carry on");
            long have = target.length();
            HttpURLConnection c = null;
            try {
                c = open(release.url);
                if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
                int code = c.getResponseCode();
                if (code != 200 && code != 206) throw new IOException("GitHub answered " + code);
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target, code == 206)) {
                    byte[] block = new byte[65536];
                    long total = code == 206 ? have : 0;
                    for (int n; (n = in.read(block)) > 0; ) {
                        out.write(block, 0, n);
                        total += n;
                        percent.accept((int) (total * 100 / Math.max(1, release.size)));
                    }
                }
            } catch (IOException dropped) {
                if (tries == 4) throw dropped;
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    throw new IOException("Stopped");
                }
            } finally {
                if (c != null) c.disconnect();
            }
        }
        String wrong = problem(context, release, target);
        if (wrong != null) {
            target.delete();
            throw new IOException(wrong);
        }
        return target;
    }

    /** Why this file must not be installed, or null. */
    private static String problem(Context context, Release release, File apk) throws IOException {
        if (apk.length() != release.size) return "The download is the wrong size";
        if (release.sha256 != null && !release.sha256.equalsIgnoreCase(sha256(apk))) return "The download is damaged or altered";
        android.content.pm.PackageManager pm = context.getPackageManager();
        int signing = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo found = pm.getPackageArchiveInfo(apk.getPath(), signing);
        if (found == null || !context.getPackageName().equals(found.packageName)) return "That file is not this app";
        try {
            PackageInfo mine = pm.getPackageInfo(context.getPackageName(), signing);
            if (found.getLongVersionCode() <= mine.getLongVersionCode()) return "That release is not newer than this app";
            // some Android versions do not read a file's signer; Android still refuses a different key when installing
            if (found.signingInfo != null && !java.util.Arrays.equals(found.signingInfo.getApkContentsSigners(),
                    mine.signingInfo.getApkContentsSigners())) return "That app is signed by someone else";
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "Could not check the update";
        }
        return null;
    }

    private static String sha256(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[65536];
            for (int n; (n = in.read(block)) > 0; ) digest.update(block, 0, n);
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b & 0xff));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    static void install(Context context, File apk) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("app", 0, apk.length())) {
                byte[] block = new byte[65536];
                for (int n; (n = in.read(block)) > 0; ) out.write(block, 0, n);
                session.fsync(out);
            }
            // the screen that receives this is open to other apps, so only an answer carrying this number is believed
            String nonce = java.util.UUID.randomUUID().toString();
            context.getSharedPreferences("digipi", Context.MODE_PRIVATE).edit().putString(NONCE, nonce).commit();
            Intent back = new Intent(context, MainActivity.class).setAction(INSTALL_STATUS).putExtra(NONCE, nonce);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getActivity(context, id, back, flags).getIntentSender());
        }
    }
}

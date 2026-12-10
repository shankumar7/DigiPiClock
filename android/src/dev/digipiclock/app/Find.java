package dev.digipiclock.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

/**
 * Find my phone. While the phone is on Wi-Fi this holds one request open to the Pi, which answers when
 * "Find phone" is tapped on the clock; the phone then sounds its alarm, also when it is on silent.
 */
public class Find extends Service {
    private static final String STOP = "stop";
    private static final int WAITING = 4, RINGING = 5;
    private static final long RING_FOR = 60_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hush = this::quiet;
    private volatile boolean alive;
    private Thread listener;
    private MediaPlayer sound;
    private PowerManager.WakeLock awake;
    private int volumeBefore;

    /** Starts or stops listening to match the setting. Safe to call again and again. */
    static void sync(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("digipi", Context.MODE_PRIVATE);
        Intent me = new Intent(context, Find.class);
        if (!prefs.getBoolean("find", false) || prefs.getString("token", null) == null) {
            context.stopService(me);
            return;
        }
        try {
            context.startForegroundService(me);
        } catch (IllegalStateException | SecurityException later) {
            Log.w("digipi", "find my phone could not start: " + later); // the next opening of the app starts it
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        NotificationManager notes = getSystemService(NotificationManager.class);
        notes.createNotificationChannel(new NotificationChannel("find-waiting", "Find my phone: waiting", NotificationManager.IMPORTANCE_MIN));
        startForeground(WAITING, new Notification.Builder(this, "find-waiting")
                .setSmallIcon(R.drawable.ic_search)
                .setContentTitle("The clock can ring this phone")
                .setContentText("Turn off in DigiPi's settings")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build());
        if (intent != null && STOP.equals(intent.getAction())) quiet();
        if (listener == null) {
            alive = true;
            listener = new Thread(this::listen, "find");
            listener.start();
        }
        return START_STICKY;
    }

    private void listen() {
        long since = -1;
        int failures = 0;
        while (alive) {
            try {
                if (!onWifi()) {
                    Thread.sleep(30_000);
                    continue;
                }
                SharedPreferences prefs = getSharedPreferences("digipi", Context.MODE_PRIVATE);
                Api api = new Api(prefs.getString("address", null), prefs.getString("token", null));
                org.json.JSONObject reply = api.waitFor(since < 0 ? "/api/ring" : "/api/ring?since=" + since);
                since = reply.getLong("count");
                failures = 0;
                if (alive && reply.getBoolean("ring")) {
                    main.post(this::ring);
                    api.get("/api/ring?heard=" + since); // so that the clock can truthfully say it is ringing
                }
            } catch (InterruptedException stopped) {
                return;
            } catch (Exception away) { // the Pi is off, out of reach or too old for this
                try {
                    Thread.sleep(Math.min(60_000, 5_000L * ++failures));
                } catch (InterruptedException stopped) {
                    return;
                }
            }
        }
    }

    /** Looks past Tailscale at the real networks underneath: a VPN does not always say what it runs over. */
    @SuppressWarnings("deprecation")
    private boolean onWifi() {
        ConnectivityManager network = getSystemService(ConnectivityManager.class);
        for (android.net.Network each : network.getAllNetworks()) {
            NetworkCapabilities is = network.getNetworkCapabilities(each);
            if (is != null && is.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !is.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private void ring() {
        if (!alive || sound != null) return;
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "digipi:find");
        awake.acquire(RING_FOR + 5_000);
        AudioAttributes alarm = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build();
        AudioManager audio = getSystemService(AudioManager.class);
        volumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM);
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        sound = new MediaPlayer();
        try {
            Uri tone = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM);
            if (tone == null) tone = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE);
            sound.setAudioAttributes(alarm);
            sound.setDataSource(this, tone);
            sound.setLooping(true);
            sound.prepare();
            sound.start();
        } catch (Exception silent) {
            Log.w("digipi", "no alarm sound: " + silent); // it still vibrates and shows
        }
        getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(new long[]{0, 800, 400}, 0), alarm);
        NotificationManager notes = getSystemService(NotificationManager.class);
        NotificationChannel loud = new NotificationChannel("find-ringing", "Find my phone: ringing", NotificationManager.IMPORTANCE_HIGH);
        loud.setSound(null, null); // the alarm above is the sound
        notes.createNotificationChannel(loud);
        PendingIntent stop = PendingIntent.getForegroundService(this, 1, new Intent(this, Find.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        notes.notify(RINGING, new Notification.Builder(this, "find-ringing")
                .setSmallIcon(R.drawable.ic_search)
                .setContentTitle("Here I am")
                .setContentText("Tap to stop ringing")
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(stop)
                .setDeleteIntent(stop)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build());
        main.postDelayed(hush, RING_FOR);
    }

    /** Stops ringing and puts the alarm volume back where it was. */
    private void quiet() {
        main.removeCallbacks(hush);
        if (sound == null) return;
        sound.release();
        sound = null;
        getSystemService(Vibrator.class).cancel();
        getSystemService(AudioManager.class).setStreamVolume(AudioManager.STREAM_ALARM, volumeBefore, 0);
        getSystemService(NotificationManager.class).cancel(RINGING);
        if (awake.isHeld()) awake.release();
    }

    @Override
    public void onDestroy() {
        alive = false;
        if (listener != null) listener.interrupt();
        quiet();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

package dev.digipiclock.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * Keeps the app running while files are on their way, with the screen off or another app open.
 * It does no work itself, but its notification says how far along they are.
 * Everything here is only touched on the main thread.
 */
public class Keep extends Service {
    static int moving = 0;
    private static Keep running;
    private PowerManager.WakeLock awake;
    private Notification.Builder note;
    private static Object followed; // the one transfer the notification shows, so two do not take turns
    private static long posted = 0;
    private static Runnable stopFollowed; // null when what is shown cannot be stopped

    static void began(Context context) {
        if (moving++ > 0) return;
        try {
            context.startForegroundService(new Intent(context, Keep.class));
        } catch (RuntimeException notAllowedNow) {
            // started from the background: the transfer still runs while the app is open
        }
    }

    static void ended(Object transfer) {
        if (followed == transfer) {
            followed = null;
            stopFollowed = null;
        }
        if (--moving == 0) {
            if (running != null) running.stopSelf();
        } else if (followed == null && running != null) {
            running.say("Moving files", "DigiPi is transferring with your Pi", 0, 0);
        }
    }

    /** Android ignores an app that updates more than a few times a second, so once a second. */
    static void progress(Object transfer, String what, String words, int permille, Runnable stop) {
        if (running == null || moving == 0) return;
        if (followed == null) followed = transfer;
        long now = SystemClock.elapsedRealtime();
        if (followed != transfer || now - posted < 1000 && permille < 1000) return;
        posted = now;
        stopFollowed = stop;
        running.say(what, words, 1000, permille);
    }

    static void cancel() {
        if (stopFollowed != null) stopFollowed.run();
    }

    private static int finished = 1;

    /** What happened, for someone who was not looking when it did. */
    static void done(Context context, String message) {
        NotificationManager to = context.getSystemService(NotificationManager.class);
        to.createNotificationChannel(new NotificationChannel("transfers", "File transfers", NotificationManager.IMPORTANCE_LOW));
        to.notify(++finished, new Notification.Builder(context, "transfers")
                .setSmallIcon(R.drawable.ic_files)
                .setContentTitle("DigiPi")
                .setContentText(message)
                .setStyle(new Notification.BigTextStyle().bigText(message))
                .setContentIntent(open(context))
                .setAutoCancel(true)
                .build());
    }

    private static PendingIntent open(Context context) {
        return PendingIntent.getActivity(context, 0, context.getPackageManager().getLaunchIntentForPackage(context.getPackageName()),
                PendingIntent.FLAG_IMMUTABLE);
    }

    private void say(String title, String words, int max, int done) {
        note.setContentTitle(title).setContentText(words).setProgress(max, done, false);
        if (stopFollowed == null) {
            note.setActions();
        } else {
            note.setActions(new Notification.Action.Builder(null, "Cancel", PendingIntent.getBroadcast(this, 0,
                    new Intent(this, Stop.class), PendingIntent.FLAG_IMMUTABLE)).build());
        }
        getSystemService(NotificationManager.class).notify(1, note.build());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        running = this;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("transfers", "File transfers", NotificationManager.IMPORTANCE_LOW));
        note = new Notification.Builder(this, "transfers")
                .setSmallIcon(R.drawable.ic_files)
                .setContentTitle("Moving files")
                .setContentText("DigiPi is transferring with your Pi")
                .setContentIntent(open(this))
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 31) note.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        followed = null;
        stopFollowed = null;
        startForeground(1, note.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        if (awake == null) {
            awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "digipi:transfer");
            awake.acquire(2 * 60 * 60 * 1000L);
        }
        if (moving == 0) stopSelf(); // finished before this ran
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int type) {
        stopSelf(); // Android allows only so many hours a day
    }

    @Override
    public void onDestroy() {
        running = null;
        if (awake != null && awake.isHeld()) awake.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

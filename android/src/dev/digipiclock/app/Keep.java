package dev.digipiclock.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps the app running while files are on their way, with the screen off or another app open.
 * It does no work itself. The count is only touched on the main thread.
 */
public class Keep extends Service {
    static int moving = 0;
    private static Keep running;
    private PowerManager.WakeLock awake;

    static void began(Context context) {
        if (moving++ > 0) return;
        try {
            context.startForegroundService(new Intent(context, Keep.class));
        } catch (RuntimeException notAllowedNow) {
            // started from the background: the transfer still runs while the app is open
        }
    }

    static void ended() {
        if (--moving == 0 && running != null) running.stopSelf();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        running = this;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("transfers", "File transfers", NotificationManager.IMPORTANCE_LOW));
        Notification shown = new Notification.Builder(this, "transfers")
                .setSmallIcon(R.drawable.ic_files)
                .setContentTitle("Moving files")
                .setContentText("DigiPi is transferring with your Pi")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
        startForeground(1, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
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

package dev.digipiclock.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * The daily LeetCode reminder: every two hours from 9:00 to 22:00 it asks the Pi whether a solution was
 * pushed to GitHub today, and stays on screen until one was. Not exported: only the alarm and the boot reach it.
 */
public class Nag extends BroadcastReceiver {
    private static final int ID = 3;
    static final String PAGE = "https://leetcode.com/problemset/";

    /** The next of 9, 11, 13 ... 21 o'clock, today or tomorrow at 9. */
    static long next() {
        Calendar c = Calendar.getInstance();
        int hour = c.get(Calendar.HOUR_OF_DAY);
        int at = hour < 9 ? 9 : hour >= 21 ? 33 : hour % 2 == 1 ? hour + 2 : hour + 1;
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.add(Calendar.HOUR_OF_DAY, at);
        return c.getTimeInMillis();
    }

    private static PendingIntent alarm(Context context) {
        return PendingIntent.getBroadcast(context, 0, new Intent(context, Nag.class).setAction("leetcode"), PendingIntent.FLAG_IMMUTABLE);
    }

    /** Safe to call again and again: the same alarm is replaced. */
    static void schedule(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (context.getSharedPreferences("digipi", Context.MODE_PRIVATE).getBoolean("leetcode", true)) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next(), alarm(context));
        } else {
            alarms.cancel(alarm(context));
            context.getSystemService(NotificationManager.class).cancel(ID);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        schedule(context); // the next one, whatever happens below
        if (!"leetcode".equals(intent.getAction())) { // the phone started, or the app was updated
            Find.sync(context);
            return;
        }
        final PendingResult later = goAsync();
        new Thread(() -> {
            try {
                check(context);
            } finally {
                later.finish();
            }
        }).start();
    }

    /** Asks the Pi; reminds unless it says today's solution is in. If the Pi cannot be reached, it reminds anyway. */
    static void check(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("digipi", Context.MODE_PRIVATE);
        NotificationManager notes = context.getSystemService(NotificationManager.class);
        try {
            JSONObject s = new Api(prefs.getString("address", null), prefs.getString("token", null)).get("/api/leetcode");
            if (!s.optBoolean("configured")) return; // not set up on the Pi: no reminder to make
            if (s.optBoolean("done")) {
                notes.cancel(ID);
                return;
            }
        } catch (Exception e) {
            // the Pi is out of reach: still remind
        }
        notes.createNotificationChannel(new NotificationChannel("leetcode", "LeetCode reminder", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(Intent.ACTION_VIEW, Uri.parse(PAGE)), PendingIntent.FLAG_IMMUTABLE);
        notes.notify(ID, new Notification.Builder(context, "leetcode")
                .setSmallIcon(R.drawable.ic_check)
                .setContentTitle("Do your LeetCode today")
                .setContentText("No solution has been pushed to GitHub yet. This stays until one is.")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(false)
                .build());
    }
}

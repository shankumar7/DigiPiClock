package dev.digipiclock.app;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;

/**
 * Sends this phone's screen to the Pi while it is on, whichever app is in front. Android asks for consent
 * each time and shows its own indicator; this adds a notification that stops it.
 */
public class Mirror extends Service {
    private static final String STOP = "stop";
    static boolean running = false; // main thread only
    static Runnable changed; // the screen that shows the button
    private volatile boolean alive;
    private volatile Socket open;

    static void start(Context context, int result, Intent consent) {
        context.startForegroundService(new Intent(context, Mirror.class).putExtra("result", result).putExtra("consent", consent));
    }

    static void stop(Context context) {
        context.startService(new Intent(context, Mirror.class).setAction(STOP));
    }

    @Override
    @SuppressWarnings("deprecation")
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) {
            end();
            if (!running) stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("mirror", "Screen mirroring", NotificationManager.IMPORTANCE_LOW));
        PendingIntent end = PendingIntent.getService(this, 0, new Intent(this, Mirror.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        // the foreground service has to be running before Android hands out the projection
        startForeground(2, new Notification.Builder(this, "mirror")
                .setSmallIcon(R.drawable.ic_tv)
                .setContentTitle("Your screen is on the Pi")
                .setContentText("Everything you see is being shown there")
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", end).build())
                .build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        MediaProjection projection = getSystemService(MediaProjectionManager.class)
                .getMediaProjection(intent.getIntExtra("result", Activity.RESULT_CANCELED), intent.getParcelableExtra("consent"));
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                end(); // taken back by the user or by Android, for example when the phone locks
            }
        }, new Handler(Looper.getMainLooper()));
        running = true;
        alive = true;
        tell();
        new Thread(() -> send(projection), "mirror").start();
        return START_NOT_STICKY;
    }

    private void end() {
        alive = false;
        final Socket stuck = open;
        // a write into a dead network can wait for minutes; closing the connection frees it
        if (stuck != null) new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                stuck.close();
            } catch (IOException ignored) {
                // already closed
            }
        }, 2000);
    }

    /** The screen's size, made small enough for the Pi: its display is only 800 by 480. */
    @SuppressWarnings("deprecation")
    private Point size() {
        Point real = new Point();
        getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(real);
        float scale = Math.min(1f, 960f / Math.max(real.x, real.y));
        return new Point(Math.round(real.x * scale / 16) * 16, Math.round(real.y * scale / 16) * 16);
    }

    private static MediaCodec encoder(Point size) throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.x, size.y);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000); // a still screen must keep sending
        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        return codec;
    }

    private void send(MediaProjection projection) {
        SharedPreferences prefs = getSharedPreferences("digipi", MODE_PRIVATE);
        String problem = null;
        MediaCodec codec = null;
        VirtualDisplay display = null;
        Surface surface = null;
        try (Socket line = new Api(prefs.getString("address", null), prefs.getString("token", null)).mirror()) {
            open = line;
            OutputStream out = line.getOutputStream();
            Point size = size();
            codec = encoder(size);
            surface = codec.createInputSurface();
            codec.start();
            int density = getResources().getDisplayMetrics().densityDpi;
            display = projection.createVirtualDisplay("digipi", size.x, size.y, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] block = new byte[65536];
            while (alive) {
                Point turned = size();
                if (!turned.equals(size)) { // rotated: a new encoder, the same capture
                    size = turned;
                    MediaCodec next = encoder(size);
                    Surface onto = next.createInputSurface();
                    next.start();
                    display.resize(size.x, size.y, density);
                    display.setSurface(onto);
                    codec.stop();
                    codec.release();
                    surface.release();
                    codec = next;
                    surface = onto;
                }
                int index = codec.dequeueOutputBuffer(info, 100_000);
                if (index < 0) continue;
                ByteBuffer data = codec.getOutputBuffer(index);
                data.position(info.offset).limit(info.offset + info.size);
                while (data.hasRemaining()) {
                    int n = Math.min(block.length, data.remaining());
                    data.get(block, 0, n);
                    out.write(block, 0, n);
                }
                codec.releaseOutputBuffer(index, false);
            }
        } catch (Api.Refused no) {
            problem = no.getMessage().startsWith("Not found") ? "Update the Pi in Settings, then try again." : no.getMessage();
        } catch (IOException e) {
            Log.w("DigiPi", "mirroring ended", e);
            if (alive) problem = "Mirroring ended: it was stopped on the Pi, or the connection dropped.";
        } catch (RuntimeException e) {
            Log.w("DigiPi", "screen capture failed", e);
            problem = "This phone could not capture its screen.";
        } finally {
            open = null;
            if (display != null) display.release();
            if (codec != null) codec.release();
            if (surface != null) surface.release();
            projection.stop();
            final String why = problem;
            new Handler(Looper.getMainLooper()).post(() -> {
                running = false;
                if (why != null) Toast.makeText(getApplicationContext(), why, Toast.LENGTH_LONG).show();
                tell();
                stopSelf();
            });
        }
    }

    private static void tell() {
        if (changed != null) changed.run();
    }

    @Override
    public void onDestroy() {
        end();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

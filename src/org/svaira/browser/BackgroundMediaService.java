package org.svaira.browser;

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

/**
 * Foreground Media Service that keeps audio/WebView playback alive when backgrounded or screen-locked.
 */
public final class BackgroundMediaService extends Service {

    static final String ACTION_START = "org.svaira.browser.BG_MEDIA_START";
    static final String ACTION_UPDATE = "org.svaira.browser.BG_MEDIA_UPDATE";
    static final String ACTION_STOP = "org.svaira.browser.BG_MEDIA_STOP";
    static final String ACTION_TOGGLE_PLAY = "org.svaira.browser.BG_MEDIA_TOGGLE";
    static final String BROADCAST_TOGGLE = "org.svaira.browser.BROADCAST_MEDIA_TOGGLE";
    static final String BROADCAST_STOP = "org.svaira.browser.BROADCAST_MEDIA_STOP";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_PLAYING = "playing";

    private static final String CHANNEL_ID = "svaira_bg_media";
    private static final int NOTIF_ID = 4102;

    private PowerManager.WakeLock wakeLock;
    private String currentTitle = "Background Media Playback";
    private boolean isPlaying = true;

    static void startOrUpdate(Context ctx, String title, boolean playing) {
        if (ctx == null) return;
        try {
            Intent intent = new Intent(ctx, BackgroundMediaService.class);
            intent.setAction(ACTION_UPDATE);
            intent.putExtra(EXTRA_TITLE, title == null ? "Svaira Media" : title);
            intent.putExtra(EXTRA_PLAYING, playing);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable t) {
            AppLogger.log("BGPlay", "Failed starting foreground service: " + t.getMessage());
        }
    }

    static void stopService(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.stopService(new Intent(ctx, BackgroundMediaService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Svaira:BgMedia");
                wakeLock.setReferenceCounted(false);
            }
        } catch (Throwable ignored) {}
        AppLogger.log("BGPlay", "BackgroundMediaService created");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            sendBroadcast(new Intent(BROADCAST_STOP).setPackage(getPackageName()));
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE_PLAY.equals(action)) {
            isPlaying = !isPlaying;
            sendBroadcast(new Intent(BROADCAST_TOGGLE).setPackage(getPackageName()));
            showForegroundNotification();
            return START_STICKY;
        }
        if (intent != null && intent.hasExtra(EXTRA_TITLE)) {
            String t = intent.getStringExtra(EXTRA_TITLE);
            if (t != null && !t.trim().isEmpty()) currentTitle = t.trim();
        }
        if (intent != null && intent.hasExtra(EXTRA_PLAYING)) {
            isPlaying = intent.getBooleanExtra(EXTRA_PLAYING, true);
        }
        if (wakeLock != null && isPlaying && !wakeLock.isHeld()) {
            try {
                wakeLock.acquire(4L * 60L * 60L * 1000L);
            } catch (Throwable ignored) {}
        } else if (wakeLock != null && !isPlaying && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Throwable ignored) {}
        }
        showForegroundNotification();
        return START_STICKY;
    }

    private void showForegroundNotification() {
        Notification notif = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private Notification buildNotification() {
        int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPending = PendingIntent.getActivity(this, 10, openIntent, pFlags);

        Intent toggleIntent = new Intent(this, BackgroundMediaService.class).setAction(ACTION_TOGGLE_PLAY);
        PendingIntent togglePending = PendingIntent.getService(this, 11, toggleIntent, pFlags);

        Intent stopIntent = new Intent(this, BackgroundMediaService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 12, stopIntent, pFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        builder.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(currentTitle)
                .setContentText(isPlaying ? "Playing in background" : "Background playback paused")
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(0, isPlaying ? "Pause" : "Resume", togglePending)
                .addAction(0, "Stop BG", stopPending);

        return builder.build();
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Background Media Playback",
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("Keeps WebView audio and video playing when Svaira is in the background.");
        nm.createNotificationChannel(ch);
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    @Override
    public void onDestroy() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Throwable ignored) {}
        }
        AppLogger.log("BGPlay", "BackgroundMediaService destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

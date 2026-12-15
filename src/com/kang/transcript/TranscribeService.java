package com.kang.transcript;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/** Foreground service kept alive while transcribing so screen-off /
 *  backgrounding does not get the process killed mid-job (vc6 had no
 *  service: a long job could simply vanish with no history record).
 *  MainActivity feeds stage/elapsed through the static fields; the
 *  notification shows them and tapping it returns to the app. */
public class TranscribeService extends Service {
    public static volatile String stageText = "";
    public static volatile long startElapsedMs = 0; // SystemClock.elapsedRealtime

    private static final int NOTIF_ID = 42;
    private static final String CHANNEL = "transcribing";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wakeLock;

    private final Runnable ticker = new Runnable() {
        public void run() {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
            handler.postDelayed(this, 2000);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "轉逐字稿", NotificationManager.IMPORTANCE_LOW));
        }
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transcript:job");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(4L * 60 * 60 * 1000); // safety cap 4 h
            }
        } catch (Throwable ignored) {}
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 2000);
        return START_STICKY;
    }

    private Notification buildNotification() {
        long el = startElapsedMs > 0
                ? Math.max(0, SystemClock.elapsedRealtime() - startElapsedMs) : 0;
        String stage = stageText == null || stageText.isEmpty() ? "處理中" : stageText;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setContentTitle("聽說成文轉逐字稿中")
                .setContentText(stage + "｜已花費 " + Durations.formatMs(el))
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(ticker);
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); }
        catch (Throwable ignored) {}
        super.onDestroy();
    }
}

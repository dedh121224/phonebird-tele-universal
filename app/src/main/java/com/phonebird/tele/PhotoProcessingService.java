package com.phonebird.tele;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

public final class PhotoProcessingService extends Service {
    private static final String TAG = "PhotoProcessingService";
    private static final String CHANNEL_ID = "photo_processing_bg";
    private static final int NOTIFICATION_ID = 2312;
    static final String EXTRA_PENDING_COUNT = "pending_count";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean channelCreated = false;
    private boolean stopped = false;

    public static void startForPendingJobs(Context context, int pendingCount) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        Intent intent = new Intent(appCtx, PhotoProcessingService.class);
        intent.putExtra(EXTRA_PENDING_COUNT, Math.max(1, pendingCount));
        try {
            appCtx.startForegroundService(intent);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to start foreground processing service", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        stopped = false;
        ensureNotificationChannel();
        int initialCount = (intent != null)
                ? Math.max(1, intent.getIntExtra(EXTRA_PENDING_COUNT, 1))
                : Math.max(1, PhotoSaver.getInstance(this).getPendingRawJobCount());
        Notification notif = buildNotification(initialCount);
        startForegroundCompat(notif);

        PhotoSaver saver = PhotoSaver.getInstance(this);
        saver.setServiceQueueListener(this::onQueueCountChanged);

        int liveCount = saver.getPendingRawJobCount();
        if (liveCount <= 0) {
            stopServiceCleanly(startId);
        } else if (liveCount != initialCount) {
            updateNotification(liveCount);
        }
        return START_NOT_STICKY;
    }

    private void onQueueCountChanged(int count) {
        mainHandler.post(() -> {
            if (stopped) return;
            int live = PhotoSaver.getInstance(this).getPendingRawJobCount();
            if (live <= 0) {
                stopServiceCleanly(-1);
            } else {
                updateNotification(live);
            }
        });
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void ensureNotificationChannel() {
        if (channelCreated) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "背景照片合成",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("在背景完成多幀 RAW / YUV 合成與寫入相簿");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            channelCreated = true;
        }
    }

    private Notification buildNotification(int pendingCount) {
        Intent launch = new Intent(this, MainActivity.class);
        launch.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                this,
                0,
                launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("PhoneBird Tele")
                .setContentText("正在背景合成照片（剩餘 " + Math.max(1, pendingCount) + " 張）")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setProgress(0, 0, true)
                .setContentIntent(pi)
                .build();
    }

    private void updateNotification(int pendingCount) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(pendingCount));
        } catch (RuntimeException ignored) {
        }
    }

    private void stopServiceCleanly(int startId) {
        if (stopped) return;
        stopped = true;
        mainHandler.removeCallbacksAndMessages(null);
        PhotoSaver.getInstance(this).setServiceQueueListener(null);
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (RuntimeException ignored) {
        }
        if (startId > 0) {
            stopSelf(startId);
        } else {
            stopSelf();
        }
    }

    @Override
    public void onTimeout(int startId) {
        Log.w(TAG, "shortService onTimeout(startId=" + startId + "), stopping service");
        stopServiceCleanly(startId);
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        Log.w(TAG, "shortService onTimeout(startId=" + startId + ", fgsType=" + fgsType + "), stopping service");
        stopServiceCleanly(startId);
    }

    @Override
    public void onDestroy() {
        stopped = true;
        mainHandler.removeCallbacksAndMessages(null);
        PhotoSaver.getInstance(this).setServiceQueueListener(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

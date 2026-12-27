package com.derech.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Foreground service for timetable updates started by the user. */
public class UpdateService extends Service {
    static volatile boolean stopped;

    private boolean running;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel("update", "Timetable download", NotificationManager.IMPORTANCE_LOW));
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(2, buildNotification());
        }
        if (running) {
            return START_NOT_STICKY;
        }
        running = true;
        stopped = false;
        new Thread("timetable") {
            @Override
            public void run() {
                TimetableUpdater.run(getApplicationContext(), true, () -> stopped);
                AppData.onMainThread(() -> {
                    running = false;
                    stopForeground(true);
                    stopSelf();
                });
            }
        }.start();
        AppData.MAIN_THREAD.post(updateNotification);
        return START_NOT_STICKY;
    }

    private final Runnable updateNotification = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            getSystemService(NotificationManager.class).notify(2, buildNotification());
            AppData.MAIN_THREAD.postDelayed(this, 1500);
        }
    };

    private Notification buildNotification() {
        PendingIntent open =
                PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "update")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Timetable")
                .setContentText(TimetableUpdater.stage)
                .setProgress(100, TimetableUpdater.percent, TimetableUpdater.percent == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        running = false;
    }
}

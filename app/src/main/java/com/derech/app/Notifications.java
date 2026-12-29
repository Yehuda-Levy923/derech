package com.derech.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** Notifications other than those of a ride in progress. */
final class Notifications {
    private static final String MOOVIT = "com.tranzmate";

    private static void createChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        long[] pattern = {0, 400, 200, 400, 200, 600};
        NotificationChannel leaving =
                new NotificationChannel("leave", "Time to leave", NotificationManager.IMPORTANCE_HIGH);
        NotificationChannel lastWay =
                new NotificationChannel("home", "Last way home", NotificationManager.IMPORTANCE_HIGH);
        leaving.enableVibration(true);
        leaving.setVibrationPattern(pattern);
        lastWay.enableVibration(true);
        lastWay.setVibrationPattern(pattern);
        manager.createNotificationChannel(leaving);
        manager.createNotificationChannel(lastWay);
        manager.createNotificationChannel(
                new NotificationChannel("renew", "Derech was updated", NotificationManager.IMPORTANCE_DEFAULT));
        manager.createNotificationChannel(new NotificationChannel(
                "watch", "Watching your bus before you leave", NotificationManager.IMPORTANCE_LOW));
    }

    static PendingIntent activityIntent(Context context, int id, Intent intent) {
        return PendingIntent.getActivity(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /**
     * A button that opens Moovit, or null if it isn't installed. Moovit documents no link to its payment
     * screen, so this opens the app where it was left.
     */
    static Notification.Action payAction(Context context) {
        Intent moovit = context.getPackageManager().getLaunchIntentForPackage(MOOVIT);
        return moovit == null
                ? null
                : new Notification.Action.Builder(null, "Pay in Moovit", activityIntent(context, 51, moovit)).build();
    }

    static Notification build(
            Context context,
            String channel,
            int id,
            String title,
            String text,
            Intent open,
            Notification.Action action) {
        createChannels(context);
        Notification.Builder builder = new Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setShowWhen(true);
        builder.setContentIntent(activityIntent(
                context,
                id,
                open == null
                        ? new Intent(context, MainActivity.class)
                                .setAction(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)
                        : open));
        if (action != null) {
            builder.addAction(action);
        }
        if (channel.equals("watch")) {
            builder.setOngoing(true).setOnlyAlertOnce(true);
        } else {
            builder.setAutoCancel(true).setCategory(Notification.CATEGORY_REMINDER);
        }
        return builder.build();
    }

    static void show(
            Context context,
            String channel,
            int id,
            String title,
            String text,
            Intent open,
            Notification.Action action) {
        context.getSystemService(NotificationManager.class)
                .notify(id, build(context, channel, id, title, text, open, action));
    }
}

package com.derech.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Schedules the exact alarms behind alerts, which must fire while the app is closed. */
final class Alarms {
    static final int WATCH_LEAD_SECONDS = 1800;

    static PendingIntent pendingIntent(Context context, String what) {
        return PendingIntent.getBroadcast(
                context,
                0,
                new Intent(context, Wake.class).setAction(what),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void schedule(Context context, String what, long when) {
        AlarmManager manager = context.getSystemService(AlarmManager.class);
        long triggerAtMillis = (when - AppData.clockOffset) * 1000;
        if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent(context, what));
        } else {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent(context, what));
        }
    }

    static void cancel(Context context, String what) {
        context.getSystemService(AlarmManager.class).cancel(pendingIntent(context, what));
    }

    /** Restores every alarm after a reboot, an app update or a new timetable. */
    static void rescheduleAll(Context context) {
        if (Prefs.leaveAlert(context).length() > 0) {
            schedule(context, Wake.LEAVE_ALERT, AppData.now() + 5);
        }
        if (GuideService.hasSavedRide(context)) {
            schedule(context, Wake.RIDE_CHECK, AppData.now() + 5);
        }
        scheduleLastWayHome(context);
        StopWidget.refreshNow(context);
    }

    static void scheduleLastWayHome(Context context) {
        if (!Prefs.lastWayHomeOn(context)) {
            cancel(context, Wake.MORNING);
            cancel(context, Wake.LAST_WAY_HOME);
            return;
        }
        schedule(context, Wake.MORNING, AppData.now() + 5);
    }
}

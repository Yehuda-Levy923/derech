package com.derech.app;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/** Handles the app's alarms, reboots and app updates. */
public class Wake extends BroadcastReceiver {
    static final String LEAVE_ALERT = "leave";
    static final String LAST_WAY_HOME = "home";
    static final String MORNING = "morning";
    static final String WIDGET = "widget";
    static final String RIDE_CHECK = "ride";
    static final String END_RIDE = "end";
    static final String TAKE_BETTER_WAY = "take";

    @Override
    public void onReceive(Context receiverContext, Intent intent) {
        Context context = receiverContext.getApplicationContext();
        String action = intent.getAction();
        if (action == null) {
            return;
        }
        if (action.equals(Intent.ACTION_BOOT_COMPLETED) || action.equals(Intent.ACTION_MY_PACKAGE_REPLACED)) {
            Alarms.rescheduleAll(context);
            if (action.equals(Intent.ACTION_MY_PACKAGE_REPLACED)) {
                Renew.showUpdated(context);
            }
            return;
        }
        if (action.equals(LEAVE_ALERT)) {
            startLeaveWatch(context);
            return;
        }
        if (action.equals(RIDE_CHECK)) {
            GuideService.resume(context);
            // The process was killed during a ride.
            return;
        }
        if (action.equals(END_RIDE)) {
            GuideService.end(context);
            return;
        }
        if (action.equals(TAKE_BETTER_WAY)) {
            GuideService.acceptBetterWay();
            return;
        }
        PendingResult pending = goAsync();
        AppData.BACKGROUND.execute(() -> {
            try {
                if (action.equals(WIDGET)) {
                    StopWidget.update(context);
                } else if (Prefs.lastWayHomeOn(context) && AppData.load(context)) {
                    checkLastWayHome(context, action.equals(LAST_WAY_HOME));
                }
            } finally {
                if (pending != null) {
                    pending.finish();
                }
            }
        });
    }

    /** Starts watching the bus if it is almost time to leave, and otherwise waits. */
    static void startLeaveWatch(Context context) {
        if (Prefs.leaveAlert(context).length() == 0) {
            return;
        }
        try {
            context.startForegroundService(new Intent(context, LeaveService.class));
        } catch (IllegalStateException e) {
            LeaveService.notifyPaused(context);
        }
    }

    /** Returns null if the location is unknown or the user is already home. */
    static LastTrip findLastWayHome(Context context) {
        Timetable timetable = AppData.timetable;
        Prefs.Place homePlace = Prefs.home(context);
        Prefs.Place fromPlace = Prefs.homeFrom(context);
        double[] origin =
                fromPlace.isCurrentLocation ? Prefs.lastLocation(context) : new double[] {fromPlace.lat, fromPlace.lon};
        if (timetable == null || homePlace == null || origin == null) {
            return null;
        }
        double distance = Math.hypot(
                Timetable.toX(origin[1]) - Timetable.toX(homePlace.lon),
                Timetable.toY(origin[0]) - Timetable.toY(homePlace.lat));
        if (distance < 900) {
            return null;
        }
        long now = AppData.now();
        Planner.Options options = Prefs.options(context);
        double[] home = {homePlace.lat, homePlace.lon};
        DoorWalks.prepare(timetable, options.maxWalk, origin, home);
        return LastTrip.find(
                timetable, options, AppData.freshLiveFeed(), origin, home, LastTrip.serviceDayOf(now), now);
    }

    static void checkLastWayHome(Context context, boolean due) {
        long now = AppData.now();
        LastTrip last = findLastWayHome(context);
        int lead = Prefs.lastWayHomeLead(context) * 60;
        long tomorrow = IsraelTime.midnight(LastTrip.serviceDayOf(now) + 1) + 5 * 3600 + 1800;
        Alarms.schedule(context, MORNING, tomorrow);
        if (last == null || last.last == null) {
            return;
        }
        long leave = last.last.departure();
        long tell = leave - lead;
        if (leave < now) {
            return;
        }
        if (tell > now + 90) {
            Alarms.schedule(context, LAST_WAY_HOME, tell);
            return;
        }
        if (Prefs.lastWayHomeToldAt(context) == leave) {
            return;
        }
        Prefs.lastWayHomeToldAt(context, leave);
        Prefs.Place homePlace = Prefs.home(context);
        Prefs.Place fromPlace = Prefs.homeFrom(context);
        double[] origin =
                fromPlace.isCurrentLocation ? Prefs.lastLocation(context) : new double[] {fromPlace.lat, fromPlace.lon};
        Notifications.show(
                context,
                "home",
                70,
                "Last way " + homePlace.name + last.reason + ": leave at " + IsraelTime.formatTime(leave),
                describe(last, now),
                TripActivity.intent(
                        context,
                        last.last,
                        fromPlace.isCurrentLocation
                                ? new Prefs.Place("Where you were", "", origin[0], origin[1])
                                : fromPlace,
                        homePlace,
                        new double[] {origin[0], origin[1], homePlace.lat, homePlace.lon},
                        null),
                null);
    }

    /** For example "In 1 h. After that nothing gets there until Sat 21:37." */
    static String describe(LastTrip found, long now) {
        if (found.last == null) {
            return found.next == null
                    ? "Nothing gets there today or tomorrow."
                    : "Nothing more gets there today. The next way arrives "
                            + describeWhen(found.next.arrival(), now)
                            + ".";
        }
        String text = found.last.departure() < now
                ? "It has gone. "
                : "In " + Names.formatMinutes(found.last.departure() - now) + ". ";
        text += found.next == null
                ? "After that nothing gets there for at least two days."
                : "After that nothing gets there until " + describeWhen(found.next.arrival(), now) + ".";
        if (found.holiday) {
            text += " Today has a holiday timetable.";
        }
        return text;
    }

    static String describeWhen(long at, long now) {
        int day = IsraelTime.dayOf(at);
        int n = IsraelTime.dayOf(now);
        return (day == n ? "" : day == n + 1 ? "tomorrow at " : Names.formatDate(day, n) + " at ")
                + IsraelTime.formatTime(at);
    }

    static boolean canNotify(Context context) {
        return Build.VERSION.SDK_INT < 33
                || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
    }
}

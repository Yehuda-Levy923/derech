package com.derech.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import java.util.ArrayList;
import java.util.List;

/**
 * Watches the first bus of a trip during the half hour before leaving and alerts when it is time to
 * go.
 */
public class LeaveService extends Service {
    private boolean running;
    private PowerManager.WakeLock wakeLock;

    /** Sets the alert for a trip, or clears it if the trip is null. */
    static void start(Context context, Timetable timetable, Trip trip, String to, double[] ends) {
        Prefs.leaveAlert(context, trip == null ? "" : TripCodec.encode(timetable, trip, to, ends));
        if (trip == null) {
            Alarms.cancel(context, Wake.LEAVE_ALERT);
            context.stopService(new Intent(context, LeaveService.class));
            return;
        }
        long at = trip.departure() - Prefs.alertMinutes(context) - Alarms.WATCH_LEAD_SECONDS;
        if (at > AppData.now() + 60) {
            Alarms.schedule(context, Wake.LEAVE_ALERT, at);
        } else {
            Wake.startLeaveWatch(context);
        }
    }

    static boolean isWatching(Context context, Timetable timetable, Trip trip, String to, double[] ends) {
        String saved = Prefs.leaveAlert(context);
        return saved.length() > 0 && saved.equals(TripCodec.encode(timetable, trip, to, ends));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        Notification notification =
                Notifications.build(this, "watch", 3, "Watching for when to leave", "Checking the bus…", null, null);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(3, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(3, notification);
            }
        } catch (IllegalStateException e) {
            // Android restarted the service at a time when it may not run.
            notifyPaused(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && "stop".equals(intent.getAction())) {
            Prefs.leaveAlert(this, "");
            Alarms.cancel(this, Wake.LEAVE_ALERT);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            return START_STICKY;
        }
        running = true;
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "derech:leave");
        wakeLock.acquire(2 * 3600000L);
        new Thread("leave") {
            @Override
            public void run() {
                watchLoop();
            }
        }.start();
        return START_STICKY;
    }

    /** Shown when Android doesn't let the app watch the bus. */
    static void notifyPaused(Context context) {
        if (Prefs.leaveAlert(context).length() > 0) {
            Notifications.show(
                    context,
                    "leave",
                    60,
                    "Check when to leave",
                    "Android stopped Derech from watching your bus. Tap for live times.",
                    new Intent(context, MainActivity.class),
                    null);
        }
    }

    /** What to tell the user now, and when to check again. */
    static final class Advice {
        String title;
        String text;
        boolean vibrate;
        boolean finished;
        long checkAgainAt;
        long leaveAt;
    }

    static Advice adviseAt(
            Context context,
            Timetable timetable,
            TripCodec.SavedTrip saved,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            long now) {
        Advice advice = new Advice();
        int firstRide = 0;
        while (saved.trip.legs.get(firstRide).walk) {
            firstRide++;
        }
        Trip.Leg leg = saved.trip.legs.get(firstRide);
        if (leg.car != null) {
            return adviseForCar(context, timetable, saved, leg, now);
        }
        long walk = firstRide == 0 ? 0 : saved.trip.legs.get(0).seconds();
        boolean isGuess = firstRide > 0 && Footpaths.isGuess(timetable, saved.trip.legs.get(0), saved.ends);
        LegTracker.LegTimes times = LegTracker.timesNow(timetable, leg, live, etas);
        String num = Names.lineName(timetable, timetable.routeOf(leg.line));
        String at = Names.stopWithCode(timetable, leg.fromStop);
        String state = times.live
                ? "● Live, "
                        + RowViews.describeDelay(times.delay)
                        + ", at "
                        + at
                        + " "
                        + IsraelTime.formatTime(times.from)
                : "○ Scheduled only for " + IsraelTime.formatTime(times.from) + " at " + at;
        advice.leaveAt = times.from - walk - Prefs.alertMinutes(context);
        MissChance.Doubt doubt = MissChance.doubtAbout(timetable, live, leg.line, leg.trip, leg.day, times.live, now);
        if (times.gone || now > times.from + 60) {
            advice.title = "The " + num + " has gone";
            advice.text =
                    (times.gone ? "It passed " + at + " already, by the live feed. " : "") + "Tap for the next way.";
            advice.vibrate = advice.finished = true;
            return advice;
        }
        if (now >= advice.leaveAt - 10) {
            advice.title = now - advice.leaveAt > 90
                    ? "Leave now for the " + num + ", you're running late"
                    : "Time to leave for the " + num;
            advice.text = state
                    + (walk >= 60 ? ". " + Names.formatMinutes(walk) + " walk" + (isGuess ? ", a guess" : "") : "")
                    + (doubt != null ? ". " + doubt.text : "");
            advice.vibrate = advice.finished = true;
            return advice;
        }
        advice.title = "Leave at " + IsraelTime.formatTime(advice.leaveAt) + " for the " + num;
        advice.text = state
                + (isGuess ? ". " + RideGuide.GUESSED_WALK : "")
                + (doubt != null && doubt.isStrong() ? ". " + doubt.text : "");
        advice.checkAgainAt = Math.max(5, Math.min(30, advice.leaveAt - now - 5));
        if (advice.leaveAt - now > Alarms.WATCH_LEAD_SECONDS + 600) {
            advice.finished = true;
            advice.checkAgainAt = advice.leaveAt - now - Alarms.WATCH_LEAD_SECONDS;
        }
        return advice;
    }

    /** For a trip that starts with a ride in someone's car. */
    private static Advice adviseForCar(
            Context context, Timetable timetable, TripCodec.SavedTrip saved, Trip.Leg car, long now) {
        Advice advice = new Advice();
        Trip.Leg first = saved.trip.legs.get(0);
        long walk = first.walk ? first.seconds() : 0;
        advice.leaveAt = car.from - walk - (walk == 0 ? 0 : Prefs.alertMinutes(context));
        advice.text = "The car is "
                + (car.fromStop < 0 ? "where you start" : "at " + Names.stopWithCode(timetable, car.fromStop))
                + " around "
                + IsraelTime.formatTime(car.from)
                + (walk >= 60 ? ". " + Names.formatMinutes(walk) + " walk" : "");
        if (now >= advice.leaveAt - 10) {
            advice.title = walk == 0 ? "Time for your ride" : "Time to leave for your ride";
            advice.vibrate = advice.finished = true;
            return advice;
        }
        advice.title = "Leave at " + IsraelTime.formatTime(advice.leaveAt) + " for your ride";
        advice.checkAgainAt = Math.max(5, Math.min(30, advice.leaveAt - now - 5));
        if (advice.leaveAt - now > Alarms.WATCH_LEAD_SECONDS + 600) {
            advice.finished = true;
            advice.checkAgainAt = advice.leaveAt - now - Alarms.WATCH_LEAD_SECONDS;
        }
        return advice;
    }

    private void watchLoop() {
        try {
            while (running) {
                if (!AppData.load(this)) {
                    return;
                }
                Timetable timetable = AppData.timetable;
                TripCodec.SavedTrip saved = TripCodec.decode(timetable, Prefs.leaveAlert(this));
                if (saved == null) {
                    if (Prefs.leaveAlert(this).length() > 0) {
                        Notifications.show(
                                this,
                                "leave",
                                60,
                                "Your trip changed",
                                "The new timetable no longer has the bus you wanted an alert for."
                                        + " Tap to plan again.",
                                null,
                                null);
                    }
                    Prefs.leaveAlert(this, "");
                    return;
                }
                if (saved.ends != null) {
                    Planner.Options options = Prefs.options(this);
                    DoorWalks.prepare(
                            timetable, options.maxWalk, new double[] {saved.ends[0], saved.ends[1]}, new double[] {
                                saved.ends[2], saved.ends[3]
                            });
                    Footpaths.applyToTrip(timetable, options, saved.trip, saved.ends);
                }
                AppData.refreshLiveFeed();
                int firstRide = 0;
                while (saved.trip.legs.get(firstRide).walk) {
                    firstRide++;
                }
                List<Integer> codes = new ArrayList<>();
                if (saved.trip.legs.get(firstRide).isBus()) {
                    codes.add(timetable.stopCode[saved.trip.legs.get(firstRide).fromStop]);
                }
                Advice advice = adviseAt(
                        this, timetable, saved, AppData.freshLiveFeed(), AppData.arrivalsAt(codes), AppData.now());
                Intent open = TripActivity.intent(
                        this,
                        saved.trip,
                        Prefs.Place.currentLocation(),
                        new Prefs.Place(saved.name, "", saved.ends[2], saved.ends[3]),
                        saved.ends,
                        advice.vibrate && advice.title.endsWith("gone") ? "again" : null);
                if (advice.vibrate) {
                    Prefs.leaveAlert(this, "");
                    PendingIntent openTrip = Notifications.activityIntent(
                            this,
                            61,
                            TripActivity.intent(
                                    this,
                                    saved.trip,
                                    Prefs.Place.currentLocation(),
                                    new Prefs.Place(saved.name, "", saved.ends[2], saved.ends[3]),
                                    saved.ends,
                                    "guide"));
                    Notifications.show(
                            this,
                            "leave",
                            60,
                            advice.title,
                            advice.text,
                            open,
                            advice.title.endsWith("gone")
                                    ? null
                                    : new Notification.Action.Builder(null, "Start ride", openTrip).build());
                    return;
                }
                if (advice.finished) {
                    Alarms.schedule(this, Wake.LEAVE_ALERT, AppData.now() + advice.checkAgainAt);
                    return;
                }
                PendingIntent stop = PendingIntent.getService(
                        this, 1, new Intent(this, LeaveService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
                Notifications.show(
                        this,
                        "watch",
                        3,
                        advice.title,
                        advice.text,
                        open,
                        new Notification.Action.Builder(null, "Turn off", stop).build());
                try {
                    Thread.sleep(advice.checkAgainAt * 1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        } finally {
            running = false;
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        running = false;
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }
}

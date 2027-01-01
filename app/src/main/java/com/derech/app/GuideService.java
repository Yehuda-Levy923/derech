package com.derech.app;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Foreground service that follows a ride, alerts the rider when to leave, board and get off, and
 * keeps the ride alive if the app is closed.
 */
public class GuideService extends Service {
    static volatile Trip trip;
    // The trip that {@code trip} replaced, if it was rerouted.
    static volatile Trip previousTrip;
    static volatile String destination = "";
    static volatile double[] ends;
    static volatile RideGuide guide;
    static volatile Tremp.Offer trempOffer;
    static volatile DelayImpact impact;
    // Goes up with each alert so that the ride screen can return to the current step.
    static volatile int alertCount;
    static volatile List<PastRide> pastRides = new ArrayList<>();
    static volatile PastRide currentRide;
    // Set before starting if the rider is already on the first bus.
    static volatile boolean onBoard;
    // What the trip comes down to right now.
    static volatile RideStage stage;
    private static GuideService instance;

    static volatile boolean resuming;
    // How long after its arrival time a ride is dropped.
    static final long OVERDUE_SECONDS = 5400;
    private static final int WALKS_GAP_SECONDS = 180;
    private static final int PAY_FROM_SECONDS = 200;
    private static final int PAY_UNTIL_SECONDS = 600;
    // How far the meeting can move before the driver should hear of it.
    private static final int NEWS_FOR_DRIVER_SECONDS = 300;
    private static final int BETTER_BY_SECONDS = 180;
    private static final String UNTIL_THE_CAR = " That's to where you meet the driver.";
    // Metres per second of someone who isn't walking any more.
    private static final int DRIVING_SPEED = 5;

    private boolean hasLocation;
    private long alarmSetAt;
    private long locationTriedAt;
    private String savedState = "";

    private final LocationTracker location = new LocationTracker();
    private final Set<String> alertsGiven = new HashSet<>();
    private Timetable timetable;
    // The trip that is followed, and the part of it with the buses that matter now.
    private Trip followed;
    private Trip ride;
    private int currentLeg;
    private boolean riding;
    private boolean loading;
    private boolean alive;
    private boolean confirmedOnBoard;
    private boolean connectionMissed;
    private long trempCheckedAt;
    private long walksAskedAt;
    private List<LiveFeed.Eta> arrivals;
    private long reroutedAt;
    private int notificationBase = 10;
    private PowerManager.WakeLock wakeLock;

    // When delays were last assessed, and when they last changed.
    private long impactCheckedAt;
    private long lastMovedAt;
    private DelayImpact lastWarning;
    private Trip lastRerouted;

    private long estimatedDelayAt;

    // How close the user came to the stop to get off at, in metres, since being told to.
    private float nearestToStop = Float.MAX_VALUE;

    private boolean isInCar;
    private long inCarSince;
    // When the user last wasn't in anything that drives, on the way from the last bus to the driver.
    private long drivingSince;
    private boolean isWithoutCar;
    private boolean wasDriverCalled;
    // When the driver expects the user, as last said.
    private long driverToldAt;
    private long carCheckedAt;
    // When the user will be where they meet the driver.
    private long meetingAt;
    // Driving times to where the user gets out.
    private int[] drivesOut;
    private Trip.Leg drivesOutOf;

    private Notification currentNotification;
    private boolean isPayTime;

    /** A ride as it actually happened. */
    static final class PastRide {
        Trip.Leg leg;
        long boardedAt;
        // When the rider got on and off, or 0 if unknown.
        long leftAt;
        long boardDelay;
        long leaveDelay;
        // True if the bus reported it, false if it was inferred from the phone.
        boolean live;
    }

    static void acceptBetterWay() {
        GuideService service = instance;
        DelayImpact offered = impact;
        if (service == null || offered == null || offered.better == null || trip != service.followed) {
            return;
        }
        service.replaceRide(offered.better, offered.betterStart);
        service.getSystemService(NotificationManager.class).cancel(service.notificationBase + 9);
        service.scheduleFollow();
        service.check();
    }

    static List<LiveFeed.Eta> currentArrivals() {
        GuideService service = instance;
        return service == null ? null : service.arrivals;
    }

    static void boarded() {
        GuideService service = instance;
        if (service != null && !service.riding) {
            service.riding = true;
            service.check();
        }
    }

    static void missedBus() {
        GuideService service = instance;
        if (service != null) {
            service.riding = false;
            currentRide = null;
            service.connectionMissed = true;
            service.reroutedAt = 0;
            service.refreshLive();
        }
    }

    static void leftBus() {
        GuideService service = instance;
        if (service != null && service.riding) {
            service.advance(AppData.now());
            service.riding = false;
            service.confirmedOnBoard = false;
            service.arrivals = null;
            service.check();
        }
    }

    /** The user got into the car, maybe before reaching the place to meet. */
    static void gotIn() {
        GuideService service = instance;
        if (service != null && service.hasCarAhead()) {
            service.getIn(AppData.now());
            service.check();
        }
    }

    static void gotOut() {
        GuideService service = instance;
        if (service != null && service.isInCar && stage.car.toStop >= 0) {
            service.getOut(AppData.now());
            service.check();
        }
    }

    /** The driver isn't coming after all. */
    static void goWithoutCar() {
        GuideService service = instance;
        if (service != null && service.hasCarAhead()) {
            service.isWithoutCar = true;
            service.refreshLive();
        }
    }

    /** True if being on board is only inferred from the schedule. */
    static boolean isEstimatedOnBoard() {
        GuideService service = instance;
        return service != null && service.riding && !service.hasLocation;
    }

    static boolean isRiding() {
        GuideService service = instance;
        return service != null && service.riding;
    }

    static int currentLeg() {
        GuideService service = instance;
        return service == null ? 0 : service.currentLeg;
    }

    static void start(Context context, Trip newTrip, String placeName, double[] tripEnds, boolean aboard) {
        trip = newTrip;
        destination = placeName;
        ends = tripEnds;
        previousTrip = null;
        guide = null;
        stage = null;
        trempOffer = null;
        impact = null;
        onBoard = aboard;
        pastRides = new ArrayList<>();
        GuideService.currentRide = null;
        context.startForegroundService(new Intent(context, GuideService.class));
    }

    static void end(Context context) {
        trip = null;
        guide = null;
        stage = null;
        trempOffer = null;
        impact = null;
        forgetRide(context);
        context.stopService(new Intent(context, GuideService.class));
    }

    private static void forgetRide(Context context) {
        resuming = false;
        Prefs.savedRide(context, "");
        Alarms.cancel(context, Wake.RIDE_CHECK);
        context.getSystemService(NotificationManager.class).cancel(1);
    }

    static boolean hasSavedRide(Context context) {
        if (Prefs.savedRide(context).length() == 0) {
            return false;
        }
        long end = Prefs.rideExpiresAt(context);
        if (end == 0 || AppData.now() < end) {
            return true;
        }
        forgetRide(context);
        return false;
    }

    static boolean isRunning() {
        return instance != null;
    }

    static String savedDestination(Context context) {
        String saved = Prefs.savedRide(context);
        int lineEnd = saved.indexOf('\n');
        return lineEnd < 0 ? "" : saved.substring(0, lineEnd);
    }

    /**
     * Resumes a saved ride. Android may refuse to start the service from the background; in that
     * case a notification offers to resume, and an alarm tries again.
     */
    static void resume(Context context) {
        if (trip != null || instance != null || !hasSavedRide(context)) {
            return;
        }
        resuming = true;
        try {
            context.startForegroundService(new Intent(context, GuideService.class).setAction("again"));
        } catch (RuntimeException e) {
            notifyPaused(context);
        }
    }

    /** Android only grants location to the service while the app is visible. */
    static void onAppVisible(Context context) {
        GuideService service = instance;
        if (service == null) {
            resume(context);
            return;
        }
        long now = AppData.now();
        if (!service.hasLocation
                && service.alive
                && LocationTracker.isAllowed(context)
                && Math.abs(now - service.locationTriedAt) > 10) {
            try {
                service.locationTriedAt = now;
                context.startForegroundService(new Intent(context, GuideService.class).setAction("near"));
            } catch (RuntimeException e) {
                return;
            }
        }
    }

    /** Shown when the ride can't be followed right now. */
    private static void notifyPaused(Context context) {
        resuming = false;
        createChannels(context);
        long end = Prefs.rideExpiresAt(context);
        Notification paused = new Notification.Builder(context, "trip")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Your ride to " + savedDestination(context))
                .setContentText("Tap to carry on"
                        + (end == 0 ? "" : ". You'd arrive about " + IsraelTime.formatTime(end - OVERDUE_SECONDS)))
                .setContentIntent(Notifications.activityIntent(
                        context,
                        50,
                        new Intent(context, GoActivity.class)
                                .putExtra("keep", Prefs.savedRide(context))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(
                        new Notification.Action.Builder(null, "End ride", Alarms.pendingIntent(context, Wake.END_RIDE))
                                .build())
                .build();
        context.getSystemService(NotificationManager.class).notify(1, paused);
        Alarms.schedule(context, Wake.RIDE_CHECK, AppData.now() + 300);
    }

    private static void createChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(
                new NotificationChannel("trip", "Ride in progress", NotificationManager.IMPORTANCE_LOW));
        NotificationChannel alerts = new NotificationChannel(
                "alert", "Time to leave, bus close and get off", NotificationManager.IMPORTANCE_HIGH);
        alerts.enableVibration(true);
        alerts.setVibrationPattern(new long[] {0, 400, 200, 400, 200, 600});
        manager.createNotificationChannel(alerts);
    }

    /**
     * Uses the location type only when the app is visible; otherwise the ride follows the schedule
     * and the live feed.
     */
    private boolean goForeground(Notification note, boolean place) {
        hasLocation = false;
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(1, note);
            hasLocation = LocationTracker.isAllowed(this);
            return true;
        }
        if (place && LocationTracker.isAllowed(this)) {
            try {
                startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                hasLocation = true;
                return true;
            } catch (RuntimeException e) {
                hasLocation = false;
            }
        }
        try {
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isAppVisible() {
        ActivityManager.RunningAppProcessInfo state = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(state);
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    /** Saves progress and sets an alarm that resumes the ride if the process is killed. */
    private void saveProgress(long now) {
        StringBuilder text = new StringBuilder();
        long late = currentLeg < ride.rides().size() ? ride.rides().get(currentLeg).delay : 0;
        text.append(currentLeg)
                .append(' ')
                .append(riding ? 1 : 0)
                .append(' ')
                .append(confirmedOnBoard ? 1 : 0)
                .append(' ')
                .append(ride.startStop < 0 ? -1 : timetable.stopCode[ride.startStop])
                .append(' ')
                .append(ride.startTime)
                .append(' ')
                .append(late)
                .append(' ')
                .append(notificationBase)
                .append(' ');
        for (String alert : alertsGiven) {
            text.append(alert).append(',');
        }
        for (int i = 0; i <= pastRides.size(); i++) {
            PastRide pastRide = i < pastRides.size() ? pastRides.get(i) : currentRide;
            if (pastRide == null) {
                continue;
            }
            Trip one = new Trip();
            one.legs.add(pastRide.leg);
            text.append('\n')
                    .append(i < pastRides.size() ? 'p' : 'a')
                    .append(pastRide.boardedAt)
                    .append(' ')
                    .append(pastRide.leftAt)
                    .append(' ')
                    .append(pastRide.boardDelay)
                    .append(' ')
                    .append(pastRide.leaveDelay)
                    .append(' ')
                    .append(pastRide.live ? 1 : 0)
                    .append('\n')
                    .append(TripCodec.encode(timetable, one, "", ends).trim());
        }
        String state = text.toString();
        if (!state.equals(savedState)) {
            savedState = state;
            Prefs.rideProgress(this, state, followed.arrival() + OVERDUE_SECONDS);
        }
        if (stage.car != null || stage.nextCar != null) {
            Prefs.carProgress(
                    this, (isInCar ? 1 : 0) + " " + inCarSince + " " + (wasDriverCalled ? 1 : 0) + " " + driverToldAt);
        }
        if (now - alarmSetAt >= 60 || now < alarmSetAt) {
            alarmSetAt = now;
            Alarms.schedule(this, Wake.RIDE_CHECK, now + 240);
        }
    }

    private void restoreRide() {
        Context context = getApplicationContext();
        String text = Prefs.savedRide(context);
        String progress = Prefs.rideProgress(context);
        AppData.BACKGROUND.execute(() -> {
            TripCodec.SavedTrip saved = AppData.load(context) ? TripCodec.decode(AppData.timetable, text) : null;
            boolean ready = AppData.timetable != null;
            AppData.onMainThread(() -> {
                if (trip != null || alive || !text.equals(Prefs.savedRide(context))) {
                    resuming = false;
                    if (!alive) {
                        stopForeground(true);
                        stopSelf();
                    }
                    // Another ride was started, or this one ended, in the meantime.
                    return;
                }
                if (saved == null || saved.trip.arrival() + OVERDUE_SECONDS < AppData.now()) {
                    resuming = false;
                    if (ready) {
                        forgetRide(context);
                    }
                    stopForeground(true);
                    stopSelf();
                    return;
                }
                trip = saved.trip;
                destination = saved.name;
                ends = saved.ends;
                restoreCarProgress(Prefs.carProgress(context));
                timetable = AppData.timetable;
                takeStage();
                previousTrip = null;
                guide = null;
                trempOffer = null;
                onBoard = false;
                alertsGiven.clear();
                currentLeg = 0;
                riding = confirmedOnBoard = connectionMissed = false;
                arrivals = null;
                trempCheckedAt = 0;
                impact = null;
                restorePastRides(progress);
                restoreProgress(progress);
                // Skip rides that ended while the service was down, and board the bus that should have left.
                List<Trip.Leg> rides = ride.rides();
                long now = AppData.now();
                while (stage.car == null
                        && currentLeg < rides.size() - 1
                        && RideGuide.legTimes(timetable, rides.get(currentLeg), AppData.freshLiveFeed(), null).to
                                < now) {
                    advance(0);
                    riding = confirmedOnBoard = false;
                }
                if (stage.car == null
                        && currentLeg < rides.size()
                        && !riding
                        && LocationTracker.recentLocation(120) == null
                        && now
                                > RideGuide.legTimes(timetable, rides.get(currentLeg), AppData.freshLiveFeed(), null)
                                                .from
                                        + 120) {
                    riding = true;
                }
                resuming = false;
                beginFollowing();
            });
        });
    }

    private void restoreCarProgress(String progress) {
        String[] fields = progress.split(" ");
        boolean isSaved = fields.length == 4;
        isInCar = isSaved && fields[0].equals("1");
        inCarSince = isSaved ? Long.parseLong(fields[1]) : 0;
        wasDriverCalled = isSaved && fields[2].equals("1");
        driverToldAt = isSaved ? Long.parseLong(fields[3]) : 0;
    }

    private void restoreProgress(String progress) {
        String[] fields = progress.split("\n", 2)[0].split(" ", 8);
        if (fields.length != 8) {
            return;
        }
        try {
            currentLeg = Math.min(Integer.parseInt(fields[0]), ride.rides().size());
            riding = fields[1].equals("1");
            confirmedOnBoard = fields[2].equals("1");
            notificationBase = Integer.parseInt(fields[6]);
            int startCode = Integer.parseInt(fields[3]);
            if (startCode >= 0) {
                for (int i = 0; i < timetable.stopCount(); i++) {
                    if (timetable.stopCode[i] == startCode) {
                        ride.startStop = i;
                        ride.startTime = Long.parseLong(fields[4]);
                        break;
                    }
                }
            }
            if (currentLeg < ride.rides().size()) {
                ride.rides().get(currentLeg).delay = Integer.parseInt(fields[5]);
            }
            for (String alert : fields[7].split(",")) {
                if (alert.length() > 0) {
                    alertsGiven.add(alert);
                }
            }
        } catch (NumberFormatException e) {
            currentLeg = 0;
        }
    }

    private void restorePastRides(String progress) {
        List<PastRide> restored = new ArrayList<>();
        currentRide = null;
        String[] blocks = progress.split("\n(?=[pa]\\d)");
        for (int i = 1; i < blocks.length; i++) {
            try {
                int cut = blocks[i].indexOf('\n');
                String[] numbers = blocks[i].substring(1, cut).split(" ");
                TripCodec.SavedTrip saved = TripCodec.decode(timetable, "\n" + blocks[i].substring(cut + 1));
                if (saved == null) {
                    continue;
                }
                PastRide pastRide = new PastRide();
                pastRide.leg = saved.trip.legs.get(0);
                pastRide.boardedAt = Long.parseLong(numbers[0]);
                pastRide.leftAt = Long.parseLong(numbers[1]);
                pastRide.boardDelay = Long.parseLong(numbers[2]);
                pastRide.leaveDelay = Long.parseLong(numbers[3]);
                pastRide.live = numbers[4].equals("1");
                if (blocks[i].charAt(0) == 'p') {
                    restored.add(pastRide);
                } else {
                    currentRide = pastRide;
                }
            } catch (RuntimeException e) {
                // Only leaves a gap in the list of finished rides.
            }
        }
        pastRides = restored;
    }

    private void recordBoarding(long now) {
        if (!riding
                || currentLeg >= ride.rides().size()
                || currentRide != null
                        && currentRide.leg.trip == ride.rides().get(currentLeg).trip
                        && currentRide.leg.day == ride.rides().get(currentLeg).day) {
            return;
        }
        PastRide boardedRide = new PastRide();
        boardedRide.leg = ride.rides().get(currentLeg);
        LegTracker.LegTimes times = RideGuide.legTimes(timetable, boardedRide.leg, AppData.freshLiveFeed(), arrivals);
        boardedRide.live = times.live;
        // When joining midway, the boarding time is unknown.
        boardedRide.boardedAt = onBoard && pastRides.isEmpty() && currentLeg == 0
                ? 0
                : times.live || !hasLocation ? times.from : Math.min(now, Math.max(times.from, now - 120));
        boardedRide.boardDelay = boardedRide.boardedAt == 0
                ? 0
                : boardedRide.boardedAt
                        - IsraelTime.midnight(boardedRide.leg.day)
                        - timetable.departure(boardedRide.leg.trip, boardedRide.leg.board);
        currentRide = boardedRide;
    }

    /** Moves on to the next ride. */
    private void advance(long when) {
        List<Trip.Leg> rides = ride.rides();
        if (riding && currentLeg < rides.size()) {
            recordBoarding(when == 0 ? rides.get(currentLeg).to : when);
            PastRide finished = currentRide;
            finished.leg = rides.get(currentLeg);
            finished.leftAt = when;
            finished.leaveDelay = when == 0
                    ? 0
                    : when
                            - IsraelTime.midnight(finished.leg.day)
                            - timetable.arrival(finished.leg.trip, finished.leg.alight);
            List<PastRide> done = new ArrayList<>(pastRides);
            done.add(finished);
            pastRides = done;
        }
        currentRide = null;
        currentLeg++;
        impact = null;
    }

    private void beginFollowing() {
        alive = true;
        instance = this;
        alarmSetAt = 0;
        savedState = "";
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "derech:trip");
            wakeLock.setReferenceCounted(false);
        }
        wakeLock.acquire(Math.max(600, followed.arrival() + OVERDUE_SECONDS - AppData.now()) * 1000);
        trackLocation();
        AppData.MAIN_THREAD.removeCallbacks(followLoop);
        followLoop.run();
    }

    private void trackLocation() {
        this.location.start(this, 5000, location -> check());
    }

    @Override
    public void onTaskRemoved(Intent intent) {
        if (alive) {
            Alarms.schedule(this, Wake.RIDE_CHECK, AppData.now() + 5);
        }
    }

    static void replaceTrip(Trip old, Trip replacement) {
        if (trip == old) {
            previousTrip = old;
            trip = replacement;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        createChannels(this);
        String what = intent == null ? "again" : intent.getAction() == null ? "" : intent.getAction();
        if (alive && !what.equals("")) {
            if (what.equals("near")
                    && !hasLocation
                    && goForeground(
                            currentNotification == null
                                    ? buildNotification("trip", "Your ride", "To " + destination)
                                    : currentNotification,
                            true)) {
                trackLocation();
                check();
            }
            return START_STICKY;
        }
        if (trip == null || AppData.timetable == null) {
            if (!hasSavedRide(this)) {
                goForeground(buildNotification("trip", "Your ride", "It's over"), false);
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
            if (!goForeground(
                    buildNotification("trip", "Your ride to " + savedDestination(this), "Picking it up again…"),
                    isAppVisible())) {
                notifyPaused(this);
                stopSelf();
                return START_NOT_STICKY;
            }
            trip = null;
            resuming = true;
            restoreRide();
            return START_STICKY;
        }
        timetable = AppData.timetable;
        Footpaths.applyToTrip(timetable, Prefs.options(this), trip, ends);
        List<Trip.Leg> legs = trip.legs;
        // Someone who starts with the driver is about to get in, and not waiting for the car.
        isInCar = legs.get(0).car != null && legs.get(0).from <= AppData.now() + 60;
        inCarSince = isInCar ? AppData.now() : 0;
        forgetDriver();
        isWithoutCar = false;
        takeStage();
        resuming = false;
        goForeground(buildNotification("trip", "Your ride", "Starting…"), true);
        lastWarning = null;
        impactCheckedAt = 0;
        alertsGiven.clear();
        currentLeg = 0;
        riding = onBoard;
        confirmedOnBoard = connectionMissed = false;
        trempCheckedAt = 0;
        arrivals = null;
        notificationBase = 10;
        Prefs.savedRide(this, TripCodec.encode(timetable, trip, destination, ends));
        // Start at the first ride that isn't over yet.
        List<Trip.Leg> rides = ride.rides();
        while (!onBoard
                && stage.car == null
                && currentLeg < rides.size() - 1
                && RideGuide.legTimes(timetable, rides.get(currentLeg), AppData.freshLiveFeed(), null).to
                        < AppData.now()) {
            currentLeg++;
        }
        beginFollowing();
        return START_STICKY;
    }

    private final Runnable followLoop = new Runnable() {
        @Override
        public void run() {
            if (!alive) {
                return;
            }
            refreshLive();
            check();
            AppData.MAIN_THREAD.postDelayed(this, 30000);
        }
    };

    private void refreshLive() {
        if (!alive) {
            return;
        }
        if (!loading && trip == followed) {
            loading = true;
            AppData.BACKGROUND.execute(() -> {
                Trip was = followed;
                boolean hasNewWalks = prepareWalks();
                prepareDrives();
                List<Trip.Leg> rides = ride.rides();
                if (currentLeg < rides.size()) {
                    AppData.refreshLiveFeed();
                    List<Integer> list = new ArrayList<>();
                    list.add(timetable.stopCode[rides.get(currentLeg).fromStop]);
                    list.add(timetable.stopCode[rides.get(currentLeg).toStop]);
                    for (int k = currentLeg + 1; k < rides.size() && k < currentLeg + 3; k++) {
                        list.add(timetable.stopCode[rides.get(k).fromStop]);
                    }
                    arrivals = AppData.arrivalsAt(list);
                }
                boolean gave = connectionMissed;
                boolean isLeavingCar = isWithoutCar;
                Reroute reroute = isLeavingCar ? findWayWithoutCar() : findReroute();
                if (reroute == null) {
                    reroute = findWayAfterCar();
                }
                Reroute found = reroute;
                DelayImpact impact = reroute == null ? assessDelays() : null;
                checkTremp();
                AppData.onMainThread(() -> {
                    loading = false;
                    isWithoutCar = false;
                    if (alive && hasNewWalks && was == followed) {
                        Footpaths.applyToTrip(timetable, Prefs.options(this), ride, stage.ends);
                    }
                    if (alive && found != null) {
                        applyReroute(found);
                    } else if (alive && isLeavingCar) {
                        alert(
                                "alert",
                                notificationBase + 9,
                                "No way found without the ride",
                                "Your trip stays as it was.");
                    } else if (alive && gave) {
                        alert("alert", notificationBase + 9, "No better way found", "Your trip stays as it was.");
                    }
                    if (alive && found == null) {
                        assessDelays(impact);
                    }
                    if (alive) {
                        check();
                    }
                });
            });
        }
    }

    /** Gets the real walks to the first stop and to the destination. Returns whether anything new arrived. */
    private boolean prepareWalks() {
        RideStage stage = GuideService.stage;
        if (stage == null || ends == null) {
            return false;
        }
        double[] goal = stage.ends;
        double[] here = currentPlace();
        // On the planned walk, its length says enough, and the server isn't asked again at every step.
        double[] start = here == null || RideGuide.isOnPlannedWalk(timetable, ride, here, goal)
                ? new double[] {goal[0], goal[1]}
                : here;
        boolean isWalkingToFirst = currentLeg == 0 && !riding && ride.startStop < 0;
        // Someone who goes there by car passes a new place every time.
        if (isWalkingToFirst && start == here && DoorWalks.around(here) == null) {
            long now = AppData.now();
            isWalkingToFirst = now - walksAskedAt >= WALKS_GAP_SECONDS || now < walksAskedAt;
            walksAskedAt = isWalkingToFirst ? now : walksAskedAt;
        }
        return DoorWalks.prepare(
                timetable, Prefs.options(this).maxWalk, isWalkingToFirst ? start : null, new double[] {goal[2], goal[3]
                });
    }

    /** Reassesses the trip when its times change, and at least every two minutes. */
    private DelayImpact assessDelays() {
        Trip ride = this.ride;
        RideStage stage = GuideService.stage;
        List<Trip.Leg> rides = ride.rides();
        lastRerouted = ride;
        if (stage == null || stage.car != null || currentLeg >= rides.size()) {
            return null;
        }
        long now = AppData.now();
        long sum = 0;
        for (int i = currentLeg; i < rides.size(); i++) {
            LegTracker.LegTimes times = RideGuide.legTimes(timetable, rides.get(i), AppData.freshLiveFeed(), arrivals);
            sum = sum * 31 + times.from / 60 * 7 + times.to / 60;
        }
        if (sum == lastMovedAt && now - impactCheckedAt < 120 && now >= impactCheckedAt) {
            return impact;
        }
        lastMovedAt = sum;
        impactCheckedAt = now;
        DelayImpact impact = DelayImpact.assess(
                timetable,
                Prefs.options(this).withAim(ride.aim),
                ride,
                currentLeg,
                riding,
                currentPlace(),
                AppData.freshLiveFeed(),
                arrivals,
                stage.ends,
                Prefs.trempEnabled(this),
                now);
        if (impact != null && stage.nextCar != null) {
            impact.text += UNTIL_THE_CAR;
        }
        return impact;
    }

    private void assessDelays(DelayImpact found) {
        if (lastRerouted != ride || trip != followed) {
            return;
        }
        impact = found;
        if (found == null) {
            return;
        }
        boolean say = found.isNewsAfter(lastWarning);
        if (say) {
            lastWarning = found;
        }
        // The current ride stays the same, so the trip can be updated without asking.
        if (found.nothingToDecide) {
            lastWarning = found;
            replaceRide(found.better, found.betterStart);
            scheduleFollow();
            lastWarning = found;
            if (say) {
                alert("alert", notificationBase + 9, found.title, found.text);
            }
            return;
        }
        if (say) {
            alert("alert", notificationBase + 9, found.title, found.text);
        }
    }

    private void checkTremp() {
        Trip ride = this.ride;
        RideStage stage = GuideService.stage;
        List<Trip.Leg> rides = ride.rides();
        long now = AppData.now();
        // A driver who comes at a fixed time isn't there any sooner.
        boolean isPointless = stage == null || stage.nextCar != null && !stage.nextCar.car.isFlexible;
        if (!Prefs.trempEnabled(this) || isPointless || riding || currentLeg >= rides.size()) {
            trempOffer = null;
            return;
        }
        if (trempOffer != null && (now > trempOffer.until || trempOffer.busArrival != ride.arrival())) {
            trempOffer = null;
        }
        if (now - trempCheckedAt < 90) {
            return;
        }
        trempCheckedAt = now;
        Trip.Leg leg = rides.get(currentLeg);
        double[] goal = stage.ends;
        double[] place = currentPlace();
        long walk =
                place == null ? 0 : (long) (Walk.to(timetable, place, leg.fromStop).metres / Prefs.options(this).speed);
        long readyAt = now + walk;
        if (stage.car != null) {
            int first = ride.legs.indexOf(leg);
            readyAt = Math.max(now, outAt(stage, now))
                    + (first == 0 ? 0 : ride.legs.get(0).seconds());
        } else if (walk > 1800) {
            return;
        }
        Tremp.Offer offer = Tremp.whileWaiting(
                timetable,
                Prefs.options(this),
                TripActivity.liveTrips(timetable, arrivals),
                leg.fromStop,
                readyAt,
                RideGuide.legTimes(timetable, leg, AppData.freshLiveFeed(), arrivals).from,
                ride.arrival(),
                new double[] {goal[2], goal[3]});
        if (offer != null) {
            offer.insteadOfLeg = ride.legs.indexOf(leg);
        }
        if (offer != null && stage.nextCar != null) {
            Trip onward = stage.whole.parts().get(1);
            double[] end = ends;
            boolean helps = end != null
                    && Tremp.helpsBefore(
                            timetable,
                            Prefs.options(this),
                            TripActivity.liveTrips(timetable, arrivals),
                            offer,
                            stage.nextCar,
                            onward,
                            new double[] {end[2], end[3]});
            offer = helps ? offer : null;
        }
        if (ride == this.ride) {
            trempOffer = offer;
        }
    }

    private static double[] currentPlace() {
        Location location = LocationTracker.recentLocation(90);
        return location == null ? null : new double[] {location.getLatitude(), location.getLongitude()};
    }

    static final class Reroute {
        Trip from;
        Trip to;
        /** Where that starts, if it isn't on the current bus. */
        double[] start;

        /** Set if this replaces everything that is left, and not only the buses that are followed. */
        boolean isWholeTrip;
        /** Set if the buses that are followed stay the same. */
        boolean isForLater;

        String title;
        String text;
    }

    /** By bus from here on, if the driver isn't coming. */
    private Reroute findWayWithoutCar() {
        RideStage stage = GuideService.stage;
        double[] goal = ends;
        if (stage == null || goal == null) {
            return null;
        }
        long now = AppData.now();
        Trip ride = this.ride;
        List<Trip.Leg> rides = ride.rides();
        Planner.Options options = Prefs.options(this).withAim(ride.aim);
        Planner.LiveTrips live = TripActivity.liveTrips(timetable, arrivals);
        Reroute change = new Reroute();
        change.from = ride;
        change.isWholeTrip = true;
        if (riding && currentLeg < rides.size()) {
            Trip.Leg bus = rides.get(currentLeg);
            change.to = Rerouter.fromBus(
                    timetable,
                    options,
                    live,
                    ride,
                    ride.legs.indexOf(bus),
                    RideGuide.legTimes(timetable, bus, AppData.freshLiveFeed(), arrivals),
                    new double[] {goal[2], goal[3]},
                    now);
        } else {
            double[] place = currentPlace();
            double[] here = place != null ? place : stage.meetingPlace(timetable);
            DoorWalks.prepare(timetable, options.maxWalk, here, new double[] {goal[2], goal[3]});
            List<Trip> ways = Planner.withUsualDelays(timetable, options, live, now)
                    .plan(here[0], here[1], goal[2], goal[3], now + 30, false, 1, null);
            change.to = ways.isEmpty() ? null : ways.get(0);
            change.start = here;
        }
        if (change.to == null) {
            return null;
        }
        change.title = "New way without the ride";
        change.text = describeReroute(timetable, change.to, riding && change.to.rideCount() > 0);
        return change;
    }

    /** Checks whether the bus after the car still fits, or if an earlier one does. */
    private Reroute findWayAfterCar() {
        RideStage stage = GuideService.stage;
        long now = AppData.now();
        RideGuide guide = GuideService.guide;
        if (stage == null || guide == null || now - carCheckedAt < 55 && now >= carCheckedAt) {
            return null;
        }
        Trip.Leg car = stage.car != null ? stage.car : stage.nextCar;
        if (car == null || car.toStop < 0 || stage.car == null && meetingAt == 0) {
            return null;
        }
        List<Trip> parts = stage.whole.parts();
        Trip planned = parts.get(1);
        if (planned.rideCount() == 0 || stage.whole.cars().size() > 1) {
            return null;
        }
        carCheckedAt = now;
        long out = stage.car != null ? outAt(stage, now) : RideStage.outAt(car, meetingAt);
        Trip.Leg bus = planned.rides().get(0);
        long walk = planned.legs.get(0).walk ? planned.legs.get(0).seconds() : 0;
        long ready = RideGuide.legTimes(timetable, bus, AppData.freshLiveFeed(), arrivals).from - walk;
        boolean isMissed = out > ready;
        double[] goal = ends;
        Trip other = Planner.withUsualDelays(
                        timetable,
                        Prefs.options(this).withAim(stage.whole.aim),
                        TripActivity.liveTrips(timetable, arrivals),
                        now)
                .onward(new int[] {car.toStop}, new long[] {out + marginFor(stage, out - now)}, goal[2], goal[3], 0);
        if (other == null
                || Rerouter.continuesAs(planned, other)
                || !isMissed && other.arrival() > planned.arrival() - BETTER_BY_SECONDS) {
            return null;
        }
        Reroute change = new Reroute();
        change.from = ride;
        change.isWholeTrip = true;
        change.isForLater = true;
        change.to = stage.whole.withPart(1, other);
        change.title = isMissed
                ? "After the ride you'd miss the " + Names.lineName(timetable, timetable.routeOf(bus.line))
                : "There's an earlier bus after the ride";
        change.text = describeReroute(timetable, other, false);
        return change;
    }

    /** Traffic can still cost time on what is left of the drive. */
    private static long marginFor(RideStage stage, long drive) {
        return stage.car == null || !stage.isInCar
                ? (stage.car != null ? stage.car : stage.nextCar).car.spareSeconds
                : Math.max(60, drive * 15 / 100);
    }

    /** Works out the drive to where the user gets out, from anywhere. Takes a moment. */
    private void prepareDrives() {
        RideStage stage = GuideService.stage;
        double[] goal = ends;
        if (stage != null && stage.car != null && drivesOutOf != stage.car && goal != null) {
            drivesOut = Roads.drives(timetable, RideStage.placeAfter(timetable, stage.car, goal), true);
            drivesOutOf = stage.car;
        }
    }

    /** When the car is where the user gets out. */
    private long outAt(RideStage stage, long now) {
        Trip.Leg car = stage.car;
        if (!stage.isInCar) {
            return RideStage.outAt(car, now);
        }
        double[] here = currentPlace();
        if (here == null || drivesOutOf != car) {
            return Math.max(now, inCarSince + car.seconds());
        }
        // Off the roads that buses take, the share of the way that is left says more.
        double[] out = RideStage.placeAfter(timetable, car, ends);
        double wholeWay = Math.max(1, RideGuide.metresBetween(stage.meetingPlace(timetable), out));
        long share = (long) (car.seconds() * (RideGuide.metresBetween(here, out) / wholeWay));
        return now + Math.min(share, Roads.secondsAt(timetable, drivesOut, here));
    }

    private Reroute findReroute() {
        Trip trip = this.ride;
        RideStage stage = GuideService.stage;
        List<Trip.Leg> rides = trip.rides();
        long now = AppData.now();
        if (stage == null || stage.car != null || currentLeg >= rides.size() || now - reroutedAt < 60) {
            return null;
        }
        Location location = LocationTracker.recentLocation(120);
        LegTracker.LegTimes times =
                RideGuide.legTimes(this.timetable, rides.get(currentLeg), AppData.freshLiveFeed(), arrivals);
        // The bus left without the rider, who was at the stop or never reached it.
        boolean left = connectionMissed || !this.riding && hasLocation && now > times.from + 60;
        Reroute found = findReroute(
                this,
                this.timetable,
                trip,
                currentLeg,
                this.riding,
                left,
                location == null ? null : new double[] {location.getLatitude(), location.getLongitude()},
                arrivals,
                stage.ends,
                now);
        if (found != null && stage.nextCar != null) {
            found.text += UNTIL_THE_CAR;
        }
        if (found != null || connectionMissed) {
            reroutedAt = now;
        }
        connectionMissed = false;
        return found;
    }

    /** Static so that tests can call it without a service. */
    static Reroute findReroute(
            Context found,
            Timetable timetable,
            Trip trip,
            int leg,
            boolean riding,
            boolean left,
            double[] here,
            List<LiveFeed.Eta> etas,
            double[] ends,
            long now) {
        List<Trip.Leg> rides = trip.rides();
        Trip.Leg current = rides.get(leg);
        LiveFeed live = AppData.freshLiveFeed();
        LegTracker.LegTimes currentTimes = RideGuide.legTimes(timetable, current, live, etas);
        Planner.LiveTrips info = TripActivity.liveTrips(timetable, etas);
        String num = Names.lineName(timetable, timetable.routeOf(current.line));
        Reroute change = new Reroute();
        change.from = trip;
        if (riding) {
            // Handled by {@link DelayImpact}.
            return null;
        }
        // A bus that isn't reporting may still come, so leave that decision to the rider.
        if (!left || !currentTimes.gone && !isMissed(currentTimes, now)) {
            return null;
        }
        if (here == null) {
            here = new double[] {timetable.stopLat[current.fromStop] / 1e6, timetable.stopLon[current.fromStop] / 1e6};
        }
        DoorWalks.prepare(timetable, Prefs.options(found).maxWalk, here, new double[] {ends[2], ends[3]});
        Planner planner =
                Planner.withUsualDelays(timetable, Prefs.options(found).withAim(trip.aim), info, now);
        planner.setFreeUntil(Fares.freeUntilAfter(timetable, trip, leg));
        List<Trip> ways = planner.plan(here[0], here[1], ends[2], ends[3], now + 30, false, 1, null);
        if (!ways.isEmpty()) {
            change.to = ways.get(0);
            change.start = here;
        }
        if (change.to == null) {
            return null;
        }
        if (Rerouter.continuesAs(trip, change.to)) {
            return null;
        }
        change.title = "New way: "
                + (currentTimes.gone
                        ? "the " + num + " left at " + IsraelTime.formatTime(currentTimes.from)
                        : "without the " + num);
        change.text = describeReroute(timetable, change.to, false);
        return change;
    }

    /** A bus that isn't reporting only counts as missed when it is long overdue. */
    private static boolean isMissed(LegTracker.LegTimes times, long now) {
        GuideService service = instance;
        return service != null && service.connectionMissed || now > times.from + 1500;
    }

    /** For example "Get off at A at 8:41, then 160 at 8:45. You'd arrive at 9:20." */
    static String describeReroute(Timetable timetable, Trip way, boolean on) {
        StringBuilder text = new StringBuilder();
        List<Trip.Leg> rides = way.rides();
        int firstRide = 0;
        if (on) {
            text.append("Get off at ")
                    .append(Names.stopWithCode(timetable, rides.get(0).toStop))
                    .append(" at ")
                    .append(IsraelTime.formatTime(rides.get(0).to));
            firstRide = 1;
        }
        for (int i = firstRide; i < rides.size(); i++) {
            text.append(text.length() == 0 ? "" : ", then ")
                    .append(Names.lineName(timetable, timetable.routeOf(rides.get(i).line)))
                    .append(" at ")
                    .append(IsraelTime.formatTime(rides.get(i).from))
                    .append(i == firstRide ? " from " + Names.stopWithCode(timetable, rides.get(i).fromStop) : "");
        }
        if (firstRide == rides.size()) {
            text.append(text.length() == 0 ? "Walk" : " and walk");
        }
        return text.append(". You'd arrive at ")
                .append(IsraelTime.formatTime(way.arrival()))
                .append(".")
                .toString();
    }

    private void applyReroute(Reroute change) {
        if (trip != followed || change.from != ride) {
            return;
        }
        if (change.isForLater) {
            replaceTrip(followed, change.to);
            takeStage();
            Prefs.savedRide(this, TripCodec.encode(timetable, trip, destination, ends));
        } else if (change.isWholeTrip) {
            isInCar = false;
            forgetDriver();
            startFrom(change.start);
            replaceTrip(followed, change.to);
            scheduleFollow();
        } else {
            replaceRide(change.to, change.start);
            scheduleFollow();
        }
        alert("alert", notificationBase + 9, change.title, change.text);
    }

    /** Takes another way in place of the buses that are followed now. */
    private void replaceRide(Trip better, double[] start) {
        startFrom(start);
        replaceTrip(followed, stage.with(better));
    }

    /** The walk to the first stop is measured from where the trip starts, so that has to move along. */
    private static void startFrom(double[] start) {
        double[] old = ends;
        if (start != null && old != null) {
            ends = new double[] {start[0], start[1], old[2], old[3]};
        }
    }

    /** Works out which part of the trip is next. */
    private void takeStage() {
        followed = trip;
        stage = RideStage.of(timetable, trip, ends, destination, isInCar);
        ride = stage.ride;
        isInCar = stage.isInCar;
    }

    private boolean hasCarAhead() {
        return stage != null && (stage.nextCar != null || stage.car != null && !stage.isInCar);
    }

    private void forgetDriver() {
        wasDriverCalled = false;
        driverToldAt = 0;
        meetingAt = 0;
    }

    /** Goes on with what is left of the trip after the buses to the car, or after the car. */
    private void goOn() {
        double[] start =
                stage.car == null ? stage.meetingPlace(timetable) : RideStage.placeAfter(timetable, stage.car, ends);
        Trip rest = stage.rest();
        ends = new double[] {start[0], start[1], ends[2], ends[3]};
        riding = false;
        currentRide = null;
        replaceTrip(followed, rest);
        scheduleFollow();
    }

    private void getIn(long now) {
        if (stage.car == null) {
            if (riding) {
                advance(now);
            }
            goOn();
        }
        isInCar = true;
        inCarSince = now;
        takeStage();
        currentRide = new PastRide();
        currentRide.leg = stage.car;
        currentRide.boardedAt = now;
    }

    private void getOut(long now) {
        PastRide finished = currentRide;
        if (finished == null || finished.leg.car == null) {
            finished = new PastRide();
            finished.leg = stage.car;
        }
        finished.leftAt = now;
        List<PastRide> done = new ArrayList<>(pastRides);
        done.add(finished);
        pastRides = done;
        isInCar = false;
        inCarSince = 0;
        forgetDriver();
        goOn();
    }

    private void scheduleFollow() {
        takeStage();
        currentLeg = 0;
        impact = null;
        lastWarning = null;
        impactCheckedAt = 0;
        notificationBase += 100;
        alertsGiven.clear();
        arrivals = null;
        confirmedOnBoard = false;
        trempOffer = null;
        trempCheckedAt = 0;
        guide = null;
        Prefs.savedRide(this, TripCodec.encode(timetable, trip, destination, ends));
        if (!ride.rides().isEmpty() && riding && ride.legs.get(0).walk) {
            riding = false;
        }
    }

    private float metresFromStop(int stop) {
        Location here = LocationTracker.recentLocation(90);
        if (here == null) {
            return Float.NaN;
        }
        float[] distance = new float[1];
        Location.distanceBetween(
                here.getLatitude(),
                here.getLongitude(),
                timetable.stopLat[stop] / 1e6,
                timetable.stopLon[stop] / 1e6,
                distance);
        return distance[0];
    }

    void check() {
        if (!alive) {
            return;
        }
        if (trip != followed) {
            if (trip == null || previousTrip != followed) {
                stopSelf();
                return;
            }
            scheduleFollow();
        }
        List<Trip.Leg> rides = ride.rides();
        long now = AppData.now();
        double[] here = currentPlace();
        Location at = LocationTracker.recentLocation(90);
        LiveFeed live = AppData.freshLiveFeed();
        if (stage.car != null) {
            checkCar(here, at, now);
            return;
        }
        if (currentLeg < rides.size()) {
            Trip.Leg leg = rides.get(currentLeg);
            LegTracker.LegTimes times = RideGuide.legTimes(timetable, leg, live, arrivals);
            float on = metresFromStop(leg.fromStop);
            float off = metresFromStop(leg.toStop);
            if (!Float.isNaN(on) && on < 150) {
                confirmedOnBoard = true;
            }
            boolean moving = at != null && at.hasSpeed() && at.getSpeed() > 4;
            // On board if the bus has left and so has the phone, or if the phone is moving along the route.
            if (!riding
                    && !Float.isNaN(on)
                    && on > 250
                    && times.from <= now + 90
                    && here != null
                    && (confirmedOnBoard && (times.gone || now > times.from + 45) || moving)
                    && RideGuide.isMovingAlong(
                            timetable, leg, here, moving && at.hasBearing() ? at.getBearing() : -1)) {
                riding = true;
            }
            if (!riding && confirmedOnBoard && here == null && now > times.from + 120) {
                riding = true;
            }
            if (!riding && !hasLocation && here == null && now > times.from + 45) {
                riding = true;
            }
            if (riding) {
                int passed = RideGuide.stopPassed(
                        timetable, timetable.linePattern[leg.line], leg.board, leg.alight, here, now, leg, times);
                boolean near = passed >= leg.alight - 1 && (off < 1200 || times.to - now < 120)
                        || off < 500 && passed >= leg.alight - 2
                        || here == null && times.to - now < 60;
                if (near && !alertsGiven.contains("off" + currentLeg)) {
                    nearestToStop = Float.MAX_VALUE;
                }
                nearestToStop = Float.isNaN(off) ? nearestToStop : Math.min(nearestToStop, off);
                boolean isPastStop = off > 900 && off > nearestToStop + 500;
                if (near && alertsGiven.add("off" + currentLeg)) {
                    alert(
                            "alert",
                            notificationBase + 40 + currentLeg,
                            "Get off at the next stop",
                            Names.stopWithCode(timetable, leg.toStop)
                                    + (currentLeg + 1 < rides.size()
                                            ? ". Then "
                                                    + Names.lineName(
                                                            timetable,
                                                            timetable.routeOf(rides.get(currentLeg + 1).line))
                                                    + " from "
                                                    + Names.stopWithCode(timetable, rides.get(currentLeg + 1).fromStop)
                                            : ""));
                }
                if (off < 90 && passed >= leg.alight - 2
                        || alertsGiven.contains("off" + currentLeg) && isPastStop && now > times.to - 60
                        || now > times.to + (here == null ? 60 : 900)) {
                    advance(now);
                    riding = false;
                    confirmedOnBoard = false;
                    arrivals = null;
                }
            }
        }
        recordBoarding(now);
        estimateDelay(here, at, now);
        RideGuide guide = RideGuide.at(
                timetable,
                Prefs.options(this),
                ride,
                currentLeg,
                riding,
                here,
                live,
                arrivals,
                stage.ends,
                stage.name,
                Prefs.alertMinutes(this),
                now);
        this.guide = guide;
        if (stage.nextCar != null) {
            boolean isThere = currentLeg >= rides.size() && here == null && now > ride.arrival() + 60;
            if (guide.kind == RideGuide.ARRIVED || isThere) {
                goOn();
                alert("alert", notificationBase + 6, "Meet the driver here", stageSummary());
                check();
                return;
            }
            boolean isDriving =
                    currentLeg >= rides.size() && isDrivingAwayFrom(stage.meetingPlace(timetable), here, at);
            if (!isDriving || drivingSince == 0) {
                drivingSince = now;
            }
            // Before the driver is due, it's more likely the bus, a moment before it stops or past the stop.
            if (now - drivingSince >= 60 && now > stage.nextCar.from - 180) {
                getIn(drivingSince);
                check();
                return;
            }
            keepDriverInformed(guide, now);
        }
        if (guide.kind == RideGuide.ARRIVED) {
            if (alertsGiven.add("there")) {
                alert("alert", notificationBase + 95, "You're there", destination);
            }
            finishRide();
            return;
        }
        if (currentLeg >= rides.size()
                ? now > guide.arrival + 2700 || here == null && now > ride.arrival() + 900
                : now > followed.arrival() + OVERDUE_SECONDS) {
            finishRide();
            return;
        }
        saveProgress(now);
        showProgress(guide, now);
        if (currentLeg >= rides.size() || riding) {
            return;
        }
        alertBeforeBus(guide, live, now);
    }

    private void showProgress(RideGuide guide, long now) {
        isPayTime = isPayTime(guide, now);
        alert(
                "trip",
                1,
                guide.headline
                        + (guide.kind == RideGuide.WAIT || guide.kind == RideGuide.LEAVE
                                ? guide.live ? "  ● live" : "  ○ timetable"
                                : ""),
                guide.detail
                        + (guide.warning == null ? "" : ". " + guide.warning)
                        + (guide.isWalkGuessed ? ". " + RideGuide.GUESSED_WALK : "")
                        + (hasLocation || !LocationTracker.isAllowed(this) ? "" : ". Tap so it can see where you are"));
    }

    private void alertBeforeBus(RideGuide guide, LiveFeed live, long now) {
        Trip.Leg leg = ride.rides().get(currentLeg);
        LegTracker.LegTimes times = RideGuide.legTimes(timetable, leg, live, arrivals);
        String num = Names.lineName(timetable, timetable.routeOf(leg.line));
        long in = times.from - now;
        if (currentLeg == 0 && guide.kind == RideGuide.WALK && now < times.from && alertsGiven.add("leave")) {
            if (!confirmedOnBoard) {
                alert(
                        "alert",
                        notificationBase + 8,
                        "Time to leave for the " + num,
                        guide.detail + (guide.isWalkGuessed ? ". " + RideGuide.GUESSED_WALK : ""));
            }
        }
        if (guide.kind == RideGuide.IN_CAR) {
            if (metresFromStop(leg.fromStop) < 1500 && alertsGiven.add("car")) {
                alert(
                        "alert",
                        notificationBase + 7,
                        "Get out soon",
                        Names.stopWithCode(timetable, leg.fromStop)
                                + ", then the "
                                + num
                                + " at "
                                + IsraelTime.formatTime(times.from));
            }
            return;
        }
        if (in < PAY_FROM_SECONDS && in > -30 && alertsGiven.add("on" + currentLeg)) {
            alert(
                    "alert",
                    notificationBase + 10 + currentLeg,
                    "The " + num + (in < 60 ? " is arriving" : " comes in " + Names.formatMinutes(in)),
                    "Get on at "
                            + Names.stopWithCode(timetable, leg.fromStop)
                            + (times.live
                                    ? " (live, scheduled " + IsraelTime.formatTime(times.from - times.delay) + ")"
                                    : " (timetable only)"),
                    true);
        }
        MissChance.Doubt doubt = MissChance.doubtAbout(timetable, live, leg.line, leg.trip, leg.day, times.live, now);
        if (doubt != null && doubt.isStrong() && now > times.from + 180 && alertsGiven.add("silent" + currentLeg)) {
            alert(
                    "alert",
                    notificationBase + 80 + currentLeg,
                    "The " + num + " hasn't shown up",
                    doubt.text + " Tap, then I missed it, for another way.");
        }
    }

    private static boolean isDrivingAwayFrom(double[] place, double[] here, Location at) {
        return here != null
                && at != null
                && at.hasSpeed()
                && at.getSpeed() > DRIVING_SPEED
                && RideGuide.metresBetween(here, place) > 300;
    }

    /** Follows the user from the place to meet the driver to where they get out. */
    private void checkCar(double[] here, Location at, long now) {
        Trip.Leg car = stage.car;
        if (!isInCar
                && (here == null ? now > car.from + 120 : isDrivingAwayFrom(stage.meetingPlace(timetable), here, at))) {
            getIn(now);
        }
        long out = outAt(stage, now);
        if (isInCar && car.toStop >= 0) {
            int metres = here == null ? -1 : RideGuide.metresBetween(here, RideStage.placeAfter(timetable, car, ends));
            boolean isStopped = at != null && (!at.hasSpeed() || at.getSpeed() < 2);
            if (metres < 0 ? now > out + car.car.spareSeconds : metres < 120 && isStopped) {
                getOut(now);
                check();
                return;
            }
            if (metres >= 0 && metres < 1500 && alertsGiven.add("car")) {
                alert(
                        "alert",
                        notificationBase + 7,
                        "Get out soon",
                        Names.stopWithCode(timetable, car.toStop) + afterCar());
            }
        }
        RideGuide guide = RideGuide.atCar(timetable, stage, here, out, now);
        if (isInCar) {
            guide.next = afterCar().replaceFirst("^, then", "Then");
        }
        GuideService.guide = guide;
        boolean isThere = guide.kind == RideGuide.ARRIVED;
        if (isThere && alertsGiven.add("there")) {
            alert("alert", notificationBase + 95, "You're there", destination);
        }
        if (isThere
                || now > followed.arrival() + OVERDUE_SECONDS
                || isInCar && car.toStop < 0 && here == null && now > guide.arrival + 900) {
            finishRide();
            return;
        }
        saveProgress(now);
        showProgress(guide, now);
    }

    /** For example ", then the 160 at 15:20", or empty if the car goes to the destination. */
    private String afterCar() {
        List<Trip.Leg> rides = ride.rides();
        if (stage.car.toStop < 0) {
            return "";
        }
        if (rides.isEmpty()) {
            return ", then walk " + Names.formatMinutes(Math.max(60, ride.seconds())) + " to " + stage.name;
        }
        Trip.Leg bus = rides.get(0);
        return ", then the "
                + Names.lineName(timetable, timetable.routeOf(bus.line))
                + " at "
                + IsraelTime.formatTime(RideGuide.legTimes(timetable, bus, AppData.freshLiveFeed(), arrivals).from)
                + (bus.fromStop == stage.car.toStop ? "" : " from " + Names.stopWithCode(timetable, bus.fromStop));
    }

    private String stageSummary() {
        Trip.Leg car = stage.car;
        return stage.meetingName(timetable) + ", about " + IsraelTime.formatTime(Math.max(AppData.now(), car.from));
    }

    /**
     * Says when the driver has to set off, and when the user will be there at another time than the
     * driver expects.
     */
    private void keepDriverInformed(RideGuide guide, long now) {
        Trip.Leg car = stage.nextCar;
        meetingAt = guide.arrival;
        long late = meetingAt - car.from;
        String where = Names.stopWithCode(timetable, car.fromStop);
        String when = IsraelTime.formatTime(meetingAt);
        boolean isMissed = !car.car.isFlexible && late >= 60;
        guide.next += (guide.next.length() == 0 ? "The" : ". The")
                + (isMissed ? " driver is there about " : " driver meets you there about ")
                + IsraelTime.formatTime(isMissed ? car.from : Math.max(meetingAt, car.from));
        guide.arrival = stage.arrivalAfter(car, RideStage.outAt(car, meetingAt));
        if (!car.car.isFlexible) {
            if (isMissed) {
                guide.warning = "You'd miss the driver by " + Names.formatMinutes(late) + ". Ask them to wait";
                if (alertsGiven.add("driver")) {
                    alert(
                            "alert",
                            notificationBase + 5,
                            "You may miss the driver",
                            "You'd be at " + where + " at " + when + ", and the car passes around "
                                    + IsraelTime.formatTime(car.from) + ".");
                }
            }
            return;
        }
        if (driverToldAt == 0) {
            driverToldAt = car.from;
        }
        boolean isNews = Math.abs(meetingAt - driverToldAt) >= NEWS_FOR_DRIVER_SECONDS;
        if (!wasDriverCalled && car.car.secondsToMeet > 0 && now >= meetingAt - car.car.secondsToMeet - 60) {
            wasDriverCalled = true;
            driverToldAt = meetingAt;
            alert(
                    "alert",
                    notificationBase + 5,
                    "The driver should set off now",
                    "You'll be at " + where + " at " + when + ". It's about "
                            + Names.formatMinutes(car.car.secondsToMeet) + " for them.");
        } else if (isNews) {
            driverToldAt = meetingAt;
            alert(
                    "alert",
                    notificationBase + 5,
                    "Tell the driver you'll be there at " + when,
                    where + ", "
                            + (wasDriverCalled
                                    ? ""
                                    : "so they should set off at "
                                            + IsraelTime.formatTime(meetingAt - car.car.secondsToMeet) + ", ")
                            + Names.formatMinutes(Math.abs(late)) + (late > 0 ? " later" : " earlier")
                            + " than planned.");
        }
    }

    /** Derives the delay of a bus that isn't reporting from the phone's position. */
    private void estimateDelay(double[] here, Location at, long now) {
        List<Trip.Leg> rides = ride.rides();
        if (!riding || currentLeg >= rides.size() || here == null || at == null) {
            return;
        }
        Trip.Leg leg = rides.get(currentLeg);
        if (RideGuide.legTimes(timetable, leg, AppData.freshLiveFeed(), arrivals).live) {
            return;
        }
        int pattern = timetable.linePattern[leg.line];
        double[] place = RunFinder.project(
                timetable,
                pattern,
                Timetable.toX(here[1]),
                Timetable.toY(here[0]),
                120,
                at.hasBearing() && at.hasSpeed() && at.getSpeed() > 4 ? at.getBearing() : -1);
        if (place == null || place[0] < leg.board || place[0] >= leg.alight) {
            return;
        }
        int segment = (int) place[0];
        long due = IsraelTime.midnight(leg.day)
                + timetable.departure(leg.trip, segment)
                + (long) (place[1]
                        * (timetable.arrival(leg.trip, segment + 1) - timetable.departure(leg.trip, segment)));
        long delay = Math.max(-300, Math.min(5400, now - due));
        // A route can pass the same place twice, so a large jump has to be seen twice.
        if (Math.abs(delay - leg.delay) > 420 && Math.abs(delay - estimatedDelayAt) > 180) {
            estimatedDelayAt = delay;
            return;
        }
        estimatedDelayAt = delay;
        if (Math.abs(delay - leg.delay) >= 45) {
            leg.delay = (int) delay;
        }
    }

    private void finishRide() {
        trip = null;
        stage = null;
        impact = null;
        forgetRide(this);
        stopSelf();
    }

    /** Riders pay as they get on, so this lasts from when the bus is close until shortly after it leaves. */
    private static boolean isPayTime(RideGuide guide, long now) {
        return guide.bus != null
                && guide.kind != RideGuide.IN_CAR
                && guide.nextAt - now < PAY_FROM_SECONDS
                && now - guide.nextAt < PAY_UNTIL_SECONDS;
    }

    private void alert(String channel, int id, String title, String text) {
        alert(channel, id, title, text, id == 1 && isPayTime);
    }

    private void alert(String channel, int id, String title, String text, boolean canPay) {
        Notification notification = buildNotification(channel, title, text, canPay);
        if (id == 1) {
            currentNotification = notification;
        } else {
            alertCount++;
        }
        getSystemService(NotificationManager.class).notify(id, notification);
    }

    private Notification buildNotification(String channel, String title, String text) {
        return buildNotification(channel, title, text, false);
    }

    private Notification buildNotification(String channel, String title, String text, boolean canPay) {
        Trip trip = followed;
        double[] goal = ends;
        PendingIntent open = trip == null || timetable == null || goal == null
                ? PendingIntent.getActivity(
                        this,
                        0,
                        new Intent(this, MainActivity.class)
                                .setAction(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER),
                        PendingIntent.FLAG_IMMUTABLE)
                : Notifications.activityIntent(this, 50, GoActivity.intent(this, trip, destination, goal));
        PendingIntent stop = Alarms.pendingIntent(this, Wake.END_RIDE);
        Notification.Builder builder = new Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setStyle(new Notification.BigTextStyle().bigText(text));
        Notification.Action pay = canPay ? Notifications.payAction(this) : null;
        if (pay != null) {
            builder.addAction(pay);
        }
        if (channel.equals("trip")) {
            builder.setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .addAction(new Notification.Action.Builder(null, "End ride", stop).build());
        } else if (impact != null && impact.better != null && text.equals(impact.text)) {
            builder.setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_NAVIGATION)
                    .addAction(new Notification.Action.Builder(
                                    null, "Take this way", Alarms.pendingIntent(this, Wake.TAKE_BETTER_WAY))
                            .build());
        } else {
            builder.setAutoCancel(true).setCategory(Notification.CATEGORY_NAVIGATION);
        }
        return builder.build();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        alive = false;
        if (instance == this) {
            instance = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        location.stop();
        AppData.MAIN_THREAD.removeCallbacks(followLoop);
        if (trip == followed) {
            trip = null;
            stage = null;
        }
    }
}

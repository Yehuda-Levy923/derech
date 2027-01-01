package com.derech.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The ride in progress: the current step in large type, and actions for when things go wrong. */
public class GoActivity extends BaseActivity {
    private SwipeLayout swipeArea;
    // Step the user swiped to, or -1 for the current one.
    private int shownStep = -1;
    private int seenAlerts = GuideService.alertCount;
    private Trip stepsTrip;
    private boolean rightToLeft;
    private TileMap map;
    private Trip drawnTrip;
    private boolean fitted;
    private double centredLat;
    private double centredLon;

    private RideStep.RideSteps steps;

    private boolean permissionAsked;

    static Intent intent(Context context, Trip trip, String to, double[] ends) {
        return new Intent(context, GoActivity.class)
                .putExtra("keep", TripCodec.encode(AppData.timetable, trip, to, ends))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    @Override
    void onTimetableReady(Bundle state) {
        if (GuideService.trip == null && !GuideService.resuming && !GuideService.hasSavedRide(this)) {
            showEnded();
            return;
        }
        if (GuideService.trip == null) {
            GuideService.resume(this);
        }
        Ui.Page screen = ui.screen(
                this,
                "To " + (GuideService.trip == null ? GuideService.savedDestination(this) : GuideService.destination));
        screen.bar.addView(ui.secondaryButton("End ride", view -> {
            GuideService.end(this);
            openMain();
        }));
        rightToLeft = TextUtils.getLayoutDirectionFromLocale(Locale.getDefault()) == View.LAYOUT_DIRECTION_RTL;
        swipeArea = new SwipeLayout(this, rightToLeft);
        swipeArea.listener = new SwipeLayout.Listener() {
            @Override
            public boolean canGo(int by) {
                return targetStep(by) >= 0;
            }

            @Override
            public void onSwipe(int by) {
                showStep(targetStep(by));
            }
        };
        screen.list.addView(swipeArea);
        map = new TileMap(this);
        map.listener = new TileMap.Listener() {
            @Override
            public void onTap(TileMap.Marker marker, double lat, double lon) {
                MapActivity.requestedPlan = GuideService.trip;
                MapActivity.ends = GuideService.ends;
                if (MapActivity.requestedPlan != null) {
                    open(MapActivity.class, "made", timetable.builtAt);
                }
            }

            @Override
            public void onMoved() {}
        };
        screen.list.addView(map, Ui.params(-1, ui.dp(360)));
        render();
    }

    /** Shown when opened from a notification after the ride has ended. */
    private void showEnded() {
        String savedRide = getIntent().getStringExtra("keep");
        TripCodec.SavedTrip saved = TripCodec.decode(timetable, savedRide);
        if (saved != null && saved.trip.arrival() > AppData.now()) {
            startActivity(new Intent(this, TripActivity.class)
                    .putExtra("keep", savedRide)
                    .putExtra("from", "where you were"));
        } else {
            openMain();
        }
        finish();
    }

    private void openMain() {
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    @Override
    long refreshInterval() {
        return 3000;
    }

    @Override
    void refresh() {
        if (swipeArea != null) {
            GuideService.onAppVisible(this);
            redraw(this::render);
        }
    }

    /** Index of the step {@code by} places away, or -1. */
    private int targetStep(int by) {
        int index = steps == null ? -1 : (shownStep < 0 ? steps.currentIndex : shownStep) + by;
        return steps == null || index < 0 || index >= steps.steps.size() ? -1 : index;
    }

    private void showStep(int index) {
        shownStep = steps == null || index == steps.currentIndex ? -1 : index;
        fitted = false;
        render();
    }

    @Override
    public void onBackPressed() {
        if (shownStep >= 0) {
            showStep(-1);
        } else {
            super.onBackPressed();
        }
    }

    private View stepCounter(int index, int total, String say) {
        LinearLayout row = ui.row();
        TextView[] arrows = new TextView[2];
        for (int i = 0; i < 2; i++) {
            int by = i == 0 == rightToLeft ? 1 : -1;
            boolean can = targetStep(by) >= 0;
            arrows[i] = ui.iconButton(
                    i == 0 ? "‹" : "›",
                    by < 0 ? "The step before" : "The next step",
                    can
                            ? view -> {
                                if (targetStep(by) >= 0) {
                                    showStep(targetStep(by));
                                    swipeArea.slideIn(by > 0 == rightToLeft ? -1 : 1);
                                }
                            }
                            : null);
            arrows[i].setAlpha(can ? 1 : 0.25f);
        }
        TextView arrow = ui.text(
                "Step " + (index + 1) + " of " + total + say,
                16,
                say.length() == 0 ? ui.MUTED : ui.ON_ACCENT,
                Ui.MEDIUM);
        arrow.setGravity(Gravity.CENTER);
        row.addView(arrows[0]);
        row.addView(arrow, Ui.fillWeight());
        row.addView(arrows[1]);
        if (say.length() > 0) {
            row.setBackgroundColor(ui.ACCENT);
            for (TextView each : arrows) {
                each.setTextColor(ui.ON_ACCENT);
            }
        }
        return row;
    }

    private void renderOtherStep(RideStep step, int index, int total) {
        swipeArea.addView(stepCounter(index, total, step.done ? ": done" : ": still to come"));
        LinearLayout header = ui.column();
        ui.pad(header, 16, 14, 16, 14);
        header.addView(ui.text(step.headline, 28, ui.MUTED, Ui.BOLD));
        if (step.bus != null) {
            LinearLayout row = ui.row();
            row.addView(ui.lineBadge(timetable, timetable.routeOf(step.bus.line), 20));
            if (step.markerColor > 0) {
                row.addView(
                        ui.text(
                                step.markerColor == 1 ? "● live" : "○ timetable only",
                                15,
                                step.markerColor == 1 ? ui.LIVE : ui.MUTED,
                                Ui.MEDIUM),
                        ui.wrapContent(10, 0, 0, 0));
            }
            header.addView(row, ui.fillWidth(0, 10, 0, 0));
        }
        header.addView(ui.text(step.detail, 19, ui.INK, Ui.REGULAR), ui.fillWidth(0, 8, 0, 0));
        if (step.warning != null) {
            header.addView(ui.text(step.warning, 17, ui.WARN, Ui.MEDIUM), ui.fillWidth(0, 6, 0, 0));
        }
        if (step.next.length() > 0) {
            header.addView(ui.text(step.next, 16, ui.MUTED, Ui.REGULAR), ui.fillWidth(0, 6, 0, 0));
        }
        swipeArea.addView(header);
        RideGuide guide = GuideService.guide;
        swipeArea.addView(
                ui.primaryButton("Back to now" + (guide == null ? "" : ": " + guide.headline), view -> showStep(-1)),
                ui.fillWidth(16, 0, 16, 12));
    }

    private void render() {
        if (swipeArea.isHeld) {
            return;
        }
        Trip trip = GuideService.trip;
        RideGuide guide = GuideService.guide;
        RideStage stage = GuideService.stage;
        swipeArea.removeAllViews();
        if (trip == null && GuideService.resuming) {
            swipeArea.addView(ui.pad(ui.text("Picking your ride up again…", 24, ui.INK, Ui.BOLD), 16, 24, 16, 24));
            map.setVisibility(View.GONE);
            return;
        }
        map.setVisibility(View.VISIBLE);
        if (trip == null) {
            swipeArea.addView(ui.pad(
                    ui.text(
                            guide != null && guide.kind == RideGuide.ARRIVED ? "You're there" : "This ride has ended",
                            32,
                            ui.INK,
                            Ui.BOLD),
                    16,
                    24,
                    16,
                    16));
            swipeArea.addView(
                    ui.primaryButton("Where to next?", view -> {
                        MainActivity.repeatSearch(Prefs.Place.currentLocation(), null);
                        openMain();
                    }),
                    ui.fillWidth(16, 0, 16, 16));
            map.setVisibility(View.GONE);
            return;
        }
        if (guide == null || stage == null) {
            swipeArea.addView(ui.pad(ui.text("Finding where you are…", 24, ui.INK, Ui.BOLD), 16, 24, 16, 24));
            drawTripOnMap(trip);
            return;
        }
        long now = AppData.now();
        int leg = GuideService.currentLeg();
        steps = RideStep.stepsOf(
                timetable,
                stage,
                leg,
                GuideService.isRiding(),
                GuideService.pastRides,
                GuideService.currentRide,
                AppData.freshLiveFeed(),
                GuideService.currentArrivals(),
                now);
        // An alert or a reroute is about the current step, so go back to it.
        if (seenAlerts != GuideService.alertCount
                || stepsTrip != null && stepsTrip != trip
                || shownStep >= steps.steps.size()
                || shownStep == steps.currentIndex) {
            if (shownStep >= 0) {
                fitted = false;
            }
            shownStep = -1;
        }
        seenAlerts = GuideService.alertCount;
        stepsTrip = trip;
        if (shownStep >= 0) {
            renderOtherStep(steps.steps.get(shownStep), shownStep, steps.steps.size());
            drawTripOnMap(trip);
            return;
        }
        swipeArea.addView(stepCounter(steps.currentIndex, steps.steps.size(), ""));
        LinearLayout header = ui.column();
        ui.pad(header, 16, 4, 16, 14);
        boolean act = guide.kind == RideGuide.GET_OFF || guide.kind == RideGuide.WALK || guide.warning != null;
        header.addView(ui.text(guide.headline, 34, act ? ui.ACCENT : ui.INK, Ui.BOLD));
        if (guide.bus != null) {
            LinearLayout row = ui.row();
            row.addView(ui.lineBadge(timetable, timetable.routeOf(guide.bus.line), 20));
            row.addView(
                    ui.text(guide.live ? "● live" : "○ timetable only", 15, guide.live ? ui.LIVE : ui.MUTED, Ui.MEDIUM),
                    ui.wrapContent(10, 0, 0, 0));
            header.addView(row, ui.fillWidth(0, 10, 0, 0));
        }
        header.addView(ui.text(guide.detail, 19, ui.INK, Ui.REGULAR), ui.fillWidth(0, 8, 0, 0));
        if (guide.isWalkGuessed) {
            header.addView(ui.text(RideGuide.GUESSED_WALK, 17, ui.WARN, Ui.MEDIUM), ui.fillWidth(0, 6, 0, 0));
        }
        if (guide.warning != null) {
            header.addView(ui.text(guide.warning, 17, ui.WARN, Ui.MEDIUM), ui.fillWidth(0, 6, 0, 0));
        }
        if (guide.next.length() > 0) {
            header.addView(ui.text(guide.next, 16, ui.MUTED, Ui.REGULAR), ui.fillWidth(0, 6, 0, 0));
        }
        swipeArea.addView(header);
        DelayImpact impact = GuideService.impact;
        if (impact != null) {
            LinearLayout titles = ui.column();
            titles.setBackgroundColor(ui.SURFACE);
            ui.pad(titles, 16, 12, 16, 12);
            titles.addView(ui.text(impact.title, 18, ui.WARN, Ui.BOLD));
            titles.addView(ui.text(impact.text, 16, ui.INK, Ui.REGULAR), ui.fillWidth(0, 4, 0, 0));
            if (impact.better != null) {
                titles.addView(
                        ui.primaryButton("Take this way", view -> {
                            GuideService.acceptBetterWay();
                            render();
                        }),
                        ui.fillWidth(0, 10, 0, 0));
            }
            swipeArea.addView(titles, ui.fillWidth(0, 0, 0, 2));
        }
        LinearLayout buttons = ui.row();
        buttons.setBackgroundColor(ui.SURFACE);
        ui.pad(buttons, 16, 10, 16, 10);
        buttons.addView(
                ui.text("Arrive " + IsraelTime.formatTime(guide.arrival), 22, ui.INK, Ui.BOLD), Ui.fillWeight());
        buttons.addView(
                ui.text("in " + Names.formatMinutes(Math.max(60, guide.arrival - now)), 17, ui.MUTED, Ui.MEDIUM));
        swipeArea.addView(buttons);

        if (!notificationsAllowed()) {
            missingPermissionRow("Notifications are off, so you won't be told when to get off.", view -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                } catch (RuntimeException e) {
                    Ui.toast(this, "Turn them on in Android's settings, under Derech");
                }
            });
        }
        if (!LocationTracker.isAllowed(this)) {
            missingPermissionRow("Location is off, so this goes by the timetable and live buses.", view -> {
                if (!permissionAsked) {
                    permissionAsked = true;
                    LocationTracker.requestPermission(this, 5);
                    return;
                }
                try {
                    startActivity(new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                } catch (RuntimeException e) {
                    Ui.toast(this, "Turn it on in Android's settings, under Derech");
                }
            });
        }
        Tremp.Offer offer = GuideService.trempOffer;
        boolean canWait = guide.kind == RideGuide.WAIT || guide.kind == RideGuide.LEAVE || stage.car != null;
        if (offer != null && offer.until > now && canWait) {
            swipeArea.addView(
                    TrempSheet.offerRow(this, ui, timetable, offer, stage.ride, stage.ends, stage.name, now, false),
                    ui.fillWidth(16, 12, 16, 0));
        }

        List<View> actions = new ArrayList<>();
        boolean riding = GuideService.isRiding();
        if (guide.target != null && (guide.kind == RideGuide.WALK || guide.kind == RideGuide.LAST_WALK)) {
            actions.add(ui.primaryButton("Walking directions", view -> openWalkingDirections(guide.target)));
        }
        if (guide.bus != null && !riding) {
            if (guide.kind != RideGuide.IN_CAR) {
                if (guide.nextAt < now + 600) {
                    actions.add(ui.secondaryButton("I'm on it", view -> {
                        GuideService.boarded();
                        render();
                    }));
                }
                if (guide.nextAt < now + 600) {
                    actions.add(ui.secondaryButton("I missed it", view -> {
                        GuideService.missedBus();
                        Ui.toast(this, "Looking for the next best way…");
                    }));
                }
            }
        }
        if (stage.isInCar) {
            if (stage.car.toStop >= 0) {
                actions.add(ui.secondaryButton("I got out", view -> {
                    GuideService.gotOut();
                    render();
                }));
            }
        } else if (stage.car != null || stage.nextCar != null) {
            if (!riding) {
                actions.add(ui.secondaryButton("I'm in the car", view -> {
                    GuideService.gotIn();
                    render();
                }));
            }
            actions.add(ui.secondaryButton("No ride after all", view -> {
                GuideService.goWithoutCar();
                Ui.toast(this, "Looking for the best way by bus…");
            }));
        } else if (riding) {
            actions.add(ui.secondaryButton("I'm getting a ride", view -> getALiftLater()));
        } else if (guide.bus != null) {
            actions.add(ui.secondaryButton("I got a ride", view -> gotALift()));
        }
        if (GuideService.isEstimatedOnBoard()) {
            actions.add(ui.secondaryButton("I missed it", view -> {
                GuideService.missedBus();
                Ui.toast(this, "Looking for the next best way…");
            }));
        }
        if (riding) {
            actions.add(ui.secondaryButton("I got off", view -> {
                GuideService.leftBus();
                render();
            }));
        }
        actions.add(ui.secondaryButton("All the steps", view -> {
            double[] ends = GuideService.ends;
            startActivity(TripActivity.intentFor(
                    this,
                    timetable,
                    trip,
                    Prefs.Place.currentLocation(),
                    new Prefs.Place(GuideService.destination, "", ends[2], ends[3]),
                    ends));
        }));
        LinearLayout buttonRow = null;
        for (int i = 0; i < actions.size(); i++) {
            boolean wide = actions.get(i) instanceof TextView
                    && ((TextView) actions.get(i)).getText().toString().startsWith("Walking");
            if (wide) {
                swipeArea.addView(actions.get(i), ui.fillWidth(16, 12, 16, 0));
                buttonRow = null;
                continue;
            }
            if (buttonRow == null || buttonRow.getChildCount() == 2) {
                buttonRow = ui.row();
                swipeArea.addView(buttonRow, ui.fillWidth(16, buttonRow == null || i < 3 ? 8 : 2, 16, 0));
            }
            LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -1, 1);
            if (buttonRow.getChildCount() == 1) {
                half.leftMargin = ui.dp(2);
            }
            buttonRow.addView(actions.get(i), half);
        }
        View gap = new View(this);
        swipeArea.addView(gap, Ui.params(-1, ui.dp(12)));
        drawTripOnMap(trip);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] got) {
        GuideService.onAppVisible(this);
        render();
    }

    private boolean notificationsAllowed() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) {
            return false;
        }
        NotificationChannel channel = manager.getNotificationChannel("alert");
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private void missingPermissionRow(String message, View.OnClickListener onTap) {
        LinearLayout row = ui.row();
        ui.pad(row, 16, 10, 16, 0);
        row.addView(ui.text(message, 15, ui.WARN, Ui.MEDIUM), Ui.fillWeight());
        row.addView(ui.secondaryButton("Turn on", onTap), ui.wrapContent(10, 0, 0, 0));
        swipeArea.addView(row);
    }

    private void openWalkingDirections(double[] target) {
        try {
            startActivity(new Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(String.format(Locale.US, "google.navigation:q=%.6f,%.6f&mode=w", target[0], target[1]))));
        } catch (RuntimeException e) {
            try {
                Places.openInMaps(this, target[0], target[1]);
            } catch (RuntimeException e2) {
                Ui.toast(this, "No maps app found");
            }
        }
    }

    private void gotALift() {
        Location location = LocationTracker.recentLocation(300);
        double[] ends = GuideService.ends;
        if (location == null || ends == null) {
            Ui.toast(this, "Still finding where you are");
            return;
        }
        planLift(new double[] {location.getLatitude(), location.getLongitude()}, null);
    }

    /** Adds a ride to the bus that the user is on. */
    private void getALiftLater() {
        RideStage stage = GuideService.stage;
        int leg = GuideService.currentLeg();
        if (stage == null || leg >= stage.ride.rides().size()) {
            return;
        }
        Trip.Leg bus = stage.ride.rides().get(leg);
        planLift(new double[] {timetable.stopLat[bus.fromStop] / 1e6, timetable.stopLon[bus.fromStop] / 1e6}, bus);
    }

    private void planLift(double[] origin, Trip.Leg bus) {
        double[] ends = GuideService.ends;
        LiftActivity.from = Prefs.Place.currentLocation();
        LiftActivity.origin = origin;
        LiftActivity.when = AppData.now();
        LiftActivity.arriveBy = false;
        LiftActivity.to = new Prefs.Place(GuideService.destination, "", ends[2], ends[3]);
        LiftActivity.other();
        LiftActivity.bus = bus;
        open(LiftActivity.class);
    }

    private void drawTripOnMap(Trip trip) {
        Location location = LocationTracker.recentLocation(300);
        if (drawnTrip != trip) {
            drawnTrip = trip;
            fitted = false;
        }
        map.markers.clear();
        map.tracks.clear();
        map.labels.clear();
        IntList all = new IntList(256);
        MapActivity.drawPlan(map, timetable, ui, trip, GuideService.ends, all);
        LiveFeed live = AppData.freshLiveFeed();
        for (Trip.Leg leg : trip.rides()) {
            int color = Names.operatorColor(timetable, timetable.routeOf(leg.line));
            map.markers.add(new TileMap.Marker(
                            timetable.stopLat[leg.fromStop] / 1e6,
                            timetable.stopLon[leg.fromStop] / 1e6,
                            color,
                            2,
                            null,
                            null)
                    .withStopCode(timetable.stopCode[leg.fromStop]));
            map.markers.add(new TileMap.Marker(
                            timetable.stopLat[leg.toStop] / 1e6,
                            timetable.stopLon[leg.toStop] / 1e6,
                            color,
                            2,
                            null,
                            null)
                    .withStopCode(timetable.stopCode[leg.toStop]));
            LiveFeed.Bus bus = live == null ? null : live.busOn(leg.trip, leg.day);
            if (bus != null && bus.lat != 0) {
                map.markers.add(new TileMap.Marker(
                        bus.lat, bus.lon, color, 1, Names.lineName(timetable, timetable.routeOf(leg.line)), null));
            }
        }
        if (shownStep >= 0) {
            // Show the whole step once, then leave the map to the user.
            if (!fitted) {
                fitted = true;
                RideStep step = this.steps.steps.get(shownStep);
                IntList points = new IntList(8);
                for (int coordinate : step.mapPoints) {
                    points.add(timetable.stopLat[coordinate]);
                    points.add(timetable.stopLon[coordinate]);
                }
                if (step.mapEnd != null) {
                    points.add((int) Math.round(step.mapEnd[0] * 1e6));
                    points.add((int) Math.round(step.mapEnd[1] * 1e6));
                }
                if (points.size == 2) {
                    map.moveTo(points.items[0] / 1e6, points.items[1] / 1e6, 16);
                } else {
                    map.fitTo(points.trim());
                }
            }
            if (location != null) {
                map.userLat = location.getLatitude();
                map.userLon = location.getLongitude();
                map.userAccuracy = location.getAccuracy();
            }
            map.invalidate();
            return;
        }
        if (location != null) {
            map.userLat = location.getLatitude();
            map.userLon = location.getLongitude();
            map.userAccuracy = location.getAccuracy();
        }
        // Follow the user until the map is moved by hand.
        if (!fitted) {
            fitted = true;
            if (location != null) {
                map.moveTo(location.getLatitude(), location.getLongitude(), 15);
                centredLat = map.lat;
                centredLon = map.lon;
            } else {
                map.fitTo(all.trim());
            }
        } else if (location != null && Math.abs(map.lat - centredLat) < 1e-6 && Math.abs(map.lon - centredLon) < 1e-6) {
            map.moveTo(location.getLatitude(), location.getLongitude(), map.zoom);
            centredLat = map.lat;
            centredLon = map.lon;
        }
        map.invalidate();
    }
}

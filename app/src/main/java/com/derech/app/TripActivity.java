package com.derech.app;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A planned trip step by step, with live times and alternatives. */
public class TripActivity extends BaseActivity {
    private static final LinkedHashMap<Integer, OpenTrip> OPEN_TRIPS = new LinkedHashMap<>();
    private static int nextId;

    private Prefs.Place from;
    private Prefs.Place to;
    private double[] ends;
    private Trip ride;
    private Ui.Page screen;
    private LinearLayout page;
    private TileMap map;
    private List<LiveFeed.Eta> arrivals;
    private boolean loading;
    private boolean footpathsLoading;
    private boolean onBoard;
    private final Set<Integer> openLegs = new HashSet<>();

    // The best alternative if each ride is missed, and the times it was worked out for.
    private Trip[] alternatives;
    private long[] alternativesFor;

    private boolean permissionAsked;

    private static final class OpenTrip {
        Timetable timetable;
        Trip trip;
        Prefs.Place from;
        Prefs.Place to;
        double[] ends;
    }

    /** Set on the intent if no other way arrives sooner. */
    static final String SOONEST = "soonest";

    static Intent intentFor(
            Context context, Timetable timetable, Trip trip, Prefs.Place from, Prefs.Place to, double[] ends) {
        OpenTrip opened = new OpenTrip();
        opened.timetable = timetable;
        opened.trip = trip;
        opened.from = from;
        opened.to = to;
        opened.ends = ends;
        OPEN_TRIPS.put(++nextId, opened);
        if (OPEN_TRIPS.size() > 40) {
            OPEN_TRIPS.remove(OPEN_TRIPS.keySet().iterator().next());
        }
        return new Intent(context, TripActivity.class)
                .putExtra("id", nextId)
                .putExtra("keep", TripCodec.encode(timetable, trip, to.fullName(), ends))
                .putExtra("from", from.name);
    }

    /**
     * Opens a trip from a notification, possibly after the app was closed. {@code then} is "again",
     * "guide" or null.
     */
    static Intent intent(Context context, Trip trip, Prefs.Place from, Prefs.Place to, double[] ends, String then) {
        Intent intent = new Intent(context, TripActivity.class)
                .putExtra("keep", TripCodec.encode(AppData.timetable, trip, to.fullName(), ends))
                .putExtra("from", from.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (then != null) {
            intent.putExtra("then", then);
        }
        return intent.setData(Uri.parse("derech:trip/" + trip.departure() + "/" + then));
    }

    @Override
    void onTimetableReady(Bundle state) {
        OpenTrip opened = OPEN_TRIPS.get(getIntent().getIntExtra("id", -1));
        if (opened != null && opened.timetable == timetable) {
            ride = opened.trip;
            from = opened.from;
            to = opened.to;
            ends = opened.ends;
        } else {
            TripCodec.SavedTrip saved = TripCodec.decode(timetable, getIntent().getStringExtra("keep"));
            if (saved == null) {
                Ui.toast(this, "That trip is not in the current timetable");
                startActivity(new Intent(this, MainActivity.class));
                finish();
                return;
            }
            ride = saved.trip;
            ends = saved.ends;
            from = new Prefs.Place(getIntent().getStringExtra("from"), "", ends[0], ends[1]);
            to = new Prefs.Place(saved.name, "", ends[2], ends[3]);
        }
        if (GuideService.trip != null
                && TripCodec.encode(timetable, GuideService.trip, to.name, ends)
                        .equals(TripCodec.encode(timetable, ride, to.name, ends))) {
            ride = GuideService.trip;
        }
        screen = ui.screen(this, "To " + to.name);
        screen.bar.addView(ui.iconButton("↗", "Share this trip", view -> share()));
        page = ui.column();
        map = new TileMap(this);
        map.listener = new TileMap.Listener() {
            @Override
            public void onTap(TileMap.Marker marker, double lat, double lon) {
                openMap();
            }

            @Override
            public void onMoved() {}
        };
        screen.list.addView(map, Ui.params(-1, ui.dp(200)));
        screen.list.addView(page);
        showTrip();
        render();
        loadFootpaths();
        String then = state == null ? getIntent().getStringExtra("then") : null;
        if ("guide".equals(then) || "aboard".equals(then)) {
            onBoard = then.equals("aboard");
            startGuide();
        } else if ("again".equals(then)) {
            searchAgain();
        }
    }

    private void showTrip() {
        Footpaths.applyToTrip(timetable, Prefs.options(this), ride, ends);
        map.markers.clear();
        map.tracks.clear();
        map.labels.clear();
        IntList all = new IntList(256);
        MapActivity.drawPlan(map, timetable, ui, ride, ends, all);
        for (Trip.Leg leg : ride.rides()) {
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
        }
        map.fitTo(all.trim());
    }

    private void loadFootpaths() {
        if (!Prefs.useFootpaths(this)) {
            return;
        }
        Trip was = ride;
        Timetable timetable = this.timetable;
        Footpaths.EXECUTOR.execute(() -> {
            if (!Footpaths.requestFor(timetable, Collections.singletonList(was), ends, true, 8)) {
                return;
            }
            Footpaths.apply(timetable);
            AppData.onMainThread(() -> redraw(() -> {
                if (ride == was) {
                    showTrip();
                    render();
                }
            }));
        });
    }

    private void replaceTrip(Trip trip) {
        ride = trip;
        loadFootpaths();
        alternatives = null;
        openLegs.clear();
        showTrip();
        render();
    }

    private void openMap() {
        MapActivity.requestedPlan = ride;
        MapActivity.ends = ends;
        open(MapActivity.class, "made", timetable.builtAt);
    }

    @Override
    void refresh() {
        if (ride == null) {
            return;
        }
        if (GuideService.previousTrip == ride && GuideService.trip != null) {
            // The trip was replaced in the meantime.
            ends = GuideService.ends == null ? ends : GuideService.ends;
            replaceTrip(GuideService.trip);
        }
        if (loading) {
            return;
        }
        loading = true;
        long now = AppData.now();
        runInBackground(
                () -> {
                    if (ride.departure() - now < 7200 && ride.arrival() > now) {
                        AppData.refreshLiveFeed();
                        List<Integer> codes = new ArrayList<>();
                        for (Trip.Leg leg : ride.rides()) {
                            if (leg.from - now < 5400 && leg.to > now - 600) {
                                codes.add(timetable.stopCode[leg.fromStop]);
                                codes.add(timetable.stopCode[leg.toStop]);
                            }
                        }
                        arrivals = codes.isEmpty() ? null : AppData.arrivalsAt(codes);
                    }
                    AppData.onMainThread(() -> redraw(this::render));
                    loadAlternatives(now);
                },
                () -> {
                    loading = false;
                    render();
                });
    }

    /** Bus positions corrected by arrival predictions. */
    static Planner.LiveTrips liveTrips(Timetable timetable, List<LiveFeed.Eta> etas) {
        LiveFeed live = AppData.freshLiveFeed();
        return etas == null || etas.isEmpty() ? live : LiveFeed.withArrivals(timetable, live, etas);
    }

    private void loadAlternatives(long now) {
        Trip trip = this.ride;
        int count = trip.legs.size();
        Trip[] newAlternatives =
                alternatives != null && alternatives.length == count ? alternatives.clone() : new Trip[count];
        long[] newKeys = alternatives != null && alternativesFor != null && alternativesFor.length == count
                ? alternativesFor.clone()
                : new long[count];
        LiveFeed live = AppData.freshLiveFeed();
        Planner.LiveTrips info = Math.abs(trip.departure() - now) < 7200 || trip.departure() < now
                ? liveTrips(timetable, arrivals)
                : null;
        for (int i = 0; i < count && !isDestroyed(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            if (!leg.isBus() || isBeforeCar(trip, i)) {
                continue;
            }
            LegTracker.LegTimes times = RideGuide.legTimes(timetable, leg, live, arrivals);
            if (times.gone || times.from < now || Math.abs(newKeys[i] - times.from) < 60) {
                continue;
            }
            Trip best = null;
            for (Trip candidate : new Planner(timetable, Prefs.options(this).withAim(Planner.FAST), info, times.from)
                    .plan(
                            timetable.stopLat[leg.fromStop] / 1e6,
                            timetable.stopLon[leg.fromStop] / 1e6,
                            ends[2],
                            ends[3],
                            times.from + 60,
                            false,
                            1,
                            null)) {
                if (best == null || candidate.arrival() < best.arrival()) {
                    best = candidate;
                }
            }
            newAlternatives[i] = best;
            newKeys[i] = times.from;
        }
        if (trip == this.ride) {
            alternatives = newAlternatives;
            alternativesFor = newKeys;
        }
    }

    private static boolean isBeforeCar(Trip trip, int index) {
        for (int i = index + 1; i < trip.legs.size(); i++) {
            if (trip.legs.get(i).car != null) {
                return true;
            }
        }
        return false;
    }

    private void render() {
        page.removeAllViews();
        long now = AppData.now();
        LiveFeed live = AppData.freshLiveFeed();
        List<LegTracker.LegTimes> times = new ArrayList<>();
        for (Trip.Leg leg : ride.legs) {
            times.add(!leg.isBus() ? null : RideGuide.legTimes(timetable, leg, live, arrivals));
        }
        long leave = ride.departure();
        long arrive = ride.arrival();
        int firstLeg = ride.legs.get(0).walk ? 1 : 0;
        int lastLeg = ride.legs.size() - (ride.legs.get(ride.legs.size() - 1).walk ? 2 : 1);
        if (firstLeg < times.size() && times.get(firstLeg) != null) {
            leave = times.get(firstLeg).from - (firstLeg == 1 ? ride.legs.get(0).seconds() : 0);
        }
        if (lastLeg >= 0 && times.get(lastLeg) != null) {
            arrive = times.get(lastLeg).to
                    + (lastLeg < ride.legs.size() - 1
                            ? ride.legs.get(lastLeg + 1).seconds()
                            : 0);
        }
        LinearLayout header = ui.column();
        ui.pad(header, 16, 14, 16, 10);
        header.addView(
                ui.text(IsraelTime.formatTime(leave) + " – " + IsraelTime.formatTime(arrive), 26, ui.INK, Ui.MEDIUM));
        long in = leave - now;
        String price = Fares.label(this, timetable, ride);
        String sub = Names.formatMinutes(arrive - leave)
                + describeRides()
                + (price.length() == 0 ? "" : ", " + price)
                + (ride.walkMetres() < 15
                        ? ""
                        : ", "
                                + Names.formatMinutes(Math.max(60, ride.walkSeconds()))
                                + " walking ("
                                + Names.formatDistance(ride.walkMetres())
                                + ")");
        header.addView(ui.small(sub));
        if (in > -60 && in < 7200) {
            header.addView(
                    ui.text(
                            in < 60 ? "Leave now" : "Leave in " + Names.formatMinutes(in),
                            16,
                            in < 180 ? ui.BAD : ui.INK,
                            Ui.MEDIUM),
                    ui.fillWidth(0, 6, 0, 0));
        } else if (IsraelTime.dayOf(leave) != IsraelTime.dayOf(now)) {
            header.addView(
                    ui.text(Names.formatDate(IsraelTime.dayOf(leave), IsraelTime.dayOf(now)), 16, ui.INK, Ui.MEDIUM),
                    ui.fillWidth(0, 6, 0, 0));
        }
        page.addView(header);

        if (in > 300 && in < 7200 && getIntent().getBooleanExtra(SOONEST, false)) {
            header.addView(ui.small("Leaving sooner won't get you there earlier."));
        }

        // Check whether the transfers still hold with live times.
        String broken = null;
        String left = null;
        // The first bus has just left, so the user may be on it.
        boolean unsure = false;
        long at = 0;
        boolean first = true;
        for (int i = 0; i < ride.legs.size(); i++) {
            Trip.Leg leg = ride.legs.get(i);
            if (leg.walk) {
                at += first ? 0 : leg.seconds();
                continue;
            }
            if (leg.car != null) {
                long late = at - leg.from;
                if (broken == null && !first && !leg.car.isFlexible && late >= 60 && now < at) {
                    broken = "The live times say you'd miss the driver at "
                            + Names.stopWithCode(timetable, leg.fromStop)
                            + " by "
                            + Names.formatMinutes(late)
                            + ".";
                }
                at = RideStage.outAt(leg, at);
                first = false;
                continue;
            }
            LegTracker.LegTimes legNow = times.get(i);
            if (broken == null && !first && legNow.from < at && now < legNow.from + 60) {
                broken = "The live times say you'd miss the "
                        + Names.lineName(timetable, timetable.routeOf(leg.line))
                        + " at "
                        + Names.stopWithCode(timetable, leg.fromStop)
                        + " by "
                        + Names.formatMinutes(Math.max(60, at - legNow.from))
                        + ".";
            }
            if (first && (legNow.gone || now > legNow.from + 60) && now < legNow.to && now - legNow.from < 600) {
                unsure = true;
                if (legNow.gone && now - legNow.from < 300) {
                    left = "The "
                            + Names.lineName(timetable, timetable.routeOf(leg.line))
                            + " has already left "
                            + Names.stopWithCode(timetable, leg.fromStop)
                            + ".";
                }
            }
            at = legNow.to;
            first = false;
        }
        if (broken == null) {
            broken = left;
        }
        if (broken != null) {
            LinearLayout warning = ui.column();
            warning.setBackgroundColor(ui.SURFACE);
            ui.pad(warning, 14, 12, 14, 12);
            warning.addView(ui.text(broken, 16, ui.BAD, Ui.MEDIUM));
            warning.addView(
                    ui.primaryButton(
                            footpathsLoading
                                    ? "Working it out…"
                                    : unsure ? "I'm on it: best way on" : "Find the best way from here",
                            view -> planOnward()),
                    ui.fillWidth(0, 10, 0, 0));
            if (unsure) {
                TextView statusText = ui.secondaryButton("I missed it", view -> searchAgain());
                ui.tappable(statusText, ui.BG, view -> searchAgain());
                warning.addView(statusText, ui.fillWidth(0, 8, 0, 0));
            }
            page.addView(warning, ui.fillWidth(16, 0, 16, 12));
        }
        if (ride.rideCount() > 0 || !ride.cars().isEmpty()) {
            boolean soon = leave - now > 150;
            boolean on = GuideService.trip == ride;
            // Following hours in advance would only drain the battery.
            boolean far = leave - now > 7200;
            if (arrive > now && (on || !far)) {
                page.addView(
                        ui.primaryButton(
                                on
                                        ? "Your ride is on: open it"
                                        : unsure || currentRide(times, now) >= 0
                                                ? "I'm on it: start ride"
                                                : "Start ride",
                                view -> {
                                    onBoard = GuideService.trip != ride
                                            && ride.rideCount() > 0
                                            && currentRide(legTimes()) == firstRideIndex();
                                    startGuide();
                                }),
                        ui.fillWidth(16, 0, 16, 8));
            }
            if (soon && !on) {
                boolean set = LeaveService.isWatching(this, timetable, ride, to.name, ends);
                View.OnClickListener onTap = view -> toggleLeaveAlert();
                String warningText = set
                        ? "Leave alert is on, tap to turn off"
                        : far ? "Tell me when to leave" : "Only tell me when to leave";
                page.addView(
                        far && !set ? ui.primaryButton(warningText, onTap) : ui.secondaryButton(warningText, onTap),
                        ui.fillWidth(16, 0, 16, 12));
            }
            if (broken == null && currentRide(times, now) >= 0) {
                page.addView(
                        ui.secondaryButton(
                                footpathsLoading ? "Working it out…" : "Is there a better way from here?",
                                view -> planOnward()),
                        ui.fillWidth(16, 0, 16, 12));
            }
        }
        if (live == null && AppData.liveProblem != null && Math.abs(in) < 7200) {
            page.addView(ui.pad(
                    ui.text(AppData.liveProblem + ". Showing the timetable.", 14, ui.WARN, Ui.REGULAR), 16, 0, 16, 10));
        }
        page.addView(ui.divider());

        at = 0;
        first = true;
        for (int i = 0; i < ride.legs.size(); i++) {
            Trip.Leg leg = ride.legs.get(i);
            if (leg.walk) {
                addWalk(leg, i, first, times, at);
                if (!first) {
                    at += leg.seconds();
                }
                continue;
            }
            if (leg.car != null) {
                addCar(leg);
                at = leg.to;
                first = false;
                continue;
            }
            addRide(leg, i, times, first, at, now);
            at = times.get(i).to;
            first = false;
        }
        boolean isGuess = !ride.cars().isEmpty();
        LinearLayout lastRow = ui.row();
        ui.pad(lastRow, 16, 14, 16, 14);
        TextView arrivalText = ui.text(IsraelTime.formatTime(arrive), 17, ui.INK, Ui.MEDIUM);
        arrivalText.setMinWidth(ui.timeColumnWidth(78));
        lastRow.addView(arrivalText);
        lastRow.addView(ui.text(to.name, 17, ui.INK, Ui.MEDIUM), Ui.fillWeight());
        page.addView(lastRow);
        if (isGuess) {
            page.addView(ui.pad(ui.small("The drive is an estimate without traffic."), 16, 0, 16, 14));
        }
    }

    private void addCar(Trip.Leg leg) {
        LinearLayout card = ui.column();
        ui.pad(card, 16, 12, 16, 12);
        LinearLayout in = ui.column();
        in.addView(ui.text(
                leg.fromStop < 0 && from.isCurrentLocation
                        ? "Get in the car where you are"
                        : "Get in the car at "
                                + (leg.fromStop < 0 ? from.name : Names.stopWithCode(timetable, leg.fromStop)),
                17,
                ui.INK,
                Ui.MEDIUM));
        if (leg.car.isFlexible && leg.car.secondsToMeet > 0) {
            in.addView(ui.text(
                    "The driver sets off at " + IsraelTime.formatTime(leg.from - leg.car.secondsToMeet),
                    16,
                    ui.ACCENT,
                    Ui.MEDIUM));
        }
        in.addView(ui.small("About " + Names.formatMinutes(Math.max(60, leg.seconds())) + " in the car"));
        card.addView(timeRow(leg.from, in));
        if (leg.toStop >= 0) {
            TextView out = ui.text("Get out at " + Names.stopWithCode(timetable, leg.toStop), 17, ui.INK, Ui.MEDIUM);
            card.addView(timeRow(leg.to, out), ui.fillWidth(0, 10, 0, 0));
        }
        page.addView(card);
        page.addView(ui.divider());
    }

    private View timeRow(long at, View view) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        TextView time = ui.text(IsraelTime.formatTime(at), 17, ui.INK, Ui.MEDIUM);
        time.setMinWidth(ui.timeColumnWidth(78));
        row.addView(time);
        row.addView(view, Ui.fillWeight());
        return row;
    }

    private void addWalk(Trip.Leg leg, int index, boolean first, List<LegTracker.LegTimes> times, long at) {
        boolean last = index == ride.legs.size() - 1;
        if (!first && !last && leg.metres < 15) {
            // Transfers at the same stop are shown with the next ride.
            return;
        }
        LinearLayout row = ui.row();
        ui.pad(row, 16, 10, 16, 10);
        LegTracker.LegTimes next = index + 1 < times.size() ? times.get(index + 1) : null;
        long start = first ? (next == null ? leg.from : next.from - leg.seconds()) : at;
        TextView label = ui.text(IsraelTime.formatTime(start), 17, ui.INK, Ui.REGULAR);
        label.setMinWidth(ui.timeColumnWidth(78));
        row.addView(label);
        LinearLayout texts = ui.column();
        String where = last ? to.fullName() : Names.stopWithCode(timetable, leg.toStop);
        if (last && leg.metres < 15) {
            return;
        }
        boolean isGuess = Footpaths.isGuess(timetable, leg, ends);
        texts.addView(ui.body("Walk " + (isGuess ? "about " : "") + Names.formatMinutes(Math.max(60, leg.seconds()))
                + " to " + where));
        if (isGuess) {
            texts.addView(ui.text("A straight-line guess. The real walk can be longer.", 14, ui.WARN, Ui.MEDIUM));
        }
        texts.addView(ui.small(Names.formatDistance(leg.metres) + ", tap for walking directions"));
        row.addView(texts, Ui.fillWeight());
        double lat = last ? ends[2] : timetable.stopLat[leg.toStop] / 1e6;
        double lon = last ? ends[3] : timetable.stopLon[leg.toStop] / 1e6;
        ui.tappable(row, 0, view -> {
            Uri directions = Uri.parse(String.format(Locale.US, "google.navigation:q=%.6f,%.6f&mode=w", lat, lon));
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, directions));
            } catch (RuntimeException e) {
                try {
                    Places.openInMaps(this, lat, lon);
                } catch (RuntimeException e2) {
                    Ui.toast(this, "No maps app found");
                }
            }
        });
        page.addView(row);
        page.addView(ui.divider());
    }

    private void addRide(Trip.Leg leg, int index, List<LegTracker.LegTimes> times, boolean first, long at, long now) {
        LegTracker.LegTimes legNow = times.get(index);
        int pat = timetable.linePattern[leg.line];
        int route = timetable.routeOf(leg.line);
        LinearLayout card = ui.column();
        ui.pad(card, 16, 12, 16, 12);
        if (!first) {
            long spare = legNow.from - at;
            boolean bad = spare < 0;
            boolean tight = spare < Math.max(90, Prefs.changeSeconds(this) - 20);
            String status = bad
                    ? "Missed by " + Names.formatMinutes(Math.max(60, -spare))
                    : spare < 60
                            ? "Less than a minute to change"
                            : Names.formatMinutes(spare) + " to change" + (tight ? ", tight" : "");
            int previous = index - 1;
            while (ride.legs.get(previous).walk) {
                previous--;
            }
            boolean isAfterCar = ride.legs.get(previous).car != null;
            if (isAfterCar && !bad) {
                status = Names.formatMinutes(Math.max(60, spare)) + " to spare after the ride";
            }
            if (!bad && !isAfterCar && now < legNow.from) {
                previous = index - 1;
                long walk = 0;
                while (ride.legs.get(previous).walk) {
                    walk += ride.legs.get(previous--).seconds();
                }
                double miss = MissChance.chanceOfMissing(
                        timetable,
                        AppData.usualDelays,
                        ride.legs.get(previous),
                        times.get(previous),
                        (int) walk,
                        leg,
                        legNow,
                        now);
                status += ". " + MissChance.describe(miss);
                tight |= miss >= 0.2;
            }
            card.addView(
                    ui.text(
                            status,
                            14,
                            bad ? ui.BAD : tight ? ui.WARN : ui.MUTED,
                            bad || tight ? Ui.MEDIUM : Ui.REGULAR),
                    ui.fillWidth(IsraelTime.twelveHour ? 94 : 78, 0, 0, 6));
        }
        LinearLayout header = ui.row();
        header.setGravity(Gravity.TOP);
        header.addView(timeView(legNow.from, legNow.live, legNow.from - legNow.delay));
        LinearLayout texts = ui.column();
        LinearLayout boardRow = ui.row();
        boardRow.addView(ui.lineBadge(timetable, route, 18));
        boardRow.addView(
                ui.oneLine(ui.text("to " + Names.destination(timetable, pat), 16, ui.INK, Ui.MEDIUM)),
                ui.wrapContent(10, 0, 0, 0));
        texts.addView(boardRow);
        String platform = timetable.text(timetable.stopPlatform[leg.fromStop]);
        texts.addView(
                ui.text("Get on at " + Names.stopName(timetable, leg.fromStop), 16, ui.INK, Ui.REGULAR),
                ui.fillWidth(0, 6, 0, 0));
        texts.addView(ui.small("Stop "
                + timetable.stopCode[leg.fromStop]
                + (platform.length() > 0 ? ", platform " + platform : "")
                + ", "
                + Names.lineDescription(timetable, route)));
        String price = legPrice(index);
        if (price.length() > 0) {
            texts.addView(ui.text(price, 15, ui.INK, Ui.MEDIUM), ui.fillWidth(0, 3, 0, 0));
        }
        String stopsText;
        int col = ui.MUTED;
        if (legNow.gone) {
            stopsText = "● Live, on its way, " + RowViews.describeDelay(legNow.delay);
            col = ui.LIVE;
        } else if (legNow.live) {
            long in = legNow.from - now;
            stopsText = "● Live, "
                    + (in < 3600 ? (in < 60 ? "due now, " : "in " + Names.formatMinutes(in) + ", ") : "")
                    + RowViews.describeDelay(legNow.delay);
            col = ui.LIVE;
            if (legNow.bus != null && legNow.bus.passed >= 0) {
                int stopsAway = leg.board - legNow.bus.passed - 1;
                stopsText += stopsAway == 0
                        ? ", yours is its next stop"
                        : stopsAway == 1 ? ", 1 stop away" : ", " + stopsAway + " stops away";
            }
        } else {
            boolean soon = legNow.from - now < 1800 && legNow.to > now;
            stopsText = "○ Scheduled only";
            if (soon) {
                col = ui.WARN;
            }
        }
        texts.addView(ui.text(stopsText, 14, col, legNow.live ? Ui.MEDIUM : Ui.REGULAR), ui.fillWidth(0, 4, 0, 0));
        MissChance.Doubt doubt = MissChance.doubtAbout(
                timetable, AppData.freshLiveFeed(), leg.line, leg.trip, leg.day, legNow.live, now);
        if (doubt != null) {
            texts.addView(
                    ui.text(doubt.text, 14, doubt.isStrong() ? ui.WARN : ui.MUTED, Ui.REGULAR),
                    ui.fillWidth(0, 2, 0, 0));
        }
        String usualDelay =
                legNow.live ? null : RowViews.usualDelayText(timetable, leg.line, leg.trip, leg.day, leg.board);
        if (usualDelay != null) {
            texts.addView(ui.small(usualDelay));
        }
        header.addView(texts, Ui.fillWeight());
        ui.tappable(
                header,
                0,
                view -> open(StopActivity.class, "code", timetable.stopCode[leg.fromStop], "stop", leg.fromStop));
        card.addView(header);

        int stops = leg.alight - leg.board;
        boolean open = openLegs.contains(index);
        TextView moreButton = ui.text(
                (stops == 1 ? "1 stop" : stops + " stops")
                        + ", "
                        + Names.formatMinutes(legNow.to - legNow.from)
                        + (open ? "  ▴" : "  ▾"),
                15,
                ui.ACCENT,
                Ui.MEDIUM);
        moreButton.setGravity(Gravity.CENTER_VERTICAL);
        moreButton.setMinHeight(ui.dp(44));
        ui.pad(moreButton, IsraelTime.twelveHour ? 94 : 78, 0, 0, 0);
        ui.tappable(moreButton, 0, view -> {
            if (!openLegs.remove(index)) {
                openLegs.add(index);
            }
            render();
        });
        card.addView(moreButton);
        if (open) {
            long mid = IsraelTime.midnight(leg.day);
            for (int position = leg.board + 1; position < leg.alight; position++) {
                LinearLayout stopRow = ui.row();
                ui.pad(stopRow, 0, 4, 0, 4);
                TextView stopTime = ui.small(IsraelTime.formatTime(
                        mid + timetable.arrival(leg.trip, position) + (legNow.live ? legNow.delay : 0)));
                stopTime.setMinWidth(ui.timeColumnWidth(78));
                stopRow.addView(stopTime);
                stopRow.addView(
                        ui.text(
                                Names.stopWithCode(timetable, timetable.stopAt(pat, position)),
                                14,
                                legNow.bus != null && position <= legNow.bus.passed ? ui.MUTED : ui.INK,
                                Ui.REGULAR),
                        Ui.fillWeight());
                card.addView(stopRow);
            }
            card.addView(
                    ui.secondaryButton(
                            "Every stop and departure",
                            view -> open(
                                    RunActivity.class,
                                    "line",
                                    leg.line,
                                    "trip",
                                    leg.trip,
                                    "day",
                                    leg.day,
                                    "at",
                                    leg.board,
                                    "made",
                                    timetable.builtAt)),
                    ui.fillWidth(IsraelTime.twelveHour ? 94 : 78, 6, 0, 8));
        }
        LinearLayout footer = ui.row();
        footer.setGravity(Gravity.TOP);
        footer.addView(timeView(
                legNow.to, legNow.live, IsraelTime.midnight(leg.day) + timetable.arrival(leg.trip, leg.alight)));
        LinearLayout alightTexts = ui.column();
        alightTexts.addView(ui.text("Get off at " + Names.stopName(timetable, leg.toStop), 16, ui.INK, Ui.REGULAR));
        String off = timetable.text(timetable.stopPlatform[leg.toStop]);
        alightTexts.addView(ui.small("Stop "
                + timetable.stopCode[leg.toStop]
                + (off.length() > 0 ? ", platform " + off : "")
                + (leg.alight - 1 > leg.board
                        ? ", right after " + Names.stopWithCode(timetable, timetable.stopAt(pat, leg.alight - 1))
                        : "")));
        footer.addView(alightTexts, Ui.fillWeight());
        card.addView(footer);
        Trip back = alternatives != null && index < alternatives.length ? alternatives[index] : null;
        if (back != null && now < legNow.from) {
            long end = ride.arrival();
            long more = back.arrival()
                    - (times.get(lastRideIndex()) == null
                            ? end
                            : times.get(lastRideIndex()).to + (end - ride.legs.get(lastRideIndex()).to));
            String missText = "If you miss it: ";
            if (back.rideCount() == 0) {
                missText += "walk";
            } else {
                Trip.Leg nextRide = back.rides().get(0);
                missText += Names.lineName(timetable, timetable.routeOf(nextRide.line))
                        + " at "
                        + IsraelTime.formatTime(nextRide.from)
                        + (nextRide.live ? " live" : "")
                        + (nextRide.fromStop == leg.fromStop
                                ? ""
                                : " from " + Names.stopWithCode(timetable, nextRide.fromStop))
                        + (back.rideCount() > 1 ? " and " + (back.rideCount() - 1) + " more" : "");
            }
            missText += ". You'd arrive "
                    + IsraelTime.formatTime(back.arrival())
                    + (more >= 60 ? ", " + Names.formatMinutes(more) + " later" : ", no later")
                    + ".  ›";
            TextView missLabel = ui.text(missText, 14, ui.ACCENT, Ui.REGULAR);
            missLabel.setMinHeight(ui.dp(44));
            missLabel.setGravity(Gravity.CENTER_VERTICAL);
            ui.pad(missLabel, IsraelTime.twelveHour ? 94 : 78, 4, 0, 0);
            ui.tappable(
                    missLabel,
                    0,
                    view -> startActivity(intentFor(this, timetable, back, from, to, new double[] {
                        timetable.stopLat[leg.fromStop] / 1e6, timetable.stopLon[leg.fromStop] / 1e6, ends[2], ends[3]
                    })));
            card.addView(missLabel);
        } else if (now < legNow.from) {
            card.addView(
                    ui.small("If you miss it: " + laterDepartures(leg, now)),
                    ui.fillWidth(IsraelTime.twelveHour ? 94 : 78, 8, 0, 0));
        }
        page.addView(card);
        page.addView(ui.divider());
    }

    private String describeRides() {
        int buses = ride.rideCount();
        long inCar = 0;
        for (Trip.Leg leg : ride.cars()) {
            inCar += leg.seconds();
        }
        if (inCar > 0) {
            return (buses == 0 ? "" : buses == 1 ? ", 1 bus" : ", " + buses + " buses") + ", "
                    + Names.formatMinutes(Math.max(60, inCar)) + " by car";
        }
        return buses == 0 ? " on foot" : buses == 1 ? ", 1 ride" : ", " + buses + " rides";
    }

    /** What a ride adds to the price of a trip that has several. */
    private String legPrice(int index) {
        int profile = Prefs.fareProfile(this);
        Fares.Price price = profile == Fares.HIDDEN || ride.rideCount() < 2 ? null : Fares.priceOf(timetable, ride);
        return price == null || price.total(profile) == 0 ? "" : Fares.describeLeg(price, index, profile);
    }

    private View timeView(long at, boolean live, long sched) {
        LinearLayout column = ui.column();
        column.setMinimumWidth(ui.timeColumnWidth(78));
        column.addView(ui.text(IsraelTime.formatTime(at), 17, live ? ui.LIVE : ui.INK, Ui.MEDIUM));
        column.addView(ui.text(live ? IsraelTime.formatTime(sched) + " sched." : "sched.", 12, ui.MUTED, Ui.REGULAR));
        return column;
    }

    /** The next departures of the line that also reach the alighting stop. */
    private String laterDepartures(Trip.Leg leg, long now) {
        Lines.Line line = lines.lines.get(lines.byPattern[timetable.linePattern[leg.line]]);
        List<Integer> pats = new ArrayList<>();
        for (int pattern : line.patterns) {
            boolean on = false;
            for (int k = 0; k < timetable.patternLength(pattern); k++) {
                if (timetable.stopAt(pattern, k) == leg.fromStop) {
                    on = true;
                } else if (on && timetable.stopAt(pattern, k) == leg.toStop) {
                    pats.add(pattern);
                    break;
                }
            }
        }
        long sched = IsraelTime.midnight(leg.day) + timetable.departure(leg.trip, leg.board);
        StringBuilder text = new StringBuilder();
        int n = 0;
        for (Lines.Departure departure : lines.departuresOn(pats, leg.fromStop, leg.day, null, null, now)) {
            if (departure.scheduled <= sched) {
                continue;
            }
            if (n++ == 3) {
                break;
            }
            text.append(text.length() == 0 ? "" : ", ").append(IsraelTime.formatTime(departure.scheduled));
        }
        return n == 0
                ? "no more " + Names.lineName(timetable, timetable.routeOf(leg.line)) + " today"
                : "the next "
                        + Names.lineName(timetable, timetable.routeOf(leg.line))
                        + (n == 1 ? " is " : "s are ")
                        + text;
    }

    private int lastRideIndex() {
        int index = ride.legs.size() - 1;
        while (index > 0 && !ride.legs.get(index).isBus()) {
            index--;
        }
        return index;
    }

    private List<LegTracker.LegTimes> legTimes() {
        List<LegTracker.LegTimes> times = new ArrayList<>();
        LiveFeed live = AppData.freshLiveFeed();
        for (Trip.Leg leg : ride.legs) {
            times.add(!leg.isBus() ? null : RideGuide.legTimes(timetable, leg, live, arrivals));
        }
        return times;
    }

    private int currentRide(List<LegTracker.LegTimes> times) {
        return currentRide(times, AppData.now());
    }

    private int firstRideIndex() {
        int index = 0;
        while (!ride.legs.get(index).isBus()) {
            index++;
        }
        return index;
    }

    /** The ride the user should be on by now, or -1. */
    private int currentRide(List<LegTracker.LegTimes> times, long now) {
        for (int i = 0; i < ride.legs.size(); i++) {
            LegTracker.LegTimes legNow = times.get(i);
            if (legNow != null && now < legNow.to && (legNow.gone || !legNow.live && now > legNow.from + 45)) {
                return i;
            }
        }
        return -1;
    }

    private void planOnward() {
        if (footpathsLoading) {
            return;
        }
        long now = AppData.now();
        LiveFeed live = AppData.freshLiveFeed();
        List<LegTracker.LegTimes> times = new ArrayList<>();
        for (Trip.Leg leg : ride.legs) {
            times.add(!leg.isBus() ? null : RideGuide.legTimes(timetable, leg, live, arrivals));
        }
        int rideIndex = currentRide(times, now);
        if (rideIndex < 0) {
            searchAgain();
            return;
        }
        footpathsLoading = true;
        render();
        Trip was = ride;
        Trip[] found = {null};
        // The buses up to the car, if there is one still to come.
        boolean isToCar = isBeforeCar(was, rideIndex);
        RideStage stage = isToCar ? RideStage.of(timetable, was, ends, to.name, false) : null;
        double[] goal = isToCar ? stage.meetingPlace(timetable) : new double[] {ends[2], ends[3]};
        runInBackground(
                () -> {
                    found[0] = Rerouter.fromBus(
                            timetable,
                            Prefs.options(this),
                            liveTrips(timetable, arrivals),
                            was,
                            rideIndex,
                            times.get(rideIndex),
                            goal,
                            now);
                    if (isToCar && found[0] != null) {
                        found[0] = stage.with(found[0]);
                    }
                },
                () -> {
                    footpathsLoading = false;
                    if (ride != was) {
                        return;
                    }
                    if (found[0] == null) {
                        Ui.toast(this, "No other way found from this bus");
                        render();
                        return;
                    }
                    if (Rerouter.continuesAs(was, found[0])) {
                        Ui.toast(this, "This is still the best way");
                        render();
                        return;
                    }
                    GuideService.replaceTrip(was, found[0]);
                    replaceTrip(found[0]);
                    Ui.toast(this, "New way from the bus you're on");
                });
    }

    private void searchAgain() {
        boolean here = LocationTracker.isAllowed(this);
        MainActivity.repeatSearch(here ? Prefs.Place.currentLocation() : from, to);
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private boolean canNotify(int code) {
        if (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, code);
        return false;
    }

    private void toggleLeaveAlert() {
        if (LeaveService.isWatching(this, timetable, ride, to.name, ends)) {
            LeaveService.start(this, timetable, null, null, null);
            render();
            return;
        }
        if (!canNotify(9)) {
            return;
        }
        LeaveService.start(this, timetable, ride, to.name, ends);
        Ui.toast(this, "You'll get a buzz when it's time to leave");
        render();
    }

    private void startGuide() {
        if (GuideService.trip != ride) {
            // Ask for both once. The ride works without them and says what is missing.
            List<String> need = new ArrayList<>();
            if (!LocationTracker.isAllowed(this)) {
                need.add(Manifest.permission.ACCESS_FINE_LOCATION);
                need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
            }
            if (!Wake.canNotify(this)) {
                need.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (!need.isEmpty() && !permissionAsked) {
                permissionAsked = true;
                requestPermissions(need.toArray(new String[0]), 7);
                return;
            }
            if (LeaveService.isWatching(this, timetable, ride, to.name, ends)) {
                LeaveService.start(this, timetable, null, null, null);
            }
            GuideService.start(this, ride, to.name, ends, onBoard);
        }
        startActivity(new Intent(this, GoActivity.class));
        render();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] got) {
        if (code == 7) {
            startGuide();
        } else if (got.length > 0 && got[0] == PackageManager.PERMISSION_GRANTED) {
            toggleLeaveAlert();
        } else {
            Ui.toast(this, "Turn on notifications to be told when to leave");
        }
    }

    private void share() {
        StringBuilder text = new StringBuilder("To "
                + to.name
                + ", "
                + IsraelTime.formatTime(ride.departure())
                + " – "
                + IsraelTime.formatTime(ride.arrival()));
        for (Trip.Leg leg : ride.legs) {
            if (leg.car != null) {
                text.append("\n")
                        .append(IsraelTime.formatTime(leg.from))
                        .append(" by car from ")
                        .append(leg.fromStop < 0 ? from.name : Names.stopWithCode(timetable, leg.fromStop))
                        .append(leg.toStop < 0 ? "" : ", out at " + Names.stopWithCode(timetable, leg.toStop))
                        .append(" ")
                        .append(IsraelTime.formatTime(leg.to));
            }
            if (!leg.isBus()) {
                continue;
            }
            text.append("\n")
                    .append(IsraelTime.formatTime(leg.from))
                    .append(" ")
                    .append(Names.lineName(timetable, timetable.routeOf(leg.line)))
                    .append(" from ")
                    .append(Names.stopWithCode(timetable, leg.fromStop))
                    .append(", off at ")
                    .append(Names.stopWithCode(timetable, leg.toStop))
                    .append(" ")
                    .append(IsraelTime.formatTime(leg.to));
        }
        startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.toString()),
                "Share trip"));
    }
}

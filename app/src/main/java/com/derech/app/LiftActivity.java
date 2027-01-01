package com.derech.app;

import android.content.Intent;
import android.location.Location;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds the best places to get into a car and out of it when someone can drive the user part of the
 * way.
 */
public class LiftActivity extends BaseActivity {
    static Prefs.Place from;
    static Prefs.Place to;
    static double[] origin;
    static long when;
    static boolean arriveBy;

    private static final int DRIVER_GOAL = 1;
    private static final int DRIVER_START = 2;
    // Stopping at the side of the road takes a moment even if it's on the way.
    private static final int[] DETOUR_SECONDS = {55, 300, 600, 1200};

    private static Prefs.Place driver;
    // Where the driver sets off when the user gets in later.
    private static Prefs.Place driverStart;
    private static boolean joinsLater;
    private static Prefs.Place lastFrom;
    private static Prefs.Place lastTo;
    private static int detour = 1;

    private Prefs.Place ownFrom;
    private Prefs.Place ownTo;
    private double[] resolvedOrigin;
    private long canLeaveAt;
    // When they leave together, or when the driver does.
    private long departAt;
    private boolean ownArriveBy;
    private boolean leaveNow;
    private LinearLayout page;
    private Results results;
    private boolean loading;
    private int generation;

    BottomSheet.TimeSheet timeSheet;

    private static final class Results {
        List<LiftPlanner.Lift> lifts = new ArrayList<>();
        /** The bus alone for each of them, or a single one if there are none. May hold null. */
        final List<Trip> buses = new ArrayList<>();

        boolean isJoining;
        long soonestArrival;
    }

    @Override
    void onTimetableReady(Bundle state) {
        ownFrom = from;
        ownTo = to;
        resolvedOrigin = origin;
        departAt = when;
        ownArriveBy = arriveBy;
        leaveNow = !ownArriveBy && Math.abs(departAt - AppData.now()) < 120;
        if (ownFrom == null || ownTo == null || resolvedOrigin == null) {
            finish();
            return;
        }
        canLeaveAt = ownArriveBy || leaveNow ? 0 : departAt;
        if (lastFrom == null || !lastFrom.same(ownFrom) || !lastTo.same(ownTo)) {
            joinsLater = false;
            driverStart = null;
        }
        lastFrom = ownFrom;
        lastTo = ownTo;
        if (joinsLater) {
            forgetArriveBy();
        }
        Ui.Page screen = ui.screen(this, "Getting a ride");
        page = ui.column();
        screen.list.addView(page);
        searchOrRender();
        if (driver == null && state == null) {
            askDriverPlace(DRIVER_GOAL);
        }
    }

    private void askDriverPlace(int which) {
        String hint = which == DRIVER_GOAL ? "Where is the driver going?" : "Where does the driver start?";
        startActivityForResult(new Intent(this, PlaceActivity.class).putExtra("hint", hint), which);
    }

    static void other() {
        driver = null;
        driverStart = null;
        joinsLater = false;
    }

    /** The driver's own time can't be worked out from when the user wants to arrive. */
    private void forgetArriveBy() {
        if (ownArriveBy) {
            ownArriveBy = false;
            leaveNow = true;
        }
    }

    private void searchOrRender() {
        if (driver == null || joinsLater && driverStart == null) {
            generation++;
            loading = false;
            results = null;
            render();
        } else {
            search();
        }
    }

    private void render() {
        page.removeAllViews();
        if (driver == null || joinsLater && driverStart == null) {
            page.addView(ui.pad(
                    ui.body(
                            joinsLater
                                    ? "Say where the driver starts and ends, to see where to get in and out."
                                    : "Say where the driver is going, to see the best place to get out."),
                    16,
                    14,
                    16,
                    0));
        }
        String start = ownFrom.isCurrentLocation ? "where you are" : ownFrom.name;
        if (joinsLater && canLeaveAt > AppData.now()) {
            start += " at " + dayAndTime(canLeaveAt) + " or later";
        }
        page.addView(ui.pad(ui.small("From " + start + " to " + ownTo.name), 16, 12, 16, 8));
        page.addView(
                ui.segmented(new String[] {"I start with them", "I get on later"}, joinsLater ? 1 : 0, choice -> {
                    joinsLater = choice == 1;
                    if (joinsLater) {
                        forgetArriveBy();
                    }
                    searchOrRender();
                    if (joinsLater && driverStart == null) {
                        askDriverPlace(DRIVER_START);
                    }
                }),
                ui.fillWidth(16, 0, 16, 12));
        if (joinsLater) {
            addPlace("The driver starts from", driverStart, DRIVER_START);
        }
        addPlace("The driver is going to", driver, DRIVER_GOAL);
        addTimes();
        page.addView(ui.pad(ui.small("How far out of their way may they go?"), 16, 0, 16, 6));
        page.addView(
                ui.segmented(new String[] {"Not at all", "5 min", "10 min", "20 min"}, detour, choice -> {
                    detour = choice;
                    searchOrRender();
                }),
                ui.fillWidth(16, 0, 16, 12));
        if (loading) {
            page.addView(ui.pad(
                    ui.body(
                            joinsLater
                                    ? "Working out the best places to get in and out…"
                                    : "Working out the best place to get out…"),
                    16,
                    12,
                    16,
                    0));
        } else if (results != null && results.lifts.isEmpty()) {
            page.addView(ui.pad(ui.body(nothingFound()), 16, 12, 16, 0));
        } else if (results != null) {
            addResults();
        }
    }

    private void addPlace(String label, Prefs.Place place, int which) {
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setMinimumHeight(ui.dp(56));
        ui.pad(box, 14, 6, 10, 6);
        box.addView(ui.text(label, 13, ui.MUTED, Ui.REGULAR));
        box.addView(ui.oneLine(ui.text(
                place == null ? "Choose a place" : place.name, 17, place == null ? ui.MUTED : ui.INK, Ui.MEDIUM)));
        ui.tappable(box, ui.SURFACE, view -> askDriverPlace(which));
        page.addView(box, ui.fillWidth(16, 0, 16, which == DRIVER_START ? 2 : 12));
    }

    private void addTimes() {
        if (joinsLater) {
            page.addView(ui.pad(ui.small("When does the driver set off?"), 16, 0, 16, 6));
        }
        page.addView(
                ui.segmented(
                        joinsLater
                                ? new String[] {"Now", "At a time"}
                                : new String[] {"Leave now", "Leave at", "Arrive by"},
                        ownArriveBy ? 2 : leaveNow ? 0 : 1,
                        choice -> {
                            if (choice == 0) {
                                ownArriveBy = false;
                                leaveNow = true;
                                searchOrRender();
                            } else {
                                openTimeSheet(choice == 2);
                            }
                        }),
                ui.fillWidth(16, 0, 16, leaveNow ? 12 : 2));
        if (!leaveNow) {
            page.addView(
                    ui.secondaryButton(
                            IsraelTime.formatDayAndTime(departAt, AppData.now()) + "  ▾",
                            view -> openTimeSheet(ownArriveBy)),
                    ui.fillWidth(16, 0, 16, 12));
        }
    }

    private String nothingFound() {
        if (results.isJoining) {
            Trip bus = results.buses.get(0);
            return "You can't get to that drive before the car passes."
                    + (bus == null ? "" : " By bus alone you'd arrive at " + dayAndTime(bus.arrival()) + ".");
        }
        if (!ownArriveBy) {
            return "No way found from anywhere on that drive.";
        }
        return "You can't be there by "
                + dayAndTime(departAt)
                + "."
                + (results.soonestArrival == 0
                        ? ""
                        : " Leaving now, the soonest is " + IsraelTime.formatTime(results.soonestArrival) + ".");
    }

    private void addResults() {
        Trip bus = results.buses.get(0);
        String alone;
        if (bus == null) {
            alone = ownArriveBy ? "By bus alone you can't make it." : "By bus alone there is no way.";
        } else if (ownArriveBy) {
            alone = "By bus alone you'd leave by " + IsraelTime.formatTime(bus.departure()) + ".";
        } else {
            alone = (results.isJoining
                            ? "Leaving then by bus alone, you'd arrive at "
                            : "By bus alone you'd arrive at ")
                    + IsraelTime.formatTime(bus.arrival())
                    + ".";
        }
        page.addView(ui.pad(ui.small(alone), 16, 0, 16, 4));
        for (int i = 0; i < results.lifts.size(); i++) {
            LiftPlanner.Lift lift = results.lifts.get(i);
            LinearLayout card = ui.column();
            ui.pad(card, 16, 12, 16, 12);
            addSummary(card, lift, results.buses.get(i), i == 0);
            if (results.isJoining) {
                addJoining(card, lift, i == 0);
            } else {
                addTogether(card, lift, i == 0);
            }
            page.addView(card);
            page.addView(ui.divider());
        }
        page.addView(ui.pad(
                ui.small(
                        results.isJoining
                                ? "Driving times are estimates without traffic. Agree on the place with the driver,"
                                        + " and be there 5 to 15 min early."
                                : "Driving times don't include traffic, so 5 to 15 min are added before the bus."),
                16,
                12,
                16,
                0));
    }

    private void addSummary(LinearLayout card, LiftPlanner.Lift lift, Trip bus, boolean isBest) {
        card.addView(ui.text(
                ownArriveBy ? "Leave by " + dayAndTime(lift.leaveAt) : "Arrive " + dayAndTime(lift.arrive()),
                isBest ? 30 : 22,
                ui.INK,
                Ui.BOLD));
        if (bus == null) {
            return;
        }
        long gain = ownArriveBy ? lift.leaveAt - bus.departure() : bus.arrival() - lift.arrive();
        card.addView(ui.text(
                gain >= 60
                        ? Names.formatMinutes(gain) + (ownArriveBy ? " later" : " sooner") + " than by bus"
                        : gain > -60
                                ? "The same as by bus"
                                : Names.formatMinutes(-gain) + (ownArriveBy ? " earlier" : " later") + " than by bus",
                16,
                gain >= 60 ? ui.LIVE : gain <= -60 && results.isJoining ? ui.WARN : ui.MUTED,
                Ui.MEDIUM));
    }

    private void addTogether(LinearLayout card, LiftPlanner.Lift lift, boolean isBest) {
        card.addView(
                ui.text(
                        lift.driveSeconds < LiftPlanner.SHORTEST_RIDE
                                ? "Skip the ride: the bus from near the start is as good"
                                : getOutAt(lift, isBest),
                        18,
                        ui.ACCENT,
                        Ui.MEDIUM),
                ui.fillWidth(0, 6, 0, 0));
        card.addView(
                ui.small(inTheCar(lift) + (ownArriveBy ? ", arrive " + IsraelTime.formatTime(lift.arrive()) : "")),
                ui.fillWidth(0, 2, 0, 0));
        if (lift.trip == null) {
            return;
        }
        FlowLayout chips = new FlowLayout(this, ui.dp(5), ui.dp(6));
        addChips(chips, lift.trip, endsAfter(lift));
        card.addView(chips, ui.fillWidth(0, 8, 0, 0));
        addFirstRide(card, lift.trip);
        ui.tappable(card, 0, view -> openAfter(lift));
    }

    private void addJoining(LinearLayout card, LiftPlanner.Lift lift, boolean isBest) {
        FlowLayout chips = new FlowLayout(this, ui.dp(5), ui.dp(6));
        if (lift.before != null) {
            addChips(chips, lift.before, endsBefore(lift));
        }
        addArrow(chips);
        TextView ride = ui.text("Ride " + Names.formatMinutes(lift.driveSeconds), 14, ui.INK, Ui.MEDIUM);
        ride.setBackgroundColor(ui.SURFACE);
        chips.addView(ui.pad(ride, 8, 3, 8, 3));
        if (lift.trip != null) {
            addChips(chips, lift.trip, endsAfter(lift));
        }
        card.addView(chips, ui.fillWidth(0, 8, 0, 0));

        LinearLayout in = ui.column();
        ui.pad(in, 0, 10, 0, 6);
        in.addView(ui.text(
                lift.before == null
                        ? "Get in " + (ownFrom.isCurrentLocation ? "where you are" : "at " + ownFrom.name)
                        : (isBest ? "Get in at " : "Or get in at ") + nameOf(lift.meetAt),
                18,
                ui.ACCENT,
                Ui.MEDIUM));
        if (lift.before == null) {
            in.addView(ui.small("The car should be there around " + dayAndTime(lift.carAt)));
        } else {
            in.addView(ui.body(
                    "Leave at " + dayAndTime(lift.leaveAt) + ", be there by " + IsraelTime.formatTime(lift.meetBy)));
            in.addView(ui.small("The car should pass around " + IsraelTime.formatTime(lift.carAt)));
            addFirstRide(in, lift.before);
            ui.tappable(
                    in,
                    0,
                    view -> startActivity(TripActivity.intentFor(
                            this, timetable, lift.before, ownFrom, stopPlace(lift.meetAt), endsBefore(lift))));
        }
        card.addView(in, ui.fillWidth(0, 0, 0, 0));

        LinearLayout out = ui.column();
        ui.pad(out, 0, 6, 0, 0);
        out.addView(ui.text(getOutAt(lift, true), 18, ui.ACCENT, Ui.MEDIUM));
        out.addView(ui.small(inTheCar(lift)));
        if (lift.trip != null) {
            addFirstRide(out, lift.trip);
            ui.tappable(out, 0, view -> openAfter(lift));
        }
        card.addView(out, ui.fillWidth(0, 0, 0, 0));
    }

    private String getOutAt(LiftPlanner.Lift lift, boolean isBest) {
        if (lift.stop < 0) {
            return "Stay in the car to " + ownTo.name;
        }
        return (isBest ? "Get out at " : "Or get out at ") + nameOf(lift.stop);
    }

    private String nameOf(int stop) {
        return Names.stopWithCode(timetable, stop) + ", " + Names.cityName(timetable, stop);
    }

    private static String inTheCar(LiftPlanner.Lift lift) {
        return "About "
                + Names.formatMinutes(lift.driveSeconds)
                + " in the car, there around "
                + IsraelTime.formatTime(lift.arriveAtStop)
                + (lift.detourSeconds >= 60
                        ? ", " + Names.formatMinutes(lift.detourSeconds) + " extra for the driver"
                        : "");
    }

    private void addArrow(FlowLayout chips) {
        if (chips.getChildCount() > 0) {
            chips.addView(ui.text("›", 16, ui.MUTED, Ui.REGULAR));
        }
    }

    private void addChips(FlowLayout chips, Trip trip, double[] ends) {
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk && (leg.metres < 15 || leg.seconds() < 20)) {
                continue;
            }
            addArrow(chips);
            chips.addView(
                    leg.walk
                            ? ui.walkLabel(leg.seconds(), 14, Footpaths.isGuess(timetable, leg, ends))
                            : ui.lineBadge(timetable, timetable.routeOf(leg.line), 15));
        }
    }

    private void addFirstRide(LinearLayout card, Trip trip) {
        List<Trip.Leg> rides = trip.rides();
        boolean isLive = false;
        for (Trip.Leg leg : rides) {
            isLive |= leg.live;
        }
        if (!rides.isEmpty()) {
            Trip.Leg first = rides.get(0);
            card.addView(
                    ui.small(Names.lineName(timetable, timetable.routeOf(first.line))
                            + " at "
                            + IsraelTime.formatTime(first.from)
                            + " from "
                            + Names.stopWithCode(timetable, first.fromStop)),
                    ui.fillWidth(0, 6, 0, 0));
            card.addView(RowViews.liveMark(ui, isLive, false, 14), ui.fillWidth(0, 2, 0, 0));
        }
    }

    private Prefs.Place stopPlace(int stop) {
        return new Prefs.Place(
                Names.stopWithCode(timetable, stop), "", timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6);
    }

    private double[] endsBefore(LiftPlanner.Lift lift) {
        Prefs.Place place = stopPlace(lift.meetAt);
        return new double[] {resolvedOrigin[0], resolvedOrigin[1], place.lat, place.lon};
    }

    private double[] endsAfter(LiftPlanner.Lift lift) {
        Prefs.Place place = stopPlace(lift.stop);
        return new double[] {place.lat, place.lon, ownTo.lat, ownTo.lon};
    }

    private void openAfter(LiftPlanner.Lift lift) {
        startActivity(TripActivity.intentFor(this, timetable, lift.trip, stopPlace(lift.stop), ownTo, endsAfter(lift)));
    }

    private static String dayAndTime(long at) {
        int day = IsraelTime.dayOf(at);
        int today = IsraelTime.dayOf(AppData.now());
        return (day == today ? "" : Names.formatDate(day, today).toLowerCase(Locale.US) + " ")
                + IsraelTime.formatTime(at);
    }

    private void openTimeSheet(boolean arrive) {
        long at =
                !leaveNow ? departAt : arrive ? (AppData.now() + 7200) / 900 * 900 : (AppData.now() + 1800) / 300 * 300;
        String title = arrive ? "Arrive by" : joinsLater ? "The driver sets off" : "Leave at";
        timeSheet = BottomSheet.pickTime(this, title, at, chosen -> {
            ownArriveBy = arrive;
            leaveNow = false;
            departAt = chosen;
            searchOrRender();
        });
    }

    @Override
    protected void onActivityResult(int code, int res, Intent intent) {
        if (res != RESULT_OK || PlaceActivity.result == null) {
            return;
        }
        if (code == DRIVER_START) {
            driverStart = PlaceActivity.result;
        } else {
            driver = PlaceActivity.result;
        }
        PlaceActivity.result = null;
        if (timetable != null && page != null) {
            searchOrRender();
        }
    }

    private double[] pointOf(Prefs.Place place) {
        if (!place.isCurrentLocation) {
            return new double[] {place.lat, place.lon};
        }
        Location location = ownFrom.isCurrentLocation ? null : LocationTracker.lastKnown;
        return location == null ? resolvedOrigin : new double[] {location.getLatitude(), location.getLongitude()};
    }

    private void search() {
        int request = ++generation;
        if (leaveNow) {
            departAt = AppData.now();
        }
        double[] goal = {ownTo.lat, ownTo.lon};
        double[] driverFrom = joinsLater ? pointOf(driverStart) : null;
        double[] driverGoal = pointOf(driver);
        boolean isJoining = !LiftPlanner.startsTogether(resolvedOrigin, driverFrom);
        Planner.Options settings = Prefs.options(this);
        int extra = DETOUR_SECONDS[detour];
        boolean by = ownArriveBy;
        long now = AppData.now();
        long time = departAt;
        long earliest = isJoining ? LiftPlanner.earliestStart(Math.max(now, canLeaveAt), time) : time;
        loading = true;
        results = null;
        render();
        Results found = new Results();
        found.isJoining = isJoining;
        runInBackground(
                () -> {
                    DoorWalks.prepare(timetable, settings.maxWalk, resolvedOrigin, goal);
                    LiveFeed live = Math.abs(earliest - now) < 5400 ? AppData.freshLiveFeed() : null;
                    Planner planner = Planner.withUsualDelays(timetable, settings, live, earliest);
                    LiftPlanner lifts =
                            new LiftPlanner(timetable, planner, resolvedOrigin, driverFrom, driverGoal, goal, extra);
                    found.lifts = isJoining ? lifts.joining(time, earliest) : lifts.startingTogether(time, by, now);
                    Trip bus = null;
                    for (int i = 0; i < Math.max(1, found.lifts.size()); i++) {
                        if (i == 0 || isJoining) {
                            long leave = isJoining && !found.lifts.isEmpty() ? found.lifts.get(i).leaveAt : time;
                            bus = byBus(planner, goal, isJoining ? Math.max(leave, earliest) : time, by, now);
                        }
                        found.buses.add(bus);
                    }
                    if (by && found.lifts.isEmpty()) {
                        Planner soonest = Planner.withUsualDelays(timetable, settings, AppData.freshLiveFeed(), now);
                        List<LiftPlanner.Lift> leavingNow = new LiftPlanner(
                                        timetable, soonest, resolvedOrigin, null, driverGoal, goal, extra)
                                .startingTogether(now, false, now);
                        found.soonestArrival =
                                leavingNow.isEmpty() ? 0 : leavingNow.get(0).arrive();
                    }
                },
                () -> {
                    if (request != generation) {
                        return;
                    }
                    loading = false;
                    results = found;
                    render();
                });
    }

    private Trip byBus(Planner planner, double[] goal, long time, boolean by, long now) {
        List<Trip> trips = planner.plan(resolvedOrigin[0], resolvedOrigin[1], goal[0], goal[1], time, by, 1, null);
        return trips.isEmpty() || by && trips.get(0).departure() < now ? null : trips.get(0);
    }
}

package com.derech.app;

import android.content.Intent;
import android.location.Location;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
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
    /** The bus that the user is on, or null. */
    static Trip.Leg bus;

    private static final int DRIVER_GOAL = 1;
    private static final int DRIVER_START = 2;
    private static final int BUS = 3;
    private static final int MOST_FOOTPATH_ROUNDS = 3;
    // Stopping at the side of the road takes a moment even if it's on the way.
    private static final int[] DETOUR_SECONDS = {55, 300, 600, 1200};

    private static Prefs.Place driver;
    // Where the driver sets off when the user gets in later.
    private static Prefs.Place driverStart;
    private static boolean joinsLater;
    // Whether the driver sets off when it suits the user. Otherwise now, if the time is 0, or later.
    private static boolean isDriverFlexible = true;
    private static long driverLeavesAt;
    private static Prefs.Place lastFrom;
    private static Prefs.Place lastTo;
    private static int detour = 1;

    private Trip.Leg ownBus;
    private Prefs.Place ownFrom;
    private Prefs.Place ownTo;
    private double[] resolvedOrigin;
    private long departAt;
    private boolean ownArriveBy;
    private boolean leaveNow;
    private LinearLayout page;
    private Results results;
    private boolean loading;
    private volatile int generation;
    // How often the walks between stops were asked for since the user last changed something.
    private int footpathRounds;

    BottomSheet.TimeSheet timeSheet;

    private static final class Results {
        List<LiftPlanner.Lift> lifts = new ArrayList<>();
        /** The bus alone for each of them, or a single one if there are none. May hold null. */
        final List<Trip> buses = new ArrayList<>();

        boolean isJoining;
        boolean isArriveBy;
        long soonestArrival;
        /** The bus, if it is as good as the rides that were found. */
        Trip bestAlone;

        /** Where a tremp could beat the buses of the best one. */
        List<Tremp.Offer> trempBefore = new ArrayList<>();

        List<Tremp.Offer> trempAfter = new ArrayList<>();
    }

    @Override
    void onTimetableReady(Bundle state) {
        ownBus = bus;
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
        if (lastFrom == null || !lastFrom.same(ownFrom) || !lastTo.same(ownTo)) {
            joinsLater = false;
            driverStart = null;
            isDriverFlexible = true;
        }
        lastFrom = ownFrom;
        lastTo = ownTo;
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
        isDriverFlexible = true;
        bus = null;
    }

    private boolean isJoiningLater() {
        return ownBus != null || joinsLater;
    }

    /** When the driver's time is fixed, the user's own only says from when on they can leave. */
    private boolean hasFixedDriver() {
        return isJoiningLater() && !isDriverFlexible;
    }

    private long canLeaveAt() {
        return ownArriveBy || leaveNow ? AppData.now() : Math.max(AppData.now(), departAt);
    }

    private void searchOrRender() {
        if (driver == null || isJoiningLater() && driverStart == null) {
            generation++;
            loading = false;
            results = null;
            render();
        } else {
            footpathRounds = 0;
            search(false);
        }
    }

    /** Asks for the real walks between stops, and searches again if that changes any. */
    private void loadFootpaths(int request, Results found) {
        if (!Prefs.useFootpaths(this) || footpathRounds >= MOST_FOOTPATH_ROUNDS || found.lifts.isEmpty()) {
            return;
        }
        Timetable timetable = this.timetable;
        List<Trip> trips = new ArrayList<>();
        for (LiftPlanner.Lift lift : found.lifts) {
            trips.add(lift.asTrip(0));
        }
        double[] ends = {resolvedOrigin[0], resolvedOrigin[1], ownTo.lat, ownTo.lon};
        Footpaths.EXECUTOR.execute(() -> {
            if (request != generation || !Footpaths.requestFor(timetable, trips, ends, false, 8)) {
                return;
            }
            Footpaths.apply(timetable);
            AppData.onMainThread(() -> {
                if (request == generation && !isDestroyed()) {
                    footpathRounds++;
                    search(true);
                }
            });
        });
    }

    private void render() {
        page.removeAllViews();
        if (driver == null || isJoiningLater() && driverStart == null) {
            page.addView(ui.pad(
                    ui.body(
                            isJoiningLater()
                                    ? "Say where the driver starts and ends, to see where to get in and out."
                                    : "Say where the driver is going, to see the best place to get out."),
                    16,
                    14,
                    16,
                    0));
        }
        String start = ownFrom.isCurrentLocation ? "where you are" : ownFrom.name;
        if (ownBus != null) {
            start = "the bus you're on";
        } else if (hasFixedDriver() && canLeaveAt() > AppData.now()) {
            start += " at " + dayAndTime(canLeaveAt()) + " or later";
        }
        page.addView(ui.pad(ui.small("From " + start + " to " + ownTo.name), 16, 12, 16, 8));
        if (ownBus != null) {
            addBus();
        } else {
            addStart();
        }
        if (isJoiningLater()) {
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
                            isJoiningLater()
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

    private void addStart() {
        page.addView(
                ui.segmented(new String[] {"I start with them", "I get on later"}, joinsLater ? 1 : 0, choice -> {
                    joinsLater = choice == 1;
                    searchOrRender();
                    if (joinsLater && driverStart == null) {
                        askDriverPlace(DRIVER_START);
                    }
                }),
                ui.fillWidth(16, 0, 16, ownFrom.isCurrentLocation ? 2 : 12));
        if (ownFrom.isCurrentLocation) {
            page.addView(ui.secondaryButton("I'm on a bus now", view -> pickBus()), ui.fillWidth(16, 0, 16, 12));
        }
    }

    private void pickBus() {
        startActivityForResult(new Intent(this, AboardActivity.class).putExtra(AboardActivity.PICK, true), BUS);
    }

    private void addBus() {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(56));
        row.setBackgroundColor(ui.SURFACE);
        ui.pad(row, 14, 6, 0, 6);
        row.addView(ui.lineBadge(timetable, timetable.routeOf(ownBus.line), 18));
        row.addView(
                ui.oneLine(ui.text(
                        "to " + Names.destination(timetable, timetable.linePattern[ownBus.line]),
                        17,
                        ui.INK,
                        Ui.MEDIUM)),
                Ui.fillWeight());
        ((LinearLayout.LayoutParams) row.getChildAt(1).getLayoutParams()).leftMargin = ui.dp(10);
        row.addView(ui.iconButton("✕", "I'm not on this bus", view -> {
            ownBus = null;
            searchOrRender();
        }));
        page.addView(row, ui.fillWidth(16, 0, 16, 12));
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
        if (isJoiningLater()) {
            page.addView(ui.pad(ui.small("When does the driver set off?"), 16, 0, 16, 6));
            boolean isNow = driverLeavesAt == 0;
            page.addView(
                    ui.segmented(
                            new String[] {"To meet me", "Now", "At a time"},
                            isDriverFlexible ? 0 : isNow ? 1 : 2,
                            choice -> {
                                if (choice == 2) {
                                    pickDriverTime();
                                } else {
                                    isDriverFlexible = choice == 0;
                                    driverLeavesAt = 0;
                                    searchOrRender();
                                }
                            }),
                    ui.fillWidth(16, 0, 16, isDriverFlexible || isNow ? 12 : 2));
            if (!isDriverFlexible && !isNow) {
                addTimeButton(driverLeavesAt, view -> pickDriverTime());
            }
        }
        if (hasFixedDriver() || ownBus != null) {
            return;
        }
        page.addView(
                ui.segmented(
                        new String[] {"Leave now", "Leave at", "Arrive by"},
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
            addTimeButton(departAt, view -> openTimeSheet(ownArriveBy));
        }
    }

    private void addTimeButton(long at, View.OnClickListener onTap) {
        page.addView(
                ui.secondaryButton(IsraelTime.formatDayAndTime(at, AppData.now()) + "  ▾", onTap),
                ui.fillWidth(16, 0, 16, 12));
    }

    private String nothingFound() {
        if (results.bestAlone != null && ownBus != null) {
            return "Going on by bus is as good: you'd arrive at "
                    + IsraelTime.formatTime(results.bestAlone.arrival())
                    + ".";
        }
        if (results.bestAlone != null) {
            return "The bus alone is as good: "
                    + (results.isArriveBy
                            ? "you'd leave by " + dayAndTime(results.bestAlone.departure())
                            : "leaving at " + dayAndTime(results.bestAlone.departure()) + " you'd arrive at "
                                    + IsraelTime.formatTime(results.bestAlone.arrival()))
                    + ".";
        }
        if (results.isJoining && !results.isArriveBy) {
            Trip bus = results.buses.get(0);
            return (isDriverFlexible
                            ? "No place to meet on that drive."
                            : "You can't get to that drive before the car passes.")
                    + (bus == null ? "" : " By bus alone you'd arrive at " + dayAndTime(bus.arrival()) + ".");
        }
        if (!results.isArriveBy) {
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
            alone = results.isArriveBy ? "By bus alone you can't make it." : "By bus alone there is no way.";
        } else if (results.isArriveBy) {
            alone = "By bus alone you'd leave by " + IsraelTime.formatTime(bus.departure()) + ".";
        } else {
            alone = (results.isJoining && ownBus == null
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
            ui.tappable(card, 0, view -> openLift(lift));
            page.addView(card);
            page.addView(ui.divider());
            if (i == 0) {
                addTrempim(lift);
            }
        }
        page.addView(ui.pad(
                ui.small(
                        results.isJoining
                                ? "Driving times are estimates without traffic. Agree on the place with the driver"
                                        + (isDriverFlexible
                                                ? ". The car may come a few minutes after you."
                                                : ", and be there 5 to 15 min early.")
                                : "Driving times don't include traffic, so 5 to 15 min are added before the bus."),
                16,
                12,
                16,
                0));
    }

    /** How many seconds the ride saves. */
    private static long gain(LiftPlanner.Lift lift, Trip bus, boolean isArriveBy) {
        return isArriveBy ? lift.leaveAt - bus.departure() : bus.arrival() - lift.arrive();
    }

    private void addSummary(LinearLayout card, LiftPlanner.Lift lift, Trip bus, boolean isBest) {
        card.addView(ui.text(
                results.isArriveBy ? "Leave by " + dayAndTime(lift.leaveAt) : "Arrive " + dayAndTime(lift.arrive()),
                isBest ? 30 : 22,
                ui.INK,
                Ui.BOLD));
        if (bus == null) {
            return;
        }
        long gain = gain(lift, bus, results.isArriveBy);
        String price = Fares.label(this, timetable, lift.asTrip(0));
        card.addView(ui.text(
                (gain >= 60
                                ? Names.formatMinutes(gain) + (results.isArriveBy ? " later" : " sooner")
                                        + " than by bus"
                                : gain > -60
                                        ? "The same as by bus"
                                        : Names.formatMinutes(-gain) + (results.isArriveBy ? " earlier" : " later")
                                                + " than by bus")
                        + (price.length() == 0 ? "" : ", " + price),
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
                ui.small(inTheCar(lift)
                        + (results.isArriveBy ? ", arrive " + IsraelTime.formatTime(lift.arrive()) : "")),
                ui.fillWidth(0, 2, 0, 0));
        if (lift.trip == null) {
            return;
        }
        FlowLayout chips = new FlowLayout(this, ui.dp(5), ui.dp(6));
        addChips(chips, lift.trip, endsAfter(lift));
        card.addView(chips, ui.fillWidth(0, 8, 0, 0));
        addFirstRide(card, lift.trip);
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
        if (ownBus != null) {
            addGettingOff(in, lift);
        }
        if (isDriverFlexible) {
            if (ownBus == null) {
                in.addView(ui.body("Leave at "
                        + dayAndTime(lift.leaveAt)
                        + (lift.before == null ? "" : ", you're there at " + IsraelTime.formatTime(lift.meetBy))));
            }
            in.addView(ui.text("The driver sets off at " + dayAndTime(lift.driverLeaves), 16, ui.INK, Ui.MEDIUM));
            if (lift.carAt - lift.meetBy >= 60) {
                in.addView(ui.small("The car is there around " + IsraelTime.formatTime(lift.carAt)));
            }
        } else if (ownBus != null) {
            in.addView(ui.text(
                    "Be there by " + IsraelTime.formatTime(lift.meetBy) + ", the car should pass around "
                            + IsraelTime.formatTime(lift.carAt),
                    16,
                    ui.INK,
                    Ui.MEDIUM));
        } else if (lift.before == null) {
            in.addView(ui.small("The car should be there around " + dayAndTime(lift.carAt)));
        } else {
            in.addView(ui.body(
                    "Leave at " + dayAndTime(lift.leaveAt) + ", be there by " + IsraelTime.formatTime(lift.meetBy)));
            in.addView(ui.small("The car should pass around " + IsraelTime.formatTime(lift.carAt)));
        }
        if (lift.before != null && ownBus == null) {
            addFirstRide(in, lift.before);
        }
        card.addView(in, ui.fillWidth(0, 0, 0, 0));

        LinearLayout out = ui.column();
        ui.pad(out, 0, 6, 0, 0);
        out.addView(ui.text(getOutAt(lift, true), 18, ui.ACCENT, Ui.MEDIUM));
        out.addView(ui.small(inTheCar(lift)));
        if (lift.trip != null) {
            addFirstRide(out, lift.trip);
        }
        card.addView(out, ui.fillWidth(0, 0, 0, 0));
    }

    /** Where to leave the bus that the user is on, and the next one if there is another before the car. */
    private void addGettingOff(LinearLayout column, LiftPlanner.Lift lift) {
        List<Trip.Leg> rides = lift.before.rides();
        Trip.Leg current = rides.get(0);
        String line = Names.lineName(timetable, timetable.routeOf(current.line));
        column.addView(ui.body("Get off the " + line
                + (current.toStop == lift.meetAt ? " there" : " at " + Names.stopWithCode(timetable, current.toStop))
                + " at " + IsraelTime.formatTime(current.to)
                + (rides.size() > 1 || lift.meetBy - current.to >= 60 && isDriverFlexible
                        ? ", you're there at "
                                + IsraelTime.formatTime(isDriverFlexible ? lift.meetBy : lift.before.arrival())
                        : "")));
        if (rides.size() > 1) {
            Trip.Leg next = rides.get(1);
            column.addView(ui.small("Then the " + Names.lineName(timetable, timetable.routeOf(next.line)) + " at "
                    + IsraelTime.formatTime(next.from) + " from " + Names.stopWithCode(timetable, next.fromStop)));
        }
    }

    private void addTrempim(LiftPlanner.Lift lift) {
        long now = AppData.now();
        for (int i = 0; i < 2; i++) {
            boolean isAfter = i == 1;
            for (Tremp.Offer offer : isAfter ? results.trempAfter : results.trempBefore) {
                page.addView(
                        ui.pad(ui.small(isAfter ? "After the ride:" : "On the way to the driver:"), 16, 10, 16, 4));
                page.addView(
                        TrempSheet.offerRow(
                                this,
                                ui,
                                timetable,
                                offer,
                                isAfter ? lift.trip : lift.before,
                                isAfter ? endsAfter(lift) : endsBefore(lift),
                                isAfter ? ownTo.name : Names.stopWithCode(timetable, lift.meetAt),
                                now,
                                true),
                        ui.fillWidth(16, 0, 16, 6));
            }
        }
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

    private void openLift(LiftPlanner.Lift lift) {
        if (!results.isJoining && lift.trip != null && lift.driveSeconds < LiftPlanner.SHORTEST_RIDE) {
            // Not worth getting in for.
            startActivity(
                    TripActivity.intentFor(this, timetable, lift.trip, stopPlace(lift.stop), ownTo, endsAfter(lift)));
            return;
        }
        Trip whole = lift.asTrip(Prefs.options(this).aim);
        double[] ends = {resolvedOrigin[0], resolvedOrigin[1], ownTo.lat, ownTo.lon};
        startActivity(TripActivity.intentFor(this, timetable, whole, ownFrom, ownTo, ends));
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
        timeSheet = BottomSheet.pickTime(this, arrive ? "Arrive by" : "Leave at", at, chosen -> {
            ownArriveBy = arrive;
            leaveNow = false;
            departAt = chosen;
            searchOrRender();
        });
    }

    private void pickDriverTime() {
        long at = driverLeavesAt > AppData.now() ? driverLeavesAt : (AppData.now() + 1800) / 300 * 300;
        timeSheet = BottomSheet.pickTime(this, "The driver sets off", at, chosen -> {
            isDriverFlexible = false;
            driverLeavesAt = chosen;
            searchOrRender();
        });
    }

    @Override
    protected void onActivityResult(int code, int res, Intent intent) {
        if (code == BUS) {
            if (res == RESULT_OK && AboardActivity.picked != null && timetable != null && page != null) {
                ownBus = RunFinder.asTrip(timetable, AboardActivity.picked).legs.get(0);
                AboardActivity.picked = null;
                searchOrRender();
                if (driverStart == null) {
                    askDriverPlace(DRIVER_START);
                }
            }
            return;
        }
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

    /** @param isAgain whether to keep showing what was found until then */
    private void search(boolean isAgain) {
        int request = ++generation;
        if (leaveNow || ownBus != null) {
            departAt = AppData.now();
        }
        double[] goal = {ownTo.lat, ownTo.lon};
        double[] driverFrom = isJoiningLater() ? pointOf(driverStart) : null;
        double[] driverGoal = pointOf(driver);
        Trip.Leg onBus = ownBus;
        boolean isJoining = onBus != null || !LiftPlanner.startsTogether(resolvedOrigin, driverFrom);
        Planner.Options settings = Prefs.options(this);
        int extra = DETOUR_SECONDS[detour];
        boolean isFlexible = isDriverFlexible;
        boolean by = ownArriveBy && !hasFixedDriver() && onBus == null;
        boolean isTrempOn = Prefs.trempEnabled(this);
        long now = AppData.now();
        long time = hasFixedDriver() ? Math.max(now, driverLeavesAt) : departAt;
        long earliest =
                onBus != null ? now : isJoining && !isFlexible ? LiftPlanner.earliestStart(canLeaveAt(), time) : time;
        if (!isAgain) {
            loading = true;
            results = null;
            render();
        }
        Results found = new Results();
        found.isJoining = isJoining;
        found.isArriveBy = by;
        runInBackground(
                () -> {
                    DoorWalks.prepare(timetable, settings.maxWalk, onBus == null ? resolvedOrigin : null, goal);
                    LiveFeed live = Math.abs(earliest - now) < 5400 ? AppData.freshLiveFeed() : null;
                    Planner planner = Planner.withUsualDelays(timetable, settings, live, earliest);
                    LegTracker.LegTimes busTimes =
                            onBus == null ? null : RideGuide.legTimes(timetable, onBus, live, null);
                    StopsAhead ahead = onBus == null ? null : StopsAhead.of(timetable, onBus, busTimes, now);
                    if (onBus != null && ahead == null) {
                        found.buses.add(null);
                        return;
                    }
                    LiftPlanner lifts = onBus == null
                            ? new LiftPlanner(timetable, planner, resolvedOrigin, driverFrom, driverGoal, goal, extra)
                            : new LiftPlanner(timetable, planner, ahead, driverFrom, driverGoal, goal, extra);
                    found.lifts = !isJoining
                            ? lifts.startingTogether(time, by, now)
                            : !isFlexible
                                    ? lifts.joining(time, earliest)
                                    : by ? lifts.meetingToArriveBy(time, now) : lifts.meeting(time, now);
                    List<LiftPlanner.Lift> possible = found.lifts;
                    found.lifts = new ArrayList<>();
                    Trip alone = onBus != null
                            ? fromBus(onBus, settings, live, busTimes, goal, now)
                            : by || !isJoining || possible.isEmpty() ? byBus(planner, goal, earliest, by, now) : null;
                    for (LiftPlanner.Lift lift : possible) {
                        Trip bus = alone != null || by || !isJoining || onBus != null
                                ? alone
                                : byBus(planner, goal, lift.leaveAt, false, now);
                        if (isJoining && !lift.isWorthwhile() && bus != null && gain(lift, bus, by) < 60) {
                            found.bestAlone = found.bestAlone == null ? bus : found.bestAlone;
                            continue;
                        }
                        found.lifts.add(lift);
                        found.buses.add(bus);
                    }
                    if (isTrempOn && !found.lifts.isEmpty()) {
                        findTrempim(found, settings, live, goal, now);
                    }
                    if (found.lifts.isEmpty()) {
                        found.buses.add(found.bestAlone != null ? found.bestAlone : alone);
                    }
                    if (by && found.lifts.isEmpty() && found.bestAlone == null) {
                        Planner soonest = Planner.withUsualDelays(timetable, settings, AppData.freshLiveFeed(), now);
                        LiftPlanner leavingNow = new LiftPlanner(
                                timetable, soonest, resolvedOrigin, driverFrom, driverGoal, goal, extra);
                        List<LiftPlanner.Lift> others =
                                isJoining ? leavingNow.meeting(now, now) : leavingNow.startingTogether(now, false, now);
                        found.soonestArrival =
                                others.isEmpty() ? 0 : others.get(0).arrive();
                    }
                },
                () -> {
                    if (request != generation) {
                        return;
                    }
                    loading = false;
                    results = found;
                    render();
                    loadFootpaths(request, found);
                });
    }

    /** Looks for trempim before and after the best ride. */
    private void findTrempim(Results found, Planner.Options settings, LiveFeed live, double[] goal, long now) {
        LiftPlanner.Lift lift = found.lifts.get(0);
        if (lift.trip != null && lift.trip.rideCount() > 0) {
            double[] start = {timetable.stopLat[lift.stop] / 1e6, timetable.stopLon[lift.stop] / 1e6};
            found.trempAfter = Tremp.offersFor(timetable, settings, live, lift.trip, start, goal, lift.trip.startTime);
        }
        if (lift.before != null && lift.before.rideCount() > 0) {
            Prefs.Place meeting = stopPlace(lift.meetAt);
            Trip.Leg ride = lift.asTrip(0).cars().get(0);
            for (Tremp.Offer offer : Tremp.offersFor(
                    timetable,
                    settings,
                    live,
                    lift.before,
                    resolvedOrigin,
                    new double[] {meeting.lat, meeting.lon},
                    Math.max(now, lift.leaveAt))) {
                // Only where the user waits anyway, and if the driver can then come sooner.
                if (offer.insteadOfLeg >= 0
                        && Tremp.helpsBefore(timetable, settings, live, offer, ride, lift.trip, goal)) {
                    found.trempBefore.add(offer);
                }
            }
        }
    }

    private Trip fromBus(
            Trip.Leg bus, Planner.Options settings, LiveFeed live, LegTracker.LegTimes times, double[] goal, long now) {
        Trip current = new Trip();
        current.legs.add(bus);
        return Rerouter.fromBus(timetable, settings, live, current, 0, times, goal, now);
    }

    private Trip byBus(Planner planner, double[] goal, long time, boolean by, long now) {
        List<Trip> trips = planner.plan(resolvedOrigin[0], resolvedOrigin[1], goal[0], goal[1], time, by, 1, null);
        return trips.isEmpty() || by && trips.get(0).departure() < now ? null : trips.get(0);
    }
}

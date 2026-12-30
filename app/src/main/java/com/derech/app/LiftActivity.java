package com.derech.app;

import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds the best place to be dropped off when someone can drive the user part of the way. */
public class LiftActivity extends BaseActivity {
    static Prefs.Place from;
    static Prefs.Place to;
    static double[] origin;
    static long when;
    static boolean arriveBy;
    private static Prefs.Place driver;
    private static int detour = 1;
    private static final int[] DETOUR_MINUTES = {0, 300, 600, 1200};

    private Prefs.Place ownFrom;
    private Prefs.Place ownTo;
    private double[] resolvedOrigin;
    private long departAt;
    private boolean ownArriveBy;
    private boolean leaveNow;
    private LinearLayout page;
    private List<LiftPlanner.DropOff> dropOffs;
    private Trip busTrip;
    private Trip soonestTrip;
    private boolean loading;
    private int generation;

    BottomSheet.TimeSheet timeSheet;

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
        Ui.Page screen = ui.screen(this, "Ride part of the way");
        page = ui.column();
        screen.list.addView(page);
        if (driver == null) {
            render();
            if (state == null) {
                askDriverPlace();
            }
        } else {
            search();
        }
    }

    private void askDriverPlace() {
        startActivityForResult(new Intent(this, PlaceActivity.class).putExtra("hint", "Where is the driver going?"), 1);
    }

    static void other() {
        driver = null;
    }

    private void render() {
        page.removeAllViews();
        if (driver == null) {
            page.addView(
                    ui.pad(ui.body("Say where the driver is going, to see the best place to get out."), 16, 14, 16, 0));
        }
        page.addView(ui.pad(
                ui.small("From " + (ownFrom.isCurrentLocation ? "where you are" : ownFrom.name) + " to " + ownTo.name),
                16,
                12,
                16,
                8));
        LinearLayout header = ui.column();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(ui.dp(56));
        ui.pad(header, 14, 6, 10, 6);
        header.addView(ui.text("The driver is going to", 13, ui.MUTED, Ui.REGULAR));
        header.addView(ui.oneLine(ui.text(
                driver == null ? "Choose a place" : driver.name, 17, driver == null ? ui.MUTED : ui.INK, Ui.MEDIUM)));
        ui.tappable(header, ui.SURFACE, view -> askDriverPlace());
        page.addView(header, ui.fillWidth(16, 0, 16, 12));
        page.addView(
                ui.segmented(
                        new String[] {"Leave now", "Leave at", "Arrive by"},
                        ownArriveBy ? 2 : leaveNow ? 0 : 1,
                        choice -> {
                            if (choice == 0) {
                                ownArriveBy = false;
                                leaveNow = true;
                                departAt = AppData.now();
                                if (driver == null) {
                                    render();
                                } else {
                                    search();
                                }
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
        page.addView(ui.pad(ui.small("How far out of their way may they go?"), 16, 0, 16, 6));
        page.addView(
                ui.segmented(new String[] {"Not at all", "5 min", "10 min", "20 min"}, detour, choice -> {
                    detour = choice;
                    if (driver == null) {
                        render();
                    } else {
                        search();
                    }
                }),
                ui.fillWidth(16, 0, 16, 12));
        if (loading) {
            page.addView(ui.pad(ui.body("Working out the best place to get out…"), 16, 12, 16, 0));
        } else if (dropOffs != null && dropOffs.isEmpty()) {
            page.addView(ui.pad(
                    ui.body(
                            ownArriveBy
                                    ? (soonestTrip == null
                                            ? "You can't be there by "
                                                    + dayLabel(departAt)
                                                    + IsraelTime.formatTime(departAt)
                                                    + "."
                                            : "You can't be there by "
                                                    + dayLabel(departAt)
                                                    + IsraelTime.formatTime(departAt)
                                                    + ". Leaving now, the soonest is "
                                                    + IsraelTime.formatTime(soonestTrip.arrival())
                                                    + ".")
                                    : "No way found from anywhere on that drive."),
                    16,
                    12,
                    16,
                    0));
        } else if (dropOffs != null) {
            page.addView(ui.pad(
                    ui.small(
                            busTrip == null
                                    ? (ownArriveBy
                                            ? "By bus alone you can't make it."
                                            : "By bus alone there is no way.")
                                    : ownArriveBy
                                            ? "By bus alone you'd leave by "
                                                    + IsraelTime.formatTime(busTrip.departure())
                                                    + "."
                                            : "By bus alone you'd arrive at "
                                                    + IsraelTime.formatTime(busTrip.arrival())
                                                    + "."),
                    16,
                    0,
                    16,
                    4));
            boolean best = true;
            for (LiftPlanner.DropOff dropOff : dropOffs) {
                LinearLayout card = ui.column();
                ui.pad(card, 16, 12, 16, 12);
                long gain = busTrip == null
                        ? 0
                        : ownArriveBy ? dropOff.leaveAt - busTrip.departure() : busTrip.arrival() - dropOff.arrive();
                card.addView(ui.text(
                        ownArriveBy
                                ? "Leave by " + dayLabel(dropOff.leaveAt) + IsraelTime.formatTime(dropOff.leaveAt)
                                : "Arrive " + dayLabel(dropOff.arrive()) + IsraelTime.formatTime(dropOff.arrive()),
                        best ? 30 : 22,
                        ui.INK,
                        Ui.BOLD));
                if (busTrip != null) {
                    card.addView(ui.text(
                            gain >= 60
                                    ? Names.formatMinutes(gain) + (ownArriveBy ? " later" : " sooner") + " than by bus"
                                    : gain > -60
                                            ? "The same as by bus"
                                            : Names.formatMinutes(-gain)
                                                    + (ownArriveBy ? " earlier" : " later")
                                                    + " than by bus",
                            16,
                            gain >= 60 ? ui.LIVE : ui.MUTED,
                            Ui.MEDIUM));
                }
                card.addView(
                        ui.text(
                                dropOff.driveSeconds < 180
                                        ? "Skip the ride: the bus from near the start is as good"
                                        : (best ? "Get out at " : "Or get out at ")
                                                + Names.stopWithCode(timetable, dropOff.stop)
                                                + ", "
                                                + Names.cityName(timetable, dropOff.stop),
                                18,
                                ui.ACCENT,
                                Ui.MEDIUM),
                        ui.fillWidth(0, 6, 0, 0));
                card.addView(
                        ui.small("About "
                                + Names.formatMinutes(dropOff.driveSeconds)
                                + " in the car, there around "
                                + IsraelTime.formatTime(dropOff.arriveAtStop)
                                + (ownArriveBy ? ", arrive " + IsraelTime.formatTime(dropOff.arrive()) : "")
                                + (dropOff.detourSeconds >= 60
                                        ? ", " + Names.formatMinutes(dropOff.detourSeconds) + " extra for the driver"
                                        : "")),
                        ui.fillWidth(0, 2, 0, 0));
                FlowLayout chips = new FlowLayout(this, ui.dp(5), ui.dp(6));
                double[] ends = {resolvedOrigin[0], resolvedOrigin[1], ownTo.lat, ownTo.lon};
                boolean first = true;
                StringBuilder text = new StringBuilder();
                boolean live = false;
                for (Trip.Leg leg : dropOff.trip.legs) {
                    if (leg.walk && (leg.metres < 15 || leg.seconds() < 20)) {
                        continue;
                    }
                    if (!first) {
                        chips.addView(ui.text("›", 16, ui.MUTED, Ui.REGULAR));
                    }
                    first = false;
                    if (leg.walk) {
                        chips.addView(ui.walkLabel(leg.seconds(), 14, Footpaths.isGuess(timetable, leg, ends)));
                    } else {
                        chips.addView(ui.lineBadge(timetable, timetable.routeOf(leg.line), 15));
                        live |= leg.live;
                        if (text.length() == 0) {
                            text.append(Names.lineName(timetable, timetable.routeOf(leg.line)))
                                    .append(" at ")
                                    .append(IsraelTime.formatTime(leg.from))
                                    .append(" from ")
                                    .append(Names.stopWithCode(timetable, leg.fromStop));
                        }
                    }
                }
                card.addView(chips, ui.fillWidth(0, 8, 0, 0));
                if (text.length() > 0) {
                    card.addView(ui.small(text.toString()), ui.fillWidth(0, 6, 0, 0));
                }
                card.addView(RowViews.liveMark(ui, live, false, 14), ui.fillWidth(0, 2, 0, 0));
                ui.tappable(
                        card,
                        0,
                        view -> startActivity(TripActivity.intentFor(
                                this,
                                timetable,
                                dropOff.trip,
                                new Prefs.Place(
                                        Names.stopWithCode(timetable, dropOff.stop),
                                        "",
                                        timetable.stopLat[dropOff.stop] / 1e6,
                                        timetable.stopLon[dropOff.stop] / 1e6),
                                ownTo,
                                new double[] {
                                    timetable.stopLat[dropOff.stop] / 1e6,
                                    timetable.stopLon[dropOff.stop] / 1e6,
                                    ownTo.lat,
                                    ownTo.lon
                                })));
                page.addView(card);
                page.addView(ui.divider());
                best = false;
            }
            page.addView(ui.pad(
                    ui.small("Driving times don't include traffic, so 5 to 15 min are added before the bus."),
                    16,
                    12,
                    16,
                    0));
        }
    }

    private static String dayLabel(long at) {
        int day = IsraelTime.dayOf(at);
        int n = IsraelTime.dayOf(AppData.now());
        return day == n ? "" : Names.formatDate(day, n).toLowerCase(Locale.US) + " ";
    }

    private void openTimeSheet(boolean arrive) {
        long at =
                !leaveNow ? departAt : arrive ? (AppData.now() + 7200) / 900 * 900 : (AppData.now() + 1800) / 300 * 300;
        timeSheet = BottomSheet.pickTime(this, arrive ? "Arrive by" : "Leave at", at, chosen -> {
            ownArriveBy = arrive;
            leaveNow = false;
            departAt = chosen;
            if (driver == null) {
                render();
            } else {
                search();
            }
        });
    }

    @Override
    protected void onActivityResult(int code, int res, Intent intent) {
        if (res != RESULT_OK || PlaceActivity.result == null) {
            return;
        }
        driver = PlaceActivity.result;
        PlaceActivity.result = null;
        if (timetable != null && page != null) {
            search();
        }
    }

    private void search() {
        int request = ++generation;
        double[] to = {ownTo.lat, ownTo.lon};
        double[] driverGoal = driver.isCurrentLocation ? resolvedOrigin : new double[] {driver.lat, driver.lon};
        Planner.Options settings = Prefs.options(this);
        int extra = DETOUR_MINUTES[detour];
        boolean by = this.ownArriveBy;
        long time = this.departAt;
        loading = true;
        dropOffs = null;
        soonestTrip = null;
        render();
        List<LiftPlanner.DropOff> found = new ArrayList<>();
        Trip[] alone = {null, null};
        runInBackground(
                () -> {
                    DoorWalks.prepare(timetable, settings.maxWalk, resolvedOrigin, to);
                    LiveFeed live = Math.abs(time - AppData.now()) < 5400 ? AppData.freshLiveFeed() : null;
                    found.addAll(LiftPlanner.dropOffs(
                            timetable, settings, live, resolvedOrigin, driverGoal, to, time, by, AppData.now(), extra));
                    List<Trip> busTrips = Planner.withUsualDelays(timetable, settings, live, time)
                            .plan(resolvedOrigin[0], resolvedOrigin[1], to[0], to[1], time, by, 1, null);
                    if (!busTrips.isEmpty()) {
                        alone[0] = busTrips.get(0);
                    }
                    if (by && alone[0] != null && alone[0].departure() < AppData.now()) {
                        alone[0] = null;
                    }
                    if (by && found.isEmpty()) {
                        List<LiftPlanner.DropOff> options = LiftPlanner.dropOffs(
                                timetable,
                                settings,
                                AppData.freshLiveFeed(),
                                resolvedOrigin,
                                driverGoal,
                                to,
                                AppData.now(),
                                false,
                                AppData.now(),
                                extra);
                        if (!options.isEmpty()) {
                            alone[1] = options.get(0).trip;
                        }
                    }
                },
                () -> {
                    if (request != generation) {
                        return;
                    }
                    loading = false;
                    dropOffs = found;
                    busTrip = alone[0];
                    soonestTrip = alone[1];
                    render();
                });
    }
}

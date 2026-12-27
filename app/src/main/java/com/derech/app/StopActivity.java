package com.derech.app;

import android.content.Intent;
import android.location.Location;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Live and scheduled departures at a stop. */
public class StopActivity extends BaseActivity {
    private int stop = -1;
    private int mode;
    private int day;
    private int shown = 25;
    private final Set<Integer> lineFilter = new HashSet<>();
    private Ui.Page screen;
    private TextView starIcon;
    private LinearLayout top;
    private LinearLayout departures;
    private Map<Long, Long> arrivals;
    private boolean loading;

    private boolean scrollToNow;

    private HorizontalScrollView lineChips;

    @Override
    void onTimetableReady(Bundle state) {
        int code = getIntent().getIntExtra("code", 0);
        int requested = getIntent().getIntExtra("stop", -1);
        if (requested >= 0 && requested < timetable.stopCount() && timetable.stopCode[requested] == code) {
            stop = requested;
        } else {
            for (int i = 0; i < timetable.stopCount(); i++) {
                if (timetable.stopCode[i] == code && timetable.isServed(i)) {
                    stop = i;
                    break;
                }
            }
        }
        if (stop < 0) {
            Ui.toast(this, "That stop is not in the current timetable");
            finish();
            return;
        }
        day = IsraelTime.dayOf(AppData.now());
        if (state != null) {
            mode = state.getInt("mode");
            day = Math.max(day - 1, state.getInt("day", day));
        }
        screen = ui.screen(this, Names.stopName(timetable, stop));
        starIcon = ui.iconButton("☆", "Star this stop", view -> {
            Prefs.setStarred(this, "stop", starId(), !isStarred());
            updateStar();
        });
        screen.bar.addView(starIcon);
        updateStar();
        LinearLayout row = ui.row();
        ui.pad(row, 16, 12, 16, 4);
        String street = timetable.text(timetable.stopStreet[stop]);
        String platform = timetable.text(timetable.stopPlatform[stop]);
        row.addView(
                ui.small(Names.cityName(timetable, stop)
                        + ", stop number "
                        + code
                        + (platform.length() > 0 ? ", platform " + platform : "")
                        + (Names.hebrew ? "" : "\n" + timetable.text(timetable.stopName[stop]))),
                Ui.fillWeight());
        Location location = LocationTracker.recentLocation(1800);
        if (location != null) {
            int distance = (int) (Math.hypot(
                            timetable.stopX[stop] - Timetable.toX(location.getLongitude()),
                            timetable.stopY[stop] - Timetable.toY(location.getLatitude()))
                    * Planner.DETOUR);
            if (distance < 20000) {
                row.addView(ui.distanceLabel(distance, 17), ui.wrapContent(10, 0, 0, 0));
            }
        }
        screen.list.addView(row);
        LinearLayout act = ui.row();
        ui.pad(act, 16, 8, 16, 12);
        act.addView(ui.secondaryButton("Go here", view -> planRoute(false)), Ui.fillWeight());
        LinearLayout.LayoutParams buttonWeight = Ui.fillWeight();
        buttonWeight.leftMargin = ui.dp(8);
        act.addView(ui.secondaryButton("Leave from here", view -> planRoute(true)), buttonWeight);
        buttonWeight = Ui.fillWeight();
        buttonWeight.leftMargin = ui.dp(8);
        act.addView(
                ui.secondaryButton(
                        "Map",
                        view -> open(
                                MainActivity.class,
                                "map",
                                1,
                                "lat",
                                timetable.stopLat[stop] / 1e6,
                                "lon",
                                timetable.stopLon[stop] / 1e6)),
                buttonWeight);
        screen.list.addView(act);
        top = ui.column();
        screen.list.addView(top);
        departures = ui.column();
        screen.list.addView(departures);
        render();
    }

    private String starId() {
        return String.valueOf(timetable.stopCode[stop]);
    }

    private boolean isStarred() {
        return Prefs.starred(this, "stop", starId());
    }

    private void updateStar() {
        starIcon.setText(isStarred() ? "★" : "☆");
        starIcon.setTextColor(isStarred() ? ui.ACCENT : ui.INK);
    }

    private void planRoute(boolean from) {
        MainActivity.pendingPlace = new Prefs.Place(
                Names.stopName(timetable, stop),
                Names.cityName(timetable, stop) + ", stop " + starId(),
                timetable.stopLat[stop] / 1e6,
                timetable.stopLon[stop] / 1e6);
        MainActivity.pendingIsOrigin = from;
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private void scrollToView(View view) {
        scrollToNow = false;
        screen.scroll.post(
                () -> screen.scroll.scrollTo(0, Math.max(0, departures.getTop() + view.getTop() - ui.dp(150))));
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("mode", mode);
        state.putInt("day", day);
    }

    @Override
    void refresh() {
        if (stop < 0 || loading) {
            return;
        }
        loading = true;
        runInBackground(
                () -> {
                    AppData.refreshLiveFeed();
                    arrivals = LiveFeed.arrivalsByTrip(
                            timetable,
                            AppData.arrivalsAt(Collections.singletonList(timetable.stopCode[stop])),
                            timetable.stopCode[stop]);
                },
                () -> {
                    loading = false;
                    render();
                });
    }

    private void render() {
        top.removeAllViews();
        LinearLayout pick = ui.segmented(new String[] {"Coming up", "Full timetable"}, mode, choice -> {
            mode = choice;
            shown = 25;
            scrollToNow = choice == 1;
            if (choice == 0) {
                screen.scroll.scrollTo(0, 0);
            }
            render();
        });
        top.addView(pick, ui.fillWidth(16, 0, 16, 8));
        if (mode == 1) {
            top.addView(
                    RowViews.dayStrip(this, day, chosenDay -> {
                        day = chosenDay;
                        render();
                    }),
                    ui.fillWidth(16, 0, 16, 8));
        }
        List<Lines.Line> here = lines.linesAt(stop);
        if (here.size() > 1) {
            HorizontalScrollView scroller = new HorizontalScrollView(this);
            scroller.setHorizontalScrollBarEnabled(false);
            LinearLayout chipRow = ui.row();
            ui.pad(chipRow, 16, 0, 16, 0);
            chipRow.addView(chip("All", lineFilter.isEmpty(), view -> {
                lineFilter.clear();
                render();
            }));
            for (Lines.Line line : here) {
                chipRow.addView(chip(
                        timetable.routeType[line.route] == 2
                                ? lines.endsLabel(line)
                                : Names.lineName(timetable, line.route),
                        lineFilter.contains(line.id),
                        view -> {
                            if (!lineFilter.remove(line.id)) {
                                lineFilter.add(line.id);
                            }
                            render();
                        }));
            }
            scroller.addView(chipRow);
            int keep = lineChips == null ? 0 : lineChips.getScrollX();
            lineChips = scroller;
            top.addView(scroller, ui.fillWidth(0, 0, 0, 8));
            int firstShown = keep;
            scroller.post(() -> {
                if (lineChips != null) {
                    lineChips.scrollTo(firstShown, 0);
                }
            });
        }
        this.departures.removeAllViews();
        long now = AppData.now();
        LiveFeed live = AppData.freshLiveFeed();
        List<Lines.Departure> departures = mode == 0
                ? lines.nextDepartures(stop, live, arrivals, now, 200)
                : lines.stopDeparturesOn(stop, day, live, arrivals, now);
        List<Lines.Departure> filtered = new ArrayList<>();
        for (Lines.Departure departure : departures) {
            if (lineFilter.isEmpty() || lineFilter.contains(lines.byPattern[timetable.linePattern[departure.line]])) {
                filtered.add(departure);
            }
        }
        if (mode == 0 && live == null && AppData.liveProblem != null) {
            this.departures.addView(ui.pad(
                    ui.text(AppData.liveProblem + ". Showing the timetable.", 14, ui.WARN, Ui.REGULAR), 16, 4, 16, 8));
        }
        if (filtered.isEmpty()) {
            this.departures.addView(ui.pad(
                    ui.body(
                            mode == 0
                                    ? "Nothing leaves here in the next 24 hours."
                                    : "Nothing leaves here on this day."),
                    16,
                    20,
                    16,
                    20));
        }
        int n = 0;
        boolean split = false;
        for (Lines.Departure departure : filtered) {
            if (mode == 0 && n >= shown) {
                this.departures.addView(
                        ui.secondaryButton("Show more", view -> {
                            shown += 40;
                            render();
                        }),
                        ui.fillWidth(16, 12, 16, 0));
                break;
            }
            if (mode == 1 && !split && !departure.gone && n > 0) {
                View view = new View(this);
                view.setBackgroundColor(ui.ACCENT);
                this.departures.addView(view, Ui.params(-1, ui.dp(2)));
            }
            View row = RowViews.departureRow(this, departure, now, mode == 1, stop);
            this.departures.addView(row);
            if (mode == 1 && !departure.gone && !split && n > 5 && scrollToNow) {
                scrollToView(row);
            }
            if (!departure.gone) {
                split = true;
            }
            this.departures.addView(ui.divider());
            n++;
        }
        if (mode == 1 && !filtered.isEmpty()) {
            this.departures.addView(ui.pad(
                    ui.small(filtered.size()
                            + " departures. Times are scheduled; a green ● time"
                            + " beside one is its live time."),
                    16,
                    12,
                    16,
                    0));
        }
    }

    private View chip(String text, boolean on, View.OnClickListener onTap) {
        TextView label = ui.text(text, 15, on ? ui.ON_ACCENT : ui.INK, Ui.MEDIUM);
        label.setGravity(Gravity.CENTER);
        label.setMinWidth(ui.dp(48));
        label.setMinHeight(ui.dp(44));
        ui.pad(label, 10, 0, 10, 0);
        ui.tappable(label, on ? ui.ACCENT : ui.SURFACE, onTap);
        label.setSelected(on);
        label.setLayoutParams(ui.wrapContent(0, 0, 4, 0));
        return label;
    }
}

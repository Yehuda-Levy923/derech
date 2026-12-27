package com.derech.app;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The stops and times of a single departure. */
public class RunActivity extends BaseActivity {
    private int line;
    private int trip;
    private int day;
    private int highlighted;
    private Ui.Page screen;
    private LinearLayout page;
    private boolean loading;
    private boolean scrolled;

    @Override
    void onTimetableReady(Bundle state) {
        if (getIntent().getLongExtra("made", 0) != timetable.builtAt) {
            finish();
            return;
        }
        line = getIntent().getIntExtra("line", 0);
        trip = getIntent().getIntExtra("trip", 0);
        day = getIntent().getIntExtra("day", 0);
        highlighted = getIntent().getIntExtra("at", 0);
        int pat = timetable.linePattern[line];
        screen = ui.screen(this, "");
        screen.bar.removeView(screen.title);
        screen.bar.addView(ui.lineBadge(timetable, timetable.routeOf(line), 20), ui.wrapContent(4, 0, 12, 0));
        screen.bar.addView(ui.oneLine(ui.title("To " + Names.destination(timetable, pat))), Ui.fillWeight());
        page = ui.column();
        screen.list.addView(page);
        render();
    }

    @Override
    void refresh() {
        if (page == null || loading) {
            return;
        }
        loading = true;
        runInBackground(() -> AppData.refreshLiveFeed(), () -> {
            loading = false;
            render();
        });
    }

    private void render() {
        page.removeAllViews();
        int pat = timetable.linePattern[line];
        int n = timetable.patternLength(pat);
        long mid = IsraelTime.midnight(day);
        long now = AppData.now();
        LiveFeed live = AppData.freshLiveFeed();
        LiveFeed.Bus bus = live == null ? null : live.busOn(trip, day);
        LinearLayout header = ui.column();
        ui.pad(header, 16, 12, 16, 12);
        header.addView(ui.body("Leaves "
                + Names.stopWithCode(timetable, timetable.stopAt(pat, 0))
                + " at "
                + IsraelTime.formatTime(mid + timetable.departure(trip, 0))
                + ", "
                + Names.formatDate(day, IsraelTime.dayOf(now))
                        .replace("Today", "today")
                        .replace("Tomorrow", "tomorrow")));
        header.addView(
                RowViews.liveMark(
                        ui,
                        bus != null,
                        mid + timetable.departure(trip, 0) < now + 600 && mid + timetable.arrival(trip, n - 1) > now,
                        15),
                ui.fillWidth(0, 6, 0, 2));
        if (bus != null) {
            header.addView(ui.text(
                    (bus.passed < 0
                                    ? "Waiting to set out"
                                    : Character.toUpperCase(RowViews.describeDelay(bus.delay)
                                                    .charAt(0))
                                            + RowViews.describeDelay(bus.delay).substring(1))
                            + ". Bus seen "
                            + Math.max(0, now - bus.reportedAt)
                            + " s ago"
                            + (bus.speed >= 0 ? ", " + bus.speed + " km/h" : ""),
                    15,
                    ui.LIVE,
                    Ui.MEDIUM));
        } else if (mid + timetable.arrival(trip, n - 1) < now) {
            header.addView(ui.small("This one has finished, by the timetable."));
        } else if (mid + timetable.departure(trip, 0) < now) {
            MissChance.Doubt doubt = MissChance.doubtAbout(timetable, live, line, trip, day, false, now);
            header.addView(
                    doubt == null
                            ? ui.small("It should be on the road, but it isn't reporting where it is.")
                            : ui.text(doubt.text, 14, doubt.isStrong() ? ui.WARN : ui.MUTED, Ui.REGULAR));
        } else {
            header.addView(ui.small("It hasn't set out yet."));
        }
        if (bus == null) {
            String usual = RowViews.usualDelayText(timetable, line, trip, day, Math.min(highlighted, n - 1));
            if (usual != null) {
                header.addView(ui.small(usual + "."));
            }
        }
        page.addView(header);
        LinearLayout act = ui.row();
        ui.pad(act, 16, 0, 16, 12);
        act.addView(
                ui.secondaryButton(
                        "Map",
                        view -> open(
                                MapActivity.class,
                                "pattern",
                                pat,
                                "trip",
                                trip,
                                "day",
                                day,
                                "made",
                                timetable.builtAt)),
                Ui.fillWeight());
        LinearLayout.LayoutParams nameWeight = Ui.fillWeight();
        nameWeight.leftMargin = ui.dp(8);
        act.addView(
                ui.secondaryButton(
                        "All departures",
                        view -> open(
                                LineActivity.class,
                                "key",
                                lines.key(lines.lines.get(lines.byPattern[pat])),
                                "pattern",
                                pat,
                                "at",
                                timetable.stopAt(pat, Math.min(highlighted, n - 2)))),
                nameWeight);
        page.addView(act);
        page.addView(ui.divider());
        View highlightedRow = null;
        for (int i = 0; i < n; i++) {
            int stop = timetable.stopAt(pat, i);
            long sched = mid + (i == 0 ? timetable.departure(trip, i) : timetable.arrival(trip, i));
            boolean past = bus != null ? i <= bus.passed : sched < now;
            LinearLayout stopRow = ui.row();
            ui.pad(stopRow, 16, 6, 16, 6);
            stopRow.setMinimumHeight(ui.dp(52));
            if (i == highlighted) {
                stopRow.setBackgroundColor(ui.SURFACE);
            }
            LinearLayout times = ui.column();
            times.setMinimumWidth(ui.timeColumnWidth(78));
            long real = bus != null && !past ? sched + bus.delay : sched;
            times.addView(ui.text(
                    IsraelTime.formatTime(real),
                    17,
                    past ? ui.MUTED : bus != null ? ui.LIVE : ui.INK,
                    past ? Ui.REGULAR : Ui.MEDIUM));
            if (bus != null && !past) {
                times.addView(ui.text(IsraelTime.formatTime(sched) + " sched.", 12, ui.MUTED, Ui.REGULAR));
            }
            stopRow.addView(times);
            LinearLayout texts = ui.column();
            texts.addView(ui.text(
                    Names.stopWithCode(timetable, stop),
                    16,
                    past ? ui.MUTED : ui.INK,
                    i == highlighted ? Ui.MEDIUM : Ui.REGULAR));
            int flags = timetable.patternFlags[timetable.patternStart[pat] + i];
            String note = i > 0 && i < n - 1 && (flags & Timetable.PICKUP) == 0
                    ? "Getting off only"
                    : i > 0 && i < n - 1 && (flags & Timetable.DROPOFF) == 0 ? "Getting on only" : null;
            if (note != null) {
                texts.addView(ui.text(note, 13, ui.MUTED, Ui.REGULAR));
            }
            stopRow.addView(texts, Ui.fillWeight());
            if (bus != null && bus.passed + 1 == i) {
                TextView label = ui.text(bus.passed < 0 ? "Bus here" : "Next", 13, 0xFFFFFFFF, Ui.MEDIUM);
                label.setBackgroundColor(Names.operatorColor(timetable, timetable.routeOf(line)));
                label.setGravity(Gravity.CENTER);
                stopRow.addView(ui.pad(label, 8, 3, 8, 3), ui.wrapContent(8, 0, 0, 0));
            }
            View rowView = stopRow;
            ui.tappable(
                    stopRow,
                    i == highlighted ? ui.SURFACE : 0,
                    view -> open(StopActivity.class, "code", timetable.stopCode[stop], "stop", stop));
            page.addView(stopRow);
            if (i == highlighted) {
                highlightedRow = rowView;
            }
        }
        if (!scrolled && highlightedRow != null && highlighted > 5) {
            scrolled = true;
            View marked = highlightedRow;
            screen.scroll.post(() -> screen.scroll.scrollTo(0, Math.max(0, marked.getTop() - ui.dp(120))));
        }
    }
}

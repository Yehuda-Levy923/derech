package com.derech.app;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** A line's departures on any day, from any of its stops, and its buses on the road. */
public class LineActivity extends BaseActivity {
    private Lines.Line line;
    private List<List<Integer>> directions;
    private int direction;
    private int day;
    private int stop = -1;
    private int stopsShown;
    private Ui.Page screen;
    private LinearLayout page;
    private TextView starIcon;
    private boolean loading;
    // Opens at the next departure, with earlier ones above it.
    private boolean scrollToNow = true;

    @Override
    void onTimetableReady(Bundle state) {
        line = lines.lineByKey(getIntent().getStringExtra("key"));
        if (line == null) {
            Ui.toast(this, "That line is not in the current timetable");
            finish();
            return;
        }
        directions = lines.directions(line);
        day = IsraelTime.dayOf(AppData.now());
        int at = getIntent().getIntExtra("pattern", -1);
        for (int i = 0; i < directions.size(); i++) {
            if (directions.get(i).contains(at)) {
                direction = i;
            }
        }
        int position = getIntent().getIntExtra("at", -1);
        if (at >= 0 && position >= 0 && position < timetable.stopCount()) {
            stop = position;
        }
        if (state != null) {
            direction = Math.min(directions.size() - 1, state.getInt("dir"));
            day = Math.max(day - 1, state.getInt("day", day));
            int savedStop = state.getInt("stop", -1);
            if (savedStop < timetable.stopCount()) {
                stop = savedStop;
            }
        }
        screen = ui.screen(this, "");
        screen.bar.removeView(screen.title);
        screen.bar.addView(ui.lineBadge(timetable, line.route, 20), ui.wrapContent(4, 0, 12, 0));
        screen.bar.addView(
                ui.oneLine(ui.text(Names.lineDescription(timetable, line.route), 16, ui.MUTED, Ui.REGULAR)),
                Ui.fillWeight());
        starIcon = ui.iconButton("☆", "Star this line", view -> {
            Prefs.setStarred(this, "line", lines.key(line), !Prefs.starred(this, "line", lines.key(line)));
            updateStar();
        });
        screen.bar.addView(starIcon);
        updateStar();
        page = ui.column();
        screen.list.addView(page);
        render();
    }

    private void updateStar() {
        boolean on = Prefs.starred(this, "line", lines.key(line));
        starIcon.setText(on ? "★" : "☆");
        starIcon.setTextColor(on ? ui.ACCENT : ui.INK);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("dir", direction);
        state.putInt("day", day);
        state.putInt("stop", stop);
    }

    @Override
    long refreshInterval() {
        return 30000;
    }

    @Override
    void refresh() {
        if (line == null || loading) {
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
        List<Integer> pats = directions.get(direction);
        int main = pats.get(0);
        if (directions.size() > 1) {
            String[] names = new String[directions.size()];
            for (int i = 0; i < names.length; i++) {
                names[i] =
                        "To " + Names.destination(timetable, directions.get(i).get(0));
            }
            page.addView(
                    ui.segmented(names, direction, choice -> {
                        direction = choice;
                        stop = -1;
                        render();
                    }),
                    ui.fillWidth(16, 12, 16, 8));
        } else {
            page.addView(ui.pad(ui.title(lines.endsLabel(this.line)), 16, 12, 16, 8));
        }
        page.addView(
                RowViews.dayStrip(this, day, chosenDay -> {
                    day = chosenDay;
                    render();
                }),
                ui.fillWidth(16, 0, 16, 8));

        LinearLayout at = ui.column();
        ui.pad(at, 14, 10, 14, 10);
        at.addView(ui.small("Times leaving"));
        int fromStop = stop < 0 ? timetable.stopAt(main, 0) : stop;
        at.addView(ui.stopLabel("", timetable, fromStop, "  ▾", 16, ui.INK, Ui.MEDIUM));
        ui.tappable(at, ui.SURFACE, view -> chooseStop(main));
        page.addView(at, ui.fillWidth(16, 0, 16, 12));

        long now = AppData.now();
        LiveFeed live = AppData.freshLiveFeed();
        List<Lines.Departure> departures = lines.departuresOn(pats, stop, day, live, null, now);
        if (departures.isEmpty()) {
            page.addView(ui.pad(ui.body("No departures on this day."), 16, 12, 16, 12));
        }
        // The hour on the left, with its departures beside it.
        int hour = -1;
        LinearLayout cells = null;
        LinearLayout line = null;
        boolean next = false;
        boolean odd = false;
        boolean hasLive = false;
        int perRow = Math.max(3, (int) ((getResources().getDisplayMetrics().widthPixels / ui.density - 84) / 66));
        int inRow = 0;
        for (Lines.Departure departure : departures) {
            int departureHour = (int) ((departure.scheduled - IsraelTime.midnight(day)) / 3600);
            if (departureHour != hour) {
                hour = departureHour;
                line = ui.row();
                line.setGravity(Gravity.TOP);
                ui.pad(line, 16, 4, 16, 4);
                TextView hourLabel = ui.text(departureHour % 24 + ":", 16, ui.MUTED, Ui.MEDIUM);
                hourLabel.setGravity(Gravity.CENTER_VERTICAL);
                hourLabel.setMinHeight(ui.dp(44));
                hourLabel.setMinWidth(ui.dp(44));
                line.addView(hourLabel);
                cells = ui.column();
                line.addView(cells, Ui.fillWeight());
                page.addView(line);
                page.addView(ui.divider());
                inRow = perRow;
            }
            if (inRow == perRow) {
                cells.addView(ui.row());
                inRow = 0;
            }
            boolean other = timetable.linePattern[departure.line] != main;
            odd |= other;
            hasLive |= departure.live && !departure.gone;
            TextView time = ui.text(
                    IsraelTime.formatTime(departure.scheduled) + (other ? "*" : ""),
                    17,
                    departure.gone ? ui.MUTED : departure.live ? ui.LIVE : ui.INK,
                    departure.gone ? Ui.REGULAR : Ui.MEDIUM);
            time.setGravity(Gravity.CENTER);
            time.setMinHeight(ui.dp(44));
            time.setMinWidth(ui.dp(64));
            int back = 0;
            if (!departure.gone && !next && day == IsraelTime.dayOf(now)) {
                next = true;
                back = ui.SURFACE;
                if (scrollToNow && hour > 4) {
                    View view = line;
                    screen.scroll.post(
                            () -> screen.scroll.scrollTo(0, Math.max(0, page.getTop() + view.getTop() - ui.dp(150))));
                }
                scrollToNow = false;
            }
            if (departure.live && !departure.gone && Math.abs(departure.expected - departure.scheduled) >= 60) {
                time.setText(time.getText() + "\n● " + IsraelTime.formatTime(departure.expected));
                time.setTextSize(14);
            } else if (departure.live && !departure.gone) {
                time.setText("● " + time.getText());
            }
            time.setContentDescription(IsraelTime.formatTime(departure.scheduled)
                    + (departure.gone
                            ? ", gone"
                            : departure.live ? ", live, expected " + IsraelTime.formatTime(departure.expected) : ""));
            ui.tappable(
                    time,
                    back,
                    view -> open(
                            RunActivity.class,
                            "line",
                            departure.line,
                            "trip",
                            departure.trip,
                            "day",
                            departure.day,
                            "at",
                            departure.position,
                            "made",
                            timetable.builtAt));
            ((LinearLayout) cells.getChildAt(cells.getChildCount() - 1)).addView(time);
            inRow++;
        }
        if (!departures.isEmpty()) {
            String note = departures.size() + " departures. Tap one to see every stop.";
            note += hasLive
                    ? " Green ● is live, with the live time under the scheduled one. The rest are scheduled only."
                    : " All of these are scheduled only: nothing is live for them now.";
            if (odd) {
                note += " * drives a different route or starts somewhere else.";
            }
            page.addView(ui.pad(ui.small(note), 16, 12, 16, 0));
        }

        List<LiveFeed.Bus> out = new ArrayList<>();
        if (live != null) {
            for (LiveFeed.Bus bus : live.buses) {
                if (bus.line >= 0 && pats.contains(timetable.linePattern[bus.line])) {
                    out.add(bus);
                }
            }
        }
        page.addView(ui.sectionHeader(
                live == null
                        ? (AppData.liveProblem == null ? "Buses on the road" : AppData.liveProblem)
                        : out.isEmpty()
                                ? "No buses on the road right now"
                                : out.size() == 1 ? "1 bus on the road" : out.size() + " buses on the road"));
        for (LiveFeed.Bus bus : out) {
            int pat = timetable.linePattern[bus.line];
            int names = Math.min(timetable.patternLength(pat) - 1, bus.passed + 1);
            LinearLayout column = ui.column();
            ui.pad(column, 16, 8, 16, 8);
            column.addView(ui.stopLabel(
                    bus.passed < 0 ? "Waiting at " : "Next stop: ",
                    timetable,
                    timetable.stopAt(pat, names),
                    "",
                    16,
                    ui.INK,
                    Ui.REGULAR));
            column.addView(ui.text(
                    "Left at "
                            + IsraelTime.formatTime(bus.originDeparture)
                            + ", "
                            + RowViews.describeDelay(bus.delay)
                            + ", seen "
                            + Math.max(0, now - bus.reportedAt)
                            + " s ago",
                    14,
                    ui.LIVE,
                    Ui.REGULAR));
            ui.tappable(
                    column,
                    0,
                    view -> open(
                            RunActivity.class,
                            "line",
                            bus.line,
                            "trip",
                            bus.trip,
                            "day",
                            bus.day,
                            "at",
                            Math.max(0, bus.passed),
                            "made",
                            timetable.builtAt));
            page.addView(column);
        }
        page.addView(
                ui.secondaryButton(
                        "Show on a map", view -> open(MapActivity.class, "pattern", main, "made", timetable.builtAt)),
                ui.fillWidth(16, 8, 16, 0));

        page.addView(ui.sectionHeader("Stops"));
        for (int i = 0; i < timetable.patternLength(main); i++) {
            int passedStop = timetable.stopAt(main, i);
            LinearLayout row = ui.row();
            ui.pad(row, 16, 0, 16, 0);
            row.setMinimumHeight(ui.dp(48));
            TextView number = ui.small(String.valueOf(i + 1));
            number.setMinWidth(ui.dp(34));
            row.addView(number);
            row.addView(ui.stopLabel("", timetable, passedStop, "", 16, ui.INK, Ui.REGULAR), Ui.fillWeight());
            ui.tappable(
                    row,
                    0,
                    view -> open(StopActivity.class, "code", timetable.stopCode[passedStop], "stop", passedStop));
            page.addView(row);
        }
    }

    private void chooseStop(int pat) {
        String[] names = new String[timetable.patternLength(pat) - 1];
        int cur = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = Names.stopWithCode(timetable, timetable.stopAt(pat, i));
            if (timetable.stopAt(pat, i) == stop) {
                cur = i;
            }
        }
        BottomSheet.choose(this, "Times leaving which stop?", names, cur, choice -> {
            stop = choice == 0 ? -1 : timetable.stopAt(pat, choice);
            render();
        });
    }
}

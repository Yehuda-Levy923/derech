package com.derech.app;

import android.location.Location;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The next departures of one line at one stop, in both directions. */
public class NextActivity extends BaseActivity {
    private static final int MODE_LINE = 0;
    private static final int MODE_STOP = 1;
    private static final int MODE_TIMES = 2;

    private EditText lineInput;
    private EditText stopInput;
    private LinearLayout inputs;
    private LinearLayout results;
    private final LocationTracker location = new LocationTracker();
    private int mode = MODE_LINE;
    private int directionIndex;
    private int generation;
    private Lines.Line line;
    private int stop = -1;
    // Direction the stop was chosen for.
    private List<Integer> direction;
    private List<LineAtStop> boards = new ArrayList<>();
    private boolean loading;
    // Set while the app itself changes the text.
    private boolean ignoreInput;
    private Ui.Page screen;

    private volatile List<LiveFeed.Eta> arrivals;
    private List<LineAtStop> listed = new ArrayList<>();
    private long loadedAt;

    @Override
    void onTimetableReady(Bundle state) {
        screen = ui.screen(this, "Next bus");
        lineInput = ui.editText("Number, or pick it below", 20);
        stopInput = ui.editText("Stop name or number", 20);
        for (EditText field : new EditText[] {lineInput, stopInput}) {
            field.setBackgroundColor(0);
            field.setMinHeight(ui.dp(46));
            ui.pad(field, 14, 2, 8, 6);
            field.setTypeface(Ui.MEDIUM);
            field.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

                @Override
                public void onTextChanged(CharSequence text, int start, int before, int count) {}

                @Override
                public void afterTextChanged(Editable text) {
                    if (!ignoreInput) {
                        mode = field == lineInput ? MODE_LINE : MODE_STOP;
                        load();
                    }
                }
            });
            field.setOnFocusChangeListener((view, on) -> {
                int wantedMode = field == lineInput ? MODE_LINE : MODE_STOP;
                if (on && mode != wantedMode && mode != MODE_TIMES) {
                    mode = wantedMode;
                    load();
                }
            });
        }
        inputs = ui.column();
        screen.root.addView(inputs, 1 + screen.root.indexOfChild(screen.bar));
        results = ui.column();
        screen.list.addView(results);
        String id = state != null ? state.getString("pair") : getIntent().getStringExtra("pair");
        LineAtStop text = id == null ? null : LineAtStop.byId(lines, id);
        if (text != null) {
            chooseBoard(text);
        } else {
            renderInputs();
            load();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (mode == MODE_TIMES && !boards.isEmpty()) {
            state.putString("pair", boards.get(0).id(lines));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        this.location.start(this, 5000, new LocationTracker.Listener() {
            private boolean had = currentPlace() != null;

            @Override
            public void onLocation(Location location) {
                if (results != null && !had) {
                    had = true;
                    load();
                }
            }
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        location.stop();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] got) {
        onStart();
    }

    private static double[] currentPlace() {
        Location location = LocationTracker.recentLocation(1800);
        return location == null ? null : new double[] {location.getLatitude(), location.getLongitude()};
    }

    private void chooseBoard(LineAtStop board) {
        line = board.line;
        stop = board.stop;
        direction = board.patterns;
        showTimes();
    }

    private void showTimes() {
        mode = MODE_TIMES;
        ignoreInput = true;
        lineInput.setText("");
        stopInput.setText("");
        ignoreInput = false;
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(lineInput.getWindowToken(), 0);
        boards = new ArrayList<>();
        screen.scroll.scrollTo(0, 0);
        renderInputs();
        load();
    }

    private void chooseLine(Lines.Line chosen) {
        line = chosen;
        boolean on = false;
        if (stop >= 0) {
            for (int pattern : line.patterns) {
                on |= LineAtStop.positionOf(timetable, pattern, stop) >= 0;
            }
        }
        if (!on) {
            stop = -1;
            direction = null;
        }
        if (stop >= 0 || currentPlace() != null) {
            showTimes();
            return;
        }
        // No location to find the nearest stop from, so ask for one.
        mode = MODE_STOP;
        renderInputs();
        stopInput.requestFocus();
        load();
    }

    @Override
    void refresh() {
        List<LineAtStop> shown = mode == MODE_TIMES ? boards : listed;
        if (results == null || loading || mode == MODE_STOP || mode == MODE_LINE && shown.isEmpty()) {
            return;
        }
        loading = true;
        loadedAt = AppData.now();
        runInBackground(
                () -> {
                    AppData.refreshLiveFeed();
                    List<Integer> list = new ArrayList<>();
                    for (LineAtStop board : shown) {
                        if (!list.contains(timetable.stopCode[board.stop])) {
                            list.add(timetable.stopCode[board.stop]);
                        }
                    }
                    arrivals = list.isEmpty() ? null : AppData.arrivalsAt(list);
                },
                () -> {
                    loading = false;
                    if (mode != MODE_STOP) {
                        load();
                    }
                });
    }

    private void load() {
        int request = ++generation;
        int what = mode;
        int chosenStop = stop;
        Lines.Line chosenLine = line;
        double[] here = currentPlace();
        List<Integer> list = direction;
        String query =
                (mode == MODE_LINE ? lineInput : stopInput).getText().toString().trim();
        List<String> kept = Prefs.stars(this, "pair");
        List<String> late = Prefs.recentLines(this);
        int nearX = here == null ? Integer.MIN_VALUE : Timetable.toX(here[1]);
        int nearY = here == null ? 0 : Timetable.toY(here[0]);
        List<LineAtStop> starred = new ArrayList<>();
        List<LineAtStop> recent = new ArrayList<>();
        List<Lines.Line> matches = new ArrayList<>();
        List<Integer> stops = new ArrayList<>();
        runInBackground(
                () -> {
                    if (request != generation) {
                        return;
                    }
                    long now = AppData.now();
                    LiveFeed live = AppData.freshLiveFeed();
                    if (what == MODE_TIMES) {
                        for (LineAtStop board : LineAtStop.bothWays(lines, chosenLine, chosenStop, list, here)) {
                            starred.add(board.load(lines, live, arrivals, now, 4));
                        }
                        return;
                    }
                    if (what == MODE_LINE) {
                        if (chosenStop >= 0) {
                            for (Lines.Line candidate : lines.linesAt(chosenStop)) {
                                if (Names.normalize(Names.lineName(timetable, candidate.route))
                                        .startsWith(Names.normalize(query))) {
                                    for (int pattern : candidate.patterns) {
                                        if (LineAtStop.positionOf(timetable, pattern, chosenStop) >= 0) {
                                            matches.add(candidate);
                                            break;
                                        }
                                    }
                                }
                            }
                            return;
                        }
                        if (query.length() > 0) {
                            for (LineAtStop board : LineAtStop.search(lines, query, here, 6)) {
                                starred.add(board.load(lines, live, arrivals, now, 2));
                            }
                            matches.addAll(lines.search(query, 20, nearX, nearY).lines);
                            return;
                        }
                        for (String key : kept) {
                            LineAtStop board = LineAtStop.byId(lines, key);
                            if (board != null) {
                                starred.add(board.load(lines, live, arrivals, now, 2));
                            }
                        }
                        for (String key : late) {
                            LineAtStop board = kept.contains(key) ? null : LineAtStop.byId(lines, key);
                            if (board != null) {
                                recent.add(board.load(lines, live, arrivals, now, 2));
                            }
                        }
                        if (here != null) {
                            int[] closest = lines.closestStops(here[0], here[1], 14);
                            for (int i = 0; i < closest.length; i += 2) {
                                for (Lines.Line candidate : lines.linesAt(closest[i])) {
                                    if (!matches.contains(candidate) && matches.size() < 25) {
                                        matches.add(candidate);
                                    }
                                }
                            }
                        }
                    } else if (chosenLine == null) {
                        if (query.length() > 0) {
                            stops.addAll(lines.search(query, 25, nearX, nearY).stops);
                        } else if (here != null) {
                            int[] closest = lines.closestStops(here[0], here[1], 14);
                            for (int i = 0; i < closest.length; i += 2) {
                                stops.add(closest[i]);
                            }
                        }
                    }
                },
                () -> {
                    if (request != generation) {
                        return;
                    }
                    if (what == MODE_TIMES) {
                        boolean first = boards.isEmpty();
                        boards = starred;
                        if (first && !starred.isEmpty()) {
                            Prefs.recentLines(this, starred.get(0).id(lines));
                            renderInputs();
                            if (loading) {
                                return;
                            }
                            renderTimes();
                            refresh();
                            return;
                        }
                        renderTimes();
                    } else if (what == MODE_LINE) {
                        renderLines(query, starred, recent, matches);
                    } else if (chosenLine == null) {
                        renderStops(stops);
                    } else {
                        renderStopMatches(query);
                    }
                });
    }

    private void renderInputs() {
        inputs.removeAllViews();
        for (int i = 0; i < 2; i++) {
            LinearLayout texts = ui.column();
            texts.setBackgroundColor(ui.SURFACE);
            texts.addView(ui.pad(ui.text(i == 0 ? "Bus" : "Stop", 14, ui.MUTED, Ui.MEDIUM), 14, 8, 14, 0));
            EditText input = i == 0 ? lineInput : stopInput;
            if (input.getParent() != null) {
                ((ViewGroup) input.getParent()).removeView(input);
            }
            boolean one = i == 0;
            boolean near = !one && mode == MODE_TIMES && stop < 0;
            if (one ? line == null : stop < 0 && !near) {
                texts.addView(input, Ui.fillWidth());
            } else {
                LinearLayout row = ui.row();
                row.setMinimumHeight(ui.dp(46));
                ui.pad(row, 14, 0, 0, 4);
                View view;
                if (one) {
                    row.addView(ui.lineBadge(timetable, line.route, 18));
                    view = ui.oneLine(ui.text(lines.endsLabel(line), 17, ui.INK, Ui.MEDIUM));
                } else {
                    view = near
                            ? ui.oneLine(ui.text("The nearest one", 18, ui.INK, Ui.MEDIUM))
                            : ui.stopLabel("", timetable, stop, "", 18, ui.INK, Ui.MEDIUM);
                }
                LinearLayout.LayoutParams weight = Ui.fillWeight();
                if (one) {
                    weight.leftMargin = ui.dp(10);
                }
                row.addView(view, weight);
                View.OnClickListener again = clicked -> reload(one);
                row.addView(ui.iconButton("✕", one ? "Another bus" : "Another stop", again));
                ui.tappable(texts, ui.SURFACE, again);
                texts.addView(row);
            }
            inputs.addView(texts, ui.fillWidth(16, i == 0 ? 8 : 2, 16, i == 0 ? 0 : 6));
        }
    }

    private void reload(boolean one) {
        if (one) {
            line = null;
            mode = MODE_LINE;
            stop = -1;
            direction = null;
        } else {
            stop = -1;
            mode = MODE_STOP;
            directionIndex = 0;
            if (direction != null && line != null) {
                directionIndex = Math.max(0, lines.directions(line).indexOf(direction));
            }
            direction = null;
        }
        renderInputs();
        results.removeAllViews();
        (one ? lineInput : stopInput).requestFocus();
        load();
    }

    private void renderLines(
            String query, List<LineAtStop> starred, List<LineAtStop> recent, List<Lines.Line> matches) {
        results.removeAllViews();
        boolean fresh = true;
        List<LineAtStop> boards = new ArrayList<>(starred);
        boards.addAll(recent);
        for (LineAtStop board : boards) {
            boolean in = false;
            for (LineAtStop old : listed) {
                in |= old.stop == board.stop;
            }
            fresh &= in;
        }
        listed = boards;
        if (!boards.isEmpty() && (!fresh || AppData.now() - loadedAt > 25)) {
            refresh();
        }
        if (stop >= 0) {
            results.addView(ui.sectionHeader("Buses at this stop"));
        } else if (query.length() == 0 && !starred.isEmpty()) {
            results.addView(ui.sectionHeader("Kept"));
        }
        for (LineAtStop board : starred) {
            results.addView(boardRow(this, board));
            results.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
        }
        if (!recent.isEmpty()) {
            results.addView(ui.sectionHeader("Lately"));
        }
        for (LineAtStop board : recent) {
            results.addView(boardRow(this, board));
            results.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
        }
        if (stop < 0 && !matches.isEmpty()) {
            results.addView(ui.sectionHeader(query.length() == 0 ? "Near you" : "Which bus?"));
        }
        for (Lines.Line line : matches) {
            LinearLayout row = RowViews.lineRow(this, line);
            ui.tappable(row, 0, view -> chooseLine(line));
            results.addView(row);
        }
        if (matches.isEmpty() && starred.isEmpty()) {
            results.addView(ui.pad(
                    ui.body(
                            query.length() > 0
                                    ? "No bus matches."
                                    : "Type the number of the bus. With your location on,"
                                            + " the nearest stop is picked for you."),
                    16,
                    20,
                    16,
                    12));
        }
        if (query.length() == 0 && stop < 0 && !LocationTracker.isAllowed(this)) {
            results.addView(
                    ui.secondaryButton("Use my location", view -> LocationTracker.requestPermission(this, 6)),
                    ui.fillWidth(16, 8, 16, 0));
        }
    }

    private void addStopRow(int rowStop, List<Integer> patterns, String subtitle) {
        LinearLayout row = ui.row();
        ui.pad(row, 16, 6, 16, 6);
        row.setMinimumHeight(ui.dp(50));
        LinearLayout texts = ui.column();
        texts.addView(ui.stopLabel("", timetable, rowStop, "", 17, ui.INK, Ui.REGULAR));
        if (subtitle != null) {
            texts.addView(ui.oneLine(ui.small(subtitle)));
        }
        row.addView(texts, Ui.fillWeight());
        double[] at = currentPlace();
        if (at != null) {
            int distance = (int) (Math.hypot(
                            timetable.stopX[rowStop] - Timetable.toX(at[1]),
                            timetable.stopY[rowStop] - Timetable.toY(at[0]))
                    * Planner.DETOUR);
            if (distance < 3000) {
                row.addView(ui.distanceLabel(distance, 14), ui.wrapContent(10, 0, 0, 0));
            }
        }
        ui.tappable(row, 0, view -> {
            stop = rowStop;
            direction = patterns;
            if (line != null) {
                showTimes();
                return;
            }
            mode = MODE_LINE;
            renderInputs();
            lineInput.requestFocus();
            load();
        });
        results.addView(row);
    }

    private void renderStops(List<Integer> stops) {
        results.removeAllViews();
        for (int stop : stops) {
            if (!lines.linesAt(stop).isEmpty()) {
                addStopRow(stop, null, Names.cityName(timetable, stop) + ", buses " + RowViews.lineNumbers(this, stop));
            }
        }
        if (stops.isEmpty()) {
            results.addView(ui.pad(
                    ui.body(
                            stopInput.length() > 0
                                    ? "No stop matches."
                                    : "Type part of the stop's name, or the number on its sign."),
                    16,
                    20,
                    16,
                    12));
        }
    }

    /** One direction at a time: the nearest stop first, then all of them in order. */
    private void renderStopMatches(String query) {
        results.removeAllViews();
        List<List<Integer>> dirs = lines.directions(line);
        if (query.length() > 0) {
            String[] words = Names.normalize(query).split(" ");
            int matches = 0;
            for (List<Integer> candidate : dirs) {
                for (int stop : LineAtStop.stopsOf(timetable, candidate)) {
                    String searchable = " "
                            + Names.normalize(timetable.text(timetable.stopName[stop]))
                            + " "
                            + (timetable.stopNameEn[stop] < 0
                                    ? ""
                                    : Names.normalize(timetable.text(timetable.stopNameEn[stop])))
                            + " "
                            + Names.normalize(Names.cityName(timetable, stop))
                            + " "
                            + timetable.stopCode[stop];
                    boolean ok = true;
                    for (String word : words) {
                        ok &= searchable.contains(" " + word);
                    }
                    if (ok && matches++ < 60) {
                        addStopRow(stop, candidate, "to " + Names.destination(timetable, candidate.get(0)));
                    }
                }
            }
            if (matches == 0) {
                results.addView(ui.pad(
                        ui.body("The " + Names.lineName(timetable, line.route) + " has no such stop."),
                        16,
                        20,
                        16,
                        12));
            }
            return;
        }
        directionIndex = Math.min(directionIndex, dirs.size() - 1);
        if (dirs.size() > 1) {
            String[] names = new String[dirs.size()];
            for (int i = 0; i < names.length; i++) {
                names[i] = "To " + Names.destination(timetable, dirs.get(i).get(0));
            }
            results.addView(
                    ui.segmented(names, directionIndex, choice -> {
                        directionIndex = choice;
                        renderStopMatches("");
                    }),
                    ui.fillWidth(16, 6, 16, 4));
        }
        List<Integer> patterns = dirs.get(directionIndex);
        List<Integer> stops = LineAtStop.stopsOf(timetable, patterns);
        double[] at = currentPlace();
        if (at != null) {
            int x = Timetable.toX(at[1]);
            int y = Timetable.toY(at[0]);
            List<Integer> near = new ArrayList<>(stops);
            Collections.sort(
                    near,
                    (a, b) -> Double.compare(
                            Math.hypot(timetable.stopX[a] - x, timetable.stopY[a] - y),
                            Math.hypot(timetable.stopX[b] - x, timetable.stopY[b] - y)));
            results.addView(ui.sectionHeader("Nearest to you"));
            for (int i = 0; i < 3 && i < near.size(); i++) {
                addStopRow(near.get(i), patterns, null);
            }
        }
        results.addView(ui.sectionHeader("Every stop, in order"));
        for (int candidateStop : stops) {
            addStopRow(candidateStop, patterns, null);
        }
    }

    private void renderTimes() {
        results.removeAllViews();
        long now = AppData.now();
        LiveFeed live = AppData.freshLiveFeed();
        if (live == null && AppData.liveProblem != null) {
            results.addView(ui.pad(
                    ui.text(AppData.liveProblem + ". Showing the timetable.", 14, ui.WARN, Ui.REGULAR), 16, 10, 16, 0));
        }
        if (boards.isEmpty()) {
            results.addView(ui.pad(ui.body("Looking…"), 16, 20, 16, 0));
            return;
        }
        for (LineAtStop board : boards) {
            LinearLayout header = ui.row();
            ui.pad(header, 16, 10, 4, 0);
            header.addView(ui.lineBadge(timetable, line.route, 20));
            header.addView(
                    ui.oneLine(ui.text("to " + board.destination(timetable), 20, ui.INK, Ui.BOLD)), Ui.fillWeight());
            ((LinearLayout.LayoutParams) header.getChildAt(1).getLayoutParams()).leftMargin = ui.dp(12);
            String id = board.id(lines);
            boolean on = Prefs.starred(this, "pair", id);
            TextView change = ui.iconButton(
                    on ? "★" : "☆", on ? "Take it off the first screen" : "Keep it on the first screen", view -> {
                        Prefs.setStarred(this, "pair", id, !on);
                        Ui.toast(
                                this,
                                on
                                        ? "Taken off the first screen"
                                        : "Kept: it's on the first screen now, with its next times");
                        renderTimes();
                    });
            change.setTextColor(on ? ui.ACCENT : ui.INK);
            header.addView(change);
            results.addView(header);
            LinearLayout footer = ui.row();
            ui.pad(footer, 16, 0, 16, 0);
            footer.setMinimumHeight(ui.dp(40));
            footer.addView(
                    ui.stopLabel("from ", timetable, board.stop, "  ▾", 16, ui.INK, Ui.REGULAR), Ui.fillWeight());
            if (board.metres >= 0 && board.metres < 20000) {
                footer.addView(ui.distanceLabel(board.metres, 15), ui.wrapContent(10, 0, 0, 0));
            }
            ui.tappable(footer, 0, view -> {
                direction = board.patterns;
                reload(false);
            });
            results.addView(footer);
            if (board.departures.isEmpty()) {
                results.addView(ui.pad(ui.body("Nothing in the next week."), 16, 6, 16, 14));
            }
            for (int i = 0; i < board.departures.size(); i++) {
                Lines.Departure departure = board.departures.get(i);
                LinearLayout row = ui.row();
                ui.pad(row, 16, i == 0 ? 2 : 5, 16, i == 0 ? 6 : 5);
                row.setMinimumHeight(ui.dp(i == 0 ? 56 : 42));
                TextView title = ui.text(
                        RowViews.timeUntil(departure.expected, now),
                        i == 0 ? 34 : 18,
                        departure.live ? ui.LIVE : ui.INK,
                        Ui.BOLD);
                title.setMaxLines(1);
                title.setMinWidth(i == 0 ? 0 : ui.timeColumnWidth(104));
                row.addView(title);
                boolean soon = departure.expected - now < 3600;
                String status = departure.live
                        ? "● live, "
                                + (soon ? IsraelTime.formatTime(departure.expected) + ", " : "")
                                + (Math.abs(departure.expected - departure.scheduled) < 60
                                        ? "on time"
                                        : "timetable " + IsraelTime.formatTime(departure.scheduled))
                        : "○ timetable" + (soon ? " " + IsraelTime.formatTime(departure.scheduled) : "");
                LinearLayout texts = ui.column();
                texts.addView(ui.text(status, 15, departure.live ? ui.LIVE : ui.MUTED, Ui.MEDIUM));
                MissChance.Doubt doubt = MissChance.doubtAbout(
                        timetable, live, departure.line, departure.trip, departure.day, departure.predicted, now);
                if (doubt != null && doubt.isStrong()) {
                    texts.addView(ui.text("May not be coming", 14, ui.WARN, Ui.MEDIUM));
                }
                LinearLayout.LayoutParams weight = Ui.fillWeight();
                weight.leftMargin = ui.dp(i == 0 ? 14 : 8);
                row.addView(texts, weight);
                ui.tappable(
                        row,
                        0,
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
                results.addView(row);
            }
            results.addView(
                    ui.secondaryButton(
                            "The whole day",
                            view -> open(
                                    LineActivity.class,
                                    "key",
                                    lines.key(line),
                                    "pattern",
                                    board.patterns.get(0),
                                    "at",
                                    board.stop)),
                    ui.fillWidth(16, 4, 16, 14));
            results.addView(ui.divider());
        }
        results.addView(ui.pad(ui.small("● Live means the bus is reporting. ○ is the timetable only."), 16, 12, 16, 0));
    }

    static View boardRow(BaseActivity host, LineAtStop board) {
        Ui ui = host.ui;
        Timetable timetable = host.timetable;
        long now = AppData.now();
        LinearLayout row = ui.row();
        ui.pad(row, 16, 9, 16, 9);
        row.setMinimumHeight(ui.dp(60));
        row.addView(ui.lineBadge(timetable, board.line.route, 18));
        LinearLayout texts = ui.column();
        LinearLayout times = ui.column();
        texts.addView(ui.oneLine(ui.text("to " + board.destination(timetable), 17, ui.INK, Ui.MEDIUM)));
        texts.addView(ui.stopLabel("", timetable, board.stop, "", 14, ui.MUTED, Ui.REGULAR));
        LinearLayout.LayoutParams weight = Ui.fillWeight();
        weight.leftMargin = ui.dp(12);
        row.addView(texts, weight);
        times.setGravity(Gravity.END);
        if (board.departures.isEmpty()) {
            times.addView(ui.small("none soon"));
        }
        for (int i = 0; i < 2 && i < board.departures.size(); i++) {
            Lines.Departure departure = board.departures.get(i);
            LinearLayout nameRow = ui.row();
            if (i == 1) {
                nameRow.addView(ui.text("then", 13, ui.MUTED, Ui.REGULAR), ui.wrapContent(0, 0, 5, 0));
            }
            nameRow.addView(ui.text(
                    RowViews.timeUntil(departure.expected, now),
                    i == 0 ? 19 : 14,
                    departure.live ? ui.LIVE : ui.INK,
                    i == 0 ? Ui.BOLD : Ui.MEDIUM));
            nameRow.addView(
                    ui.text(
                            departure.live ? "●" : "○",
                            i == 0 ? 11 : 9,
                            departure.live ? ui.LIVE : ui.MUTED,
                            Ui.REGULAR),
                    ui.wrapContent(4, 0, 0, 0));
            nameRow.setContentDescription(
                    RowViews.timeUntil(departure.expected, now) + (departure.live ? ", live" : ", timetable only"));
            times.addView(nameRow);
        }
        row.addView(times, ui.wrapContent(10, 0, 0, 0));
        ui.tappable(row, 0, view -> {
            if (host instanceof NextActivity) {
                ((NextActivity) host).chooseBoard(board);
            } else {
                host.open(NextActivity.class, "pair", board.id(host.lines));
            }
        });
        return row;
    }
}

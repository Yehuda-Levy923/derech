package com.derech.app;

import android.content.Intent;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Plans a trip that starts on a bus the user is already riding. */
public class AboardActivity extends BaseActivity {
    static Prefs.Place presetDestination;
    /** Set on the intent to only ask which bus it is, which is left in {@link #picked}. */
    static final String PICK = "pick";

    static RunFinder.Run picked;

    private boolean isPicking;
    private Prefs.Place destination;
    private EditText lineInput;
    private PlaceFinder placeFinder;
    private LinearLayout page;
    private LinearLayout inputs;
    private LinearLayout results;
    private final LocationTracker location = new LocationTracker();
    private int generation;
    private List<RunFinder.Run> runs;
    private RunFinder.Run chosen;
    private boolean loading;
    // True while the list shows places rather than buses.
    private boolean choosingPlace;
    private String renderedState = "";
    private String message;
    private final Set<String> expandedLines = new HashSet<>();

    @Override
    void onTimetableReady(Bundle state) {
        isPicking = getIntent().getBooleanExtra(PICK, false);
        destination = isPicking ? null : presetDestination;
        Ui.Page screen = ui.screen(this, "I'm on a bus");
        lineInput = ui.editText("Number, or pick it below", 20);
        placeFinder = new PlaceFinder(this, ui, this, "Place, address or stop", false, new PlaceFinder.Listener() {
            @Override
            public void onPlacePicked(Prefs.Place place) {
                chooseDestination(place);
            }

            @Override
            public void onChooseOnMap() {}
        });
        for (EditText input : new EditText[] {lineInput, placeFinder.input}) {
            input.setBackgroundColor(0);
            input.setMinHeight(ui.dp(46));
            ui.pad(input, 14, 2, 8, 6);
            input.setTypeface(Ui.MEDIUM);
        }
        LinearLayout column = ui.column();
        ui.pad(column, 16, 0, 16, 0);
        column.setGravity(Gravity.CENTER_VERTICAL);
        column.setMinimumHeight(ui.dp(54));
        column.addView(ui.text("Choose on the map", 17, ui.INK, Ui.MEDIUM));
        ui.tappable(
                column,
                0,
                view -> startActivityForResult(
                        new Intent(this, PlaceActivity.class)
                                .putExtra("hint", "Get me to")
                                .putExtra("map", true),
                        1));
        placeFinder.header = column;
        inputs = ui.column();
        screen.root.addView(inputs, 1 + screen.root.indexOfChild(screen.bar));
        results = ui.column();
        screen.list.addView(results);
        page = ui.column();
        lineInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable text) {
                choosingPlace = false;
                message = null;
                expandedLines.clear();
                load(false);
            }
        });
        View.OnFocusChangeListener onFocus = (view, on) -> {
            if (on && choosingPlace != (view == placeFinder.input)) {
                choosingPlace = view == placeFinder.input;
                render();
            }
        };
        lineInput.setOnFocusChangeListener(onFocus);
        placeFinder.input.setOnFocusChangeListener(onFocus);
        renderInputs();
        render();
        load(true);
        if (!LocationTracker.isAllowed(this)) {
            LocationTracker.requestPermission(this, 5);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] got) {
        bindInput();
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindInput();
    }

    private void bindInput() {
        this.location.start(this, 3000, location -> {
            if (page != null && runs == null) {
                load(false);
            }
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        location.stop();
    }

    @Override
    void refresh() {
        if (page != null && chosen == null) {
            load(true);
        }
    }

    private void load(boolean fetch) {
        int request = ++generation;
        String query = lineInput.getText().toString().trim();
        Location here = LocationTracker.recentLocation(query.length() > 0 ? 900 : 120);
        if (here == null && query.length() == 0) {
            if (renderedState.length() > 0) {
                runs = null;
                renderedState = "";
            }
            render();
            return;
        }
        List<RunFinder.Run> found = new ArrayList<>();
        runInBackground(
                () -> {
                    if (fetch) {
                        AppData.refreshLiveFeed();
                    }
                    if (request != generation) {
                        return;
                    }
                    long now = AppData.now();
                    LiveFeed live = AppData.freshLiveFeed();
                    if (query.length() == 0) {
                        found.addAll(RunFinder.runsNear(
                                timetable,
                                live,
                                here.getLatitude(),
                                here.getLongitude(),
                                here.getAccuracy(),
                                here.hasSpeed() && here.getSpeed() > 3 && here.hasBearing() ? here.getBearing() : -1,
                                now));
                        return;
                    }
                    double[] at = here == null ? null : new double[] {here.getLatitude(), here.getLongitude()};
                    for (Lines.Line line : lines.search(
                                    query,
                                    8,
                                    at == null ? Integer.MIN_VALUE : Timetable.toX(at[1]),
                                    at == null ? 0 : Timetable.toY(at[0]))
                            .lines) {
                        if (request != generation) {
                            return;
                        }
                        found.addAll(RunFinder.runsOfLine(timetable, line, live, at, now));
                        if (found.size() > 40) {
                            break;
                        }
                    }
                },
                () -> {
                    if (request == generation) {
                        runs = found;
                        renderedState = query;
                        if (!choosingPlace) {
                            render();
                        }
                    }
                });
    }

    private void renderInputs() {
        inputs.removeAllViews();
        for (int i = 0; i < (isPicking ? 1 : 2); i++) {
            LinearLayout column = ui.column();
            column.setBackgroundColor(ui.SURFACE);
            column.addView(ui.pad(ui.text(i == 0 ? "I'm on bus" : "Get me to", 14, ui.MUTED, Ui.MEDIUM), 14, 8, 14, 0));
            EditText input = i == 0 ? lineInput : placeFinder.input;
            if (input.getParent() != null) {
                ((ViewGroup) input.getParent()).removeView(input);
            }
            if (i == 0 ? chosen == null : destination == null) {
                column.addView(input, Ui.fillWidth());
            } else {
                LinearLayout row = ui.row();
                row.setMinimumHeight(ui.dp(46));
                ui.pad(row, 14, 0, 0, 4);
                if (i == 0) {
                    row.addView(ui.lineBadge(timetable, timetable.routeOf(chosen.line), 18));
                    row.addView(
                            ui.oneLine(ui.text(
                                    "to " + Names.destination(timetable, timetable.linePattern[chosen.line]),
                                    18,
                                    ui.INK,
                                    Ui.MEDIUM)),
                            Ui.fillWeight());
                    ((LinearLayout.LayoutParams) row.getChildAt(1).getLayoutParams()).leftMargin = ui.dp(10);
                } else {
                    row.addView(ui.oneLine(ui.text(destination.fullName(), 18, ui.INK, Ui.MEDIUM)), Ui.fillWeight());
                }
                int index = i;
                row.addView(ui.iconButton("✕", i == 0 ? "Another bus" : "Another place", view -> {
                    if (loading) {
                        return;
                    }
                    if (index == 0) {
                        chosen = null;
                        choosingPlace = false;
                    } else {
                        destination = null;
                        choosingPlace = true;
                    }
                    message = null;
                    renderInputs();
                    (index == 0 ? lineInput : placeFinder.input).requestFocus();
                    render();
                    if (index == 0) {
                        load(false);
                    }
                }));
                column.addView(row);
            }
            inputs.addView(column, ui.fillWidth(16, i == 0 ? 8 : 2, 16, i == 0 ? 0 : 6));
        }
    }

    private void render() {
        results.removeAllViews();
        if (loading) {
            results.addView(ui.pad(
                    ui.text(
                            "Finding the best way on from the "
                                    + Names.lineName(timetable, timetable.routeOf(chosen.line))
                                    + "…",
                            18,
                            ui.INK,
                            Ui.MEDIUM),
                    16,
                    20,
                    16,
                    0));
            return;
        }
        if (message != null) {
            results.addView(ui.pad(ui.text(message, 16, ui.WARN, Ui.MEDIUM), 16, 12, 16, 8));
        }
        if (choosingPlace && destination == null) {
            placeFinder.render();
            results.addView(placeFinder.list);
            return;
        }
        results.addView(page);
        page.removeAllViews();
        if (this.runs == null) {
            page.addView(ui.pad(
                    ui.body(
                            LocationTracker.isAllowed(this)
                                    ? "Finding the buses where you are… Or type the number."
                                    : "Type the number of the bus."),
                    16,
                    16,
                    16,
                    0));
            return;
        }
        // One heading per line and direction, most likely first.
        List<String> ways = new ArrayList<>();
        Map<String, List<RunFinder.Run>> by = new HashMap<>();
        for (RunFinder.Run run : this.runs) {
            String way = lines.byPattern[timetable.linePattern[run.line]]
                    + " "
                    + Names.destination(timetable, timetable.linePattern[run.line]);
            if (!by.containsKey(way)) {
                by.put(way, new ArrayList<RunFinder.Run>());
                ways.add(way);
            }
            by.get(way).add(run);
        }
        if (!ways.isEmpty()) {
            page.addView(ui.sectionHeader(
                    renderedState.length() == 0
                            ? "Here right now. Which one is yours?"
                            : ways.size() > 1 ? "Which way is it going?" : "Which one is yours?"));
        }
        int n = 0;
        for (String way : ways) {
            if (n++ == 14) {
                break;
            }
            List<RunFinder.Run> runs = by.get(way);
            LinearLayout row = ui.row();
            row.addView(ui.lineBadge(timetable, timetable.routeOf(runs.get(0).line), 20));
            TextView label = ui.oneLine(ui.text(
                    "to " + Names.destination(timetable, timetable.linePattern[runs.get(0).line]),
                    18,
                    ui.INK,
                    Ui.MEDIUM));
            row.addView(label, Ui.fillWeight());
            ((LinearLayout.LayoutParams) label.getLayoutParams()).leftMargin = ui.dp(12);
            if (runs.size() == 1) {
                LinearLayout one = ui.column();
                ui.pad(one, 16, 12, 16, 12);
                one.addView(row);
                one.addView(runSummary(runs.get(0)), ui.fillWidth(0, 5, 0, 0));
                chooseRun(one, runs.get(0));
                page.addView(one);
            } else {
                page.addView(ui.pad(row, 16, 12, 16, 2));
                int most = expandedLines.contains(way) ? 20 : 3;
                int shown = 0;
                for (RunFinder.Run run : runs) {
                    if (shown++ == most) {
                        break;
                    }
                    LinearLayout one = ui.row();
                    ui.pad(one, 16, 7, 16, 7);
                    one.setMinimumHeight(ui.dp(52));
                    one.addView(runSummary(run), Ui.fillWeight());
                    one.addView(ui.text("›", 20, ui.MUTED, Ui.REGULAR), ui.wrapContent(8, 0, 0, 0));
                    chooseRun(one, run);
                    page.addView(one);
                }
                if (runs.size() > most && most == 3) {
                    page.addView(
                            ui.secondaryButton((runs.size() - 3) + " more going this way", view -> {
                                expandedLines.add(way);
                                render();
                            }),
                            ui.fillWidth(16, 4, 16, 10));
                }
            }
            page.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
        }
        if (n == 0) {
            page.addView(ui.pad(
                    ui.body(
                            renderedState.length() == 0
                                    ? "No bus is due here now. Type your bus's number."
                                    : "No " + renderedState + " is on the road now."),
                    16,
                    16,
                    16,
                    0));
        }
    }

    private View runSummary(RunFinder.Run run) {
        int pattern = timetable.linePattern[run.line];
        LinearLayout column = ui.column();
        column.addView(ui.stopLabel(
                "next stop ",
                timetable,
                timetable.stopAt(pattern, Math.min(timetable.patternLength(pattern) - 1, run.passed + 1)),
                "",
                15,
                ui.INK,
                Ui.REGULAR));
        String summary = run.live
                ? "● live, " + (run.metresFromRoad >= 0 ? "right here now" : RowViews.describeDelay(run.delay))
                : run.metresFromRoad >= 0
                        ? "○ timetable, due here " + (run.delay < 60 ? "now" : Names.formatMinutes(run.delay) + " ago")
                        : "○ timetable";
        column.addView(ui.text(
                summary
                        + ", set out at "
                        + IsraelTime.formatTime(IsraelTime.midnight(run.day) + timetable.tripStart[run.trip]),
                14,
                run.live ? ui.LIVE : ui.MUTED,
                Ui.REGULAR));
        return column;
    }

    private void chooseRun(View view, RunFinder.Run run) {
        ui.tappable(view, 0, clicked -> {
            if (isPicking) {
                picked = run;
                setResult(RESULT_OK);
                finish();
                return;
            }
            chosen = run;
            message = null;
            if (destination != null) {
                startRide();
                return;
            }
            choosingPlace = true;
            renderInputs();
            placeFinder.input.requestFocus();
            render();
            InputMethodManager keyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (Prefs.savedPlaces(this).isEmpty() && Prefs.recentPlaces(this).isEmpty() && Prefs.home(this) == null) {
                keyboard.showSoftInput(placeFinder.input, 0);
            } else {
                keyboard.hideSoftInputFromWindow(lineInput.getWindowToken(), 0);
            }
        });
    }

    private void chooseDestination(Prefs.Place place) {
        if (place == null || place.isCurrentLocation) {
            return;
        }
        destination = place;
        message = null;
        choosingPlace = false;
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(placeFinder.input.getWindowToken(), 0);
        if (chosen != null) {
            startRide();
            return;
        }
        renderInputs();
        render();
    }

    @Override
    protected void onActivityResult(int code, int res, Intent intent) {
        Prefs.Place place = PlaceActivity.result;
        PlaceActivity.result = null;
        if (res == RESULT_OK && timetable != null && page != null) {
            chooseDestination(place);
        }
    }

    private void startRide() {
        RunFinder.Run run = chosen;
        double[] tripEnds = {destination.lat, destination.lon};
        Trip[] result = {null};
        loading = true;
        renderInputs();
        render();
        Location location = LocationTracker.recentLocation(900);
        runInBackground(
                () -> {
                    LiveFeed live = AppData.freshLiveFeed();
                    result[0] = RunFinder.bestWayOn(
                            timetable, Prefs.options(this), live, live, run, tripEnds, AppData.now());
                },
                () -> {
                    loading = false;
                    if (result[0] == null) {
                        message = "No way found to "
                                + destination.name
                                + " from that bus. Try another place, or another bus.";
                        destination = null;
                        choosingPlace = true;
                        renderInputs();
                        render();
                        return;
                    }
                    Trip.Leg leg = result[0].legs.get(0);
                    double[] ends = {
                        location == null ? timetable.stopLat[leg.fromStop] / 1e6 : location.getLatitude(),
                        location == null ? timetable.stopLon[leg.fromStop] / 1e6 : location.getLongitude(),
                        tripEnds[0],
                        tripEnds[1]
                    };
                    startActivity(TripActivity.intentFor(
                                    this, timetable, result[0], Prefs.Place.currentLocation(), destination, ends)
                            .putExtra("then", "aboard"));
                    finish();
                });
    }
}

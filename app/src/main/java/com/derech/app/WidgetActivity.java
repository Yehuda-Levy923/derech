package com.derech.app;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.location.Location;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.List;

/** Configures a new home screen widget. */
public class WidgetActivity extends BaseActivity {
    private int widgetId;
    private EditText input;
    private LinearLayout list;
    private int generation;

    @Override
    protected void onCreate(Bundle state) {
        setResult(Activity.RESULT_CANCELED);
        super.onCreate(state);
    }

    @Override
    void onTimetableReady(Bundle state) {
        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
        if (widgetId == 0) {
            finish();
            return;
        }
        Ui.Page screen = ui.screen(this, "Which stop?");
        input = new EditText(this);
        input.setHint("Stop name or number");
        input.setTextSize(17);
        input.setTextColor(ui.INK);
        input.setHintTextColor(ui.MUTED);
        input.setBackgroundColor(ui.SURFACE);
        input.setSingleLine(true);
        ui.pad(input, 14, 12, 14, 12);
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable text) {
                textChanged();
            }
        });
        screen.list.addView(input, ui.fillWidth(16, 12, 16, 8));
        list = ui.column();
        screen.list.addView(list);
        textChanged();
    }

    private void textChanged() {
        String query = input.getText().toString().trim();
        int request = ++generation;
        list.removeAllViews();
        if (query.length() == 0) {
            List<String> starredStops = Prefs.stars(this, "stop");
            if (!starredStops.isEmpty()) {
                list.addView(ui.sectionHeader("Starred stops"));
            }
            for (String code : starredStops) {
                for (int i = 0; i < timetable.stopCount(); i++) {
                    if (timetable.isServed(i)
                            && String.valueOf(timetable.stopCode[i]).equals(code)) {
                        addStop(i, null);
                        break;
                    }
                }
            }
            Location location = LocationTracker.recentLocation(3600);
            double[] near = location != null
                    ? new double[] {location.getLatitude(), location.getLongitude()}
                    : Prefs.lastLocation(this);
            if (near != null) {
                int[] closest = lines.closestStops(near[0], near[1], 10);
                if (closest.length > 0) {
                    list.addView(ui.sectionHeader(location != null ? "Near you" : "Near where you last were"));
                }
                for (int i = 0; i < closest.length; i += 2) {
                    addStop(
                            closest[i],
                            Names.formatMinutes(Math.max(
                                            60, (long) (closest[i + 1] * Planner.DETOUR / Prefs.options(this).speed)))
                                    + " walk");
                }
            }
            return;
        }
        Lines.SearchResult[] result = new Lines.SearchResult[1];
        runInBackground(() -> result[0] = lines.search(query, 25, Integer.MIN_VALUE, 0), () -> {
            if (request != generation) {
                return;
            }
            for (int stop : result[0].stops) {
                addStop(stop, null);
            }
            if (result[0].stops.isEmpty()) {
                list.addView(ui.pad(ui.small("Nothing matches."), 16, 16, 16, 0));
            }
        });
    }

    private void addStop(int stop, String note) {
        LinearLayout row = RowViews.stopRow(this, stop, note);
        ui.tappable(row, 0, view -> chooseLine(stop));
        list.addView(row);
    }

    private void chooseLine(int stop) {
        List<Lines.Line> linesHere = lines.linesAt(stop);
        if (linesHere.size() < 2) {
            finishWith(stop, "");
            return;
        }
        String[] names = new String[linesHere.size() + 1];
        names[0] = "Every bus here";
        for (int i = 0; i < linesHere.size(); i++) {
            names[i + 1] = "Only the "
                    + Names.lineName(timetable, linesHere.get(i).route)
                    + ", "
                    + lines.endsLabel(linesHere.get(i));
        }
        BottomSheet.choose(
                this,
                Names.stopWithCode(timetable, stop),
                names,
                -1,
                choice -> finishWith(stop, choice == 0 ? "" : lines.key(linesHere.get(choice - 1))));
    }

    private void finishWith(int stop, String line) {
        Prefs.widgetStopCode(this, widgetId, timetable.stopCode[stop]);
        Prefs.widgetLineKey(this, widgetId, line);
        setResult(Activity.RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
        StopWidget.refreshNow(this);
        finish();
    }
}

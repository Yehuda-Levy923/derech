package com.derech.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

/** A dialog that slides up from the bottom of the screen. */
final class BottomSheet extends Dialog {
    final Ui ui;
    final LinearLayout list;

    BottomSheet(Activity activity, String title) {
        super(activity, R.style.Sheet);
        ui = new Ui(activity);
        LinearLayout column = ui.column();
        column.setBackgroundColor(ui.BG);
        View top = new View(activity);
        top.setBackgroundColor(ui.ACCENT);
        column.addView(top, Ui.params(-1, ui.dp(3)));
        LinearLayout header = ui.row();
        ui.pad(header, 16, 6, 4, 2);
        header.addView(ui.text(title, 20, ui.INK, Ui.BOLD), Ui.fillWeight());
        header.addView(ui.iconButton("✕", "Close", view -> dismiss()));
        column.addView(header);
        list = ui.column();
        ui.pad(list, 0, 0, 0, 12);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        column.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        setContentView(column);
        getWindow().setBackgroundDrawable(new ColorDrawable(0));
        getWindow().setLayout(-1, -2);
        getWindow().setGravity(Gravity.BOTTOM);
        getWindow().setNavigationBarColor(ui.BG);
        setCanceledOnTouchOutside(true);
    }

    static BottomSheet choose(Activity activity, String title, String[] names, int chosen, Ui.PickListener on) {
        BottomSheet sheet = new BottomSheet(activity, title);
        for (int i = 0; i < names.length; i++) {
            int index = i;
            LinearLayout row = sheet.ui.row();
            row.setMinimumHeight(sheet.ui.dp(54));
            sheet.ui.pad(row, 16, 8, 16, 8);
            row.addView(
                    sheet.ui.text(
                            names[i],
                            17,
                            i == chosen ? sheet.ui.ACCENT : sheet.ui.INK,
                            i == chosen ? Ui.BOLD : Ui.REGULAR),
                    Ui.fillWeight());
            if (i == chosen) {
                row.addView(sheet.ui.text("✓", 18, sheet.ui.ACCENT, Ui.BOLD));
            }
            sheet.ui.tappable(row, 0, view -> {
                sheet.dismiss();
                on.onPick(index);
            });
            sheet.list.addView(row);
            if (i < names.length - 1) {
                sheet.list.addView(sheet.ui.divider(), sheet.ui.fillWidth(16, 0, 16, 0));
            }
        }
        sheet.show();
        return sheet;
    }

    interface TextListener {
        void onText(String text);
    }

    static BottomSheet ask(Activity activity, String title, String value, String button, TextListener on) {
        BottomSheet sheet = new BottomSheet(activity, title);
        EditText input = sheet.ui.editText("", 20);
        input.setText(value);
        input.setSelectAllOnFocus(true);
        input.setBackgroundColor(sheet.ui.SURFACE);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        sheet.list.addView(input, sheet.ui.fillWidth(16, 6, 16, 12));
        sheet.list.addView(
                sheet.ui.primaryButton(button, view -> {
                    sheet.dismiss();
                    on.onText(input.getText().toString().trim());
                }),
                sheet.ui.fillWidth(16, 0, 16, 4));
        sheet.getWindow()
                .setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        sheet.show();
        input.requestFocus();
        return sheet;
    }

    /** Like {@link #ask}, for a longer text that the user cuts down. */
    static void askToShorten(Activity activity, String title, String value, String button, TextListener on) {
        BottomSheet sheet = ask(activity, title, value, button, on);
        EditText input = (EditText) sheet.list.getChildAt(0);
        input.setSingleLine(false);
        input.setMaxLines(6);
        input.setSelectAllOnFocus(false);
        input.setSelection(input.length());
    }

    interface TimeListener {
        void onTimeSet(long at);
    }

    /** Picks a day and a time together. */
    static final class TimeSheet {
        BottomSheet sheet;
        TimeChoice choice;
        private WheelPicker day;
        private WheelPicker hour;
        private WheelPicker minute;
        private TextView relativeText;
        private TextView note;
        private TextView confirmButton;
        private String confirmVerb;

        void showWheels() {
            day.setRows(choice.dayNames(), choice.day);
            hour.setRows(choice.hourNames(), choice.hour);
            minute.setRows(choice.minuteNames(), choice.minute);
            updateText();
        }

        void updateText() {
            long at = choice.selected();
            long now = AppData.now();
            String when = IsraelTime.formatDayAndTime(at, now);
            if (when.startsWith("To")) {
                when = "t" + when.substring(1);
            }
            confirmButton.setText(confirmVerb + " " + when);
            int days = IsraelTime.dayOf(at) - IsraelTime.dayOf(now);
            relativeText.setText(
                    days < 2 ? "in " + Names.formatMinutes(Math.max(60, at - now)) : "in " + days + " days");
            Timetable timetable = AppData.timetable;
            if (timetable == null) {
                return;
            }
            AppData.BACKGROUND.execute(() -> {
                String warning = ServiceGaps.warningFor(timetable, at);
                AppData.onMainThread(() -> {
                    if (choice.selected() == at) {
                        note.setText(warning == null ? "" : warning);
                    }
                });
            });
        }
    }

    static TimeSheet pickTime(Activity activity, String title, long at, TimeListener on) {
        TimeSheet controls = new TimeSheet();
        BottomSheet sheet = new BottomSheet(activity, title);
        Ui ui = sheet.ui;
        long now = AppData.now();
        controls.sheet = sheet;
        controls.confirmVerb = title.equals("Leave at") ? "Leave" : title;
        controls.choice = new TimeChoice(
                now, AppData.timetable == null ? IsraelTime.dayOf(now) + 7 : AppData.timetable.lastDay(), at);
        LinearLayout row = ui.row();
        controls.day = new WheelPicker(ui, "Day", 1, index -> {
            controls.choice.selectDay(index);
            controls.showWheels();
        });
        controls.hour = new WheelPicker(ui, "Hour", 1, index -> {
            controls.choice.selectHour(index);
            controls.showWheels();
        });
        controls.minute = new WheelPicker(ui, "Minute", 5, index -> {
            controls.choice.minute = index;
            controls.updateText();
        });
        row.addView(controls.day, new LinearLayout.LayoutParams(0, -2, 1.7f));
        row.addView(controls.hour, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(controls.minute, new LinearLayout.LayoutParams(0, -2, 1));
        sheet.list.addView(withBand(ui, row), ui.fillWidth(16, 0, 16, 0));
        controls.relativeText = ui.text("", 15, ui.MUTED, Ui.REGULAR);
        controls.relativeText.setGravity(Gravity.CENTER);
        sheet.list.addView(controls.relativeText, ui.fillWidth(16, 4, 16, 0));
        controls.note = ui.text("", 15, ui.WARN, Ui.MEDIUM);
        controls.note.setGravity(Gravity.CENTER);
        controls.note.setMinHeight(ui.dp(24));
        sheet.list.addView(controls.note, ui.fillWidth(16, 2, 16, 8));
        controls.confirmButton = ui.primaryButton("", view -> {
            sheet.dismiss();
            on.onTimeSet(Math.max(AppData.now(), controls.choice.selected()));
        });
        controls.confirmButton.setTextSize(18);
        sheet.list.addView(controls.confirmButton, ui.fillWidth(16, 0, 16, 4));
        controls.showWheels();
        sheet.show();
        return controls;
    }

    interface RangeListener {
        void onRangeSet(TimeRange range);
    }

    /** Picks a day or several and the times to leave between, or any time then. */
    static final class RangeSheet {
        BottomSheet sheet;
        RangeChoice choice;
        private WheelPicker day;
        private WheelPicker from;
        private WheelPicker to;
        private TextView dayLabel;
        private LinearLayout week;
        private LinearLayout modes;
        private TextView anyTimeButton;

        void showWheels() {
            day.setRows(choice.dayNames(), choice.day);
            from.setRows(choice.startNames(), choice.from);
            to.setRows(choice.endNames(), choice.to);
            day.setVisibility(choice.isSeveralDays ? View.GONE : View.VISIBLE);
            dayLabel.setVisibility(day.getVisibility());
            showDays();
            String dayName = choice.dayNames()[choice.day];
            anyTimeButton.setText("Any time "
                    + (choice.isSeveralDays
                            ? "on those days"
                            : choice.day < 2 ? dayName.toLowerCase(Locale.US) : dayName));
        }

        private void showDays() {
            modes.removeAllViews();
            week.removeAllViews();
            // With one day left in the timetable there is nothing to choose.
            if (choice.week.length < 2) {
                return;
            }
            Ui ui = sheet.ui;
            modes.addView(ui.segmented(new String[] {"One day", "Several days"}, choice.isSeveralDays ? 1 : 0, mode -> {
                choice.selectSeveralDays(mode == 1);
                showWheels();
            }));
            if (!choice.isSeveralDays) {
                return;
            }
            for (int i = 0; i < choice.week.length; i++) {
                int index = i;
                boolean isPicked = choice.isPicked[i];
                int date = IsraelTime.yearMonthDay(choice.week[i])[2];
                String weekday = Names.shortDayName(IsraelTime.weekday(choice.week[i]));
                TextView cell = ui.text(weekday + "\n" + date, 15, isPicked ? ui.ON_ACCENT : ui.INK, Ui.MEDIUM);
                cell.setGravity(Gravity.CENTER);
                cell.setMinHeight(ui.dp(52));
                cell.setSelected(isPicked);
                ui.tappable(cell, isPicked ? ui.ACCENT : ui.SURFACE, view -> {
                    choice.togglePicked(index);
                    showDays();
                });
                LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, -1, 1);
                place.leftMargin = i == 0 ? 0 : ui.dp(2);
                week.addView(cell, place);
            }
        }
    }

    static RangeSheet pickRange(Activity activity, TimeRange wanted, int weekdays, int lastDay, RangeListener on) {
        RangeSheet controls = new RangeSheet();
        BottomSheet sheet = new BottomSheet(activity, "Best time to leave");
        Ui ui = sheet.ui;
        controls.sheet = sheet;
        controls.choice = new RangeChoice(AppData.now(), lastDay, wanted, weekdays);
        controls.day = new WheelPicker(ui, "Day", 1, index -> {
            controls.choice.selectDay(index);
            controls.showWheels();
        });
        controls.from = new WheelPicker(ui, "From", 60, index -> {
            controls.choice.selectFrom(index);
            controls.showWheels();
        });
        controls.to = new WheelPicker(ui, "To", 60, index -> controls.choice.to = index);
        LinearLayout labels = ui.row();
        LinearLayout row = ui.row();
        String[] names = {"", "from", "to"};
        WheelPicker[] wheels = {controls.day, controls.from, controls.to};
        for (int i = 0; i < wheels.length; i++) {
            float weight = i == 0 ? 1.4f : 1;
            TextView label = ui.small(names[i]);
            label.setGravity(Gravity.CENTER);
            if (i == 0) {
                controls.dayLabel = label;
            }
            labels.addView(label, new LinearLayout.LayoutParams(0, -2, weight));
            row.addView(wheels[i], new LinearLayout.LayoutParams(0, -2, weight));
        }
        controls.modes = ui.column();
        controls.week = ui.row();
        sheet.list.addView(controls.modes, ui.fillWidth(16, 0, 16, 0));
        sheet.list.addView(controls.week, ui.fillWidth(16, 2, 16, 10));
        sheet.list.addView(labels, ui.fillWidth(16, 0, 16, 0));
        sheet.list.addView(withBand(ui, row), ui.fillWidth(16, 0, 16, 12));
        sheet.list.addView(
                ui.primaryButton("Find the best time", view -> {
                    sheet.dismiss();
                    on.onRangeSet(controls.choice.selected());
                }),
                ui.fillWidth(16, 0, 16, 2));
        controls.anyTimeButton = ui.secondaryButton("", view -> {
            sheet.dismiss();
            on.onRangeSet(TimeRange.anyTime(controls.choice.selectedDays()));
        });
        sheet.list.addView(controls.anyTimeButton, ui.fillWidth(16, 0, 16, 4));
        controls.showWheels();
        sheet.show();
        return controls;
    }

    /** The selected row sits on a band that spans all the wheels. */
    private static View withBand(Ui ui, LinearLayout row) {
        FrameLayout wheels = new FrameLayout(ui.context);
        View band = new View(ui.context);
        band.setBackgroundColor(ui.SURFACE);
        wheels.addView(band, new FrameLayout.LayoutParams(-1, ui.dp(46), Gravity.CENTER));
        wheels.addView(row);
        return wheels;
    }
}

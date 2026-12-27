package com.derech.app;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Row views shared between screens. */
final class RowViews {
    static String describeDelay(long secs) {
        long minutes = Math.round(secs / 60.0);
        return minutes == 0 ? "on time" : minutes > 0 ? minutes + " min late" : -minutes + " min early";
    }

    static TextView liveMark(Ui ui, boolean live, boolean soon, float textSize) {
        return ui.text(
                live ? "● Live" : "○ Scheduled only", textSize, live ? ui.LIVE : soon ? ui.WARN : ui.MUTED, Ui.MEDIUM);
    }

    /** Returns null until enough delays have been recorded. */
    static String usualDelayText(Timetable timetable, int line, int trip, int day, int at) {
        UsualDelays delays = AppData.usualDelays;
        String text = delays == null ? null : UsualDelays.describe(delays.get(timetable, line, trip, day, at));
        return text == null ? null : text + " at this hour";
    }

    static View departureRow(BaseActivity host, Lines.Departure departure, long now, boolean day, int stop) {
        Ui ui = host.ui;
        Timetable timetable = host.timetable;
        int route = timetable.routeOf(departure.line);
        int pat = timetable.linePattern[departure.line];
        LinearLayout row = ui.row();
        ui.pad(row, 16, day ? 8 : 10, 16, day ? 8 : 10);
        row.setMinimumHeight(ui.dp(day ? 48 : 60));
        boolean dim = departure.gone;
        TextView badge = ui.lineBadge(timetable, route, 16);
        if (dim) {
            badge.setAlpha(0.5f);
        }
        if (day) {
            TextView time = ui.text(
                    IsraelTime.formatTime(departure.scheduled),
                    17,
                    dim ? ui.MUTED : ui.INK,
                    dim ? Ui.REGULAR : Ui.MEDIUM);
            time.setMinWidth(ui.timeColumnWidth(58));
            row.addView(time);
        }
        LinearLayout hold = ui.row();
        hold.setMinimumWidth(ui.dp(62));
        hold.addView(badge);
        row.addView(hold);
        LinearLayout mid = ui.column();
        mid.addView(ui.oneLine(ui.text(Names.destination(timetable, pat), 16, dim ? ui.MUTED : ui.INK, Ui.REGULAR)));
        if (!day) {
            LinearLayout firstLine = ui.row();
            firstLine.addView(liveMark(ui, departure.live, departure.expected - now < 1800, 14));
            String destination = departure.live
                    ? "scheduled "
                            + IsraelTime.formatTime(departure.scheduled)
                            + ", "
                            + describeDelay(departure.expected - departure.scheduled)
                    : "";
            if (IsraelTime.dayOf(departure.expected) != IsraelTime.dayOf(now)) {
                destination = Names.formatDate(IsraelTime.dayOf(departure.expected), IsraelTime.dayOf(now))
                        + (destination.length() > 0 ? ", " + destination : "");
            }
            if (destination.length() > 0) {
                firstLine.addView(ui.oneLine(ui.small(destination)), ui.wrapContent(8, 0, 0, 0));
            }
            mid.addView(firstLine);
            MissChance.Doubt doubt = MissChance.doubtAbout(
                    timetable,
                    AppData.freshLiveFeed(),
                    departure.line,
                    departure.trip,
                    departure.day,
                    departure.predicted,
                    now);
            if (doubt != null) {
                mid.addView(ui.text(doubt.text, 13, doubt.isStrong() ? ui.WARN : ui.MUTED, Ui.REGULAR));
            } else if (!departure.live && departure.expected - now < 7200) {
                String usual =
                        usualDelayText(timetable, departure.line, departure.trip, departure.day, departure.position);
                if (usual != null) {
                    mid.addView(ui.oneLine(ui.small(usual)));
                }
            }
        }
        row.addView(mid, Ui.fillWeight());
        LinearLayout end = ui.column();
        end.setGravity(Gravity.END);
        if (day) {
            if (departure.live && !departure.gone) {
                end.addView(
                        ui.text("● " + IsraelTime.formatTime(departure.expected) + " live", 14, ui.LIVE, Ui.MEDIUM));
            } else if (departure.gone) {
                end.addView(ui.text("gone", 13, ui.MUTED, Ui.REGULAR));
            }
        } else {
            long in = departure.expected - now;
            String big = in < 45 ? "Now" : in < 3600 ? in / 60 + " min" : IsraelTime.formatTime(departure.expected);
            if (in >= 45 && in < 60) {
                big = "1 min";
            }
            end.addView(ui.text(big, 19, departure.live ? ui.LIVE : ui.INK, Ui.MEDIUM));
            if (in < 3600) {
                end.addView(ui.text(
                        IsraelTime.formatTime(departure.expected),
                        13,
                        departure.live ? ui.LIVE : ui.MUTED,
                        Ui.REGULAR));
            }
        }
        row.addView(end, ui.wrapContent(10, 0, 0, 0));
        ui.tappable(
                row,
                0,
                view -> host.open(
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
                        host.timetable.builtAt));
        return row;
    }

    static LinearLayout stopRow(BaseActivity host, int stop, String extra) {
        Ui ui = host.ui;
        LinearLayout column = ui.column();
        ui.pad(column, 16, 10, 16, 10);
        LinearLayout top = ui.row();
        top.addView(ui.oneLine(ui.text(Names.stopName(host.timetable, stop), 16, ui.INK, Ui.MEDIUM)), Ui.fillWeight());
        if (extra != null) {
            top.addView(ui.small(extra), ui.wrapContent(8, 0, 0, 0));
        }
        column.addView(top);
        String platform = host.timetable.text(host.timetable.stopPlatform[stop]);
        column.addView(ui.oneLine(ui.small(Names.cityName(host.timetable, stop)
                + ", stop "
                + host.timetable.stopCode[stop]
                + (platform.length() > 0 ? ", platform " + platform : ""))));
        column.addView(ui.oneLine(ui.small(lineNumbers(host, stop))));
        ui.tappable(
                column, 0, view -> host.open(StopActivity.class, "code", host.timetable.stopCode[stop], "stop", stop));
        return column;
    }

    static String lineNumbers(BaseActivity host, int stop) {
        StringBuilder text = new StringBuilder();
        int n = 0;
        for (Lines.Line line : host.lines.linesAt(stop)) {
            if (n++ == 14) {
                text.append(" …");
                break;
            }
            if (text.length() > 0) {
                text.append("  ");
            }
            text.append(Names.lineName(host.timetable, line.route));
        }
        return text.toString();
    }

    static LinearLayout lineRow(BaseActivity host, Lines.Line line) {
        Ui ui = host.ui;
        LinearLayout row = ui.row();
        ui.pad(row, 16, 10, 16, 10);
        row.setMinimumHeight(ui.dp(56));
        LinearLayout hold = ui.row();
        hold.setMinimumWidth(ui.dp(66));
        hold.addView(ui.lineBadge(host.timetable, line.route, 17));
        row.addView(hold);
        LinearLayout texts = ui.column();
        texts.addView(ui.oneLine(ui.text(host.lines.endsLabel(line), 16, ui.INK, Ui.REGULAR)));
        texts.addView(ui.oneLine(ui.small(Names.lineDescription(host.timetable, line.route))));
        row.addView(texts, Ui.fillWeight());
        ui.tappable(row, 0, view -> host.open(LineActivity.class, "key", host.lines.key(line)));
        return row;
    }

    /** For example "4 min", "15:20" or "Sun 6:05". */
    static String timeUntil(long at, long now) {
        long seconds = at - now;
        if (seconds < 45) {
            return "now";
        }
        if (seconds < 3600) {
            return Math.max(1, seconds / 60) + " min";
        }
        return (IsraelTime.dayOf(at) == IsraelTime.dayOf(now)
                        ? ""
                        : Names.shortDayName(IsraelTime.weekday(IsraelTime.dayOf(at))) + " ")
                + IsraelTime.formatTime(at);
    }

    private static TextView alignLeft(TextView label) {
        label.setTextDirection(View.TEXT_DIRECTION_LTR);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    static View nextRow(BaseActivity host, NextDepartures entry) {
        Ui ui = host.ui;
        Timetable timetable = host.timetable;
        long now = AppData.now();
        LinearLayout column = ui.column();
        ui.pad(column, 16, 12, 16, 13);
        if (entry.stop >= 0) {
            LinearLayout header = ui.row();
            header.addView(alignLeft(ui.text(entry.title, 19, ui.INK, Ui.MEDIUM)), Ui.fillWeight());
            if (entry.metres >= 0 && entry.metres < 20000) {
                header.addView(ui.distanceLabel(entry.metres, 15), ui.wrapContent(10, 0, 0, 0));
            }
            column.addView(header);
            column.addView(alignLeft(ui.text(
                    "Stop " + timetable.stopCode[entry.stop] + ", " + entry.subtitle, 14, ui.MUTED, Ui.REGULAR)));
            FlowLayout times = new FlowLayout(host.ui.context, ui.dp(16), ui.dp(8));
            for (Lines.Departure departure : entry.departures) {
                LinearLayout cell = ui.row();
                cell.addView(ui.lineBadge(timetable, timetable.routeOf(departure.line), 15));
                cell.addView(timeCell(ui, departure, now, 18), ui.wrapContent(7, 0, 0, 0));
                times.addView(cell);
            }
            if (entry.departures.isEmpty()) {
                times.addView(ui.small("Nothing in the next 24 hours"));
            }
            column.addView(times, ui.fillWidth(0, 9, 0, 0));
            int stop = entry.stop;
            ui.tappable(
                    column,
                    0,
                    view -> host.open(StopActivity.class, "code", host.timetable.stopCode[stop], "stop", stop));
            return column;
        }
        LinearLayout lineHeader = ui.row();
        lineHeader.addView(ui.lineBadge(timetable, entry.line.route, 20));
        LinearLayout texts = ui.column();
        texts.addView(alignLeft(ui.text(entry.title, 17, ui.INK, Ui.MEDIUM)));
        if (timetable.routeType[entry.line.route] != 3) {
            texts.addView(ui.oneLine(ui.small(Names.lineDescription(timetable, entry.line.route))));
        }
        lineHeader.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        ((LinearLayout.LayoutParams) texts.getLayoutParams()).leftMargin = ui.dp(12);
        column.addView(lineHeader);
        for (Lines.Departure departure : entry.departures) {
            LinearLayout lineRow = ui.row();
            LinearLayout lineTexts = ui.column();
            lineTexts.addView(alignLeft(ui.text(
                    "to " + Names.destination(timetable, timetable.linePattern[departure.line]),
                    16,
                    ui.INK,
                    Ui.REGULAR)));
            lineTexts.addView(ui.stopLabel(
                    "from ",
                    timetable,
                    timetable.stopAt(timetable.linePattern[departure.line], departure.position),
                    "",
                    14,
                    ui.MUTED,
                    Ui.REGULAR));
            lineRow.addView(lineTexts, Ui.fillWeight());
            int far = entry.metresToStops.get(entry.departures.indexOf(departure));
            if (far >= 0) {
                lineRow.addView(ui.distanceLabel(far, 14), ui.wrapContent(8, 0, 0, 0));
            }
            lineRow.addView(timeCell(ui, departure, now, 18), ui.wrapContent(10, 0, 0, 0));
            column.addView(lineRow, ui.fillWidth(0, 8, 0, 0));
        }
        Lines.Line line = entry.line;
        ui.tappable(column, 0, view -> host.open(LineActivity.class, "key", host.lines.key(line)));
        return column;
    }

    /** The dot is filled for live times and hollow for scheduled ones. */
    private static View timeCell(Ui ui, Lines.Departure departure, long now, float textSize) {
        LinearLayout row = ui.row();
        row.addView(ui.text(timeUntil(departure.expected, now), textSize, departure.live ? ui.LIVE : ui.INK, Ui.BOLD));
        row.addView(
                ui.text(departure.live ? "●" : "○", 11, departure.live ? ui.LIVE : ui.MUTED, Ui.REGULAR),
                ui.wrapContent(4, 0, 0, 0));
        row.setContentDescription(
                timeUntil(departure.expected, now) + (departure.live ? ", live" : ", timetable only"));
        return row;
    }

    interface DayListener {
        void onDaySelected(int day);
    }

    static View dayStrip(BaseActivity host, int day, DayListener on) {
        Ui ui = host.ui;
        int today = IsraelTime.dayOf(AppData.now());
        int first = Math.max(host.timetable.baseDay, today - 1);
        int last = host.timetable.lastDay();
        LinearLayout row = ui.row();
        row.setBackgroundColor(ui.SURFACE);
        TextView earlier = ui.iconButton("‹", "Day before", view -> on.onDaySelected(day - 1));
        TextView label = ui.iconButton("›", "Day after", view -> on.onDaySelected(day + 1));
        earlier.setVisibility(day > first ? View.VISIBLE : View.INVISIBLE);
        label.setVisibility(day < last ? View.VISIBLE : View.INVISIBLE);
        TextView later = ui.text(
                day <= today + 1 && day >= today
                        ? Names.formatDate(day, today) + ", " + Names.dayName(IsraelTime.weekday(day))
                        : Names.formatDate(day, today),
                16,
                ui.INK,
                Ui.MEDIUM);
        later.setGravity(Gravity.CENTER);
        row.addView(earlier);
        row.addView(later, Ui.fillWeight());
        row.addView(label);
        return row;
    }
}

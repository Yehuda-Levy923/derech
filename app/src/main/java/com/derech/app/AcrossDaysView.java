package com.derech.app;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shows the best time over several days: the time to leave, how it does on each day, and other times. */
final class AcrossDaysView {
    // Another time that day has to save this much to be worth a mention.
    private static final int WORTH_SAVING = 600;

    interface Host {
        View rideChips(Trip trip, float textSize);

        void openTrip(Trip trip);

        void onChoice(int index);
    }

    private final Ui ui;
    private final Timetable timetable;
    private final Host host;

    AcrossDaysView(Ui ui, Timetable timetable, Host host) {
        this.ui = ui;
        this.timetable = timetable;
        this.host = host;
    }

    /**
     * @param shown the choice to show in full. The others follow as rows.
     * @param usualSeconds or 0 to leave it out
     */
    void addTo(LinearLayout list, BestAcrossDays result, int shown, long usualSeconds) {
        BestAcrossDays.Choice choice = result.choices.get(shown);
        list.addView(topCard(choice, usualSeconds), ui.fillWidth(16, 12, 16, 0));
        list.addView(ui.sectionHeader("On each day"));
        // Most weekdays are alike, so those share a row.
        Map<String, List<BestAcrossDays.Day>> alike = new LinkedHashMap<>();
        for (BestAcrossDays.Day day : choice.days) {
            alike.computeIfAbsent(keyOf(day), key -> new ArrayList<>()).add(day);
        }
        for (List<BestAcrossDays.Day> days : alike.values()) {
            list.addView(dayRow(days), Ui.fillWidth());
            list.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
        }
        if (result.choices.size() > 1) {
            list.addView(ui.sectionHeader("At other times"));
        }
        for (int i = 0; i < result.choices.size(); i++) {
            if (i != shown) {
                int index = i;
                View row = choiceRow(result.choices.get(i), i == 0);
                list.addView(ui.tappable(row, 0, view -> host.onChoice(index)), Ui.fillWidth());
                list.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
            }
        }
    }

    private View topCard(BestAcrossDays.Choice choice, long usualSeconds) {
        LinearLayout card = ui.column();
        ui.pad(card, 16, 14, 16, 16);
        card.setBackgroundColor(ui.SURFACE);
        LinearLayout header = ui.row();
        header.setGravity(Gravity.BOTTOM);
        LinearLayout leave = ui.column();
        leave.addView(ui.text("leave", 14, ui.MUTED, Ui.REGULAR));
        leave.addView(ui.text(IsraelTime.formatSecondOfDay(choice.second), 38, ui.INK, Ui.BOLD));
        header.addView(leave, Ui.fillWeight());
        LinearLayout arrive = ui.column();
        arrive.setGravity(Gravity.END);
        arrive.addView(ui.text("arrive", 14, ui.MUTED, Ui.REGULAR));
        arrive.addView(ui.text(arrivals(choice), 20, ui.INK, Ui.MEDIUM));
        header.addView(arrive, ui.wrapContent(10, 0, 0, 5));
        card.addView(header);
        LinearLayout average = ui.row();
        average.setGravity(Gravity.BOTTOM);
        average.addView(ui.text(averageOf(choice), 22, ui.ACCENT, Ui.BOLD), Ui.fillWeight());
        average.addView(ui.text(price(choice), 18, ui.INK, Ui.MEDIUM), ui.wrapContent(10, 0, 0, 1));
        card.addView(average, ui.fillWidth(0, 12, 0, 0));
        if (usualSeconds > 0) {
            card.addView(
                    ui.text("Most times take about " + Names.formatMinutes(usualSeconds), 15, ui.MUTED, Ui.REGULAR),
                    ui.fillWidth(0, 2, 0, 0));
        }
        addMissedDays(card, choice);
        return card;
    }

    private void addMissedDays(LinearLayout card, BestAcrossDays.Choice choice) {
        int[] missed = choice.missedDays();
        if (missed.length > 0) {
            card.addView(
                    ui.text("Not on " + Names.formatWeekdays(missed), 15, ui.WARN, Ui.MEDIUM),
                    ui.fillWidth(0, 6, 0, 0));
        }
    }

    private static String averageOf(BestAcrossDays.Choice choice) {
        return Names.formatMinutes(choice.averageSeconds) + " on average";
    }

    /** For example "8:50 to 8:58". */
    private static String arrivals(BestAcrossDays.Choice choice) {
        int first = Integer.MAX_VALUE;
        int last = 0;
        for (BestAcrossDays.Day day : choice.days) {
            if (day.trip != null) {
                int second = TimeRange.secondOn(day.day, day.trip.arrival());
                first = Math.min(first, second);
                last = Math.max(last, second);
            }
        }
        String from = IsraelTime.formatSecondOfDay(first);
        String to = IsraelTime.formatSecondOfDay(last);
        return from.equals(to) ? from : from + " to " + to;
    }

    /** The price if it's the same every day. */
    private String price(BestAcrossDays.Choice choice) {
        String price = null;
        for (BestAcrossDays.Day day : choice.days) {
            if (day.trip != null) {
                String that = Fares.label(ui.context, timetable, day.trip);
                if (price != null && !price.equals(that)) {
                    return "";
                }
                price = that;
            }
        }
        return price == null ? "" : price;
    }

    /** The same for days with the same rides at the same times. */
    private String keyOf(BestAcrossDays.Day day) {
        StringBuilder key = new StringBuilder(describeBest(day));
        if (day.trip != null) {
            key.append(' ').append(TimeRange.secondOn(day.day, day.trip.arrival()));
            for (Trip.Leg leg : day.trip.rides()) {
                key.append(' ').append(leg.line).append(' ').append(leg.fromStop);
            }
        }
        return key.toString();
    }

    /** Says when it's best to leave that day, if that is much better than the time of the choice. */
    private static String describeBest(BestAcrossDays.Day day) {
        if (day.best == null || !isMuchBetter(day)) {
            return "";
        }
        return "Best that day: leave at "
                + IsraelTime.formatTime(day.best.departure())
                + ", "
                + Names.formatMinutes(day.best.seconds());
    }

    private static String namesOf(List<BestAcrossDays.Day> days) {
        if (days.size() == 1) {
            return Names.formatDate(days.get(0).day, IsraelTime.dayOf(AppData.now()));
        }
        int[] all = new int[days.size()];
        for (int i = 0; i < all.length; i++) {
            all[i] = days.get(i).day;
        }
        String names = Names.formatWeekdays(all);
        return Character.toUpperCase(names.charAt(0)) + names.substring(1);
    }

    /** A tap opens the trip on the first of the days. */
    private View dayRow(List<BestAcrossDays.Day> days) {
        BestAcrossDays.Day day = days.get(0);
        LinearLayout row = ui.column();
        ui.pad(row, 16, 12, 16, 12);
        LinearLayout header = ui.row();
        header.setGravity(Gravity.BOTTOM);
        header.addView(ui.oneLine(ui.text(namesOf(days), 18, ui.INK, Ui.MEDIUM)), Ui.fillWeight());
        row.addView(header);
        Trip opened = day.trip != null ? day.trip : day.best;
        if (day.trip != null) {
            header.addView(ui.text("arrive ", 14, ui.MUTED, Ui.REGULAR), ui.wrapContent(8, 0, 0, 1));
            header.addView(ui.text(IsraelTime.formatTime(day.trip.arrival()), 18, ui.INK, Ui.MEDIUM));
            LinearLayout details = ui.row();
            details.setGravity(Gravity.TOP);
            details.addView(host.rideChips(day.trip, 16), Ui.fillWeight());
            details.addView(
                    ui.text(Names.formatMinutes(day.seconds), 15, ui.ACCENT, Ui.MEDIUM), ui.wrapContent(10, 3, 0, 0));
            row.addView(details, ui.fillWidth(0, 6, 0, 0));
            addRisk(row, day.trip);
        } else {
            row.addView(
                    ui.text(day.best == null ? "No way there" : "No way there at this time", 15, ui.WARN, Ui.MEDIUM),
                    ui.fillWidth(0, 3, 0, 0));
        }
        String better = describeBest(day);
        if (!better.isEmpty()) {
            row.addView(
                    ui.text(better, 15, day.trip == null ? ui.INK : ui.MUTED, Ui.REGULAR), ui.fillWidth(0, 4, 0, 0));
        }
        return opened == null ? row : ui.tappable(row, 0, view -> host.openTrip(opened));
    }

    private void addRisk(LinearLayout row, Trip trip) {
        Trip.Risk risk = RouteAims.mainRisk(trip);
        if (risk != null) {
            row.addView(
                    ui.text(RouteAims.describeRisk(timetable, trip, risk, 0), 15, ui.WARN, Ui.MEDIUM),
                    ui.fillWidth(0, 4, 0, 0));
        }
    }

    private static boolean isMuchBetter(BestAcrossDays.Day day) {
        long saved = day.seconds - day.best.seconds();
        return day.trip == null || saved >= WORTH_SAVING && saved * 5 >= day.seconds;
    }

    private View choiceRow(BestAcrossDays.Choice choice, boolean isBest) {
        LinearLayout row = ui.column();
        ui.pad(row, 16, 14, 16, 14);
        LinearLayout header = ui.row();
        header.setGravity(Gravity.BOTTOM);
        String time = IsraelTime.formatSecondOfDay(choice.second);
        header.addView(ui.oneLine(ui.text(time, 24, ui.INK, Ui.BOLD)), Ui.fillWeight());
        header.addView(ui.text("arrive ", 14, ui.MUTED, Ui.REGULAR), ui.wrapContent(8, 0, 0, 2));
        header.addView(ui.text(arrivals(choice), 18, ui.INK, Ui.MEDIUM));
        row.addView(header);
        row.addView(
                ui.text((isBest ? "Best time, " : "") + averageOf(choice), 15, ui.ACCENT, Ui.MEDIUM),
                ui.fillWidth(0, 3, 0, 0));
        addMissedDays(row, choice);
        int risky = 0;
        for (BestAcrossDays.Day day : choice.days) {
            risky += day.trip != null && RouteAims.mainRisk(day.trip) != null ? 1 : 0;
        }
        if (risky > 0) {
            row.addView(ui.text("Easy to miss a bus", 15, ui.WARN, Ui.MEDIUM), ui.fillWidth(0, 6, 0, 0));
        }
        return row;
    }
}

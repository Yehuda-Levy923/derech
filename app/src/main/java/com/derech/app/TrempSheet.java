package com.derech.app;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Views for hitchhiking offers. */
final class TrempSheet {
    static String minutes(long seconds) {
        return seconds / 60 + " min";
    }

    static String title(Tremp.Offer offer, long now) {
        if (offer.insteadOfLeg < 0) {
            return "Get to a junction by bus, and a tremp within " + minutes(offer.window()) + " beats the buses";
        }
        long from = Math.max(now, offer.from);
        return "Catch a tremp within " + minutes(Math.max(60, offer.until - from)) + " and you beat the bus";
    }

    static String noRideText(Timetable timetable, Tremp.Offer offer, Trip trip) {
        if (offer.insteadOfLeg >= 0) {
            Trip.Leg leg = offer.insteadOfLeg < trip.legs.size() ? trip.legs.get(offer.insteadOfLeg) : null;
            return leg == null || leg.walk
                    ? "No ride? Your bus still comes."
                    : "No ride? The "
                            + Names.lineName(timetable, timetable.routeOf(leg.line))
                            + " still comes at "
                            + IsraelTime.formatTime(leg.from)
                            + ".";
        }
        long later = offer.fallbackArrival() - offer.busArrival;
        return "No ride by then? You'd arrive "
                + IsraelTime.formatTime(offer.fallbackArrival())
                + (later >= 60 ? ", " + Names.formatMinutes(later) + " later than by bus." : ", no later than by bus.");
    }

    static String afterRideText(Timetable timetable, Tremp.Offer offer) {
        if (offer.onward == null) {
            long remaining = offer.bestArrival - offer.from - offer.driveSeconds;
            return remaining < 60 ? null : "Walk " + Names.formatMinutes(remaining);
        }
        StringBuilder text = new StringBuilder();
        for (Trip.Leg leg : offer.onward.legs) {
            if (leg.walk && (leg.metres < 15 || leg.seconds() < 20)) {
                continue;
            }
            text.append(text.length() == 0 ? "" : ", ")
                    .append(
                            leg.walk
                                    ? "walk " + Names.formatMinutes(Math.max(60, leg.seconds()))
                                    : Names.lineName(timetable, timetable.routeOf(leg.line))
                                            + " at "
                                            + IsraelTime.formatTime(leg.from));
        }
        return text.length() == 0 ? null : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    static View offerRow(
            Activity activity,
            Ui ui,
            Timetable timetable,
            Tremp.Offer offer,
            Trip trip,
            double[] ends,
            String name,
            long now,
            boolean plan) {
        LinearLayout texts = ui.column();
        ui.pad(texts, 14, 12, 14, 12);
        texts.addView(ui.text(title(offer, now), 17, ui.INK, Ui.MEDIUM));
        texts.addView(
                ui.text(
                        "At "
                                + Names.stopWithCode(timetable, offer.stop)
                                + ", "
                                + IsraelTime.formatTime(offer.from)
                                + " to "
                                + IsraelTime.formatTime(offer.until)
                                + ". Up to "
                                + Names.formatMinutes(offer.busArrival - offer.bestArrival)
                                + " sooner. "
                                + noRideText(timetable, offer, trip),
                        15,
                        ui.MUTED,
                        Ui.REGULAR),
                ui.fillWidth(0, 3, 0, 0));
        LinearLayout row = ui.row();
        View bar = new View(activity);
        bar.setBackgroundColor(ui.ACCENT);
        row.addView(bar, new LinearLayout.LayoutParams(ui.dp(3), -1));
        row.addView(texts, Ui.fillWeight());
        ui.tappable(row, ui.SURFACE, view -> show(activity, timetable, offer, trip, ends, name, now));
        return row;
    }

    static BottomSheet show(
            Activity activity,
            Timetable timetable,
            Tremp.Offer offer,
            Trip trip,
            double[] ends,
            String name,
            long now) {
        BottomSheet sheet = new BottomSheet(activity, "Tremp from " + Names.stopName(timetable, offer.stop));
        Ui ui = sheet.ui;
        String[][] facts = {
            {
                "Stand at",
                Names.stopWithCode(timetable, offer.stop)
                        + ", "
                        + Names.cityName(timetable, offer.stop)
                        + (offer.insteadOfLeg < 0
                                ? ", there at " + IsraelTime.formatTime(offer.from) + " by bus"
                                : offer.walkSeconds >= 60
                                        ? ", " + Names.formatMinutes(offer.walkSeconds) + " walk from your bus's stop"
                                        : ", where your bus stops")
            },
            {
                "Try from",
                IsraelTime.formatTime(offer.from)
                        + " to "
                        + IsraelTime.formatTime(offer.until)
                        + ". After that, take the bus"
            },
            {
                "Ask for",
                Names.stopWithCode(timetable, offer.dropStop)
                        + ", "
                        + Names.cityName(timetable, offer.dropStop)
                        + ", about "
                        + Names.formatMinutes(offer.driveSeconds)
                        + " by car. It's on the way of the "
                        + Names.lineName(timetable, timetable.routeOf(offer.line))
            },
            {"Then", afterRideText(timetable, offer)},
            {
                "At best",
                "You're there at "
                        + IsraelTime.formatTime(offer.bestArrival)
                        + ", if a car stops at once. By bus it's "
                        + IsraelTime.formatTime(offer.busArrival)
            },
            {"If none stops", noRideText(timetable, offer, trip).replaceFirst("^No ride[^?]*\\? ", "")}
        };
        for (String[] fact : facts) {
            if (fact[1] == null) {
                continue;
            }
            LinearLayout row = ui.row();
            row.setGravity(Gravity.TOP);
            ui.pad(row, 16, 7, 16, 7);
            TextView label = ui.text(fact[0], 15, ui.MUTED, Ui.MEDIUM);
            label.setMinWidth(ui.dp(104));
            label.setMaxWidth(ui.dp(104));
            row.addView(label);
            row.addView(ui.text(fact[1], 16, ui.INK, Ui.REGULAR), Ui.fillWeight());
            sheet.list.addView(row);
        }
        sheet.list.addView(ui.pad(
                ui.small("The drive is the quickest a bus does it, plus a sixth for traffic,"
                        + " and 3 min to get in, out and to the next bus. How often"
                        + " cars stop here isn't known. Your arrival time counts on"
                        + " buses only."),
                16,
                8,
                16,
                12));
        if (offer.wayToPickup != null) {
            sheet.list.addView(
                    ui.primaryButton("Buses to there", view -> {
                        sheet.dismiss();
                        double lat = timetable.stopLat[offer.stop] / 1e6;
                        double lon = timetable.stopLon[offer.stop] / 1e6;
                        activity.startActivity(TripActivity.intentFor(
                                activity,
                                timetable,
                                offer.wayToPickup,
                                Prefs.Place.currentLocation(),
                                new Prefs.Place(Names.stopWithCode(timetable, offer.stop), "", lat, lon),
                                new double[] {ends[0], ends[1], lat, lon}));
                    }),
                    ui.fillWidth(16, 0, 16, 8));
        }
        sheet.list.addView(
                ui.secondaryButton("Tell someone where I'm standing", view -> {
                    String share = "I'm waiting for a ride at "
                            + Names.stopWithCode(timetable, offer.stop)
                            + ", "
                            + Names.cityName(timetable, offer.stop)
                            + ", from "
                            + IsraelTime.formatTime(offer.from)
                            + ", on the way to "
                            + name
                            + ". https://www.google.com/maps/search/?api=1&query="
                            + timetable.stopLat[offer.stop] / 1e6
                            + ","
                            + timetable.stopLon[offer.stop] / 1e6;
                    activity.startActivity(Intent.createChooser(
                            new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share),
                            "Tell someone"));
                }),
                ui.fillWidth(16, 0, 16, 4));
        sheet.show();
        return sheet;
    }

    /** Shown once, before the feature is first turned on. */
    static BottomSheet showIntro(Activity activity, Runnable on) {
        BottomSheet sheet = new BottomSheet(activity, "Trempim");
        Ui ui = sheet.ui;
        sheet.list.addView(ui.pad(
                ui.text(
                        "Shows where a ride from a stop out of town would beat the bus, and"
                                + " until when it's worth trying.",
                        17,
                        ui.INK,
                        Ui.REGULAR),
                16,
                4,
                16,
                10));
        sheet.list.addView(ui.pad(
                ui.text(
                        "It can't say when a car will stop, so your arrival time always counts on buses only.",
                        16,
                        ui.INK,
                        Ui.REGULAR),
                16,
                0,
                16,
                10));
        sheet.list.addView(ui.pad(
                ui.text(
                        "It also can't tell whether a ride is safe. Tell someone where"
                                + " you're standing, and let a car go if something feels off.",
                        16,
                        ui.WARN,
                        Ui.MEDIUM),
                16,
                0,
                16,
                16));
        sheet.list.addView(
                ui.primaryButton("Turn on trempim", view -> {
                    sheet.dismiss();
                    on.run();
                }),
                ui.fillWidth(16, 0, 16, 4));
        sheet.show();
        return sheet;
    }
}

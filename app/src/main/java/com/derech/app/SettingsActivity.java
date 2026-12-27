package com.derech.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The settings screen. */
public class SettingsActivity extends Activity {
    private Ui ui;
    private LinearLayout content;

    private boolean started;
    private boolean wasUpdating;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        Ui.Page screen = ui.screen(this, "Settings");
        content = screen.list;
        render();
    }

    private final Runnable refreshLoop = new Runnable() {
        @Override
        public void run() {
            if (started) {
                if (TimetableUpdater.running || wasUpdating) {
                    wasUpdating = TimetableUpdater.running;
                    render();
                }
                AppData.MAIN_THREAD.postDelayed(this, 1000);
            }
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        Renew.onChange = () -> {
            if (started) {
                render();
            }
        };
        Renew.onReturn(this);
        Ui.showPendingToast(this);
        AppData.MAIN_THREAD.post(refreshLoop);
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
    }

    private void render() {
        content.removeAllViews();
        View fresh = Renew.statusRow(this, ui);
        if (fresh != null) {
            content.addView(fresh, ui.fillWidth(16, 10, 16, 0));
        }
        content.addView(ui.sectionHeader("Routes"));
        addRow(
                "Usual kind of route",
                RouteAims.NAME[Prefs.aim(this)] + ". " + RouteAims.DESCRIPTION[Prefs.aim(this)],
                view -> {
                    String[] names = new String[5];
                    for (int i = 0; i < 5; i++) {
                        names[i] = RouteAims.NAME[i] + "\n" + RouteAims.DESCRIPTION[i];
                    }
                    showChoices("Usual kind of route", names, Prefs.aim(this), choice -> Prefs.aim(this, choice));
                });
        int[] walk = {300, 500, 1000, 1500, 2000};
        addRow("Longest walk", "To, from and between stops: " + walkLabel(Prefs.maxWalk(this)), view -> {
            String[] names = new String[walk.length];
            int chosen = 0;
            for (int i = 0; i < names.length; i++) {
                names[i] = "Up to " + walkLabel(walk[i]);
                if (walk[i] == Prefs.maxWalk(this)) {
                    chosen = i;
                }
            }
            showChoices("Longest walk", names, chosen, choice -> Prefs.maxWalk(this, walk[choice]));
        });
        String[] pace = {"Slow", "Normal", "Fast"};
        addRow(
                "Walking pace",
                pace[Prefs.walkingPace(this)],
                view -> showChoices(
                        "Walking pace", pace, Prefs.walkingPace(this), choice -> Prefs.walkingPace(this, choice)));
        int[] changeChoices = {0, 60, 120, 180, 300, 600};
        addRow(
                "Spare time at each change",
                Prefs.changeSeconds(this) == 0
                        ? "None: any change that works on paper"
                        : "At least " + Prefs.changeSeconds(this) / 60 + " min",
                view -> {
                    String[] names = new String[changeChoices.length];
                    int chosen = 0;
                    for (int i = 0; i < names.length; i++) {
                        names[i] = changeChoices[i] == 0 ? "None" : changeChoices[i] / 60 + " min";
                        if (changeChoices[i] == Prefs.changeSeconds(this)) {
                            chosen = i;
                        }
                    }
                    showChoices(
                            "Spare time at each change",
                            names,
                            chosen,
                            choice -> Prefs.changeSeconds(this, changeChoices[choice]));
                });
        addSwitch(
                "Use trains",
                "Israel Railways as well as buses and light rail",
                Prefs.useTrains(this),
                (button, on) -> Prefs.useTrains(this, on));
        int profile = Prefs.fareProfile(this);
        addRow("Prices", Fares.PROFILE_NAME[profile] + ". " + Fares.PROFILE_DESCRIPTION[profile], view -> {
            String[] names = new String[Fares.PROFILE_NAME.length];
            for (int i = 0; i < names.length; i++) {
                names[i] = Fares.PROFILE_NAME[i] + "\n" + Fares.PROFILE_DESCRIPTION[i];
            }
            showChoices("What you pay", names, profile, choice -> Prefs.fareProfile(this, choice));
        });
        addSwitch(
                "Real footpaths between stops",
                "Times each change by the streets, from OpenStreetMap. Only the two stops are sent,"
                        + " never where you are or where you're going",
                Prefs.useFootpaths(this),
                (button, on) -> Prefs.useFootpaths(this, on));
        addSwitch(
                "Trempim",
                "Says when a ride from a stop on the way would beat the bus, and until when it's"
                        + " worth trying. Never counted in the arrival time",
                Prefs.trempEnabled(this),
                (button, on) -> Prefs.trempEnabled(this, on));
        content.addView(ui.sectionHeader("Alerts"));
        int[] early = {0, 120, 300, 600};
        addRow(
                "Time to spare at the first stop",
                Prefs.alertMinutes(this) == 0
                        ? "None: told to leave at the last moment"
                        : "Told to leave " + Prefs.alertMinutes(this) / 60 + " min before you have to",
                view -> {
                    String[] names = new String[early.length];
                    int chosen = 0;
                    for (int i = 0; i < names.length; i++) {
                        names[i] = early[i] == 0 ? "None" : early[i] / 60 + " min";
                        if (early[i] == Prefs.alertMinutes(this)) {
                            chosen = i;
                        }
                    }
                    showChoices(
                            "Time to spare at the first stop",
                            names,
                            chosen,
                            choice -> Prefs.alertMinutes(this, early[choice]));
                });
        Prefs.Place home = Prefs.home(this);
        Prefs.Place place = Prefs.homeFrom(this);
        addSwitch(
                "Last way home",
                home == null
                        ? "Tells you before the last bus of the day, and before Shabbat and holidays"
                        : "To "
                                + home.name
                                + ", told "
                                + Names.formatMinutes(Prefs.lastWayHomeLead(this) * 60)
                                + " before",
                Prefs.lastWayHomeOn(this),
                (button, on) -> enableLastWayHome(on));
        if (home != null) {
            addRow("Home", home.name + (home.detail.length() > 0 ? ", " + home.detail : ""), view -> choosePlace(1));
            addRow(
                    "From",
                    place.isCurrentLocation ? "Wherever the app last saw you" : place.name,
                    view -> choosePlace(2));
            int[] lead = {30, 60, 90, 120, 180};
            addRow("How long before", Names.formatMinutes(Prefs.lastWayHomeLead(this) * 60), view -> {
                String[] names = new String[lead.length];
                int chosen = 0;
                for (int i = 0; i < names.length; i++) {
                    names[i] = Names.formatMinutes(lead[i] * 60);
                    if (lead[i] == Prefs.lastWayHomeLead(this)) {
                        chosen = i;
                    }
                }
                showChoices("How long before", names, chosen, choice -> {
                    Prefs.lastWayHomeLead(this, lead[choice]);
                    Alarms.scheduleLastWayHome(this);
                });
            });
        }
        UsualDelays usual = AppData.usualDelays;
        addSwitch(
                "Learn usual delays",
                "Notes how late lines run, about once an hour. "
                        + (usual == null || usual.size == 0
                                ? "Nothing learned yet."
                                : String.format(
                                        Locale.US,
                                        "%,d averages so far, %.1f MB, never more than 3 MB.",
                                        usual.size,
                                        usual.size * 9 / 1e6)),
                Prefs.learnDelays(this),
                (button, on) -> {
                    AppData.learnDelays(this, on);
                    UpdateJob.scheduleLearning(this);
                });
        content.addView(ui.sectionHeader("Names"));
        content.addView(
                ui.segmented(new String[] {"English", "עברית"}, Prefs.hebrew(this) ? 1 : 0, choice -> {
                    Prefs.hebrew(this, choice == 1);
                    render();
                }),
                ui.fillWidth(16, 0, 16, 0));
        content.addView(ui.sectionHeader("Timetable"));
        Timetable timetable = AppData.timetable;
        String summary;
        if (TimetableUpdater.running) {
            summary = TimetableUpdater.stage
                    + (TimetableUpdater.percent > 0 ? ", " + TimetableUpdater.percent + "%" : "");
        } else if (timetable == null) {
            summary = "Not downloaded yet";
        } else {
            summary = "Covers "
                    + Names.formatDate(timetable.baseDay + 1, -9)
                    + " to "
                    + Names.formatDate(timetable.lastDay(), -9)
                    + ", "
                    + String.format(Locale.US, "%,d", timetable.tripStart.length)
                    + " different trips.";
            if (timetable.feedModifiedAt > 0) {
                summary += " Published "
                        + new SimpleDateFormat("d MMM, H:mm", Locale.ENGLISH).format(new Date(timetable.feedModifiedAt))
                        + ".";
            }
        }
        if (!TimetableUpdater.running && TimetableUpdater.problem != null) {
            summary += "\nLast try: " + TimetableUpdater.problem + ".";
        }
        content.addView(ui.pad(ui.small(summary), 16, 0, 16, 10));
        content.addView(
                ui.secondaryButton(TimetableUpdater.running ? "Stop" : "Update now (about 150 MB)", view -> {
                    if (TimetableUpdater.running) {
                        UpdateService.stopped = true;
                    } else {
                        startForegroundService(new Intent(this, UpdateService.class));
                        wasUpdating = true;
                    }
                    AppData.MAIN_THREAD.postDelayed(
                            () -> {
                                if (started) {
                                    render();
                                }
                            },
                            300);
                }),
                ui.fillWidth(16, 0, 16, 8));
        addSwitch("Update by itself", "Every other day, on Wi-Fi only", Prefs.autoUpdate(this), (button, on) -> {
            Prefs.autoUpdate(this, on);
            UpdateJob.schedule(this);
        });
        addRow("Clear recent places", null, view -> {
            Prefs.clearRecent(this);
            Ui.toast(this, "Cleared");
        });
        if (Renew.baseUrl.length() > 0) {
            content.addView(ui.sectionHeader("Derech " + Renew.installedName(this)));
            if (Renew.availableRelease(this) == null) {
                addRow(
                        "Check for a new version",
                        "Derech looks by itself a few times a day",
                        view -> Renew.checkForUpdate(this, true, message -> {
                            if (Renew.availableRelease(this) == null) {
                                Ui.toast(this, message);
                            } else {
                                render();
                                addTimetableSection();
                            }
                        }));
            }
        }
        content.addView(ui.sectionHeader("Where the times come from"));
        content.addView(ui.pad(
                ui.small("Timetable: Israel's Ministry of Transport, published nightly.\n\n"
                        + "Buses' positions: the Ministry's live feed, passed on each"
                        + " minute by the Public Knowledge Workshop's Open Bus"
                        + " project.\n\n"
                        + "Arrival times at a stop, trains included: the Ministry's own"
                        + " predictions, through curlbus.app.\n\n"
                        + "Prices: the Ministry's price list, for paying ride by ride. Short"
                        + " rides within 90 minutes count as one. A price marked \"about\""
                        + " is close to where a dearer one starts.\n\n"
                        + "● Live means a bus or train is reporting right now. ○"
                        + " Scheduled only means nothing is, so go by the timetable"
                        + " with care. A bus that should be on the road and isn't"
                        + " reporting gets a warning, with how many of its company's"
                        + " buses are reporting, so you can judge it. Not reporting is"
                        + " not the same as cancelled.\n\n"
                        + "Chances of missing a change are the app's own estimate, from"
                        + " live times, usual delays and the length of the ride."
                        + " Jerusalem's light rail, the Carmelit and Haifa's cable car"
                        + " don't report live at all.\n\n"
                        + "Footpaths between stops: FOSSGIS's routing server, on"
                        + " OpenStreetMap data. Other walks, and changes it hasn't"
                        + " answered for, are estimated: the straight line plus 30%, at"
                        + " your walking pace.\n\n"
                        + "Map © OpenStreetMap contributors. Addresses come from your"
                        + " phone's own lookup.\n\n"
                        + "Routes are worked out on the phone. No ads, no account,"
                        + " nothing about you is collected. To show live times the app"
                        + " asks curlbus.app about the stops you are looking at, and"
                        + " the routing server about the walk between two stops. A few"
                        + " times a day it asks GitHub whether there's a newer"
                        + " Derech."),
                16,
                0,
                16,
                8));
        addRow("Fix the map", "A path missing or wrong? Tell OpenStreetMap", view -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/fixthemap")));
            } catch (RuntimeException e) {
                Ui.toast(this, "No browser found");
            }
        });
    }

    private void addTimetableSection() {
        content.post(() -> {
            View view = content;
            while (view != null && !(view instanceof ScrollView)) {
                view = view.getParent() instanceof View ? (View) view.getParent() : null;
            }
            if (view != null) {
                view.scrollTo(0, 0);
            }
        });
    }

    private void enableLastWayHome(boolean on) {
        if (on && Build.VERSION.SDK_INT >= 33 && !Wake.canNotify(this)) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
        Prefs.lastWayHomeOn(this, on);
        Prefs.lastWayHomeToldAt(this, 0);
        if (on && Prefs.home(this) == null) {
            choosePlace(1);
            return;
        }
        Alarms.scheduleLastWayHome(this);
        content.post(() -> render());
    }

    private void choosePlace(int code) {
        startActivityForResult(
                new Intent(this, PlaceActivity.class).putExtra("hint", code == 1 ? "Where is home?" : "Where from?"),
                code);
    }

    @Override
    protected void onActivityResult(int code, int res, Intent intent) {
        Prefs.Place place = res == RESULT_OK ? PlaceActivity.result : null;
        PlaceActivity.result = null;
        if (place != null && code == 1) {
            if (place.isCurrentLocation) {
                double[] lastPlace = Prefs.lastLocation(this);
                place = lastPlace == null ? null : new Prefs.Place("home", "", lastPlace[0], lastPlace[1]);
            }
            if (place != null) {
                Prefs.home(this, place);
            } else {
                Ui.toast(this, "The app doesn't know where you are yet");
            }
        }
        if (place != null && code == 2) {
            Prefs.homeFrom(this, place.isCurrentLocation ? null : place);
        }
        if (Prefs.home(this) == null) {
            Prefs.lastWayHomeOn(this, false);
        }
        Alarms.scheduleLastWayHome(this);
        render();
    }

    private void showChoices(String title, String[] names, int chosen, Ui.PickListener on) {
        BottomSheet.choose(this, title, names, chosen, choice -> {
            on.onPick(choice);
            render();
        });
    }

    private String walkLabel(int straight) {
        return Names.formatDistance((int) (straight * Planner.DETOUR))
                + ", about "
                + Names.formatMinutes((long) (straight * Planner.DETOUR / Prefs.options(this).speed));
    }

    private void addRow(String title, String subtitle, View.OnClickListener onTap) {
        LinearLayout column = ui.column();
        column.setGravity(Gravity.CENTER_VERTICAL);
        column.setMinimumHeight(ui.dp(60));
        ui.pad(column, 16, 8, 16, 8);
        column.addView(ui.body(title));
        if (subtitle != null) {
            column.addView(ui.small(subtitle));
        }
        ui.tappable(column, 0, onTap);
        content.addView(column);
    }

    private void addSwitch(String title, String subtitle, boolean on, CompoundButton.OnCheckedChangeListener onToggle) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(60));
        ui.pad(row, 16, 8, 16, 8);
        LinearLayout texts = ui.column();
        texts.addView(ui.body(title));
        texts.addView(ui.small(subtitle));
        row.addView(texts, Ui.fillWeight());
        CompoundButton toggle = new Ui.FlipDrawable(ui, on, title);
        toggle.setOnCheckedChangeListener(onToggle);
        row.addView(toggle, ui.wrapContent(12, 0, 0, 0));
        ui.tappable(row, 0, view -> toggle.toggle());
        content.addView(row);
    }
}

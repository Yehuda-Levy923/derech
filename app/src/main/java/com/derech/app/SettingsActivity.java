package com.derech.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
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

/**
 * The settings, on a few pages: what people change now and then comes first, and what they set once
 * is a tap further.
 */
public class SettingsActivity extends Activity {
    static final int MAIN = 0;
    static final int MORE = 1;
    static final int TIMETABLE = 2;
    static final int ABOUT = 3;
    private static final String[] TITLES = {"Settings", "More settings", "Timetable", "About Derech"};

    private int page;
    private Ui ui;
    private LinearLayout content;

    private boolean started;
    private boolean wasUpdating;

    static void open(Context context, int page) {
        context.startActivity(new Intent(context, SettingsActivity.class).putExtra("page", page));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        page = getIntent().getIntExtra("page", MAIN);
        Ui.Page screen = ui.screen(this, TITLES[page]);
        content = screen.list;
    }

    private final Runnable refreshLoop = new Runnable() {
        @Override
        public void run() {
            if (started) {
                if (page == TIMETABLE && (TimetableUpdater.running || wasUpdating)) {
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
        render();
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
        switch (page) {
            case MORE:
                renderMore();
                break;
            case TIMETABLE:
                renderTimetable();
                break;
            case ABOUT:
                renderAbout();
                break;
            default:
                renderMain();
        }
    }

    private void renderMain() {
        View update = Renew.statusRow(this, ui);
        if (update != null) {
            content.addView(update, ui.fillWidth(16, 10, 16, 6));
        }
        addAimRow();
        int[] metres = {300, 500, 1000, 1500, 2000};
        addChoice(
                "Longest walk",
                walkLabel(Prefs.maxWalk(this)),
                metres,
                Prefs.maxWalk(this),
                this::walkLabel,
                choice -> Prefs.maxWalk(this, choice));
        addSwitch("Use trains", null, Prefs.useTrains(this), (button, on) -> Prefs.useTrains(this, on));
        addRow("More settings", null, view -> open(this, MORE));
        if (Renew.baseUrl.length() > 0 && update == null) {
            addRow("Check for a new version", "You have " + Renew.installedName(this), view -> checkForUpdate());
        }
        addRow("About Derech", null, view -> open(this, ABOUT));
    }

    private void addAimRow() {
        boolean showsPrices = Prefs.fareProfile(this) != Fares.HIDDEN;
        IntList aims = new IntList(Planner.AIMS);
        for (int aim : RouteAims.ORDER) {
            if (aim != Planner.CHEAP || showsPrices) {
                aims.add(aim);
            }
        }
        addChoice(
                "Usual route",
                RouteAims.NAME[Prefs.aim(this)],
                aims.trim(),
                Prefs.aim(this),
                aim -> RouteAims.NAME[aim] + "\n" + RouteAims.DESCRIPTION[aim],
                aim -> Prefs.aim(this, aim));
    }

    private void checkForUpdate() {
        Renew.checkForUpdate(this, true, message -> {
            if (Renew.availableRelease(this) == null) {
                Ui.toast(this, message);
            } else {
                render();
                scrollToTop();
            }
        });
    }

    /** What people set once. */
    private void renderMore() {
        content.addView(ui.sectionHeader("Routes"));
        String[] paces = {"Slow", "Normal", "Fast"};
        addChoice(
                "Walking pace",
                paces[Prefs.walkingPace(this)],
                new int[] {0, 1, 2},
                Prefs.walkingPace(this),
                pace -> paces[pace],
                pace -> Prefs.walkingPace(this, pace));
        addChoice(
                "Spare time at each change",
                minutesLabel(Prefs.changeSeconds(this)),
                new int[] {0, 60, 120, 180, 300, 600},
                Prefs.changeSeconds(this),
                SettingsActivity::minutesLabel,
                seconds -> Prefs.changeSeconds(this, seconds));
        addChoice(
                "Prices",
                Fares.PROFILE_NAME[Prefs.fareProfile(this)],
                new int[] {Fares.FULL, Fares.HALF, Fares.STUDENT, Fares.PASS, Fares.HIDDEN},
                Prefs.fareProfile(this),
                profile -> Fares.PROFILE_NAME[profile] + "\n" + Fares.PROFILE_DESCRIPTION[profile],
                profile -> Prefs.fareProfile(this, profile));
        addSwitch(
                "Trempim",
                "Shows where a ride would beat the bus",
                Prefs.trempEnabled(this),
                (button, on) -> Prefs.trempEnabled(this, on));
        addSwitch(
                "Real walking paths",
                walkingPathsText(),
                Prefs.useFootpaths(this),
                (button, on) -> Prefs.useFootpaths(this, on));

        content.addView(ui.sectionHeader("Alerts"));
        addChoice(
                "Spare time at the first stop",
                minutesLabel(Prefs.alertMinutes(this)),
                new int[] {0, 120, 300, 600},
                Prefs.alertMinutes(this),
                SettingsActivity::minutesLabel,
                seconds -> Prefs.alertMinutes(this, seconds));
        addLastWayHome();
        addSwitch(
                "Learn usual delays",
                "Checks how late buses run, once an hour",
                Prefs.learnDelays(this),
                (button, on) -> {
                    AppData.learnDelays(this, on);
                    UpdateJob.scheduleLearning(this);
                });

        content.addView(ui.sectionHeader("Stop names"));
        content.addView(
                ui.segmented(new String[] {"English", "עברית"}, Prefs.hebrew(this) ? 1 : 0, choice -> {
                    Prefs.hebrew(this, choice == 1);
                    render();
                }),
                ui.fillWidth(16, 0, 16, 0));

        content.addView(ui.sectionHeader("On this phone"));
        addRow("Timetable", timetableLabel(), view -> open(this, TIMETABLE));
        addRow("Clear recent places", null, view -> {
            Prefs.clearRecent(this);
            Ui.toast(this, "Cleared");
        });
    }

    private void addLastWayHome() {
        addSwitch(
                "Last way home",
                "Warns you before the last bus",
                Prefs.lastWayHomeOn(this),
                (button, on) -> enableLastWayHome(on));
        Prefs.Place home = Prefs.home(this);
        if (home == null) {
            return;
        }
        Prefs.Place from = Prefs.homeFrom(this);
        addRow("Home", home.name + (home.detail.length() > 0 ? ", " + home.detail : ""), view -> choosePlace(1));
        addRow("From", from.isCurrentLocation ? "Where you last were" : from.name, view -> choosePlace(2));
        addChoice(
                "How long before",
                Names.formatMinutes(Prefs.lastWayHomeLead(this) * 60),
                new int[] {30, 60, 90, 120, 180},
                Prefs.lastWayHomeLead(this),
                minutes -> Names.formatMinutes(minutes * 60),
                minutes -> {
                    Prefs.lastWayHomeLead(this, minutes);
                    Alarms.scheduleLastWayHome(this);
                });
    }

    private static String timetableLabel() {
        if (TimetableUpdater.running) {
            return TimetableUpdater.stage + (TimetableUpdater.percent > 0 ? ", " + TimetableUpdater.percent + "%" : "");
        }
        Timetable timetable = AppData.timetable;
        return timetable == null ? "Not downloaded yet" : "Times until " + Names.formatDate(timetable.lastDay(), -9);
    }

    private void renderTimetable() {
        String summary = timetableLabel();
        Timetable timetable = AppData.timetable;
        if (!TimetableUpdater.running && timetable != null && timetable.feedModifiedAt > 0) {
            summary += ". Published "
                    + new SimpleDateFormat("d MMM, H:mm", Locale.ENGLISH).format(new Date(timetable.feedModifiedAt));
        }
        if (!TimetableUpdater.running && TimetableUpdater.problem != null) {
            summary += "\nLast try: " + TimetableUpdater.problem;
        }
        content.addView(ui.pad(ui.body(summary), 16, 16, 16, 12));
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
        addSwitch("Update by itself", "Every other day, on Wi-Fi", Prefs.autoUpdate(this), (button, on) -> {
            Prefs.autoUpdate(this, on);
            UpdateJob.schedule(this);
        });
    }

    private void renderAbout() {
        addParagraph(
                "Live times",
                "● live: the bus or train is reporting now.\n"
                        + "○ timetable: it isn't, so it may be late or not come.\n"
                        + "Jerusalem's light rail, the Carmelit and Haifa's cable car never report.");
        addParagraph("Prices", "For paying ride by ride. \"About\" means the price could be one step higher or lower.");
        addParagraph(
                "Estimates",
                "The chance of missing a bus comes from live times and usual delays. Walks go by the"
                        + " streets where those are known. A walk marked ~ is the straight line plus 30%.");
        addParagraph(
                "Privacy",
                "No ads and no account, and nothing about you is collected. Routes are worked out on"
                        + " your phone. Derech asks curlbus.app about the stops you look at, a walking"
                        + " server for the way on foot, OpenStreetMap for the map, and"
                        + " GitHub for new versions. The walking server, run by the FOSSGIS association in"
                        + " Germany, gets your start and destination, and where you are during a ride if you"
                        + " leave the planned walk. It keeps a log. Turn off Real walking paths to send it"
                        + " nothing.");
        addParagraph(
                "Sources",
                "Timetable, prices and live times: Israel's Ministry of Transport, through Open Bus"
                        + " and curlbus.app.\n"
                        + "Map: © OpenStreetMap contributors. Walking paths: FOSSGIS.");
        addRow("Fix the map", "Tell OpenStreetMap about a wrong or missing path", view -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/fixthemap")));
            } catch (RuntimeException e) {
                Ui.toast(this, "No browser found");
            }
        });
    }

    private void addParagraph(String title, String text) {
        content.addView(ui.sectionHeader(title));
        content.addView(ui.pad(ui.body(text), 16, 0, 16, 4));
    }

    private void scrollToTop() {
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

    private interface Label {
        String of(int value);
    }

    /** Adds a row that opens a list to pick one value from. */
    private void addChoice(
            String title, String current, int[] values, int chosen, Label label, Ui.PickListener onChosen) {
        addRow(title, current, view -> {
            String[] names = new String[values.length];
            int index = 0;
            for (int i = 0; i < values.length; i++) {
                names[i] = label.of(values[i]);
                if (values[i] == chosen) {
                    index = i;
                }
            }
            BottomSheet.choose(this, title, names, index, choice -> {
                onChosen.onPick(values[choice]);
                render();
            });
        });
    }

    private String walkingPathsText() {
        String sends = "Your start and destination go to a walking server";
        if (!Prefs.useFootpaths(this)) {
            return sends;
        }
        long answeredAt = WalkServer.answeredAt();
        return sends
                + (WalkServer.isResting()
                        ? ". It isn't answering now"
                        : answeredAt > 0 ? ". It last answered at " + IsraelTime.formatTime(answeredAt) : "");
    }

    private static String minutesLabel(int seconds) {
        return seconds == 0 ? "None" : seconds / 60 + " min";
    }

    private String walkLabel(int straight) {
        return Names.formatDistance((int) (straight * Planner.DETOUR))
                + ", "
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
        if (subtitle != null) {
            texts.addView(ui.small(subtitle));
        }
        row.addView(texts, Ui.fillWeight());
        CompoundButton toggle = new Ui.FlipDrawable(ui, on, title);
        toggle.setOnCheckedChangeListener(onToggle);
        row.addView(toggle, ui.wrapContent(12, 0, 0, 0));
        ui.tappable(row, 0, view -> toggle.toggle());
        content.addView(row);
    }
}

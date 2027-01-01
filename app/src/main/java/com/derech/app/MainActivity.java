package com.derech.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;

/** The home screen: route search, lines and stops, and the map. */
public class MainActivity extends Activity {
    static final String GUESSED_WALKS = "~ is a straight-line guess. The real walk can be longer, so leave early.";

    /** Set by other screens to plan a route from or to a place. */
    static Prefs.Place pendingPlace;
    // Text shared from another app, until the timetable is ready.
    static String pendingShare;
    static boolean pendingShareIsSelection;

    static boolean pendingIsOrigin;

    // Static so that the search survives rotation and returning to the app.
    private static Prefs.Place from = Prefs.Place.currentLocation();
    private static Prefs.Place to;
    private static int timeMode; // 0 now, 1 depart at, 2 arrive by, 3 best time in a range
    private static final int BEST_TIME = 3;
    private static long chosenTime;
    private static TimeRange range;
    // The best time over several days, and which of its choices is shown in full.
    private static BestAcrossDays acrossDays;
    private static int shownChoice;
    private static long usualSeconds;
    // The time to go back to from the best time.
    private static int timeModeBefore;
    private static long chosenTimeBefore;
    private static int currentTab;
    private static List<Trip> trips;
    private static double[] ends;
    private static long tripsFoundAt;
    private static String message;
    private static final String[] browseQuery = {"", ""};
    private static int browseTab = -1; // 0 lines, 1 stops
    private static long leftScreenAt;

    // Aim of the current results, or -1 for the user's default.
    private static int currentAim = -1;
    private static String searchedWith;
    private HorizontalScrollView aimChips;
    // Where the user scrolled the kinds to, or -1 to start with the chosen one in view.
    private int savedChipScroll = -1;
    private final Stillness stillness = new Stillness();
    private boolean redrawWaiting;
    // Best trip for each aim, once compared.
    private static final Trip[] tripByAim = new Trip[Planner.AIMS];
    // When each was last searched for, or 0.
    private static final long[] aimFoundAt = new long[Planner.AIMS];
    private static List<Trip> fastestTrips;
    private static BestTime bestTime;
    // Whether the kinds of route are still being worked out, and when that last ended.
    private static boolean comparing;
    private static long comparedAt;

    private static List<Tremp.Offer> trempOffers;
    private static Trip trempOffersTrip;
    private static long trempOffersAt;

    private static LastTrip lastWayHome;
    private static long lastWayHomeAt;
    private static String lastWayHomeKey = "";
    private static double[] lastMapBox;

    private Ui ui;
    private Timetable timetable;
    private LinearLayout root;
    private LinearLayout body;
    private LinearLayout tabs;
    private boolean started;
    private boolean loadFinished;
    private boolean hasTimetable;
    private final LocationTracker location = new LocationTracker();

    private double[] mapCentre;

    private volatile boolean planning;
    private boolean waitingForLocation;
    private int searchGeneration;
    private Planner planner;
    private int savedScroll;
    private ScrollView routeScroll;

    private PlaceFinder placeFinder;
    private LinearLayout starredStrip;

    private List<LineAtStop> starredBuses = new ArrayList<>();
    private boolean loadingStarred;
    private long starredLoadedAt;
    private Timetable starredTimetable;

    BottomSheet.TimeSheet timeSheet;
    BottomSheet.RangeSheet rangeSheet;
    private boolean loadingLastWayHome;

    private boolean locationAsked;

    private int footpathRounds;
    // Whether real walks may still arrive for this search. Until then a guess isn't worth a warning.
    private boolean checkingWalks;

    private EditText browseInput;
    private LinearLayout browseList;
    private volatile int browseGeneration;
    private BrowseResults browseResults;

    private TileMap map;
    private boolean mapCentredOnUser;
    private boolean mapLoading;
    private TextView mapStatus;
    private LinearLayout mapSheet;

    private final Runnable refreshMapSoon = () -> loadMapBuses(false);

    static void repeatSearch(Prefs.Place origin, Prefs.Place destination) {
        from = origin;
        to = destination;
        timeMode = 0;
        trips = null;
        currentTab = 0;
        message = null;
        trempOffers = null;
        currentAim = -1;
    }

    private int usualAim() {
        boolean canChoose = currentAim >= 0 && (currentAim != Planner.CHEAP || showsPrices());
        return canChoose ? currentAim : Prefs.aim(this);
    }

    private boolean showsPrices() {
        return Prefs.fareProfile(this) != Fares.HIDDEN;
    }

    /** Everything set by the user that changes which routes are found. */
    private String searchSettings() {
        Planner.Options options = Prefs.options(this);
        return options.maxWalk
                + " "
                + options.speed
                + " "
                + options.changeSeconds
                + " "
                + options.trains
                + " "
                + options.fareProfile
                + " "
                + options.aim;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (CrashLog.isAny(this)) {
            startActivity(new Intent(this, CrashActivity.class));
            if (CrashLog.wasEarly(this)) {
                finish();
                return;
            }
        }
        // Load the timetable in the background while the screen is drawn.
        Context app = getApplicationContext();
        if (AppData.timetable != null) {
            loadFinished = true;
            timetable = AppData.timetable;
        } else {
            hasTimetable = AppData.timetableFile(this).exists();
            AppData.BACKGROUND.execute(() -> {
                AppData.load(app);
                AppData.onMainThread(() -> {
                    loadFinished = true;
                    timetable = AppData.timetable;
                    if (!isDestroyed()) {
                        render();
                        loadLastWayHome();
                    }
                });
            });
        }
        ui = new Ui(this);
        root = ui.column();
        root.setBackgroundColor(ui.BG);
        body = ui.column();
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(ui.divider());
        tabs = ui.row();
        root.addView(tabs);
        ui.setContent(this, root);
        stillness.watch(root);
        if (browseTab < 0) {
            browseTab = Prefs.browseTab(this);
        }
        dropStaleResults();
        handleIntent(getIntent());
        render();
        if (state == null
                && to == null
                && currentTab == 0
                && placeFinder != null
                && pendingShare == null
                && GuideService.trip == null
                && !getIntent().hasExtra("map")) {
            getWindow()
                    .setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            placeFinder.input.requestFocus();
        }
        UpdateJob.schedule(this);
        UpdateJob.scheduleLearning(this);
        loadLastWayHome();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        if (loadFinished) {
            render();
        }
    }

    /** After an hour away, clears the last search unless its time is still ahead. */
    private void dropStaleResults() {
        long now = AppData.now();
        if (leftScreenAt > 0 && now - leftScreenAt > 3600 && to != null && (timeMode == 0 || chosenTime < now)) {
            repeatSearch(Prefs.Place.currentLocation(), null);
        }
        leftScreenAt = 0;
    }

    private void handleIntent(Intent intent) {
        if (intent.getIntExtra("map", 0) == 1) {
            currentTab = 2;
            mapCentre = new double[] {intent.getDoubleExtra("lat", 31.78), intent.getDoubleExtra("lon", 35.21)};
            intent.removeExtra("map");
            if (map != null) {
                map.moveTo(mapCentre[0], mapCentre[1], 17);
            }
        }
        if (pendingPlace != null) {
            if (pendingIsOrigin) {
                from = pendingPlace;
            } else {
                to = pendingPlace;
            }
            pendingPlace = null;
            trips = null;
            currentTab = 0;
        }
        if (pendingShare != null) {
            repeatSearch(Prefs.Place.currentLocation(), null);
        }
    }

    /** Opens what was shared, once there is a timetable to plan with. */
    private void openPendingShare() {
        if (pendingShare == null || timetable == null || !started) {
            return;
        }
        String message = pendingShare;
        pendingShare = null;
        openMessage(message, pendingShareIsSelection);
    }

    private void openMessage(String message, boolean isSelection) {
        SharedPlace.open(this, AppData.lines, message, isSelection, new SharedPlace.Listener() {
            @Override
            public void onPlace(Prefs.Place place) {
                Prefs.addRecent(MainActivity.this, place);
                currentTab = 0;
                planTo(place);
            }

            @Override
            public void onAddress(String address) {
                to = null;
                currentTab = 0;
                render();
                placeFinder.search(address);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        Renew.onChange = () -> {
            if (started && currentTab == 0 && to == null) {
                renderStarredStrip();
            }
        };
        GuideService.onAppVisible(this);
        Renew.onReturn(this);
        Renew.checkForUpdate(this, false, null);
        started = true;
        dropStaleResults();
        if (to != null && trips != null && searchedWith != null && !searchedWith.equals(searchSettings())) {
            trips = null;
            message = null;
        }
        startLocation();
        if (loadFinished) {
            timetable = AppData.timetable;
            render();
            loadLastWayHome();
        }
        Ui.showPendingToast(this);
        AppData.MAIN_THREAD.removeCallbacks(refreshLoop);
        AppData.MAIN_THREAD.postDelayed(refreshLoop, 1000);
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        leftScreenAt = AppData.now();
        location.stop();
        AppData.MAIN_THREAD.removeCallbacks(refreshLoop);
    }

    private void startLocation() {
        this.location.start(this, 5000, location -> {
            if (map != null) {
                map.userLat = location.getLatitude();
                map.userLon = location.getLongitude();
                map.userAccuracy = location.getAccuracy();
                map.invalidate();
            }
            if (waitingForLocation) {
                waitingForLocation = false;
                plan();
            }
        });
    }

    private final Runnable refreshLoop = new Runnable() {
        @Override
        public void run() {
            if (!started) {
                return;
            }
            if (timetable == null && hasTimetable && !loadFinished) {
                AppData.MAIN_THREAD.postDelayed(this, 1000);
                return;
            }
            if (timetable == null || TimetableUpdater.running) {
                if (timetable != AppData.timetable) {
                    timetable = AppData.timetable;
                }
                render();
                AppData.MAIN_THREAD.postDelayed(this, 1000);
                return;
            }
            if (timetable != AppData.timetable) {
                timetable = AppData.timetable;
                trips = null;
                render();
            }
            if (isTimePast()) {
                renderRoute();
                startSearch();
            } else if (currentTab == 0 && to == null) {
                stillness.run(MainActivity.this::renderStarredStrip);
            }
            if (currentTab == 0 && timeMode == BEST_TIME) {
                checkBestTime();
            }
            // Starting again earlier would keep a slow phone from ever finding the last kinds of route.
            if (currentTab == 0
                    && timeMode == 0
                    && trips != null
                    && !planning
                    && !comparing
                    && AppData.now() - Math.max(tripsFoundAt, comparedAt) > 45) {
                plan();
            }
            if (currentTab == 2) {
                loadMapBuses(true);
            }
            if (currentTab == 1 && browseInput != null) {
                loadBrowse();
            }
            AppData.MAIN_THREAD.postDelayed(this, 15000);
        }
    };

    private void render() {
        tabs.removeAllViews();
        if (timetable == null && (loadFinished || !hasTimetable)) {
            body.removeAllViews();
            map = null;
            browseInput = null;
            if (loadFinished) {
                renderFirstRun();
            }
            return;
        }
        String[] names = {"Route", "Lines & stops", "Map"};
        for (int i = 0; i < 3; i++) {
            int index = i;
            TextView label = ui.text(
                    names[i], 15, i == currentTab ? ui.ACCENT : ui.MUTED, i == currentTab ? Ui.BOLD : Ui.MEDIUM);
            label.setGravity(Gravity.CENTER);
            label.setMinHeight(ui.dp(54));
            label.setSelected(i == currentTab);
            ui.tappable(label, 0, view -> {
                if (currentTab != index) {
                    currentTab = index;
                    render();
                }
            });
            tabs.addView(label, Ui.fillWeight());
        }
        if (timetable == null && currentTab != 0) {
            body.removeAllViews();
            return;
        }
        if (currentTab != 2) {
            map = null;
        }
        if (currentTab != 1) {
            browseInput = null;
        }
        if (currentTab != 0) {
            placeFinder = null;
        }
        if (currentTab == 0) {
            renderRoute();
            openPendingShare();
        } else if (currentTab == 1) {
            if (browseInput == null) {
                renderBrowse();
            } else {
                loadBrowse();
            }
        } else if (map == null) {
            renderMap();
        }
    }

    private LinearLayout titleBar(String title) {
        LinearLayout row = ui.row();
        ui.pad(row, 16, 4, 4, 4);
        row.addView(ui.text(title, 22, ui.INK, Ui.BOLD), Ui.fillWeight());
        row.addView(ui.iconButton("⋮", "Settings", view -> startActivity(new Intent(this, SettingsActivity.class))));
        return row;
    }

    /** Shown until a timetable has been downloaded. */
    private void renderFirstRun() {
        LinearLayout column = ui.column();
        column.setGravity(Gravity.CENTER_VERTICAL);
        ui.pad(column, 24, 24, 24, 24);
        column.addView(ui.text("Derech", 34, ui.INK, Ui.BOLD));
        if (!TimetableUpdater.running) {
            column.addView(
                    ui.text(
                            "The fastest way there by bus, train and light rail, with live times.",
                            18,
                            ui.INK,
                            Ui.REGULAR),
                    ui.fillWidth(0, 8, 0, 0));
        }
        column.addView(
                ui.text(
                        TimetableUpdater.running
                                ? TimetableUpdater.stage
                                : "First it downloads Israel's timetable. That takes a few minutes.",
                        18,
                        ui.INK,
                        Ui.REGULAR),
                ui.fillWidth(0, 12, 0, 16));
        if (TimetableUpdater.running) {
            column.addView(new Ui.ProgressBarDrawable(ui, TimetableUpdater.percent), ui.fillWidth(0, 0, 0, 12));
            column.addView(ui.small("You can leave the app while it downloads."));
            column.addView(ui.secondaryButton("Stop", view -> UpdateService.stopped = true), ui.fillWidth(0, 16, 0, 0));
        } else {
            ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
            boolean paid = connectivity != null && connectivity.isActiveNetworkMetered();
            if (TimetableUpdater.problem != null) {
                column.addView(
                        ui.text(TimetableUpdater.problem + ".", 16, ui.BAD, Ui.MEDIUM), ui.fillWidth(0, 0, 0, 12));
            }
            column.addView(ui.primaryButton("Get the timetable (about 150 MB)", view -> {
                startForegroundService(new Intent(this, UpdateService.class));
                AppData.MAIN_THREAD.removeCallbacks(refreshLoop);
                AppData.MAIN_THREAD.postDelayed(refreshLoop, 400);
            }));
            column.addView(
                    ui.small((paid ? "You're on mobile data. Wi-Fi is better for this. " : "")
                            + "After that, routes work without a connection."),
                    ui.fillWidth(0, 12, 0, 0));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(column);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    /** Shows what a search in the background has found. */
    private void redrawResults() {
        if (redrawWaiting) {
            return;
        }
        redrawWaiting = true;
        stillness.run(() -> {
            redrawWaiting = false;
            if (started && currentTab == 0) {
                renderRoute();
            }
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        stillness.onTouch(event);
        return super.dispatchTouchEvent(event);
    }

    private void renderRoute() {
        if (to == null && placeFinder != null && placeFinder.input.getParent() != null) {
            renderStarredStrip();
            if (placeFinder.text().length() == 0) {
                placeFinder.render();
            } else {
                placeFinder.textChanged();
            }
            return;
        }
        // A view that was replaced before it got a size has no position of its own yet.
        if (routeScroll != null && routeScroll.isLaidOut()) {
            savedScroll = routeScroll.getScrollY();
        }
        if (aimChips != null && aimChips.isLaidOut()) {
            savedChipScroll = aimChips.getScrollX();
        }
        body.removeAllViews();
        LinearLayout column = ui.column();
        if (to != null) {
            placeFinder = null;
            isTimePast();
            body.addView(placesCard());
            addResumeRide(column);
            addTimeRow(column);
            addAimChips(column);
            if (message != null) {
                column.addView(ui.pad(ui.text(message, 18, ui.INK, Ui.REGULAR), 16, 28, 16, 14));
                if (timetable != null && IsraelTime.dayOf(searchTime()) > timetable.lastDay()) {
                    addTimetableButton(column);
                }
            }
            if (trips != null && timetable != null) {
                renderResults(column);
            }
            addScroll(column);
            return;
        }
        renderStart();
    }

    private void renderStart() {
        LinearLayout actions = ui.row();
        ui.pad(actions, 16, 10, 4, 0);
        placeFinder = new PlaceFinder(this, ui, rowHost(), "Where to?", false, new PlaceFinder.Listener() {
            @Override
            public void onPlacePicked(Prefs.Place place) {
                planTo(place);
            }

            @Override
            public void onChooseOnMap() {}
        });
        placeFinder.matchesBuses = true;
        placeFinder.messageListener = message -> openMessage(message, false);
        placeFinder.input.setTextSize(24);
        placeFinder.input.setTypeface(Ui.MEDIUM);
        placeFinder.input.setMinHeight(ui.dp(60));
        placeFinder.input.setBackgroundColor(ui.SURFACE);
        actions.addView(placeFinder.input, Ui.fillWeight());
        actions.addView(
                ui.iconButton("⋮", "Settings", view -> startActivity(new Intent(this, SettingsActivity.class))));
        body.addView(actions);
        TextView label = ui.oneLine(ui.text(
                "from " + (from == null || from.isCurrentLocation ? "where you are" : from.fullName()) + "  ▾",
                15,
                ui.MUTED,
                Ui.REGULAR));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setMinHeight(ui.dp(40));
        ui.pad(label, 30, 0, 16, 0);
        ui.tappable(label, 0, view -> choosePlace(1, "Where from?"));
        body.addView(label, Ui.fillWidth());
        LinearLayout top = ui.column();
        starredStrip = ui.column();
        top.addView(starredStrip);
        LinearLayout on = ui.column();
        ui.pad(on, 14, 11, 10, 11);
        on.addView(ui.text("I'm on a bus", 19, ui.ACCENT, Ui.MEDIUM));
        on.addView(ui.text("Pick your bus, then where to", 15, ui.MUTED, Ui.REGULAR));
        ui.tappable(on, ui.SURFACE, view -> openAboard());
        LinearLayout nextBus = ui.column();
        ui.pad(nextBus, 14, 11, 10, 11);
        nextBus.addView(ui.text("Next bus", 19, ui.ACCENT, Ui.MEDIUM));
        nextBus.addView(ui.text("When it's at your stop", 15, ui.MUTED, Ui.REGULAR));
        ui.tappable(nextBus, ui.SURFACE, view -> open(NextActivity.class));
        LinearLayout two = ui.row();
        two.addView(nextBus, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -1, 1);
        half.leftMargin = ui.dp(2);
        two.addView(on, half);
        top.addView(two, ui.fillWidth(16, 2, 16, 2));
        top.addView(
                ui.secondaryButton(
                        "Choose on the map",
                        view -> startActivityForResult(
                                new Intent(this, PlaceActivity.class)
                                        .putExtra("hint", "Where to?")
                                        .putExtra("map", true),
                                2)),
                ui.fillWidth(16, 0, 16, 6));
        placeFinder.header = top;
        renderStarredStrip();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(placeFinder.list);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        placeFinder.render();
        routeScroll = null;
    }

    private void renderStarredStrip() {
        if (starredStrip == null) {
            return;
        }
        starredStrip.removeAllViews();
        addResumeRide(starredStrip);
        View view = Renew.statusRow(this, ui);
        if (view != null) {
            starredStrip.addView(view, ui.fillWidth(16, 6, 16, 6));
        }
        loadStarred();
        addLastWayHome(starredStrip);
    }

    private void loadStarred() {
        List<String> ids = Prefs.stars(this, "pair");
        if (ids.isEmpty() || this.timetable == null) {
            starredBuses.clear();
            return;
        }
        if (starredTimetable == this.timetable && !starredBuses.isEmpty()) {
            BaseActivity host = rowHost();
            LinearLayout column = ui.column();
            for (LineAtStop board : starredBuses) {
                if (ids.contains(board.id(AppData.lines))) {
                    column.addView(NextActivity.boardRow(host, board));
                    column.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
                }
            }
            starredStrip.addView(column, ui.fillWidth(0, 0, 0, 4));
        }
        if (loadingStarred
                || starredTimetable == this.timetable
                        && starredBuses.size() >= Math.min(5, ids.size())
                        && AppData.now() - starredLoadedAt < 12) {
            return;
        }
        loadingStarred = true;
        Lines lines = AppData.lines;
        Timetable timetable = this.timetable;
        AppData.BACKGROUND.execute(() -> {
            List<LineAtStop> boards = new ArrayList<>();
            List<Integer> codes = new ArrayList<>();
            for (String key : ids) {
                LineAtStop board = boards.size() < 5 ? LineAtStop.byId(lines, key) : null;
                if (board != null) {
                    boards.add(board);
                    if (!codes.contains(lines.timetable.stopCode[board.stop])) {
                        codes.add(lines.timetable.stopCode[board.stop]);
                    }
                }
            }
            for (int round = 0; round < 2; round++) {
                List<LiveFeed.Eta> etas = null;
                if (round == 1) {
                    if (!started) {
                        break;
                    }
                    AppData.refreshLiveFeed();
                    etas = codes.isEmpty() ? null : AppData.arrivalsAt(codes);
                }
                List<LineAtStop> done = new ArrayList<>();
                for (LineAtStop board : boards) {
                    done.add(new LineAtStop(board.line, board.patterns, board.stop)
                            .load(lines, AppData.freshLiveFeed(), etas, AppData.now(), 2));
                }
                boolean last = round == 1;
                AppData.onMainThread(() -> {
                    starredBuses = done;
                    starredTimetable = timetable;
                    starredLoadedAt = AppData.now();
                    if (last) {
                        loadingStarred = false;
                    }
                    if (started && currentTab == 0 && to == null) {
                        stillness.run(this::renderStarredStrip);
                    }
                });
            }
            AppData.onMainThread(() -> loadingStarred = false);
        });
    }

    private void addResumeRide(LinearLayout list) {
        Trip trip = GuideService.trip;
        String kept = trip == null ? Prefs.savedRide(this) : "";
        String title;
        String subtitle;
        TripCodec.SavedTrip saved;
        if (trip != null) {
            RideGuide guide = GuideService.guide;
            saved = null;
            title = guide == null ? "Your ride" : guide.headline;
            subtitle = guide == null ? "To " + GuideService.destination : guide.detail;
        } else {
            saved = timetable == null || kept.length() == 0 ? null : TripCodec.decode(timetable, kept);
            if (saved == null || !GuideService.hasSavedRide(this)) {
                if (kept.length() > 0 && timetable != null) {
                    Prefs.savedRide(this, "");
                }
                return;
            }
            if (GuideService.resuming) {
                AppData.MAIN_THREAD.postDelayed(
                        () -> {
                            if (started && currentTab == 0 && to == null) {
                                renderStarredStrip();
                            }
                        },
                        800);
            }
            title = GuideService.resuming ? "Picking up your ride" : "Carry on your ride";
            subtitle = "To " + saved.name;
        }
        LinearLayout texts = ui.column();
        ui.pad(texts, 14, 12, 14, 12);
        texts.addView(ui.text(title, 20, ui.ON_ACCENT, Ui.BOLD));
        texts.addView(ui.oneLine(ui.text(subtitle + "  ›", 15, ui.ON_ACCENT, Ui.REGULAR)));
        ui.tappable(texts, ui.ACCENT, view -> open(GoActivity.class));
        list.addView(texts, ui.fillWidth(16, 6, 16, 6));
    }

    private void planTo(Prefs.Place place) {
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) {
            keyboard.hideSoftInputFromWindow(body.getWindowToken(), 0);
        }
        to = place;
        trips = null;
        message = null;
        savedScroll = 0;
        currentAim = -1;
        showChosenChip();
        renderRoute();
    }

    private void openAboard() {
        AboardActivity.presetDestination = to == null || to.isCurrentLocation ? null : to;
        open(AboardActivity.class);
    }

    private void addScroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        ui.pad(content, 0, 0, 0, 24);
        scroll.addView(content);
        routeScroll = scroll;
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (trips == null) {
            savedScroll = 0;
        }
        int savedPosition = savedScroll;
        if (savedPosition > 0) {
            Stillness.scrollWhenLaidOut(scroll, () -> scroll.scrollTo(0, savedPosition));
        }
        if (to != null && trips == null && !planning && !waitingForLocation && message == null && timetable != null) {
            startSearch();
        }
    }

    private View placesCard() {
        LinearLayout box = ui.row();
        ui.pad(box, 4, 6, 4, 2);
        box.addView(ui.iconButton("‹", "Back", view -> leaveResults()));
        LinearLayout places = ui.column();
        TextView destination = ui.oneLine(ui.text(to.name, 21, ui.INK, Ui.BOLD));
        destination.setMaxLines(2);
        destination.setTextDirection(View.TEXT_DIRECTION_LTR);
        ui.pad(destination, 0, 4, 4, 2);
        destination.setContentDescription("To " + to.name + ", change");
        ui.tappable(destination, 0, view -> choosePlace(2, "Where to?"));
        places.addView(destination, Ui.fillWidth());
        TextView origin = ui.oneLine(ui.text(
                (to.stopCode() > 0 ? "stop " + to.stopCode() + ", " : "")
                        + "from "
                        + (from == null || from.isCurrentLocation ? "where you are" : from.fullName()),
                15,
                ui.MUTED,
                Ui.REGULAR));
        ui.pad(origin, 0, 2, 4, 6);
        origin.setMinHeight(ui.dp(32));
        ui.tappable(origin, 0, view -> choosePlace(1, "Where from?"));
        places.addView(origin, Ui.fillWidth());
        box.addView(places, Ui.fillWeight());
        box.addView(ui.iconButton("⇅", "Swap from and to", view -> {
            Prefs.Place place = from;
            from = to;
            to = place;
            trips = null;
            message = null;
            savedScroll = 0;
            renderRoute();
        }));
        box.addView(ui.iconButton("⋮", "Settings", view -> startActivity(new Intent(this, SettingsActivity.class))));
        return box;
    }

    private void choosePlace(int code, String hint) {
        startActivityForResult(new Intent(this, PlaceActivity.class).putExtra("hint", hint), code);
    }

    private void leaveResults() {
        to = null;
        currentAim = -1;
        trips = null;
        message = null;
        searchGeneration++;
        planning = comparing = waitingForLocation = false;
        if (planner != null) {
            planner.cancelled = true;
        }
        timeMode = 0;
        savedScroll = 0;
        placeFinder = null;
        renderRoute();
    }

    private void addTimeRow(LinearLayout list) {
        list.addView(
                ui.segmented(
                        new String[] {"Leave now", "Leave at", "Arrive by"}, timeMode, choice -> setTimeMode(choice)),
                ui.fillWidth(16, 4, 16, 0));
        if (timeMode == 1 || timeMode == 2) {
            list.addView(
                    ui.secondaryButton(
                            IsraelTime.formatDayAndTime(chosenTime, AppData.now()) + "  ▾",
                            view -> setTimeMode(timeMode)),
                    ui.fillWidth(16, 2, 16, 0));
        }
        LinearLayout row = ui.row();
        row.addView(
                ui.secondaryButton("I'm getting a ride", view -> openLift()),
                new LinearLayout.LayoutParams(0, -1, 1.3f));
        ui.pad(row.getChildAt(0), 3, 6, 3, 6);
        boolean on = Prefs.trempEnabled(this);
        TextView trempButton = ui.secondaryButton(on ? "Trempim ✓" : "Trempim", null);
        ui.tappable(trempButton, on ? ui.ACCENT : ui.SURFACE, view -> setTremp(!on));
        if (on) {
            trempButton.setTextColor(ui.ON_ACCENT);
        }
        trempButton.setContentDescription("Trempim, " + (on ? "on" : "off"));
        TextView timeButton = ui.secondaryButton("I'm on a bus", view -> openAboard());
        for (TextView button : new TextView[] {trempButton, timeButton}) {
            ui.pad(button, 3, 6, 3, 6);
            LinearLayout.LayoutParams halfWidth =
                    new LinearLayout.LayoutParams(0, -1, button == trempButton ? 1.1f : 1.05f);
            halfWidth.leftMargin = ui.dp(2);
            row.addView(button, halfWidth);
        }
        list.addView(row, ui.fillWidth(16, 2, 16, 0));
    }

    private void setTremp(boolean on) {
        Runnable set = () -> {
            Prefs.trempExplained(this, true);
            Prefs.trempEnabled(this, on);
            trempOffers = null;
            trempOffersTrip = null;
            renderRoute();
            if (on) {
                loadTrempOffers();
            }
        };
        if (on && !Prefs.trempExplained(this)) {
            TrempSheet.showIntro(this, set);
        } else {
            set.run();
        }
    }

    private void loadTrempOffers() {
        if (!Prefs.trempEnabled(this)
                || timeMode == BEST_TIME && range.isSeveralDays()
                || trips == null
                || trips.isEmpty()
                || trips.get(0).rideCount() == 0
                || this.timetable == null
                || to == null) {
            return;
        }
        Trip trip = trips.get(0);
        long now = AppData.now();
        long free = timeMode == 0 ? now : timeMode == 1 ? Math.max(now, chosenTime) : trip.departure();
        if (trempOffersTrip != null
                && trempOffers != null
                && trempOffersTrip.sameRides(trip)
                && trempOffersTrip.arrival() == trip.arrival()
                && now - trempOffersAt < 150) {
            return;
        }
        int generation = searchGeneration;
        double[] goal = ends;
        Timetable timetable = this.timetable;
        Planner.Options options = Prefs.options(this);
        AppData.BACKGROUND.execute(() -> {
            List<Tremp.Offer> found = Tremp.offersFor(
                    timetable,
                    options,
                    Math.abs(free - now) < 7200 ? AppData.freshLiveFeed() : null,
                    trip,
                    new double[] {goal[0], goal[1]},
                    new double[] {goal[2], goal[3]},
                    free);
            AppData.onMainThread(() -> {
                if (generation != searchGeneration) {
                    return;
                }
                trempOffers = found;
                trempOffersTrip = trip;
                trempOffersAt = now;
                redrawResults();
            });
        });
    }

    void setTimeMode(int newMode) {
        if (newMode == 0) {
            if (timeMode != 0) {
                timeMode = 0;
                trips = null;
                message = null;
                renderRoute();
            }
            return;
        }
        long at = timeMode == 1 || timeMode == 2
                ? chosenTime
                : (AppData.now() + (newMode == 1 ? 1800 : 7200)) / 900 * 900;
        timeSheet = BottomSheet.pickTime(this, newMode == 1 ? "Leave at" : "Arrive by", at, chosen -> {
            timeMode = newMode;
            chosenTime = chosen;
            trips = null;
            message = null;
            savedScroll = 0;
            renderRoute();
        });
    }

    /** Asks for the times to leave between, starting with the last ones or the next four hours. */
    private void chooseRange() {
        long at = Math.max(AppData.now(), searchTime());
        int second = IsraelTime.secondOfDay(at);
        TimeRange hours = Prefs.lastRange(this);
        if (timeMode == BEST_TIME && !range.isAnyTime()) {
            hours = range;
        } else if (hours == null) {
            hours = new TimeRange(0, second, second + 4 * 3600);
        }
        int[] days = timeMode == BEST_TIME ? range.days : new int[] {IsraelTime.dayOf(at)};
        TimeRange wanted = new TimeRange(days, hours.from, hours.to);
        rangeSheet = BottomSheet.pickRange(this, wanted, Prefs.lastWeekdays(this), timetable.lastDay(), chosen -> {
            if (!chosen.isAnyTime()) {
                Prefs.lastRange(this, chosen);
            }
            if (chosen.isSeveralDays()) {
                Prefs.lastWeekdays(this, chosen.days);
            }
            if (timeMode != BEST_TIME) {
                timeModeBefore = timeMode;
                chosenTimeBefore = chosenTime;
                timeMode = BEST_TIME;
                showChosenChip();
            }
            findBestTimeIn(chosen);
        });
    }

    private void findBestTimeIn(TimeRange newRange) {
        long now = AppData.now();
        range = newRange.isSeveralDays() ? newRange.inComingWeek(now, timetable.lastDay()) : newRange;
        chosenTime = Math.max(now, range.start());
        acrossDays = null;
        shownChoice = 0;
        trips = null;
        message = null;
        savedScroll = 0;
        renderRoute();
    }

    /** Goes back to one kind of route, at the time that was set before. */
    private void leaveBestTime(int aim) {
        timeMode = timeModeBefore;
        chosenTime = chosenTimeBefore;
        currentAim = aim;
        trips = null;
        message = null;
        savedScroll = 0;
        showChosenChip();
        renderRoute();
    }

    /** Scrolls the kinds to the chosen one when they are drawn again. */
    private void showChosenChip() {
        aimChips = null;
        savedChipScroll = -1;
    }

    /** What the best time goes by. */
    private void chooseKind() {
        List<Integer> aims = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int aim : RouteAims.ORDER) {
            if (aim != Planner.CHEAP || showsPrices()) {
                aims.add(aim);
                names.add(RouteAims.NAME[aim]);
            }
        }
        BottomSheet.choose(this, "Kind of route", names.toArray(new String[0]), aims.indexOf(usualAim()), choice -> {
            currentAim = aims.get(choice);
            findBestTimeIn(range);
        });
    }

    /** Searches again once the best time has passed or live times have changed. */
    private void checkBestTime() {
        long now = AppData.now();
        if (planning || trips == null || trips.isEmpty()) {
            return;
        }
        if (range.isSeveralDays()) {
            // Goes by the timetable alone, so nothing changes until the first of the days.
            if (range.start() <= now) {
                findBestTimeIn(range);
            }
            return;
        }
        if (trips.get(0).departure() < now) {
            int today = IsraelTime.dayOf(now);
            findBestTimeIn(range.isAnyTime() && range.day < today ? TimeRange.anyTime(today) : range);
            return;
        }
        if (now - tripsFoundAt < 45 || !isAnySoon(trips, now)) {
            return;
        }
        int generation = searchGeneration;
        List<Trip> shown = trips;
        tripsFoundAt = now;
        AppData.BACKGROUND.execute(() -> {
            LiveFeed live = AppData.refreshLiveFeed();
            boolean isAnyOutdated = false;
            for (Trip trip : shown) {
                isAnyOutdated |= live != null && isOutdated(trip, live);
            }
            if (isAnyOutdated) {
                AppData.onMainThread(() -> {
                    if (generation == searchGeneration) {
                        plan();
                    }
                });
            }
        });
    }

    private static boolean isAnySoon(List<Trip> trips, long now) {
        for (Trip trip : trips) {
            if (trip.departure() - now < 7200) {
                return true;
            }
        }
        return false;
    }

    private boolean isTimePast() {
        if (timeMode == 0 || timeMode == BEST_TIME || chosenTime > AppData.now() - 60) {
            return false;
        }
        timeMode = 0;
        trips = null;
        message = null;
        Ui.toast(this, IsraelTime.formatTime(chosenTime) + " has passed, so this is for leaving now");
        return true;
    }

    /** The shared rows expect a {@link BaseActivity}, so this provides the few parts they use. */
    private BaseActivity rowHost() {
        BaseActivity host = new BaseActivity() {
            @Override
            void onTimetableReady(Bundle state) {}

            @Override
            void open(Class<?> screen, Object... extras) {
                MainActivity.this.open(screen, extras);
            }
        };
        host.ui = ui;
        host.timetable = timetable;
        host.lines = AppData.lines;
        return host;
    }

    private void open(Class<?> screen, Object... extras) {
        Intent intent = new Intent(this, screen);
        for (int n = 0; n + 1 < extras.length; n += 2) {
            Object value = extras[n + 1];
            if (value instanceof Integer) {
                intent.putExtra((String) extras[n], (Integer) value);
            } else if (value instanceof Long) {
                intent.putExtra((String) extras[n], (Long) value);
            } else if (value instanceof Double) {
                intent.putExtra((String) extras[n], (Double) value);
            } else {
                intent.putExtra((String) extras[n], String.valueOf(value));
            }
        }
        startActivity(intent);
    }

    @Override
    protected void onActivityResult(int code, int res, Intent intent) {
        if (res != RESULT_OK || PlaceActivity.result == null) {
            return;
        }
        if (code == 1) {
            from = PlaceActivity.result;
        } else {
            to = PlaceActivity.result;
        }
        PlaceActivity.result = null;
        trips = null;
        message = null;
        savedScroll = 0;
        placeFinder = null;
        if (timetable != null) {
            renderRoute();
        }
    }

    /** Refreshed at most every ten minutes, or when one of the places changes. */
    private void loadLastWayHome() {
        if (timetable == null || loadingLastWayHome || !Prefs.lastWayHomeOn(this)) {
            return;
        }
        double[] lastPlace = Prefs.lastLocation(this);
        Prefs.Place homePlace = Prefs.home(this);
        Prefs.Place fromPlace = Prefs.homeFrom(this);
        String key = homePlace.lat
                + " "
                + homePlace.lon
                + " "
                + (fromPlace.isCurrentLocation
                        ? lastPlace == null ? "" : Math.round(lastPlace[0] * 200) + " " + Math.round(lastPlace[1] * 200)
                        : fromPlace.lat + " " + fromPlace.lon)
                + " "
                + timetable.builtAt;
        if (key.equals(lastWayHomeKey) && AppData.now() - lastWayHomeAt < 600) {
            return;
        }
        loadingLastWayHome = true;
        Context context = getApplicationContext();
        AppData.BACKGROUND.execute(() -> {
            LastTrip last = Wake.findLastWayHome(context);
            AppData.onMainThread(() -> {
                loadingLastWayHome = false;
                lastWayHome = last;
                lastWayHomeKey = key;
                lastWayHomeAt = AppData.now();
                if (started && currentTab == 0 && to == null && timetable != null) {
                    renderStarredStrip();
                }
            });
        });
    }

    private void addLastWayHome(LinearLayout list) {
        LastTrip last = lastWayHome;
        if (last == null || !Prefs.lastWayHomeOn(this)) {
            return;
        }
        Prefs.Place homePlace = Prefs.home(this);
        Prefs.Place fromPlace = Prefs.homeFrom(this);
        long now = AppData.now();
        LinearLayout texts = ui.column();
        texts.setBackgroundColor(ui.SURFACE);
        ui.pad(texts, 14, 12, 14, 12);
        boolean gone = last.last == null || last.last.departure() < now;
        String title = "Last way " + homePlace.name + (last.reason.length() > 0 ? last.reason : " today");
        texts.addView(ui.text(
                title + (last.last == null ? "" : ": leave at " + IsraelTime.formatTime(last.last.departure())),
                16,
                !gone && last.last.departure() - now < 7200 ? ui.WARN : ui.INK,
                Ui.MEDIUM));
        texts.addView(
                ui.small(Wake.describe(last, now)
                        + " From "
                        + (fromPlace.isCurrentLocation ? "where the app last saw you" : fromPlace.name)
                        + ". ○ Scheduled times."),
                ui.fillWidth(0, 3, 0, 0));
        Trip trip = gone ? last.next : last.last;
        if (trip != null) {
            ui.tappable(texts, ui.SURFACE, view -> {
                double[] origin = fromPlace.isCurrentLocation
                        ? Prefs.lastLocation(this)
                        : new double[] {fromPlace.lat, fromPlace.lon};
                if (origin != null) {
                    startActivity(TripActivity.intentFor(
                            this,
                            timetable,
                            trip,
                            fromPlace.isCurrentLocation ? Prefs.Place.currentLocation() : fromPlace,
                            homePlace,
                            new double[] {origin[0], origin[1], homePlace.lat, homePlace.lon}));
                }
            });
        }
        list.addView(texts, ui.fillWidth(16, 14, 16, 4));
    }

    private void startSearch() {
        message = null;
        footpathRounds = 0;
        checkingWalks = Prefs.useFootpaths(this);
        Arrays.fill(tripByAim, null);
        Arrays.fill(aimFoundAt, 0);
        fastestTrips = null;
        bestTime = null;
        if (to != null) {
            plan();
        }
    }

    private void showMessage(String text) {
        message = text;
        if (currentTab == 0 && timetable != null) {
            renderRoute();
        }
    }

    private double[] resolvePoint(Prefs.Place place) {
        if (!place.isCurrentLocation) {
            return new double[] {place.lat, place.lon};
        }
        Location location = LocationTracker.recentLocation(300);
        return location == null ? null : new double[] {location.getLatitude(), location.getLongitude()};
    }

    private void plan() {
        if (to == null || timetable == null) {
            return;
        }
        if (from == null) {
            from = Prefs.Place.currentLocation();
        }
        if (from.isCurrentLocation || to.isCurrentLocation) {
            if (!LocationTracker.isAllowed(this)) {
                if (!locationAsked) {
                    locationAsked = true;
                    message = "Waiting for permission to use your location…";
                    LocationTracker.requestPermission(this, 5);
                } else {
                    showMessage("Derech can't see your location. Allow it in Android's settings, or tap"
                            + " \"from\" and choose a place.");
                }
                return;
            }
            if (resolvePoint(from.isCurrentLocation ? from : to) == null) {
                waitingForLocation = true;
                if (trips == null) {
                    message = "Finding where you are…";
                    if (currentTab == 0) {
                        renderRoute();
                    }
                }
                return;
            }
        }
        if (from.same(to)) {
            showMessage("From and To are the same place.");
            return;
        }
        double[] origin = resolvePoint(from);
        double[] goal = resolvePoint(to);
        int generation = ++searchGeneration;
        int requestedMode = timeMode;
        long now = AppData.now();
        long at = requestedMode == 0 ? now : chosenTime;
        Timetable planTimetable = timetable;
        if (planner != null) {
            planner.cancelled = true;
        }
        planning = true;
        comparing = requestedMode != BEST_TIME;
        if (trips == null) {
            message = requestedMode == BEST_TIME ? "Comparing every departure…" : "Working out the best way…";
            if (currentTab == 0) {
                renderRoute();
            }
        }
        searchedWith = searchSettings();
        Planner.Options options = Prefs.options(this).withAim(usualAim());
        double[] newEnds = {origin[0], origin[1], goal[0], goal[1]};
        if (requestedMode == BEST_TIME) {
            TimeRange wantedRange = range;
            AppData.BACKGROUND.execute(() -> {
                // Comparing a whole day twice would take longer than waiting for the walks.
                DoorWalks.prepare(planTimetable, options.maxWalk, origin, goal);
                if (wantedRange.isSeveralDays()) {
                    planSeveralDays(generation, planTimetable, options, wantedRange, newEnds);
                } else {
                    planRange(generation, planTimetable, options, wantedRange, newEnds);
                }
            });
            return;
        }
        boolean near = Math.abs(at - now) < 2 * 3600;
        Future<Boolean> walks =
                DoorWalks.isAllowed ? DoorWalks.request(planTimetable, options.maxWalk, origin, goal) : null;
        AppData.BACKGROUND.execute(() -> {
            // Answer from the current data first, then with real walks and fresh positions, then with predictions.
            LiveFeed live = near ? AppData.freshLiveFeed() : null;
            List<Trip> found = findForScreen(
                    planTimetable,
                    options,
                    live,
                    origin,
                    goal,
                    at,
                    requestedMode,
                    trips == null ? generation : -1,
                    newEnds);
            if (generation != searchGeneration) {
                return;
            }
            List<LiveFeed.Eta> etas = null;
            if (near) {
                if (trips == null || trips.isEmpty()) {
                    showTrips(generation, found, newEnds, false);
                }
                LiveFeed newerFeed = AppData.refreshLiveFeed();
                if (generation != searchGeneration) {
                    return;
                }
                boolean hasNewWalks = walks != null && DoorWalks.await(walks);
                if (generation != searchGeneration) {
                    return;
                }
                if (newerFeed != live || hasNewWalks) {
                    live = newerFeed;
                    found = findForScreen(planTimetable, options, live, origin, goal, at, requestedMode, -1, newEnds);
                }
                if (generation != searchGeneration) {
                    return;
                }
                List<Integer> codes = new ArrayList<>();
                for (Trip trip : found) {
                    for (Trip.Leg leg : trip.rides()) {
                        if (leg.from - now < 3600
                                && !codes.contains(planTimetable.stopCode[leg.fromStop])
                                && codes.size() < 24) {
                            codes.add(planTimetable.stopCode[leg.fromStop]);
                        }
                    }
                }
                etas = codes.isEmpty() ? new ArrayList<LiveFeed.Eta>() : AppData.arrivalsAt(codes);
                if (!etas.isEmpty()) {
                    found = findForScreen(
                            planTimetable,
                            options,
                            LiveFeed.withArrivals(planTimetable, live, etas),
                            origin,
                            goal,
                            at,
                            requestedMode,
                            -1,
                            newEnds);
                }
            } else if (walks != null) {
                if (trips == null || trips.isEmpty()) {
                    showTrips(generation, found, newEnds, false);
                }
                if (DoorWalks.await(walks)) {
                    found = findForScreen(planTimetable, options, live, origin, goal, at, requestedMode, -1, newEnds);
                }
            }
            showTrips(generation, found, newEnds, true);
            if (generation == searchGeneration) {
                compareAims(
                        generation,
                        planTimetable,
                        options,
                        near
                                ? etas == null || etas.isEmpty()
                                        ? live
                                        : LiveFeed.withArrivals(planTimetable, live, etas)
                                : null,
                        origin,
                        goal,
                        at,
                        requestedMode,
                        found,
                        newEnds);
            }
        });
    }

    /** Finds the best time in the range. If any time today will do and nothing is left, tries the next days. */
    private void planRange(
            int generation, Timetable planTimetable, Planner.Options options, TimeRange wanted, double[] newEnds) {
        long now = AppData.now();
        int today = IsraelTime.dayOf(now);
        LiveFeed live = wanted.start() - now < 7200 ? AppData.refreshLiveFeed() : null;
        int lastDay =
                wanted.isAnyTime() && wanted.day == today ? Math.min(today + 6, planTimetable.lastDay()) : wanted.day;
        BestDeparture found = null;
        int walkingSeconds = Planner.INFINITY;
        // Walking is possible any day, so then there is no need to look further.
        for (int day = wanted.day;
                day <= lastDay && found == null && walkingSeconds == Planner.INFINITY && generation == searchGeneration;
                day++) {
            Planner dayPlanner =
                    Planner.withUsualDelays(planTimetable, options, live, IsraelTime.midnight(day) + 12 * 3600);
            planner = dayPlanner;
            found = BestDeparture.find(planTimetable, dayPlanner, options, newEnds, wanted.onDay(day), now);
            walkingSeconds = dayPlanner.walkingSeconds(newEnds[0], newEnds[1], newEnds[2], newEnds[3]);
        }
        BestDeparture best = found;
        boolean isWalkingAsQuick = walkingSeconds < Planner.INFINITY
                && (best == null || walkingSeconds <= best.trips.get(0).seconds());
        AppData.onMainThread(() -> {
            if (generation == searchGeneration && best != null) {
                range = best.range;
                usualSeconds = options.aim == Planner.FAST ? best.usualSeconds : 0;
            }
        });
        showTrips(generation, best == null || isWalkingAsQuick ? new ArrayList<Trip>() : best.trips, newEnds, true);
        if (isWalkingAsQuick) {
            showWalking(generation, walkingSeconds, best == null);
        }
    }

    private void showWalking(int generation, int seconds, boolean isOnlyWay) {
        String walking = "Any time. Walking takes " + Names.formatMinutes(seconds);
        AppData.onMainThread(() -> {
            if (generation == searchGeneration) {
                showMessage(walking + (isOnlyWay ? "." : ", and nothing is quicker."));
            }
        });
    }

    /** Finds one time to leave that is good on all the days of the range. */
    private void planSeveralDays(
            int generation, Timetable planTimetable, Planner.Options options, TimeRange wanted, double[] newEnds) {
        Planner daysPlanner = Planner.withUsualDelays(planTimetable, options, null, wanted.start());
        planner = daysPlanner;
        BestAcrossDays best = BestAcrossDays.find(planTimetable, daysPlanner, options, newEnds, wanted, count -> {
            AppData.onMainThread(() -> {
                if (generation == searchGeneration && trips == null) {
                    message = "Comparing every departure, day " + count + " of " + wanted.days.length + "…";
                    redrawResults();
                }
            });
        });
        int walkingSeconds = daysPlanner.walkingSeconds(newEnds[0], newEnds[1], newEnds[2], newEnds[3]);
        boolean isWalkingAsQuick = walkingSeconds < Planner.INFINITY
                && (best == null || walkingSeconds <= best.choices.get(0).averageSeconds);
        List<Trip> found = new ArrayList<>();
        if (best != null && !isWalkingAsQuick) {
            for (BestAcrossDays.Day day : best.choices.get(0).days) {
                if (day.trip != null) {
                    found.add(day.trip);
                }
            }
        }
        AppData.onMainThread(() -> {
            if (generation == searchGeneration) {
                // Another choice may have been opened from the results so far.
                shownChoice = best == null || acrossDays == null
                        ? 0
                        : best.indexOf(acrossDays.choices.get(shownChoice).second);
                acrossDays = best;
                usualSeconds = best != null && options.aim == Planner.FAST ? best.usualSeconds : 0;
            }
        });
        showTrips(generation, found, newEnds, true);
        if (isWalkingAsQuick) {
            showWalking(generation, walkingSeconds, best == null);
        }
    }

    /** Finds the best trip for every aim, and shows each as it is found. */
    private void compareAims(
            int generation,
            Timetable planTimetable,
            Planner.Options options,
            Planner.LiveTrips live,
            double[] origin,
            double[] goal,
            long at,
            int requestedMode,
            List<Trip> found,
            double[] newEnds) {
        dropOutdated(generation, live, options.aim);
        List<Trip> fastest = options.aim == Planner.FAST
                ? found
                : findTrips(
                        planTimetable,
                        options.withAim(Planner.FAST),
                        live,
                        origin,
                        goal,
                        at,
                        requestedMode,
                        -1,
                        newEnds,
                        6);
        // For the fastest kind this is quick. The others can take longer, so their arrival times come first.
        int findBestTimeAt = options.aim == Planner.FAST ? Planner.FAST : Planner.CHEAP;
        for (int k = 0; k < Planner.AIMS && generation == searchGeneration; k++) {
            if (k == findBestTimeAt && requestedMode != 2 && !found.isEmpty()) {
                findBestTime(generation, planTimetable, options, live, at, found.get(0), fastest, newEnds);
            }
            if (k == Planner.CHEAP && k != options.aim && options.fareProfile == Fares.HIDDEN) {
                continue;
            }
            List<Trip> forAim = k == Planner.FAST
                    ? fastest
                    : k == options.aim
                            ? found
                            : findTrips(
                                    planTimetable,
                                    options.withAim(k),
                                    live,
                                    origin,
                                    goal,
                                    at,
                                    requestedMode,
                                    -1,
                                    newEnds,
                                    1);
            Trip best = forAim.isEmpty() ? null : forAim.get(0);
            if (best == null) {
                showAim(generation, k, null, fastest);
                continue;
            }
            Planner aimOptions = Planner.withUsualDelays(planTimetable, options.withAim(Planner.FAST), live, at);
            planner = aimOptions;
            aimOptions.assessRisks(best, goal[0], goal[1], requestedMode == 2 ? 0 : at, requestedMode == 2 ? at : 0);
            showAim(generation, k, best, fastest);
        }
        AppData.onMainThread(() -> {
            if (generation == searchGeneration) {
                comparing = false;
                comparedAt = AppData.now();
            }
        });
    }

    private void findBestTime(
            int generation,
            Timetable planTimetable,
            Planner.Options options,
            Planner.LiveTrips live,
            long at,
            Trip first,
            List<Trip> fastest,
            double[] newEnds) {
        Planner aimPlanner = Planner.withUsualDelays(planTimetable, options, live, at);
        planner = aimPlanner;
        BestTime best = BestTime.find(planTimetable, aimPlanner, options, first, fastest, newEnds);
        AppData.onMainThread(() -> {
            if (generation != searchGeneration) {
                return;
            }
            bestTime = best;
            redrawResults();
        });
    }

    private void showAim(int generation, int aim, Trip best, List<Trip> fastest) {
        AppData.onMainThread(() -> {
            if (generation != searchGeneration) {
                return;
            }
            tripByAim[aim] = best;
            aimFoundAt[aim] = AppData.now();
            if (aim == Planner.FAST) {
                fastestTrips = fastest;
            }
            redrawResults();
        });
    }

    /** Clears the routes that rely on live times which have changed, until they are found again. */
    private void dropOutdated(int generation, Planner.LiveTrips live, int searchedAim) {
        AppData.onMainThread(() -> {
            if (generation != searchGeneration) {
                return;
            }
            for (int aim = 0; aim < Planner.AIMS; aim++) {
                if (aim != searchedAim && tripByAim[aim] != null && isOutdated(tripByAim[aim], live)) {
                    tripByAim[aim] = null;
                    aimFoundAt[aim] = 0;
                    if (aim == Planner.FAST) {
                        fastestTrips = null;
                    }
                }
            }
            if (bestTime != null && isOutdated(bestTime.trip, live)) {
                bestTime = null;
            }
        });
    }

    private static boolean isOutdated(Trip trip, Planner.LiveTrips live) {
        for (Trip.Leg leg : trip.rides()) {
            if (Math.abs(delayOf(leg, live) - leg.delay) >= 60) {
                return true;
            }
        }
        return false;
    }

    private static int delayOf(Trip.Leg leg, Planner.LiveTrips live) {
        Planner.LiveTrip[] onLine = live == null ? null : live.forLine(leg.line);
        if (onLine != null) {
            for (Planner.LiveTrip liveTrip : onLine) {
                if (liveTrip.trip == leg.trip && liveTrip.day == leg.day) {
                    return liveTrip.delay;
                }
            }
        }
        return 0;
    }

    private void selectAim(int newAim) {
        currentAim = newAim;
        bestTime = null;
        Trip trip = tripByAim[newAim];
        trips = newAim == Planner.FAST && fastestTrips != null
                ? fastestTrips
                : trip == null ? null : new ArrayList<Trip>(Collections.singletonList(trip));
        message = null;
        savedScroll = 0;
        routeScroll = null;
        trempOffers = null;
        if (trips == null) {
            plan();
            return;
        }
        renderRoute();
        if (newAim != Planner.FAST || fastestTrips == null) {
            plan();
        } else {
            searchGeneration++;
            planning = comparing = false;
            loadTrempOffers();
        }
    }

    private List<Trip> findForScreen(
            Timetable planTimetable,
            Planner.Options options,
            Planner.LiveTrips live,
            double[] origin,
            double[] goal,
            long at,
            int requestedMode,
            int generation,
            double[] newEnds) {
        return findTrips(
                planTimetable,
                options,
                live,
                origin,
                goal,
                at,
                requestedMode,
                generation,
                newEnds,
                options.aim == Planner.FAST ? 6 : options.aim == Planner.CHEAP ? 3 : 4);
    }

    private List<Trip> findTrips(
            Timetable planTimetable,
            Planner.Options options,
            Planner.LiveTrips live,
            double[] origin,
            double[] goal,
            long at,
            int requestedMode,
            int generation,
            double[] newEnds,
            int want) {
        Planner newPlanner = Planner.withUsualDelays(planTimetable, options, live, at);
        planner = newPlanner;
        return newPlanner.plan(
                origin[0],
                origin[1],
                goal[0],
                goal[1],
                at,
                requestedMode == 2,
                want,
                generation < 0 ? null : soFar -> showTrips(generation, soFar, newEnds, false));
    }

    private void showTrips(int generation, List<Trip> found, double[] newEnds, boolean last) {
        AppData.onMainThread(() -> {
            if (generation != searchGeneration) {
                return;
            }
            if (last) {
                planning = false;
            }
            trips = found;
            ends = newEnds;
            tripsFoundAt = AppData.now();
            message = null;
            if (found.isEmpty() && last) {
                message = noResultsText();
            }
            if (found.isEmpty() && !last) {
                return;
            }
            redrawResults();
            if (last) {
                loadTrempOffers();
                loadFootpaths(generation, found);
            }
        });
    }

    /** Loads walking routes for the visible results and searches again if any changes a walk. */
    private void loadFootpaths(int generation, List<Trip> found) {
        // A whole day takes longer to search again.
        int mostRounds = timeMode == BEST_TIME ? 2 : 3;
        if (!Prefs.useFootpaths(this) || footpathRounds >= mostRounds || this.timetable == null) {
            if (checkingWalks) {
                checkingWalks = false;
                redrawResults();
            }
            return;
        }
        Timetable timetable = this.timetable;
        double[] tripEnds = ends;
        Footpaths.EXECUTOR.execute(() -> {
            if (generation != searchGeneration) {
                return;
            }
            // The walks around the door may have come too late for the search.
            boolean isNew = usesOldWalks(timetable, found, tripEnds);
            isNew |= Footpaths.requestFor(timetable, found, tripEnds, false, 8);
            if (!isNew) {
                AppData.onMainThread(() -> {
                    if (generation == searchGeneration) {
                        checkingWalks = false;
                        redrawResults();
                    }
                });
                return;
            }
            Footpaths.apply(timetable);
            AppData.onMainThread(() -> {
                if (generation != searchGeneration || !started) {
                    return;
                }
                footpathRounds++;
                plan();
            });
        });
    }

    /** Whether a walk on these trips differs from what is known by now. */
    private static boolean usesOldWalks(Timetable timetable, List<Trip> trips, double[] ends) {
        for (Trip trip : trips) {
            for (Trip.Leg leg : trip.legs) {
                if (Footpaths.isOutdated(timetable, leg, ends)) {
                    return true;
                }
            }
        }
        return false;
    }

    private long searchTime() {
        return timeMode == 0 ? AppData.now() : chosenTime;
    }

    private String noResultsText() {
        if (IsraelTime.dayOf(searchTime()) > timetable.lastDay()) {
            return "The timetable on your phone ends on " + Names.formatDate(timetable.lastDay(), -9) + ".";
        }
        if (timeMode == BEST_TIME && range.isSeveralDays()) {
            return "No way there"
                    + (range.isAnyTime() ? "" : " from " + range.hours(AppData.now()))
                    + " on those days.";
        }
        if (timeMode == BEST_TIME && (!range.isAnyTime() || range.day != IsraelTime.dayOf(AppData.now()))) {
            return range.end() < AppData.now()
                    ? "Those times have passed."
                    : range.isAnyTime()
                            ? "No way there that day."
                            : "No way there from " + range.hours(AppData.now()) + ".";
        }
        return "No way found by the end of the next day. Try a longer walk in Settings.";
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] got) {
        if (code != 5 && code != 6) {
            return;
        }
        startLocation();
        if (code == 6) {
            if (LocationTracker.isAllowed(this)) {
                mapCentredOnUser = true;
            }
            return;
        }
        trips = null;
        if (LocationTracker.isAllowed(this)) {
            startSearch();
        } else {
            showMessage("Tap \"from\" and choose where you're starting.");
        }
    }

    private void addTimetableWarning(LinearLayout list, String text, int color) {
        list.addView(ui.pad(ui.text(text, 15, color, Ui.MEDIUM), 16, 14, 16, 6));
        addTimetableButton(list);
    }

    private void addTimetableButton(LinearLayout list) {
        list.addView(
                ui.secondaryButton(
                        "Update the timetable", view -> SettingsActivity.open(this, SettingsActivity.TIMETABLE)),
                ui.fillWidth(16, 0, 16, 0));
    }

    private void renderResults(LinearLayout list) {
        long now = AppData.now();
        if (timeMode == 0 && IsraelTime.dayOf(now) > timetable.lastDay()) {
            addTimetableWarning(list, "The timetable has run out.", ui.BAD);
        } else if (timetable.lastDay() - IsraelTime.dayOf(now) < 3) {
            addTimetableWarning(
                    list, "The timetable runs out on " + Names.formatDate(timetable.lastDay(), -9) + ".", ui.WARN);
        }
        boolean near = timeMode == 0 || Math.abs(chosenTime - now) < 7200;
        if (near && !planning && AppData.freshLiveFeed() == null && AppData.liveProblem != null) {
            list.addView(ui.pad(ui.text(AppData.liveProblem, 15, ui.WARN, Ui.MEDIUM), 16, 14, 16, 0));
        }
        if (!trips.isEmpty() && isWorthWarning(trips.get(0))) {
            list.addView(ui.pad(ui.text(GUESSED_WALKS, 15, ui.WARN, Ui.MEDIUM), 16, 14, 16, 0));
        }
        if (timeMode == BEST_TIME && range.isSeveralDays()) {
            if (acrossDays != null && !trips.isEmpty()) {
                new AcrossDaysView(ui, timetable, acrossDaysHost).addTo(list, acrossDays, shownChoice, usualSeconds);
            }
            return;
        }
        boolean best = true;
        boolean dots = false;
        boolean guesses = false;
        for (Trip trip : trips) {
            guesses |= !best && isWorthWarning(trip);
            View card = best ? topResult(trip, now) : resultRow(trip, now);
            boolean isSoonest = best && trip.rideCount() > 0 && timeMode < 2 && usualAim() == Planner.FAST;
            for (Trip.Leg leg : trip.legs) {
                dots |= !leg.walk;
            }
            ui.tappable(
                    card,
                    best ? ui.SURFACE : 0,
                    view -> startActivity(TripActivity.intentFor(this, timetable, trip, from, to, ends)
                            .putExtra(TripActivity.SOONEST, isSoonest)));
            list.addView(card, best ? ui.fillWidth(16, 12, 16, best && trip.rideCount() > 0 ? 0 : 6) : Ui.fillWidth());
            if (best && trip.rideCount() > 0) {
                if (trip.departure() - now < 7200 && GuideService.trip != trip) {
                    list.addView(
                            ui.primaryButton(
                                    "Start ride",
                                    view -> startActivity(TripActivity.intentFor(this, timetable, trip, from, to, ends)
                                            .putExtra("then", "guide"))),
                            ui.fillWidth(16, 0, 16, 6));
                }
                if (Prefs.trempEnabled(this)
                        && trempOffers != null
                        && trempOffersTrip != null
                        && trempOffersTrip.sameRides(trip)) {
                    for (Tremp.Offer offer : trempOffers) {
                        if (offer.until > now + 60) {
                            list.addView(
                                    TrempSheet.offerRow(this, ui, timetable, offer, trip, ends, to.name, now, true),
                                    ui.fillWidth(16, 4, 16, 4));
                        }
                    }
                    if (trempOffers.isEmpty()) {
                        list.addView(ui.pad(ui.small("No tremp beats the bus on this way."), 16, 6, 16, 2));
                    }
                }
            }
            if (best && timeMode == BEST_TIME && trips.size() > 1) {
                list.addView(ui.sectionHeader("At other times"));
            }
            if (!best) {
                list.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
            }
            best = false;
        }
        if (dots) {
            TextView label = ui.text(
                    "● live     ○ timetable only"
                            + (guesses ? "     ~ straight-line guess" : "")
                            + (near && planning
                                    ? "     Checking live buses…"
                                    : checkingWalks ? "     Checking the walks…" : ""),
                    13,
                    ui.MUTED,
                    Ui.REGULAR);
            SpannableString underlined = new SpannableString(label.getText());
            underlined.setSpan(new ForegroundColorSpan(ui.LIVE), 0, 1, 0);
            label.setText(underlined);
            list.addView(ui.pad(label, 16, 14, 16, 0));
        }
        if (timeMode < 2 && !trips.isEmpty()) {
            list.addView(
                    ui.secondaryButton("Later", view -> {
                        long last = 0;
                        for (Trip trip : trips) {
                            if (!trip.fewerRides && trip.rideCount() > 0) {
                                last = Math.max(last, trip.departure());
                            }
                        }
                        if (last == 0) {
                            return;
                        }
                        timeMode = 1;
                        chosenTime = last + 60;
                        trips = null;
                        message = null;
                        savedScroll = 0;
                        renderRoute();
                    }),
                    ui.fillWidth(16, 14, 16, 0));
        }
    }

    /** Whether to say that this trip's walks are a guess, since a walk that is too short means a missed bus. */
    private boolean isWorthWarning(Trip trip) {
        return !checkingWalks && ends != null && Footpaths.hasGuess(timetable, trip, ends);
    }

    private final AcrossDaysView.Host acrossDaysHost = new AcrossDaysView.Host() {
        @Override
        public View rideChips(Trip trip, float textSize) {
            return MainActivity.this.rideChips(trip, textSize);
        }

        @Override
        public void openTrip(Trip trip) {
            startActivity(TripActivity.intentFor(MainActivity.this, timetable, trip, from, to, ends));
        }

        @Override
        public void onChoice(int index) {
            shownChoice = index;
            savedScroll = 0;
            routeScroll = null;
            renderRoute();
        }
    };

    private View topResult(Trip trip, long now) {
        LinearLayout card = ui.column();
        ui.pad(card, 16, 14, 16, 16);
        Trip fast = tripByAim[Planner.FAST];
        if (usualAim() != Planner.FAST && fast != null) {
            String comparison = !isSameWay(fast, trip)
                    ? "Against the fastest: " + describeCost(trip, fast)
                    : usualAim() == Planner.CHEAP ? "Also the fastest. Nothing cheaper found" : "Also the fastest";
            card.addView(ui.text(comparison, 15, ui.MUTED, Ui.REGULAR), ui.fillWidth(0, 0, 0, 6));
        }
        LinearLayout header = ui.row();
        header.setGravity(Gravity.BOTTOM);
        boolean isBestTime = timeMode == BEST_TIME;
        String length = Names.formatMinutes(trip.seconds());
        String leaveTime = IsraelTime.formatTime(trip.departure());
        if (isBestTime) {
            LinearLayout leave = ui.column();
            leave.addView(ui.text("leave", 14, ui.MUTED, Ui.REGULAR));
            leave.addView(ui.text(leaveTime, 38, ui.INK, Ui.BOLD));
            header.addView(leave, Ui.fillWeight());
        } else {
            header.addView(ui.oneLine(ui.text(length, 38, ui.INK, Ui.BOLD)), Ui.fillWeight());
        }
        LinearLayout times = ui.column();
        times.setGravity(Gravity.END);
        times.addView(ui.text("arrive", 14, ui.MUTED, Ui.REGULAR));
        times.addView(ui.text(IsraelTime.formatTime(trip.arrival()), 24, ui.INK, Ui.MEDIUM));
        header.addView(times, ui.wrapContent(10, 0, 0, 4));
        card.addView(header);
        card.addView(rideChips(trip, 20), ui.fillWidth(0, 10, 0, 0));
        long in = trip.departure() - now;
        boolean soon = in < 7200 && in > -120;
        String day = IsraelTime.dayOf(trip.departure()) == IsraelTime.dayOf(now)
                ? ""
                : Names.formatDate(IsraelTime.dayOf(trip.departure()), IsraelTime.dayOf(now)) + ", ";
        String leaveText = !soon
                ? day + "leave at " + IsraelTime.formatTime(trip.departure())
                : in < 60 ? "Leave now" : "Leave in " + Names.formatMinutes(in);
        LinearLayout leaveRow = ui.row();
        leaveRow.setGravity(Gravity.BOTTOM);
        leaveRow.addView(
                isBestTime
                        ? ui.text(length, 22, ui.ACCENT, Ui.BOLD)
                        : ui.text(capitalize(leaveText), 22, soon && in < 180 ? ui.BAD : ui.ACCENT, Ui.BOLD),
                Ui.fillWeight());
        leaveRow.addView(
                ui.text(Fares.label(this, timetable, trip), 18, ui.INK, Ui.MEDIUM), ui.wrapContent(10, 0, 0, 1));
        card.addView(leaveRow, ui.fillWidth(0, 12, 0, 0));
        addBestTime(card, trip, now);
        if (trip.rideCount() > 0) {
            Trip.Leg leg = trip.rides().get(0);
            LinearLayout footer = ui.row();
            footer.setGravity(Gravity.TOP);
            TextView label = ui.oneLine(ui.text(
                    Names.lineName(timetable, timetable.routeOf(leg.line))
                            + " at "
                            + IsraelTime.formatTime(leg.from)
                            + ", "
                            + Names.stopWithCode(timetable, leg.fromStop),
                    16,
                    ui.INK,
                    Ui.REGULAR));
            label.setMaxLines(4);
            footer.addView(label, Ui.fillWeight());
            footer.addView(
                    ui.text(leg.live ? "● live" : "○ timetable", 14, leg.live ? ui.LIVE : ui.MUTED, Ui.MEDIUM),
                    ui.wrapContent(10, 2, 0, 0));
            card.addView(footer, ui.fillWidth(0, 3, 0, 0));
        }
        addWarnings(card, trip, now, true);
        return card;
    }

    /** Says whether a later departure takes less time, and opens it with a tap. */
    private void addBestTime(LinearLayout card, Trip first, long now) {
        if (timeMode == BEST_TIME && usualSeconds > 0) {
            card.addView(
                    ui.text("Most times take about " + Names.formatMinutes(usualSeconds), 15, ui.MUTED, Ui.REGULAR),
                    ui.fillWidth(0, 2, 0, 4));
        }
        if (timeMode >= 2 || first.rideCount() == 0) {
            return;
        }
        if (bestTime == null || !bestTime.first.sameRides(first)) {
            if (planning || comparing) {
                card.addView(ui.text("Better time: …", 15, ui.MUTED, Ui.REGULAR), ui.fillWidth(0, 2, 0, 4));
            }
            return;
        }
        Trip best = bestTime.trip;
        if (best == bestTime.first) {
            if (bestTime.until > now) {
                card.addView(
                        ui.text(
                                "No better time before " + IsraelTime.formatTime(bestTime.until),
                                15,
                                ui.MUTED,
                                Ui.REGULAR),
                        ui.fillWidth(0, 2, 0, 4));
            }
            return;
        }
        long minutesShorter = Math.round(first.seconds() / 60.0) - Math.round(best.seconds() / 60.0);
        if (best.departure() < now || minutesShorter <= 0) {
            return;
        }
        int departureDay = IsraelTime.dayOf(best.departure());
        String day = departureDay == IsraelTime.dayOf(now)
                ? ""
                : Names.formatDate(departureDay, IsraelTime.dayOf(now)).replace("Tomorrow", "tomorrow") + " ";
        LinearLayout panel = ui.column();
        ui.pad(panel, 12, 9, 12, 10);
        panel.addView(ui.text("Better time: " + day + IsraelTime.formatTime(best.departure()), 18, ui.ACCENT, Ui.BOLD));
        panel.addView(ui.text(
                Names.formatMinutes(minutesShorter * 60) + " shorter, arrive " + IsraelTime.formatTime(best.arrival()),
                15,
                ui.INK,
                Ui.REGULAR));
        ui.tappable(panel, ui.BG, view -> startActivity(TripActivity.intentFor(this, timetable, best, from, to, ends)));
        card.addView(panel, ui.fillWidth(0, 8, 0, 8));
    }

    private String describeCost(Trip trip, Trip fastest) {
        return RouteAims.describeCost(
                trip, fastest, timeMode == 2, Fares.describeDifference(this, timetable, trip, fastest));
    }

    private static String capitalize(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static boolean isSameWay(Trip a, Trip b) {
        return RouteAims.sameRoute(a, b) || a.rideCount() == 0 && b.rideCount() == 0;
    }

    /** The kinds of route to choose from, each with when it gets there. */
    private void addAimChips(LinearLayout list) {
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout row = ui.row();
        ui.pad(row, 16, 0, 16, 0);
        View chosen = null;
        for (int aim : RouteAims.ORDER) {
            if (aim == Planner.CHEAP && !showsPrices()) {
                continue;
            }
            View chip = aimChip(aim);
            if (aim == usualAim() && timeMode != BEST_TIME) {
                chosen = chip;
            }
            addChip(row, chip);
        }
        View bestTimeChip = chip("Best time", timeMode == BEST_TIME ? "" : "pick times", timeMode == BEST_TIME);
        bestTimeChip.setOnClickListener(view -> chooseRange());
        if (timeMode == BEST_TIME) {
            chosen = bestTimeChip;
        }
        addChip(row, bestTimeChip);
        scroller.addView(row);
        list.addView(scroller, ui.fillWidth(0, 10, 0, 0));
        // Stay where the user scrolled to, or start with the chosen one in view.
        int position = savedChipScroll;
        aimChips = scroller;
        View first = chosen;
        Stillness.scrollWhenLaidOut(
                scroller,
                () -> scroller.scrollTo(
                        position >= 0 ? position : first == null ? 0 : Math.max(0, first.getLeft() - ui.dp(60)), 0));
        if (timeMode == BEST_TIME) {
            addRangeRow(list);
        } else if (usualAim() != Prefs.aim(this)) {
            int aim = usualAim();
            list.addView(
                    ui.secondaryButton("Always start with " + RouteAims.NAME[aim].toLowerCase(Locale.US), view -> {
                        Prefs.aim(this, aim);
                        searchedWith = searchSettings();
                        renderRoute();
                    }),
                    ui.fillWidth(16, 2, 16, 0));
        }
    }

    private void addChip(LinearLayout row, View chip) {
        LinearLayout.LayoutParams margins = new LinearLayout.LayoutParams(-2, -1);
        margins.leftMargin = row.getChildCount() == 0 ? 0 : ui.dp(2);
        row.addView(chip, margins);
    }

    /** The range of the best time and the kind of route it goes by. A tap changes either. */
    private void addRangeRow(LinearLayout list) {
        long now = AppData.now();
        String day = range.isSeveralDays()
                ? capitalize(Names.formatWeekdays(range.days))
                : Names.formatDate(range.day, IsraelTime.dayOf(now));
        LinearLayout row = ui.row();
        TextView rangeButton = ui.secondaryButton(day + ", " + range.hours(now) + "  ▾", view -> chooseRange());
        TextView kindButton = ui.secondaryButton(RouteAims.NAME[usualAim()] + "  ▾", view -> chooseKind());
        ui.pad(rangeButton, 6, 6, 6, 6);
        ui.pad(kindButton, 6, 6, 6, 6);
        row.addView(rangeButton, new LinearLayout.LayoutParams(0, -1, 1.7f));
        LinearLayout.LayoutParams margins = new LinearLayout.LayoutParams(0, -1, 1);
        margins.leftMargin = ui.dp(2);
        row.addView(kindButton, margins);
        list.addView(row, ui.fillWidth(16, 2, 16, 0));
    }

    private View aimChip(int aim) {
        Trip trip = tripByAim[aim];
        // A best time takes too long to find for every kind.
        String result = timeMode == BEST_TIME ? "" : "…";
        if (trip != null && timetable != null) {
            String price = aim == Planner.CHEAP ? Fares.label(this, timetable, trip) : "";
            result = (price.isEmpty() ? "" : price + ", ")
                    + (timeMode == 2
                            ? "leave " + IsraelTime.formatTime(trip.departure())
                            : IsraelTime.formatTime(trip.arrival()));
        } else if (aimFoundAt[aim] > 0) {
            result = "none";
        }
        boolean isChosen = aim == usualAim() && timeMode != BEST_TIME;
        View chip = chip(RouteAims.NAME[aim], result, isChosen);
        chip.setContentDescription(RouteAims.NAME[aim] + (trip == null ? "" : ", " + result));
        chip.setOnClickListener(view -> {
            if (timeMode == BEST_TIME) {
                leaveBestTime(aim);
            } else if (!isChosen) {
                selectAim(aim);
            }
        });
        return chip;
    }

    private View chip(String name, String detail, boolean isChosen) {
        LinearLayout chip = ui.column();
        chip.setGravity(Gravity.CENTER);
        chip.setMinimumHeight(ui.dp(52));
        ui.pad(chip, 12, 6, 12, 6);
        chip.addView(ui.text(name, 15, isChosen ? ui.ON_ACCENT : ui.INK, Ui.MEDIUM));
        if (!detail.isEmpty()) {
            chip.addView(ui.text(detail, 14, isChosen ? ui.ON_ACCENT : ui.MUTED, Ui.REGULAR));
        }
        chip.setSelected(isChosen);
        return ui.tappable(chip, isChosen ? ui.ACCENT : ui.SURFACE, view -> {});
    }

    private View resultRow(Trip trip, long now) {
        LinearLayout card = ui.column();
        ui.pad(card, 16, 14, 16, 14);
        boolean isBestTime = timeMode == BEST_TIME;
        String length = Names.formatMinutes(trip.seconds());
        String leaveTime = IsraelTime.formatTime(trip.departure());
        LinearLayout header = ui.row();
        header.setGravity(Gravity.BOTTOM);
        header.addView(ui.oneLine(ui.text(isBestTime ? leaveTime : length, 24, ui.INK, Ui.BOLD)), Ui.fillWeight());
        header.addView(ui.text("arrive ", 14, ui.MUTED, Ui.REGULAR), ui.wrapContent(8, 0, 0, 2));
        header.addView(ui.text(IsraelTime.formatTime(trip.arrival()), 20, ui.INK, Ui.MEDIUM));
        card.addView(header);
        LinearLayout details = ui.row();
        details.setGravity(Gravity.TOP);
        details.addView(rideChips(trip, 16), Ui.fillWeight());
        long in = trip.departure() - now;
        String day = IsraelTime.dayOf(trip.departure()) == IsraelTime.dayOf(now)
                ? ""
                : Names.formatDate(IsraelTime.dayOf(trip.departure()), IsraelTime.dayOf(now)) + " ";
        LinearLayout side = ui.column();
        side.setGravity(Gravity.END);
        side.addView(
                ui.text(
                        isBestTime
                                ? length
                                : in < 60 && in > -120
                                        ? "leave now"
                                        : in < 3600 && in > 0
                                                ? "leave in " + Names.formatMinutes(in)
                                                : day + "leave " + leaveTime,
                        15,
                        !isBestTime && in < 180 && in > -120 ? ui.BAD : ui.ACCENT,
                        Ui.MEDIUM),
                Ui.wrapContent());
        String price = Fares.label(this, timetable, trip);
        if (price.length() > 0) {
            side.addView(ui.text(price, 15, ui.INK, Ui.MEDIUM), ui.wrapContent(0, 3, 0, 0));
        }
        details.addView(side, ui.wrapContent(10, 3, 0, 0));
        card.addView(details, ui.fillWidth(0, 7, 0, 0));
        addWarnings(card, trip, now, false);
        return card;
    }

    /** The dot under each ride shows whether it is live. */
    private View rideChips(Trip bus, float textSize) {
        FlowLayout chips = new FlowLayout(this, ui.dp(11), ui.dp(8));
        if (bus.rideCount() == 0) {
            chips.addView(ui.text("Walk, " + Names.formatDistance(bus.walkMetres()), textSize, ui.INK, Ui.MEDIUM));
            return chips;
        }
        for (Trip.Leg leg : bus.legs) {
            if (leg.walk && (leg.metres < 15 || leg.seconds() < 20)) {
                continue;
            }
            if (leg.walk) {
                chips.addView(ui.walkLabel(leg.seconds(), textSize * 0.8f, Footpaths.isGuess(timetable, leg, ends)));
                continue;
            }
            LinearLayout row = ui.row();
            TextView label = ui.text(leg.live ? "●" : "○", 11, leg.live ? ui.LIVE : ui.MUTED, Ui.REGULAR);
            row.addView(ui.lineBadge(timetable, timetable.routeOf(leg.line), textSize));
            row.addView(label, ui.wrapContent(3, 0, 0, 0));
            row.setContentDescription(Names.lineName(timetable, timetable.routeOf(leg.line))
                    + (leg.live ? ", live" : ", timetable only"));
            chips.addView(row);
        }
        return chips;
    }

    /**
     * Shows only what could go wrong: a bus that isn't reporting, or a connection likely to fail.
     */
    private void addWarnings(LinearLayout card, Trip trip, long now, boolean top) {
        Trip.Risk risk = trip.riskAssessed ? RouteAims.mainRisk(trip) : null;
        if (risk != null && top) {
            card.addView(
                    ui.text(
                            RouteAims.describeRisk(timetable, trip, risk, timeMode == 2 ? chosenTime : 0),
                            15,
                            risk.chance >= 0.1 ? ui.WARN : ui.MUTED,
                            Ui.MEDIUM),
                    ui.fillWidth(0, 6, 0, 0));
        }
        if (trip.departure() - now > 7200) {
            return;
        }
        LiveFeed live = AppData.freshLiveFeed();
        Trip.Leg arriving = null;
        LegTracker.LegTimes arrivingTimes = null;
        int walk = 0;
        double worst = 0;
        String what = null;
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk) {
                walk += leg.seconds();
                continue;
            }
            LegTracker.LegTimes times = LegTracker.timesNow(timetable, leg, live, null);
            times.live = leg.live;
            times.from = leg.from;
            times.to = leg.to;
            MissChance.Doubt doubt = MissChance.doubtAbout(timetable, live, leg.line, leg.trip, leg.day, leg.live, now);
            if (doubt != null && doubt.isStrong()) {
                card.addView(
                        ui.text(
                                Names.lineName(timetable, timetable.routeOf(leg.line)) + " may not come",
                                15,
                                ui.WARN,
                                Ui.MEDIUM),
                        ui.fillWidth(0, 6, 0, 0));
            }
            if (arriving != null) {
                double chance = MissChance.chanceOfMissing(
                        timetable, AppData.usualDelays, arriving, arrivingTimes, walk, leg, times, now);
                if (chance > worst) {
                    worst = chance;
                    what = Names.lineName(timetable, timetable.routeOf(leg.line));
                }
            }
            arriving = leg;
            arrivingTimes = times;
            walk = 0;
        }
        if (worst >= 0.3 && (risk == null || !top)) {
            card.addView(
                    ui.text(
                            worst > 0.95
                                    ? "You'd most likely miss the " + what
                                    : "Tight: " + Math.round(worst * 20) * 5 + "% chance of missing the " + what,
                            15,
                            ui.WARN,
                            Ui.MEDIUM),
                    ui.fillWidth(0, 6, 0, 0));
        }
    }

    private void openLift() {
        double[] origin = resolvePoint(from);
        if (origin == null || to == null) {
            Ui.toast(this, "Still finding where you are");
            return;
        }
        LiftActivity.from = from;
        LiftActivity.bus = null;
        LiftActivity.origin = origin;
        LiftActivity.when = timeMode == 0 ? AppData.now() : Math.max(AppData.now(), chosenTime);
        LiftActivity.arriveBy = timeMode == 2;
        LiftActivity.to = to;
        if (to.isCurrentLocation) {
            double[] goal = resolvePoint(to);
            if (goal == null) {
                return;
            }
            LiftActivity.to = new Prefs.Place(to.name, "", goal[0], goal[1]);
        }
        open(LiftActivity.class);
    }

    private void renderBrowse() {
        body.removeAllViews();
        body.addView(titleBar("Lines & stops"));
        body.addView(
                ui.segmented(new String[] {"Lines", "Stops"}, browseTab, choice -> {
                    if (choice == browseTab) {
                        return;
                    }
                    browseTab = choice;
                    Prefs.browseTab(this, choice);
                    browseResults = null;
                    renderBrowse();
                }),
                ui.fillWidth(16, 2, 16, 0));
        LinearLayout row = ui.row();
        row.setBackgroundColor(ui.SURFACE);
        EditText input = ui.editText(browseTab == 0 ? "Line number, town or stop" : "Stop name or number", 20);
        input.setText(browseQuery[browseTab]);
        input.setSelection(input.length());
        row.addView(input, Ui.fillWeight());
        row.addView(ui.iconButton("✕", "Clear", view -> input.setText("")));
        body.addView(row, ui.fillWidth(16, 2, 16, 8));
        browseInput = input;
        browseList = ui.column();
        ui.pad(browseList, 0, 0, 0, 24);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(browseList);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        int mine = browseTab;
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence before, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence changed, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable text) {
                browseQuery[mine] = text.toString();
                loadBrowse();
            }
        });
        loadBrowse();
    }

    private void loadBrowse() {
        int request = ++browseGeneration;
        int tab = browseTab;
        String query = browseQuery[tab].trim();
        Lines lines = AppData.lines;
        Location lastPlace = LocationTracker.recentLocation(1800);
        Location here = LocationTracker.recentLocation(600);
        double[] at = lastPlace == null ? null : new double[] {lastPlace.getLatitude(), lastPlace.getLongitude()};
        List<String> star = Prefs.stars(this, tab == 0 ? "line" : "stop");
        AppData.BACKGROUND.execute(() -> {
            // Show cached results at once, and fetch live times once typing pauses.
            List<LiveFeed.Eta> etas = new ArrayList<>();
            for (int round = 0; round < 2 && request == browseGeneration; round++) {
                BrowseResults found = new BrowseResults();
                found.query = query;
                found.tab = tab;
                long now = AppData.now();
                LiveFeed live = AppData.freshLiveFeed();
                if (query.length() > 0) {
                    Lines.SearchResult matches = lines.search(
                            query,
                            25,
                            at == null ? Integer.MIN_VALUE : Timetable.toX(at[1]),
                            at == null ? 0 : Timetable.toY(at[0]));
                    found.otherTabCount = tab == 0 ? matches.stops.size() : matches.lines.size();
                    if (tab == 0) {
                        for (LineAtStop entry : LineAtStop.search(lines, query, at, 6)) {
                            found.lineAtStop.add(entry.load(lines, live, etas, now, 2));
                        }
                    }
                    if (tab == 0) {
                        for (int i = 0; i < matches.lines.size() && i < 25; i++) {
                            found.matches.add(NextDepartures.ofLine(lines, matches.lines.get(i), live, etas, at, now));
                        }
                    } else {
                        List<NextDepartures> last = new ArrayList<>();
                        for (int stop : matches.stops) {
                            NextDepartures entry = NextDepartures.atStop(lines, stop, live, etas, at, now);
                            // Stops where passengers can only get off come last.
                            (entry.departures.isEmpty() ? last : found.matches).add(entry);
                        }
                        found.matches.addAll(last);
                    }
                } else if (tab == 0) {
                    List<Lines.Line> seen = new ArrayList<>();
                    for (String key : star) {
                        Lines.Line entry = lines.lineByKey(key);
                        if (entry != null) {
                            seen.add(entry);
                            found.matches.add(NextDepartures.ofLine(lines, entry, live, etas, at, now));
                        }
                    }
                    if (here != null) {
                        int[] closest = lines.closestStops(at[0], at[1], 12);
                        for (int i = 0; i < closest.length; i += 2) {
                            for (Lines.Line entry : lines.linesAt(closest[i])) {
                                if (!seen.contains(entry) && found.nearby.size() < 15) {
                                    seen.add(entry);
                                    found.nearby.add(NextDepartures.ofLine(lines, entry, live, etas, at, now));
                                }
                            }
                        }
                    }
                } else {
                    for (String key : star) {
                        for (int i = 0; i < lines.timetable.stopCount(); i++) {
                            if (lines.timetable.isServed(i)
                                    && String.valueOf(lines.timetable.stopCode[i])
                                            .equals(key)) {
                                found.matches.add(NextDepartures.atStop(lines, i, live, etas, at, now));
                                break;
                            }
                        }
                    }
                    if (here != null) {
                        int[] closest = lines.closestStops(at[0], at[1], 12);
                        for (int i = 0; i < closest.length; i += 2) {
                            found.nearby.add(NextDepartures.atStop(lines, closest[i], live, etas, at, now));
                        }
                    }
                }
                AppData.onMainThread(() -> {
                    if (request == browseGeneration && browseInput != null) {
                        browseResults = found;
                        renderBrowseResults();
                    }
                });
                if (round == 1) {
                    return;
                }
                try {
                    Thread.sleep(400);
                } catch (InterruptedException e) {
                    return;
                }
                if (request != browseGeneration) {
                    return;
                }
                AppData.refreshLiveFeed();
                List<Integer> codes = new ArrayList<>();
                for (LineAtStop entry : found.lineAtStop) {
                    if (!codes.contains(lines.timetable.stopCode[entry.stop])) {
                        codes.add(lines.timetable.stopCode[entry.stop]);
                    }
                }
                for (List<NextDepartures> group : Arrays.asList(found.matches, found.nearby)) {
                    for (NextDepartures entry : group) {
                        for (Lines.Departure departure : entry.departures) {
                            int code = lines.timetable
                                    .stopCode[
                                    lines.timetable.stopAt(
                                            lines.timetable.linePattern[departure.line], departure.position)];
                            if (!codes.contains(code) && codes.size() < 25) {
                                codes.add(code);
                            }
                        }
                    }
                }
                if (request == browseGeneration && !codes.isEmpty()) {
                    etas = AppData.arrivalsAt(codes);
                }
            }
        });
    }

    private static final class BrowseResults {
        String query = "";
        int tab;
        int otherTabCount;
        final List<LineAtStop> lineAtStop = new ArrayList<>();
        final List<NextDepartures> matches = new ArrayList<>();
        final List<NextDepartures> nearby = new ArrayList<>();
    }

    private void renderBrowseResults() {
        if (browseList == null || browseResults == null || browseResults.tab != browseTab) {
            return;
        }
        browseList.removeAllViews();
        BaseActivity host = rowHost();
        String what = browseTab == 0 ? "lines" : "stops";
        String other = browseTab == 0 ? "stop" : "line";
        if (browseResults.query.length() > 0) {
            for (LineAtStop board : browseResults.lineAtStop) {
                browseList.addView(NextActivity.boardRow(host, board));
                browseList.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
            }
            for (NextDepartures next : browseResults.matches) {
                browseList.addView(RowViews.nextRow(host, next));
                browseList.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
            }
            if (browseResults.matches.isEmpty() && browseResults.lineAtStop.isEmpty()) {
                browseList.addView(ui.pad(ui.text("No " + what + " match", 20, ui.INK, Ui.MEDIUM), 16, 24, 16, 4));
                browseList.addView(ui.pad(
                        ui.small(
                                browseTab == 0
                                        ? "Try the line's number, or a town it goes to."
                                        : "Try part of the name, or the number on the sign."),
                        16,
                        0,
                        16,
                        12));
            }
            if (browseResults.otherTabCount > 0 && browseResults.matches.size() < 3) {
                browseList.addView(
                        ui.secondaryButton(
                                browseResults.otherTabCount
                                        + (browseResults.otherTabCount >= 25 ? "+ " : " ")
                                        + other
                                        + (browseResults.otherTabCount == 1 ? "" : "s")
                                        + " match instead",
                                view -> {
                                    browseTab = 1 - browseTab;
                                    browseQuery[browseTab] = browseQuery[1 - browseTab];
                                    Prefs.browseTab(this, browseTab);
                                    browseResults = null;
                                    renderBrowse();
                                }),
                        ui.fillWidth(16, 12, 16, 0));
            }
            return;
        }
        if (!browseResults.matches.isEmpty()) {
            browseList.addView(ui.sectionHeader("Starred"));
        }
        for (NextDepartures next : browseResults.matches) {
            browseList.addView(RowViews.nextRow(host, next));
            browseList.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
        }
        if (!browseResults.nearby.isEmpty()) {
            browseList.addView(ui.sectionHeader("Near you"));
        }
        for (NextDepartures next : browseResults.nearby) {
            browseList.addView(RowViews.nextRow(host, next));
            browseList.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
        }
        if (LocationTracker.recentLocation(600) == null) {
            browseList.addView(ui.pad(
                    ui.small("Search any " + (browseTab == 0 ? "line" : "stop") + " in the country."), 16, 16, 16, 12));
            if (!LocationTracker.isAllowed(this)) {
                browseList.addView(
                        ui.secondaryButton(
                                "Show " + what + " near me", view -> LocationTracker.requestPermission(this, 6)),
                        ui.fillWidth(16, 0, 16, 0));
            }
        }
    }

    private void renderMap() {
        body.removeAllViews();
        LinearLayout row = titleBar("Map");
        row.addView(
                ui.iconButton("◎", "My location", view -> {
                    if (!LocationTracker.isAllowed(this)) {
                        LocationTracker.requestPermission(this, 6);
                        return;
                    }
                    Location location = LocationTracker.recentLocation(600);
                    if (location == null) {
                        Ui.toast(this, "Still finding where you are");
                    } else {
                        map.moveTo(location.getLatitude(), location.getLongitude(), Math.max(16, map.zoom));
                    }
                }),
                1);
        body.addView(row);
        mapStatus = ui.small("");
        body.addView(ui.pad(mapStatus, 16, 0, 16, 6));
        map = new TileMap(this);
        Location location = LocationTracker.lastKnown;
        if (location != null) {
            map.userLat = location.getLatitude();
            map.userLon = location.getLongitude();
            map.userAccuracy = location.getAccuracy();
        }
        if (mapCentre != null) {
            map.moveTo(mapCentre[0], mapCentre[1], 17);
        } else if (lastMapBox != null) {
            map.moveTo(lastMapBox[0], lastMapBox[1], lastMapBox[2]);
        } else if (location != null) {
            map.moveTo(location.getLatitude(), location.getLongitude(), 16);
        } else {
            map.moveTo(31.7857, 35.2007, 15);
        }
        mapCentre = null;
        map.listener = new TileMap.Listener() {
            @Override
            public void onTap(TileMap.Marker marker, double lat, double lon) {
                showMarkerSheet(marker);
            }

            @Override
            public void onMoved() {
                lastMapBox = new double[] {map.lat, map.lon, map.zoom};
                AppData.MAIN_THREAD.removeCallbacks(refreshMapSoon);
                AppData.MAIN_THREAD.postDelayed(refreshMapSoon, 120);
            }
        };
        body.addView(map, new LinearLayout.LayoutParams(-1, 0, 1));
        mapSheet = ui.column();
        body.addView(mapSheet);
        loadMapBuses(true);
    }

    private String mapStatusText(LiveFeed live, int n) {
        if (map.zoom < 12) {
            return "Zoom in to see buses and stops";
        }
        if (live == null) {
            return AppData.liveProblem == null ? "Finding the buses…" : AppData.liveProblem;
        }
        String text = n == 0 ? "No live buses here now" : n == 1 ? "1 live bus here now" : n + " live buses here now";
        return text + (map.zoom < 14.5 ? ". Zoom in for stops" : ". Rings are stops");
    }

    private static double[] userPoint() {
        Location location = LocationTracker.recentLocation(1800);
        return location == null ? null : new double[] {location.getLatitude(), location.getLongitude()};
    }

    private void showMarkerSheet(TileMap.Marker marker) {
        mapSheet.removeAllViews();
        if (marker == null) {
            return;
        }
        BaseActivity host = rowHost();
        mapSheet.addView(ui.divider());
        if (marker.tag instanceof Integer) {
            mapSheet.addView(RowViews.nextRow(
                    host,
                    NextDepartures.atStop(
                            AppData.lines,
                            (Integer) marker.tag,
                            AppData.freshLiveFeed(),
                            null,
                            userPoint(),
                            AppData.now())));
        } else if (marker.tag instanceof LiveFeed.Bus) {
            LiveFeed.Bus bus = (LiveFeed.Bus) marker.tag;
            int pat = timetable.linePattern[bus.line];
            LinearLayout row = ui.row();
            ui.pad(row, 16, 10, 16, 10);
            row.addView(ui.lineBadge(timetable, timetable.routeOf(bus.line), 18));
            LinearLayout texts = ui.column();
            texts.addView(ui.oneLine(ui.text("To " + Names.destination(timetable, pat), 16, ui.INK, Ui.MEDIUM)));
            texts.addView(ui.stopLabel(
                    RowViews.describeDelay(bus.delay) + ", next stop ",
                    timetable,
                    timetable.stopAt(pat, Math.min(timetable.patternLength(pat) - 1, bus.passed + 1)),
                    "",
                    14,
                    ui.LIVE,
                    Ui.REGULAR));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            ((LinearLayout.LayoutParams) texts.getLayoutParams()).leftMargin = ui.dp(12);
            ui.tappable(
                    row,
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
                            Math.max(0, bus.passed + 1),
                            "made",
                            timetable.builtAt));
            mapSheet.addView(row);
        }
    }

    private void loadMapBuses(boolean fetch) {
        if (map == null || timetable == null) {
            return;
        }
        if (mapCentredOnUser) {
            Location location = LocationTracker.recentLocation(600);
            if (location != null) {
                mapCentredOnUser = false;
                map.moveTo(location.getLatitude(), location.getLongitude(), 16);
            }
        }
        double[] area = map.visibleBox();
        List<TileMap.Marker> markers = new ArrayList<>();
        if (map.zoom >= 14.5) {
            for (int stop = 0; stop < timetable.stopCount(); stop++) {
                double lat = timetable.stopLat[stop] / 1e6;
                double lo = timetable.stopLon[stop] / 1e6;
                if (lat > area[0] && lat < area[1] && lo > area[2] && lo < area[3] && timetable.isServed(stop)) {
                    markers.add(new TileMap.Marker(lat, lo, ui.night ? 0xFF4F8FE8 : 0xFF0B4DA2, 0, null, stop)
                            .withStopCode(timetable.stopCode[stop]));
                }
            }
        }
        LiveFeed live = AppData.freshLiveFeed();
        int n = 0;
        if (live != null && map.zoom >= 12) {
            for (LiveFeed.Bus bus : live.buses) {
                if (bus.line >= 0 && bus.lat > area[0] && bus.lat < area[1] && bus.lon > area[2] && bus.lon < area[3]) {
                    int route = timetable.routeOf(bus.line);
                    TileMap.Marker marker = new TileMap.Marker(
                            bus.lat,
                            bus.lon,
                            Names.operatorColor(timetable, route),
                            1,
                            Names.lineName(timetable, route),
                            bus);
                    marker.bearing = bus.speed > 3 ? bus.bearing : -1;
                    markers.add(marker);
                    n++;
                }
            }
        }
        map.markers = markers;
        map.invalidate();
        mapStatus.setText(mapStatusText(live, n));
        if (fetch && !mapLoading) {
            mapLoading = true;
            AppData.BACKGROUND.execute(() -> {
                AppData.refreshLiveFeed();
                AppData.onMainThread(() -> {
                    mapLoading = false;
                    if (started && map != null) {
                        loadMapBuses(false);
                    }
                });
            });
        }
    }

    @Override
    public void onBackPressed() {
        if (currentTab != 0 && timetable != null) {
            currentTab = 0;
            render();
            return;
        }
        if (to != null) {
            leaveResults();
            return;
        }
        super.onBackPressed();
    }
}

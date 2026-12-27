package com.derech.app;

import android.app.Activity;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A place search box with results, shared by several screens. */
final class PlaceFinder {
    final EditText input;
    final LinearLayout list;
    private final Activity activity;
    private final Ui ui;
    private final BaseActivity host;
    private final boolean offersMyLocation;
    private final Listener listener;
    // Whether "18 3296" should offer that bus as well as places.
    boolean matchesBuses;
    private List<LineAtStop> busMatches = new ArrayList<>();
    // Shown above the places while nothing is typed.
    View header;
    private int generation;
    private List<Prefs.Place> addresses = new ArrayList<>();
    private String addressesQuery = "";
    private Lines.SearchResult stops;

    private final Runnable lookUpLater = () -> lookUpAddress(text());

    interface Listener {
        void onPlacePicked(Prefs.Place place);

        void onChooseOnMap();
    }

    PlaceFinder(Activity activity, Ui ui, BaseActivity host, String hint, boolean here, Listener listener) {
        this.activity = activity;
        this.ui = ui;
        this.host = host;
        this.offersMyLocation = here;
        this.listener = listener;
        input = ui.editText(hint, 20);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        list = ui.column();
        ui.pad(list, 0, 0, 0, 24);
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
        input.setOnEditorActionListener((field, action, event) -> {
            lookUpAddress(text());
            return true;
        });
    }

    String text() {
        return input.getText().toString().trim();
    }

    private void runInBackground(Runnable background, Runnable afterwards) {
        AppData.BACKGROUND.execute(() -> {
            background.run();
            AppData.onMainThread(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    afterwards.run();
                }
            });
        });
    }

    void textChanged() {
        String query = text();
        int request = ++generation;
        AppData.MAIN_THREAD.removeCallbacks(lookUpLater);
        if (query.length() == 0) {
            stops = null;
            busMatches.clear();
            addresses.clear();
            addressesQuery = "";
            render();
            return;
        }
        Lines lines = AppData.lines;
        if (lines == null) {
            return;
        }
        Lines.SearchResult[] result = new Lines.SearchResult[1];
        List<LineAtStop> matches = new ArrayList<>();
        Location here = LocationTracker.lastKnown;
        runInBackground(
                () -> {
                    result[0] = lines.search(
                            query,
                            12,
                            here == null ? Integer.MIN_VALUE : Timetable.toX(here.getLongitude()),
                            here == null ? 0 : Timetable.toY(here.getLatitude()));
                    if (matchesBuses) {
                        for (LineAtStop match : LineAtStop.search(
                                lines,
                                query,
                                here == null ? null : new double[] {here.getLatitude(), here.getLongitude()},
                                4)) {
                            matches.add(match.load(lines, AppData.freshLiveFeed(), null, AppData.now(), 2));
                        }
                    }
                },
                () -> {
                    if (request != generation) {
                        return;
                    }
                    stops = result[0];
                    busMatches = matches;
                    render();
                    if (!matches.isEmpty()) {
                        refreshBusMatches(lines, matches, request);
                    }
                });
        if (query.length() >= 3) {
            AppData.MAIN_THREAD.postDelayed(lookUpLater, 400);
        }
    }

    private void refreshBusMatches(Lines lines, List<LineAtStop> matches, int request) {
        runInBackground(
                () -> {
                    if (request != generation) {
                        return;
                    }
                    AppData.refreshLiveFeed();
                    List<Integer> codes = new ArrayList<>();
                    for (LineAtStop match : matches) {
                        if (!codes.contains(lines.timetable.stopCode[match.stop])) {
                            codes.add(lines.timetable.stopCode[match.stop]);
                        }
                    }
                    List<LiveFeed.Eta> arrivals = AppData.arrivalsAt(codes);
                    for (LineAtStop match : matches) {
                        match.load(lines, AppData.freshLiveFeed(), arrivals, AppData.now(), 2);
                    }
                },
                () -> {
                    if (request == generation) {
                        render();
                    }
                });
    }

    /** Uses the device's geocoder. */
    private void lookUpAddress(String query) {
        if (query.length() < 2 || query.equals(addressesQuery) || !Geocoder.isPresent()) {
            return;
        }
        addressesQuery = query;
        List<Prefs.Place> results = new ArrayList<>();
        runInBackground(() -> results.addAll(geocode(activity, query)), () -> {
            if (query.equals(addressesQuery)) {
                addresses = results;
                render();
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static List<Prefs.Place> geocode(Activity context, String query) {
        List<Prefs.Place> results = new ArrayList<>();
        try {
            List<Address> addresses = new Geocoder(context, Names.hebrew ? new Locale("iw", "IL") : Locale.ENGLISH)
                    .getFromLocationName(query, 6, 29.4, 34.2, 33.4, 35.9);
            if (addresses != null) {
                for (Address address : addresses) {
                    if (!address.hasLatitude()) {
                        continue;
                    }
                    String line = address.getMaxAddressLineIndex() >= 0 ? address.getAddressLine(0) : "";
                    String name = address.getFeatureName();
                    if (name == null || name.length() < 3 || name.matches("[\\d+ ,]+")) {
                        int comma = line.indexOf(',');
                        name = comma > 0 ? line.substring(0, comma) : line;
                    }
                    if (name.length() == 0) {
                        continue;
                    }
                    results.add(new Prefs.Place(
                            name, line.replace(", Israel", ""), address.getLatitude(), address.getLongitude()));
                }
            }
        } catch (IOException e) {
            // Offline; stops can still be found.
        } catch (RuntimeException e) {
            // Some devices' geocoders throw unchecked exceptions.
        }
        return results;
    }

    void render() {
        list.removeAllViews();
        String query = text();
        List<Prefs.Place> saved = Prefs.savedPlaces(activity);
        List<Prefs.Place> recent = Prefs.recentPlaces(activity);
        Prefs.Place home = Prefs.home(activity);
        if (home != null) {
            boolean alreadySaved = false;
            for (Prefs.Place place : saved) {
                alreadySaved |= place.same(home);
            }
            if (!alreadySaved) {
                saved.add(0, home);
            }
        }
        if (query.length() == 0) {
            if (header != null) {
                list.addView(header);
            }
            if (offersMyLocation) {
                list.addView(placeRow(Prefs.Place.currentLocation(), "Wherever you are when you search", false));
                list.addView(ui.divider());
            }
            for (Prefs.Place place : saved) {
                list.addView(placeRow(place, place.detail, true));
            }
            if (!saved.isEmpty() && !recent.isEmpty()) {
                list.addView(ui.divider(), ui.fillWidth(16, 0, 16, 0));
            }
            for (Prefs.Place place : recent) {
                list.addView(placeRow(place, place.detail, true));
            }
            if (saved.isEmpty() && recent.isEmpty() && !offersMyLocation) {
                list.addView(ui.pad(
                        ui.text(
                                "Type an address, a place or a stop, in English or Hebrew."
                                        + " Where you've been going shows up here, one tap"
                                        + " away.",
                                16,
                                ui.MUTED,
                                Ui.REGULAR),
                        16,
                        16,
                        16,
                        0));
            }
            return;
        }
        String prefix = Names.normalize(query);
        saved.addAll(recent);
        int shown = 0;
        for (Prefs.Place place : saved) {
            String name = Names.normalize(place.name);
            if (shown < 3 && (name.startsWith(prefix) || name.contains(" " + prefix))) {
                list.addView(placeRow(place, place.detail, true));
                shown++;
            }
        }
        // Stops appear at once. Addresses arrive later and go below the first few, so rows don't jump.
        if (!busMatches.isEmpty()) {
            host.adopt(ui);
        }
        for (LineAtStop place : busMatches) {
            list.addView(NextActivity.boardRow(host, place));
            shown++;
        }
        List<Integer> stopMatches = stops == null ? new ArrayList<Integer>() : stops.stops;
        for (int i = 0; i < stopMatches.size() && i < 3; i++) {
            list.addView(stopRow(stopMatches.get(i)));
        }
        for (Prefs.Place place : addresses) {
            list.addView(placeRow(place, place.detail, true));
        }
        for (int i = 3; i < stopMatches.size(); i++) {
            list.addView(stopRow(stopMatches.get(i)));
        }
        if (shown == 0 && stopMatches.isEmpty() && addresses.isEmpty() && stops != null) {
            list.addView(ui.pad(
                    ui.small(
                            addressesQuery.equals(query) || query.length() < 3
                                    ? "Nothing found. Try the town's name too."
                                    : "Searching…"),
                    16,
                    20,
                    16,
                    0));
        }
    }

    private View stopRow(int stop) {
        host.adopt(ui);
        Timetable timetable = host.timetable;
        String subtitle = Names.cityName(timetable, stop) + ", stop " + timetable.stopCode[stop];
        return placeRow(
                new Prefs.Place(
                        Names.stopName(timetable, stop),
                        subtitle,
                        timetable.stopLat[stop] / 1e6,
                        timetable.stopLon[stop] / 1e6),
                subtitle + ", lines " + RowViews.lineNumbers(host, stop),
                true);
    }

    private View placeRow(Prefs.Place place, String subtitle, boolean canSave) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(58));
        LinearLayout texts = ui.column();
        ui.pad(texts, 16, 9, 8, 9);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.setMinimumHeight(ui.dp(58));
        texts.addView(ui.oneLine(ui.text(place.name, 17, ui.INK, Ui.MEDIUM)));
        if (subtitle != null && subtitle.length() > 0) {
            texts.addView(ui.oneLine(ui.small(subtitle)));
        }
        row.addView(texts, Ui.fillWeight());
        ui.tappable(texts, 0, view -> {
            Prefs.addRecent(activity, place);
            listener.onPlacePicked(place);
        });
        if (canSave) {
            boolean isSaved = false;
            for (Prefs.Place savedPlace : Prefs.savedPlaces(activity)) {
                isSaved |= savedPlace.same(place);
            }
            boolean saved = isSaved;
            TextView star =
                    ui.iconButton(isSaved ? "★" : "☆", isSaved ? "Remove from saved" : "Save this place", view -> {
                        if (saved) {
                            Prefs.removePlace(activity, place);
                            render();
                            return;
                        }
                        BottomSheet.ask(activity, "Save as", place.name, "Save", name -> {
                            Prefs.savePlace(
                                    activity,
                                    new Prefs.Place(
                                            name.length() == 0 ? place.name : name,
                                            place.detail,
                                            place.lat,
                                            place.lon));
                            render();
                        });
                    });
            star.setTextColor(isSaved ? ui.ACCENT : ui.MUTED);
            row.addView(star);
        }
        return row;
    }
}

package com.derech.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Settings, saved places and starred items. */
final class Prefs {
    static final class Place {
        String name;
        String detail = "";
        double lat;
        double lon;
        boolean isCurrentLocation;

        Place() {}

        Place(String name, String detail, double lat, double lon) {
            this.name = name;
            this.detail = detail;
            this.lat = lat;
            this.lon = lon;
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject()
                    .put("n", name)
                    .put("s", detail)
                    .put("a", lat)
                    .put("o", lon)
                    .put("h", isCurrentLocation);
        }

        static Place fromJson(JSONObject json) {
            Place place = new Place(json.optString("n"), json.optString("s"), json.optDouble("a"), json.optDouble("o"));
            place.isCurrentLocation = json.optBoolean("h");
            return place;
        }

        static Place currentLocation() {
            Place place = new Place("My location", "", 0, 0);
            place.isCurrentLocation = true;
            return place;
        }

        /** Code of the stop this place was picked from, or 0. */
        int stopCode() {
            Matcher matcher = Pattern.compile("(?:^|, )stop (\\d{1,8})$").matcher(detail == null ? "" : detail);
            return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
        }

        String fullName() {
            return stopCode() > 0 ? Names.stopWithCode(name, stopCode()) : name;
        }

        boolean same(Place other) {
            return isCurrentLocation == other.isCurrentLocation
                    && Math.abs(lat - other.lat) < 1e-5
                    && Math.abs(lon - other.lon) < 1e-5;
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("p", Context.MODE_PRIVATE);
    }

    static int maxWalk(Context context) {
        return preferences(context).getInt("walk", 1000);
    }

    static void maxWalk(Context context, int value) {
        preferences(context).edit().putInt("walk", value).apply();
    }

    static int changeSeconds(Context context) {
        return preferences(context).getInt("change", 120);
    }

    static void changeSeconds(Context context, int value) {
        preferences(context).edit().putInt("change", value).apply();
    }

    /** 0 is slow, 1 normal and 2 fast. */
    static int walkingPace(Context context) {
        return preferences(context).getInt("pace", 1);
    }

    static void walkingPace(Context context, int value) {
        preferences(context).edit().putInt("pace", value).apply();
    }

    /** One of the aims in {@link Planner}. */
    static int aim(Context context) {
        int aim = Math.max(0, Math.min(Planner.AIMS - 1, preferences(context).getInt("aim", 0)));
        // Without prices there's no cheapest route to look for.
        return aim == Planner.CHEAP && fareProfile(context) == Fares.HIDDEN ? Planner.FAST : aim;
    }

    static void aim(Context context, int value) {
        preferences(context).edit().putInt("aim", value).apply();
    }

    /** What the passenger pays, one of the profiles in {@link Fares}. */
    static int fareProfile(Context context) {
        return Math.max(0, Math.min(Fares.HIDDEN, preferences(context).getInt("fare", 0)));
    }

    static void fareProfile(Context context, int value) {
        preferences(context).edit().putInt("fare", value).apply();
    }

    static boolean useTrains(Context context) {
        return preferences(context).getBoolean("trains", true);
    }

    static void useTrains(Context context, boolean value) {
        preferences(context).edit().putBoolean("trains", value).apply();
    }

    static boolean hebrew(Context context) {
        return preferences(context)
                .getBoolean(
                        "hebrew",
                        "iw".equals(Locale.getDefault().getLanguage())
                                || "he".equals(Locale.getDefault().getLanguage()));
    }

    static void hebrew(Context context, boolean value) {
        preferences(context).edit().putBoolean("hebrew", value).apply();
        Names.hebrew = value;
    }

    static boolean autoUpdate(Context context) {
        return preferences(context).getBoolean("auto", true);
    }

    static void autoUpdate(Context context, boolean value) {
        preferences(context).edit().putBoolean("auto", value).apply();
    }

    static boolean learnDelays(Context context) {
        return preferences(context).getBoolean("learn", true);
    }

    static void learnDelays(Context context, boolean value) {
        preferences(context).edit().putBoolean("learn", value).apply();
    }

    static boolean trempEnabled(Context context) {
        return preferences(context).getBoolean("tremp", false);
    }

    static void trempEnabled(Context context, boolean value) {
        preferences(context).edit().putBoolean("tremp", value).apply();
    }

    static boolean useFootpaths(Context context) {
        return preferences(context).getBoolean("paths", true);
    }

    static void useFootpaths(Context context, boolean value) {
        preferences(context).edit().putBoolean("paths", value).apply();
        DoorWalks.isAllowed = value;
        if (!value) {
            DoorWalks.clear();
        }
    }

    static boolean trempExplained(Context context) {
        return preferences(context).getBoolean("trempTold", false);
    }

    static void trempExplained(Context context, boolean value) {
        preferences(context).edit().putBoolean("trempTold", value).apply();
    }

    /** 0 is lines, 1 is stops. */
    static int browseTab(Context context) {
        return preferences(context).getInt("page", 1);
    }

    static void browseTab(Context context, int value) {
        preferences(context).edit().putInt("page", value).apply();
    }

    /** The ride in progress, encoded by {@link TripCodec}. */
    static String savedRide(Context context) {
        return preferences(context).getString("ride", "");
    }

    static void savedRide(Context context, String value) {
        SharedPreferences.Editor editor = preferences(context).edit().putString("ride", value);
        if (value.length() == 0) {
            editor.remove("rideat").remove("rideend").remove("ridecar");
        }
        editor.commit();
    }

    /** Progress as written by {@link GuideService}. */
    static String rideProgress(Context context) {
        return preferences(context).getString("rideat", "");
    }

    static void rideProgress(Context context, String value, long end) {
        preferences(context)
                .edit()
                .putString("rideat", value)
                .putLong("rideend", end)
                .commit();
    }

    /** What is known about the car on a ride, as written by {@link GuideService}. */
    static String carProgress(Context context) {
        return preferences(context).getString("ridecar", "");
    }

    static void carProgress(Context context, String value) {
        if (!value.equals(carProgress(context))) {
            preferences(context).edit().putString("ridecar", value).commit();
        }
    }

    static long rideExpiresAt(Context context) {
        return preferences(context).getLong("rideend", 0);
    }

    /** The hours last chosen for the best time to leave, or null. The day isn't kept. */
    static TimeRange lastRange(Context context) {
        int to = preferences(context).getInt("rangeTo", 0);
        return to == 0 ? null : new TimeRange(0, preferences(context).getInt("rangeFrom", 0), to);
    }

    static void lastRange(Context context, TimeRange range) {
        preferences(context)
                .edit()
                .putInt("rangeFrom", range.from / RangeChoice.STEP * RangeChoice.STEP)
                .putInt("rangeTo", range.to)
                .apply();
    }

    /** The weekdays last chosen for the best time to leave, one bit each from Sunday. At first Sunday to Thursday. */
    static int lastWeekdays(Context context) {
        return preferences(context).getInt("rangeDays", 0b11111);
    }

    static void lastWeekdays(Context context, int[] days) {
        int weekdays = 0;
        for (int day : days) {
            weekdays |= 1 << IsraelTime.weekday(day);
        }
        preferences(context).edit().putInt("rangeDays", weekdays).apply();
    }

    static int alertMinutes(Context context) {
        return preferences(context).getInt("early", 120);
    }

    static void alertMinutes(Context context, int value) {
        preferences(context).edit().putInt("early", value).apply();
    }

    /** The trip a leave alert is set for, encoded by {@link TripCodec}, or empty. */
    static String leaveAlert(Context context) {
        return preferences(context).getString("leave", "");
    }

    static void leaveAlert(Context context, String value) {
        preferences(context).edit().putString("leave", value).apply();
    }

    static boolean lastWayHomeOn(Context context) {
        return preferences(context).getBoolean("homeOn", false) && home(context) != null;
    }

    static void lastWayHomeOn(Context context, boolean value) {
        preferences(context).edit().putBoolean("homeOn", value).apply();
    }

    static Place home(Context context) {
        return placeAt(context, "home");
    }

    static void home(Context context, Place place) {
        placeAt(context, "home", place);
    }

    static Place homeFrom(Context context) {
        Place place = placeAt(context, "homeFrom");
        return place == null ? Place.currentLocation() : place;
    }

    static void homeFrom(Context context, Place place) {
        placeAt(context, "homeFrom", place);
    }

    static int lastWayHomeLead(Context context) {
        return preferences(context).getInt("homeLead", 60);
    }

    static void lastWayHomeLead(Context context, int value) {
        preferences(context).edit().putInt("homeLead", value).apply();
    }

    static long lastWayHomeToldAt(Context context) {
        return preferences(context).getLong("homeTold", 0);
    }

    static void lastWayHomeToldAt(Context context, long value) {
        preferences(context).edit().putLong("homeTold", value).apply();
    }

    static double[] lastLocation(Context context) {
        String saved = preferences(context).getString("spot", "");
        if (saved.length() == 0) {
            return null;
        }
        String[] parts = saved.split(" ");
        return new double[] {Double.parseDouble(parts[0]), Double.parseDouble(parts[1])};
    }

    static void lastLocation(Context context, double lat, double lon) {
        preferences(context).edit().putString("spot", lat + " " + lon).apply();
    }

    private static Place placeAt(Context context, String key) {
        String saved = preferences(context).getString(key, "");
        if (saved.length() == 0) {
            return null;
        }
        try {
            return Place.fromJson(new JSONObject(saved));
        } catch (JSONException e) {
            return null;
        }
    }

    private static void placeAt(Context context, String key, Place place) {
        try {
            preferences(context)
                    .edit()
                    .putString(key, place == null ? "" : place.toJson().toString())
                    .apply();
        } catch (JSONException e) {
            // Places always have coordinates.
        }
    }

    /** Key of the line a widget is limited to, or empty for all lines. */
    static String widgetLineKey(Context context, int id) {
        return preferences(context).getString("widgetline_" + id, "");
    }

    static void widgetLineKey(Context context, int id, String key) {
        if (key.length() == 0) {
            preferences(context).edit().remove("widgetline_" + id).apply();
        } else {
            preferences(context).edit().putString("widgetline_" + id, key).apply();
        }
    }

    static int widgetStopCode(Context context, int id) {
        return preferences(context).getInt("widget_" + id, 0);
    }

    static void widgetStopCode(Context context, int id, int code) {
        if (code == 0) {
            preferences(context).edit().remove("widget_" + id).apply();
        } else {
            preferences(context).edit().putInt("widget_" + id, code).apply();
        }
    }

    static long timetableCheckedAt(Context context) {
        return preferences(context).getLong("checked", 0);
    }

    static void timetableCheckedAt(Context context, long value) {
        preferences(context).edit().putLong("checked", value).apply();
    }

    static Planner.Options options(Context context) {
        Planner.Options options = new Planner.Options();
        options.maxWalk = maxWalk(context);
        options.changeSeconds = changeSeconds(context);
        options.trains = useTrains(context);
        options.speed = new double[] {0.95, 1.25, 1.6}[walkingPace(context)];
        options.aim = aim(context);
        options.fareProfile = fareProfile(context);
        return options;
    }

    private static List<Place> places(Context context, String key) {
        List<Place> places = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(preferences(context).getString(key, "[]"));
            for (int i = 0; i < array.length(); i++) {
                places.add(Place.fromJson(array.getJSONObject(i)));
            }
        } catch (JSONException e) {
            places.clear();
        }
        return places;
    }

    private static void places(Context context, String key, List<Place> places) {
        JSONArray array = new JSONArray();
        try {
            for (Place place : places) {
                array.put(place.toJson());
            }
        } catch (JSONException e) {
            return;
        }
        preferences(context).edit().putString(key, array.toString()).apply();
    }

    static List<Place> savedPlaces(Context context) {
        return places(context, "saved");
    }

    static void savePlace(Context context, Place place) {
        List<Place> places = savedPlaces(context);
        for (int i = places.size() - 1; i >= 0; i--) {
            if (places.get(i).same(place)) {
                places.remove(i);
            }
        }
        places.add(place);
        places(context, "saved", places);
    }

    static void removePlace(Context context, Place place) {
        List<Place> places = savedPlaces(context);
        for (int i = places.size() - 1; i >= 0; i--) {
            if (places.get(i).same(place)) {
                places.remove(i);
            }
        }
        places(context, "saved", places);
    }

    static List<Place> recentPlaces(Context context) {
        return places(context, "recent");
    }

    static void addRecent(Context context, Place place) {
        if (place.isCurrentLocation) {
            return;
        }
        for (Place savedPlace : savedPlaces(context)) {
            if (savedPlace.same(place)) {
                return;
            }
        }
        List<Place> places = recentPlaces(context);
        for (int i = places.size() - 1; i >= 0; i--) {
            if (places.get(i).same(place)) {
                places.remove(i);
            }
        }
        places.add(0, place);
        while (places.size() > 8) {
            places.remove(places.size() - 1);
        }
        places(context, "recent", places);
    }

    static void clearRecent(Context context) {
        preferences(context).edit().remove("recent").remove("star_lately").apply();
    }

    static List<String> stars(Context context, String kind) {
        List<String> ids = new ArrayList<>();
        for (String id : preferences(context).getString("star_" + kind, "").split("\n")) {
            if (id.length() > 0) {
                ids.add(id);
            }
        }
        return ids;
    }

    static List<String> recentLines(Context context) {
        return stars(context, "lately");
    }

    static void recentLines(Context context, String id) {
        List<String> ids = recentLines(context);
        ids.remove(id);
        ids.add(0, id);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < ids.size() && i < 5; i++) {
            text.append(ids.get(i)).append('\n');
        }
        preferences(context).edit().putString("star_lately", text.toString()).apply();
    }

    static boolean starred(Context context, String kind, String id) {
        return stars(context, kind).contains(id);
    }

    static void setStarred(Context context, String kind, String id, boolean on) {
        List<String> ids = stars(context, kind);
        ids.remove(id);
        if (on) {
            ids.add(id);
        }
        StringBuilder joined = new StringBuilder();
        for (String other : ids) {
            joined.append(other).append('\n');
        }
        preferences(context).edit().putString("star_" + kind, joined.toString()).apply();
    }
}

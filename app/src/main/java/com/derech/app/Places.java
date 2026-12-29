package com.derech.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.location.Address;
import android.location.Geocoder;
import android.net.Uri;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Looks up addresses with the device's geocoder, which needs a connection. */
@SuppressWarnings("deprecation")
final class Places {
    private static final double SOUTH = 29.4;
    private static final double WEST = 34.2;
    private static final double NORTH = 33.4;
    private static final double EAST = 35.9;

    private static Geocoder geocoder(Context context) {
        return new Geocoder(context, Names.hebrew ? new Locale("iw", "IL") : Locale.ENGLISH);
    }

    static boolean isInIsrael(double lat, double lon) {
        return lat > SOUTH && lat < NORTH && lon > WEST && lon < EAST;
    }

    /** Returns nothing if there is no connection. */
    static List<Prefs.Place> find(Context context, String query) {
        List<Prefs.Place> results = new ArrayList<>();
        if (!Geocoder.isPresent()) {
            return results;
        }
        try {
            List<Address> addresses = geocoder(context).getFromLocationName(query, 6, SOUTH, WEST, NORTH, EAST);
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

    /** Shows a point in the user's map app. Derech opens such links too, so it is left out. */
    static void openInMaps(Context context, double lat, double lon) {
        Uri point = Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f", lat, lon, lat, lon));
        context.startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW, point), null)
                .putExtra(
                        Intent.EXTRA_EXCLUDE_COMPONENTS,
                        new ComponentName[] {new ComponentName(context, ShareActivity.class)}));
    }

    /** The address at a point, or the closest stop if there is no connection. */
    static String nameOf(Context context, Lines lines, double lat, double lon) {
        try {
            List<Address> addresses = Geocoder.isPresent() ? geocoder(context).getFromLocation(lat, lon, 1) : null;
            if (addresses != null && !addresses.isEmpty() && addresses.get(0).getMaxAddressLineIndex() >= 0) {
                String name = addresses.get(0).getAddressLine(0);
                int suffix = name.lastIndexOf(", Israel");
                return suffix > 0 ? name.substring(0, suffix) : name;
            }
        } catch (IOException e) {
            // Offline.
        } catch (RuntimeException e) {
            // As above.
        }
        int[] closest = lines.closestStops(lat, lon, 1);
        return closest.length > 0 && closest[1] < 1000
                ? "Near " + Names.stopWithCode(lines.timetable, closest[0])
                : "Point on the map";
    }
}

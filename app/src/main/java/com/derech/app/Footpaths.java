package com.derech.app;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Walking routes between pairs of stops, from FOSSGIS's OpenStreetMap routing server.
 *
 * <p>Each pair is requested once and cached on the device. The walks to the first stop and from the last
 * one are in {@link DoorWalks}. Until a route is known, walks use a straight-line estimate.
 */
final class Footpaths {
    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    static final int MAX_KEPT = 3000;
    static final int KEEP_DAYS = 180;
    static final int MIN_METRES = 40;
    private static final int MOST_DOOR_PATHS = 40;
    // About a minute on foot.
    static final int SHORT_WALK = 80;

    private static final Map<Long, Path> PATHS = new HashMap<>();
    // The way between a door and a stop, only to draw it.
    private static final Map<String, Path> DOOR_PATHS = new LinkedHashMap<>();
    private static File file;

    static final class Path {
        int metres;
        int[] points;
        int fetchedDay;
    }

    private static long key(int stop, int other) {
        return (long) Math.min(stop, other) << 32 | Math.max(stop, other);
    }

    static synchronized void load(File stored) {
        if (stored.equals(file)) {
            return;
        }
        file = stored;
        PATHS.clear();
        DOOR_PATHS.clear();
        if (!stored.exists()) {
            return;
        }
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(stored)));
            try {
                if (in.readInt() != 0x50415448) {
                    return;
                }
                for (int remaining = in.readInt(); remaining > 0; remaining--) {
                    long pair = in.readLong();
                    Path path = new Path();
                    path.metres = in.readInt();
                    path.fetchedDay = in.readInt();
                    path.points = new int[in.readUnsignedShort()];
                    for (int i = 0; i < path.points.length; i++) {
                        path.points[i] = i < 2 ? in.readInt() : path.points[i - 2] + in.readShort();
                    }
                    PATHS.put(pair, path);
                }
            } finally {
                in.close();
            }
        } catch (IOException e) {
            PATHS.clear();
        }
    }

    private static void save() {
        if (file == null) {
            return;
        }
        try {
            File replacement = new File(file.getPath() + ".new");
            DataOutputStream output = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(replacement)));
            try {
                output.writeInt(0x50415448);
                output.writeInt(PATHS.size());
                for (Map.Entry<Long, Path> entry : PATHS.entrySet()) {
                    Path path = entry.getValue();
                    output.writeLong(entry.getKey());
                    output.writeInt(path.metres);
                    output.writeInt(path.fetchedDay);
                    output.writeShort(path.points.length);
                    for (int i = 0; i < path.points.length; i++) {
                        if (i < 2) {
                            output.writeInt(path.points[i]);
                        } else {
                            output.writeShort(path.points[i] - path.points[i - 2]);
                        }
                    }
                }
            } finally {
                output.close();
            }
            if (!replacement.renameTo(file)) {
                replacement.delete();
            }
        } catch (IOException e) {
            // Retried on a later request.
        }
    }

    /** Returns null if the path isn't known. */
    static synchronized Path get(Timetable timetable, int stop, int other) {
        return stop < 0 || other < 0 ? null : PATHS.get(key(timetable.stopCode[stop], timetable.stopCode[other]));
    }

    /** The path from one stop to another, or null. */
    static int[] pointsBetween(Timetable timetable, int stop, int other) {
        Path path = get(timetable, stop, other);
        if (path == null || path.points.length < 4) {
            return null;
        }
        if (timetable.stopCode[stop] <= timetable.stopCode[other]) {
            return path.points;
        }
        return reversed(path.points);
    }

    private static int[] reversed(int[] points) {
        int[] reversed = new int[points.length];
        for (int i = 0; i < reversed.length; i += 2) {
            reversed[i] = points[reversed.length - 2 - i];
            reversed[i + 1] = points[reversed.length - 1 - i];
        }
        return reversed;
    }

    /** The way of this walk from its start to its end, or null. */
    static int[] pointsOf(Timetable timetable, Trip.Leg leg, double[] ends) {
        if (leg.fromStop >= 0 && leg.toStop >= 0) {
            return pointsBetween(timetable, leg.fromStop, leg.toStop);
        }
        if (leg.fromStop < 0 && leg.toStop < 0) {
            return null;
        }
        Path path;
        synchronized (Footpaths.class) {
            path = DOOR_PATHS.get(doorKey(timetable, leg, ends));
        }
        if (path == null || path.points.length < 4) {
            return null;
        }
        // Kept as the way from the door.
        return leg.fromStop < 0 ? path.points : reversed(path.points);
    }

    private static int straightMetres(Timetable timetable, int stop, int other) {
        return (int) Math.hypot(
                timetable.stopX[stop] - timetable.stopX[other], timetable.stopY[stop] - timetable.stopY[other]);
    }

    /**
     * Requests the unknown walks between stops on these trips. Also asks for the way from the door and to
     * it, if {@code withDoors} or if their length is unknown. Blocks on the network. Returns true if
     * anything new arrived.
     */
    static boolean requestFor(Timetable timetable, List<Trip> trips, double[] ends, boolean withDoors, int limit) {
        int requests = 0;
        boolean isNew = false;
        boolean isNewBetweenStops = false;
        try {
            for (Trip trip : trips) {
                for (Trip.Leg leg : trip.legs) {
                    if (DoorWalks.isWaiting() || requests >= limit) {
                        return isNew;
                    }
                    if (!leg.walk || leg.fromStop < 0 && leg.toStop < 0) {
                        continue;
                    }
                    if (leg.fromStop < 0 || leg.toStop < 0) {
                        if (requestDoorPath(timetable, leg, ends, withDoors)) {
                            requests++;
                            isNew = true;
                        }
                    } else if (isWorthAsking(timetable, leg)) {
                        requests++;
                        requestPath(timetable, leg);
                        isNew = isNewBetweenStops = true;
                    }
                }
            }
        } catch (IOException e) {
            // The rest are asked for another time.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (isNewBetweenStops) {
                synchronized (Footpaths.class) {
                    save();
                }
            }
        }
        return isNew;
    }

    private static boolean isWorthAsking(Timetable timetable, Trip.Leg leg) {
        if (timetable.stopCode[leg.fromStop] == timetable.stopCode[leg.toStop]
                || straightMetres(timetable, leg.fromStop, leg.toStop) < MIN_METRES) {
            return false;
        }
        Path path = get(timetable, leg.fromStop, leg.toStop);
        return path == null || today() - path.fetchedDay >= KEEP_DAYS;
    }

    private static int today() {
        return (int) (System.currentTimeMillis() / 86400000L);
    }

    private static void requestPath(Timetable timetable, Trip.Leg leg) throws IOException, InterruptedException {
        boolean inOrder = timetable.stopCode[leg.fromStop] <= timetable.stopCode[leg.toStop];
        int lower = inOrder ? leg.fromStop : leg.toStop;
        int higher = inOrder ? leg.toStop : leg.fromStop;
        Path path = ask(placeOf(timetable, lower), placeOf(timetable, higher));
        synchronized (Footpaths.class) {
            if (PATHS.size() >= MAX_KEPT) {
                long oldest = 0;
                int oldestDay = Integer.MAX_VALUE;
                for (Map.Entry<Long, Path> entry : PATHS.entrySet()) {
                    if (entry.getValue().fetchedDay < oldestDay) {
                        oldestDay = entry.getValue().fetchedDay;
                        oldest = entry.getKey();
                    }
                }
                PATHS.remove(oldest);
            }
            PATHS.put(key(timetable.stopCode[lower], timetable.stopCode[higher]), path);
        }
    }

    private static boolean requestDoorPath(Timetable timetable, Trip.Leg leg, double[] ends, boolean withDoors)
            throws IOException, InterruptedException {
        int stop = leg.fromStop < 0 ? leg.toStop : leg.fromStop;
        double[] door = doorOf(leg, ends);
        double[] stopPlace = placeOf(timetable, stop);
        String key = doorKey(timetable, leg, ends);
        DoorWalks walks = DoorWalks.around(door);
        boolean isLengthKnown = walks != null && walks.metresTo(timetable.stopCode[stop]) != DoorWalks.UNKNOWN;
        synchronized (Footpaths.class) {
            if (DOOR_PATHS.containsKey(key)
                    || isLengthKnown && !withDoors
                    || RideGuide.metresBetween(door, stopPlace) < MIN_METRES) {
                return false;
            }
        }
        Path path = ask(door, stopPlace);
        synchronized (Footpaths.class) {
            if (DOOR_PATHS.size() >= MOST_DOOR_PATHS) {
                DOOR_PATHS.remove(DOOR_PATHS.keySet().iterator().next());
            }
            DOOR_PATHS.put(key, path);
        }
        if (path.metres > 0 && !isLengthKnown) {
            DoorWalks.learn(door[0], door[1], timetable.stopCode[stop], path.metres);
        }
        return true;
    }

    private static double[] doorOf(Trip.Leg leg, double[] ends) {
        return leg.fromStop < 0 ? new double[] {ends[0], ends[1]} : new double[] {ends[2], ends[3]};
    }

    private static double[] placeOf(Timetable timetable, int stop) {
        return new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6};
    }

    private static String doorKey(Timetable timetable, Trip.Leg leg, double[] ends) {
        double[] door = doorOf(leg, ends);
        int stop = leg.fromStop < 0 ? leg.toStop : leg.fromStop;
        return String.format(Locale.US, "%.4f,%.4f,%d", door[0], door[1], timetable.stopCode[stop]);
    }

    /** Returns a path with no length if there is no way. */
    private static Path ask(double[] from, double[] to) throws IOException, InterruptedException {
        String request = String.format(
                Locale.US,
                "route/v1/foot/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=polyline&steps=false&alternatives=false",
                from[1],
                from[0],
                to[1],
                to[0]);
        Path path = null;
        try {
            path = parse(WalkServer.ask(request), RideGuide.metresBetween(from, to));
        } catch (Http.HttpError e) {
            // This is how the server says that there is no route.
            if (e.code != 400) {
                throw e;
            }
        }
        if (path == null) {
            path = new Path();
            path.metres = -1;
            path.points = new int[0];
        }
        path.fetchedDay = today();
        return path;
    }

    /** Returns null if there is no path, or if it starts or ends too far from the stops. */
    static Path parse(byte[] json, int straight) throws IOException {
        Object answer = new JsonReader(new ByteArrayInputStream(json)).value();
        String code = JsonReader.string(answer, "code");
        if ("NoRoute".equals(code) || "NoSegment".equals(code)) {
            return null;
        }
        if (!"Ok".equals(code)) {
            throw new IOException("the walking server said " + code);
        }
        Object route = first(JsonReader.path(answer, "routes"));
        Object waypoints = JsonReader.path(answer, "waypoints");
        if (route == null || !(waypoints instanceof List) || ((List<?>) waypoints).size() < 2) {
            throw new IOException("not a route");
        }
        double fromSnap = JsonReader.decimal(((List<?>) waypoints).get(0), 0, "distance");
        double toSnap = JsonReader.decimal(((List<?>) waypoints).get(1), 0, "distance");
        double distance = JsonReader.decimal(route, -1, "distance");
        if (distance < 0) {
            throw new IOException("not a route");
        }
        if (fromSnap > 120 || toSnap > 120) {
            return null;
        }
        Path path = new Path();
        path.metres = (int) Math.round(Math.max(straight, distance + fromSnap + toSnap));
        if (path.metres > 20000) {
            return null;
        }
        path.points = decodePolyline(JsonReader.string(route, "geometry"));
        return path;
    }

    private static Object first(Object list) {
        return list instanceof List && !((List<?>) list).isEmpty() ? ((List<?>) list).get(0) : null;
    }

    /** Decodes Google's polyline format with five decimals. */
    static int[] decodePolyline(String encoded) {
        IntList out = new IntList(64);
        if (encoded == null) {
            return new int[0];
        }
        int lat = 0;
        int lo = 0;
        int at = 0;
        while (at < encoded.length() && out.size < 8000) {
            for (int k = 0; k < 2; k++) {
                int value = 0;
                int shift = 0;
                int chunk = 32;
                while (chunk >= 32 && at < encoded.length()) {
                    chunk = encoded.charAt(at++) - 63;
                    value |= (chunk & 31) << shift;
                    shift += 5;
                }
                value = (value >>> 1) ^ -(value & 1);
                if (k == 0) {
                    lat += value;
                } else {
                    lo += value;
                }
            }
            int points = out.size;
            if (points > 0
                    && (Math.abs(lat * 10 - out.items[points - 2]) > 32000
                            || Math.abs(lo * 10 - out.items[points - 1]) > 32000)) {
                return new int[0];
            }
            out.add(lat * 10);
            out.add(lo * 10);
        }
        return out.trim();
    }

    /** Replaces the estimated walks that searches use with known paths. */
    static void apply(Timetable timetable) {
        Map<Long, Path> all;
        synchronized (Footpaths.class) {
            all = new HashMap<>(PATHS);
        }
        if (all.isEmpty()) {
            return;
        }
        Map<Integer, List<Integer>> at = new HashMap<>();
        Set<Integer> codes = new HashSet<>();
        for (long pair : all.keySet()) {
            codes.add((int) (pair >> 32));
            codes.add((int) pair);
        }
        for (int stop = 0; stop < timetable.stopCount(); stop++) {
            if (codes.contains(timetable.stopCode[stop])) {
                List<Integer> list = at.get(timetable.stopCode[stop]);
                if (list == null) {
                    at.put(timetable.stopCode[stop], list = new ArrayList<>());
                }
                list.add(stop);
            }
        }
        Map<Long, Integer> known = new HashMap<>();
        for (Map.Entry<Long, Path> entry : all.entrySet()) {
            List<Integer> stopsA = at.get((int) (entry.getKey() >> 32));
            List<Integer> stopsB = at.get((int) (long) entry.getKey());
            if (entry.getValue().metres < 0 || stopsA == null || stopsB == null) {
                continue;
            }
            // Searches work in straight-line metres.
            int metres = (int) Math.min(65535, Math.round(entry.getValue().metres / Planner.DETOUR));
            for (int from : stopsA) {
                for (int to : stopsB) {
                    known.put((long) from << 32 | to, metres);
                    known.put((long) to << 32 | from, metres);
                }
            }
        }
        timetable.useFootpaths(known);
    }

    /** Updates the walks on an already planned trip with their real length. */
    static void applyToTrip(Timetable timetable, Planner.Options options, Trip trip, double[] ends) {
        for (Trip.Leg leg : trip.legs) {
            int metres = leg.walk ? metresOf(timetable, leg, ends) : DoorWalks.UNKNOWN;
            if (metres < 0) {
                continue;
            }
            long seconds = (long) (metres / options.speed);
            leg.metres = metres;
            if (leg.fromStop < 0 && leg.toStop >= 0) {
                // The bus sets when to leave.
                leg.from = leg.to - seconds;
            } else {
                leg.to = leg.from + seconds;
            }
        }
    }

    /** The real length of a walk, or a negative number if it isn't known. */
    private static int metresOf(Timetable timetable, Trip.Leg leg, double[] ends) {
        if (leg.fromStop >= 0 && leg.toStop >= 0) {
            Path path = get(timetable, leg.fromStop, leg.toStop);
            return path == null ? DoorWalks.UNKNOWN : path.metres;
        }
        if (ends == null) {
            return DoorWalks.UNKNOWN;
        }
        if (leg.fromStop < 0 && leg.toStop < 0) {
            return DoorWalks.metresBetween(
                    DoorWalks.known(),
                    Timetable.toX(ends[1]),
                    Timetable.toY(ends[0]),
                    Timetable.toX(ends[3]),
                    Timetable.toY(ends[2]));
        }
        DoorWalks door = DoorWalks.around(doorOf(leg, ends));
        return door == null
                ? DoorWalks.UNKNOWN
                : door.metresTo(timetable.stopCode[leg.fromStop < 0 ? leg.toStop : leg.fromStop]);
    }

    /** Whether the real length of this walk is known, and it isn't the one the trip was planned with. */
    static boolean isOutdated(Timetable timetable, Trip.Leg leg, double[] ends) {
        int metres = leg.walk ? metresOf(timetable, leg, ends) : DoorWalks.UNKNOWN;
        return metres >= 0 && Math.abs(metres - leg.metres) > MIN_METRES;
    }

    /** Whether the length of this walk is only a guess from the straight line. Very short walks don't count. */
    static boolean isGuess(Timetable timetable, Trip.Leg leg, double[] ends) {
        if (!leg.walk || leg.metres < SHORT_WALK) {
            return false;
        }
        int metres = metresOf(timetable, leg, ends);
        return metres < 0 || Math.abs(metres - leg.metres) > SHORT_WALK;
    }

    static boolean hasGuess(Timetable timetable, Trip trip, double[] ends) {
        for (Trip.Leg leg : trip.legs) {
            if (isGuess(timetable, leg, ends)) {
                return true;
            }
        }
        return false;
    }
}

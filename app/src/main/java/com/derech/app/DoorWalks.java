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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * How far each stop around a place is on foot. Searches use this for the walk to the first stop and from
 * the last one. A place is asked about once and kept on the phone. Where nothing is known, walks are
 * a guess from the straight line.
 */
final class DoorWalks {
    static final int UNKNOWN = -1;
    /** How long a search waits for the walking server before it goes on with what it has. */
    static final long PATIENCE_MILLIS = 6000;

    // A location moves by about this much while standing still.
    private static final int SAME_PLACE_METRES = 40;
    // Farther than this from any path on the map, the server's answer says little.
    private static final int MOST_OFF_ROAD = 120;
    private static final int LONGEST_WALK = 20000;
    private static final int MOST_KEPT = 40;
    private static final int MOST_REQUESTS = 4;
    private static final int FILE_MARK = 0x444f4f52;
    private static final DoorWalks[] NONE = {};

    /** Whether the user lets the app ask the walking server. */
    static volatile boolean isAllowed = true;

    // Newest first. Never changed in place, so a search can keep using the one it started with.
    private static volatile DoorWalks[] known = NONE;
    private static File file;
    // How many places fit in one request. The server's own limit isn't published.
    private static int mostPoints = 100;
    private static final AtomicInteger WAITING = new AtomicInteger();

    private final double lat;
    private final double lon;
    private final int x;
    private final int y;
    // How far out all stops were asked about, in metres.
    private int radius;
    private int day;
    private final Map<Integer, Integer> metresByStop = new HashMap<>();
    // Latitude, longitude and metres of other places within walking distance, or UNKNOWN metres if the
    // server was asked and there is no way.
    private final List<double[]> places = new ArrayList<>();

    private DoorWalks(double lat, double lon) {
        this.lat = lat;
        this.lon = lon;
        x = Timetable.toX(lon);
        y = Timetable.toY(lat);
    }

    private DoorWalks copy() {
        DoorWalks copy = new DoorWalks(lat, lon);
        copy.radius = radius;
        copy.day = day;
        copy.metresByStop.putAll(metresByStop);
        copy.places.addAll(places);
        return copy;
    }

    /** The places whose walks are known. */
    static DoorWalks[] known() {
        return known;
    }

    /** Returns the known walks from a point, or null. */
    static DoorWalks around(DoorWalks[] known, int x, int y) {
        DoorWalks closest = null;
        double least = SAME_PLACE_METRES;
        for (DoorWalks door : known) {
            double distance = Math.hypot(door.x - x, door.y - y);
            if (distance <= least && (closest == null || distance < least)) {
                least = distance;
                closest = door;
            }
        }
        return closest;
    }

    static DoorWalks around(double[] place) {
        return place == null ? null : around(known, Timetable.toX(place[1]), Timetable.toY(place[0]));
    }

    /** The walk to a stop in metres, or {@link #UNKNOWN}. */
    int metresTo(int stopCode) {
        Integer metres = metresByStop.get(stopCode);
        return metres == null ? UNKNOWN : metres;
    }

    /** The walk to another place in metres, or {@link #UNKNOWN}. */
    int metresTo(int otherX, int otherY) {
        for (double[] place : places) {
            if (Math.hypot(Timetable.toX(place[1]) - otherX, Timetable.toY(place[0]) - otherY) <= SAME_PLACE_METRES) {
                return (int) place[2];
            }
        }
        return UNKNOWN;
    }

    /** Whether the server was asked about the walk between two places, even if it found none. */
    private static boolean wasAsked(DoorWalks door, double[] other) {
        DoorWalks otherDoor = around(other);
        return door.hasPlace(Timetable.toX(other[1]), Timetable.toY(other[0]))
                || otherDoor != null && otherDoor.hasPlace(door.x, door.y);
    }

    private boolean hasPlace(int otherX, int otherY) {
        for (double[] place : places) {
            if (Math.hypot(Timetable.toX(place[1]) - otherX, Timetable.toY(place[0]) - otherY) <= SAME_PLACE_METRES) {
                return true;
            }
        }
        return false;
    }

    /** The walk between two places in metres, or {@link #UNKNOWN}. */
    static int metresBetween(DoorWalks[] known, int x1, int y1, int x2, int y2) {
        DoorWalks first = around(known, x1, y1);
        int metres = first == null ? UNKNOWN : first.metresTo(x2, y2);
        if (metres == UNKNOWN) {
            DoorWalks second = around(known, x2, y2);
            metres = second == null ? UNKNOWN : second.metresTo(x1, y1);
        }
        return metres;
    }

    /** Remembers one walk, such as from the directions for a trip. */
    static void learn(double lat, double lon, int stopCode, int metres) {
        DoorWalks door = around(known, Timetable.toX(lon), Timetable.toY(lat));
        if (door != null && door.metresTo(stopCode) == metres) {
            return;
        }
        DoorWalks changed = door == null ? new DoorWalks(lat, lon) : door.copy();
        changed.day = today();
        changed.metresByStop.put(stopCode, metres);
        keep(changed);
    }

    /** Whether another request is waiting for the server. Walks between stops let it go first. */
    static boolean isWaiting() {
        return WAITING.get() > 0;
    }

    /**
     * Asks for the walks around these places, unless they are known. The answer is whether anything new
     * arrived.
     */
    static Future<Boolean> request(Timetable timetable, int radius, double[]... places) {
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            try {
                return askAround(timetable, radius, places);
            } finally {
                WAITING.decrementAndGet();
            }
        });
        WAITING.incrementAndGet();
        Footpaths.EXECUTOR.execute(task);
        return task;
    }

    /** Like {@link #request}, but waits for the answer for a few seconds. Call off the main thread. */
    static boolean prepare(Timetable timetable, int radius, double[]... places) {
        return isAllowed && await(request(timetable, radius, places));
    }

    static boolean await(Future<Boolean> request) {
        try {
            return request.get(PATIENCE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            // Unknown walks stay a guess.
        } catch (TimeoutException e) {
            // The answer is used once it comes.
        }
        return false;
    }

    private static boolean askAround(Timetable timetable, int radius, double[]... places) throws InterruptedException {
        boolean isNew = false;
        for (int i = 0; i < places.length; i++) {
            if (places[i] == null || !isAllowed) {
                continue;
            }
            DoorWalks door = around(places[i]);
            boolean isKnown = door != null && door.radius >= radius && today() - door.day < Footpaths.KEEP_DAYS;
            List<double[]> others = new ArrayList<>();
            for (double[] other : places) {
                if (other != null && other != places[i] && isWalkable(places[i], other)) {
                    others.add(other);
                    isKnown = isKnown && wasAsked(door, other);
                }
            }
            if (isKnown) {
                continue;
            }
            try {
                isNew |= askAround(timetable, radius, places[i], others);
            } catch (IOException e) {
                return isNew;
            }
        }
        return isNew;
    }

    private static boolean isWalkable(double[] from, double[] to) {
        return RideGuide.metresBetween(from, to) <= Planner.MOST_WALKING;
    }

    private static boolean askAround(Timetable timetable, int radius, double[] place, List<double[]> others)
            throws IOException, InterruptedException {
        IntList near = new IntList(256);
        timetable.stopsWithin(Timetable.toX(place[1]), Timetable.toY(place[0]), radius, near);
        List<Long> closestFirst = new ArrayList<>();
        for (int i = 0; i < near.size; i += 2) {
            if (timetable.isServed(near.items[i])) {
                closestFirst.add((long) near.items[i + 1] << 32 | near.items[i]);
            }
        }
        Collections.sort(closestFirst);
        DoorWalks door = new DoorWalks(place[0], place[1]);
        door.radius = radius;
        door.day = today();
        int asked = 0;
        for (int requests = 0; requests < MOST_REQUESTS && asked < closestFirst.size() + others.size(); requests++) {
            int count = Math.min(mostPoints - 1, closestFirst.size() + others.size() - asked);
            double[][] targets = new double[count][];
            for (int i = 0; i < count; i++) {
                int index = asked + i - others.size();
                int stop = index < 0 ? -1 : (int) (long) closestFirst.get(index);
                targets[i] = index < 0
                        ? others.get(asked + i)
                        : new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6};
            }
            int[] metres;
            try {
                metres = parse(WalkServer.ask(tableRequest(place, targets)), place, targets);
            } catch (Http.HttpError e) {
                if (e.code == 400 && mostPoints > 25) {
                    // Too many places at once.
                    mostPoints /= 2;
                    continue;
                }
                throw e;
            } catch (IOException e) {
                if (asked > 0) {
                    // The closest stops matter most. Without the radius, the rest is asked for next time.
                    door.radius = 0;
                    keep(door);
                }
                throw e;
            }
            for (int i = 0; i < count; i++) {
                int index = asked + i - others.size();
                if (index < 0) {
                    door.places.add(new double[] {targets[i][0], targets[i][1], metres[i]});
                } else if (metres[i] != UNKNOWN) {
                    door.metresByStop.put(timetable.stopCode[(int) (long) closestFirst.get(index)], metres[i]);
                }
            }
            asked += count;
        }
        keep(door);
        return true;
    }

    /** Asks only for the way from the first place to each of the others. */
    static String tableRequest(double[] from, double[][] targets) {
        StringBuilder request = new StringBuilder("table/v1/foot/");
        request.append(String.format(Locale.US, "%.5f,%.5f", from[1], from[0]));
        for (double[] target : targets) {
            request.append(String.format(Locale.US, ";%.5f,%.5f", target[1], target[0]));
        }
        return request.append("?sources=0&annotations=distance&generate_hints=false")
                .toString();
    }

    /** Returns the metres to each target, or {@link #UNKNOWN} where there is no way or no path nearby. */
    static int[] parse(byte[] json, double[] from, double[][] targets) throws IOException {
        Object answer = new JsonReader(new ByteArrayInputStream(json)).value();
        Object row = item(JsonReader.path(answer, "distances"), 0);
        Object source = item(JsonReader.path(answer, "sources"), 0);
        Object destinations = JsonReader.path(answer, "destinations");
        if (!"Ok".equals(JsonReader.string(answer, "code"))
                || !(row instanceof List)
                || ((List<?>) row).size() != targets.length + 1
                || !(destinations instanceof List)
                || ((List<?>) destinations).size() != targets.length + 1) {
            throw new IOException("not a table of walks");
        }
        int[] metres = new int[targets.length];
        Arrays.fill(metres, UNKNOWN);
        // The server measures from the closest path, so add the way to it.
        double toPath = JsonReader.decimal(source, 0, "distance");
        for (int i = 0; i < targets.length && toPath <= MOST_OFF_ROAD; i++) {
            double fromPath = JsonReader.decimal(item(destinations, i + 1), 0, "distance");
            double length = JsonReader.decimal(item(row, i + 1), -1);
            double total = toPath + length + fromPath;
            if (length >= 0 && fromPath <= MOST_OFF_ROAD && total <= LONGEST_WALK) {
                metres[i] = (int) Math.round(Math.max(total, RideGuide.metresBetween(from, targets[i])));
            }
        }
        return metres;
    }

    private static Object item(Object list, int index) {
        return list instanceof List && index < ((List<?>) list).size() ? ((List<?>) list).get(index) : null;
    }

    private static int today() {
        return (int) (System.currentTimeMillis() / 86400000L);
    }

    private static synchronized void keep(DoorWalks door) {
        List<DoorWalks> kept = new ArrayList<>();
        kept.add(door);
        for (DoorWalks other : known) {
            boolean isSame = Math.hypot(other.x - door.x, other.y - door.y) <= SAME_PLACE_METRES;
            if (!isSame && kept.size() < MOST_KEPT) {
                kept.add(other);
            }
        }
        known = kept.toArray(NONE);
        save();
    }

    /** Forgets every place, as when the user turns real walking paths off. */
    static synchronized void clear() {
        known = NONE;
        if (file != null) {
            file.delete();
        }
    }

    static synchronized void load(File stored) {
        if (stored.equals(file)) {
            return;
        }
        file = stored;
        known = NONE;
        if (!stored.exists()) {
            return;
        }
        List<DoorWalks> read = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(stored)))) {
            if (in.readInt() != FILE_MARK) {
                return;
            }
            for (int remaining = in.readInt(); remaining > 0; remaining--) {
                DoorWalks door = new DoorWalks(in.readDouble(), in.readDouble());
                door.radius = in.readInt();
                door.day = in.readInt();
                for (int stops = in.readInt(); stops > 0; stops--) {
                    door.metresByStop.put(in.readInt(), in.readInt());
                }
                for (int places = in.readInt(); places > 0; places--) {
                    door.places.add(new double[] {in.readDouble(), in.readDouble(), in.readInt()});
                }
                read.add(door);
            }
            known = read.toArray(NONE);
        } catch (IOException e) {
            stored.delete();
        }
    }

    private static void save() {
        if (file == null) {
            return;
        }
        File replacement = new File(file.getPath() + ".new");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(replacement)))) {
            out.writeInt(FILE_MARK);
            out.writeInt(known.length);
            for (DoorWalks door : known) {
                out.writeDouble(door.lat);
                out.writeDouble(door.lon);
                out.writeInt(door.radius);
                out.writeInt(door.day);
                out.writeInt(door.metresByStop.size());
                for (Map.Entry<Integer, Integer> entry : door.metresByStop.entrySet()) {
                    out.writeInt(entry.getKey());
                    out.writeInt(entry.getValue());
                }
                out.writeInt(door.places.size());
                for (double[] place : door.places) {
                    out.writeDouble(place[0]);
                    out.writeDouble(place[1]);
                    out.writeInt((int) place[2]);
                }
            }
        } catch (IOException e) {
            replacement.delete();
            return;
        }
        if (!replacement.renameTo(file)) {
            replacement.delete();
        }
    }
}

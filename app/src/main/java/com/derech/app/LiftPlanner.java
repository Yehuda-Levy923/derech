package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds where to get into a car and where to get out so as to arrive soonest, with buses or a walk
 * before and after. Driving times come from {@link Roads}.
 */
final class LiftPlanner {
    /** Shorter rides aren't worth it. */
    static final int SHORTEST_RIDE = 180;
    /** How long before the driver sets off it can make sense to leave. */
    private static final int EARLIEST_START = 4 * 3600;

    private static final int SAME_PLACE_METRES = 150;
    private static final int OTHER_PLACE_METRES = 1500;
    /** How much worse the second and third choice can be. */
    private static final int WORTH_SHOWING = 2700;
    // How much later the car can be at the last stop if nothing depends on it.
    private static final int SLACK = 60;
    // Getting out at the destination is worth this much of a later arrival.
    private static final int DOOR_TO_DOOR = 120;
    // The bus graph makes crossing the road look easy, so count a short detour for more.
    private static final int CROSSING_SECONDS = 60;
    private static final int CROSSING_WEIGHT = 3;

    private final Timetable timetable;
    private final Planner planner;
    private final double[] from;
    private final double[] driverStart;
    private final double[] driverGoal;
    private final double[] to;
    private final int detour;

    private int[] fromStart;
    private int[] toGoal;
    private int directDrive;

    /** One way to use the ride. */
    static final class Lift {
        /** The way to the car, or null to get in where the trip starts. */
        Trip before;

        int meetAt = -1;
        long meetBy;
        long carAt;
        /** Where to get out, or -1 at the destination. */
        int stop = -1;

        int driveSeconds;
        long arriveAtStop;
        int detourSeconds;
        long leaveAt;
        /** The way on from there, or null if the ride goes all the way. */
        Trip trip;

        private long arrival;

        long arrive() {
            return trip == null ? arrival : trip.arrival();
        }
    }

    /**
     * @param driverStart where the driver sets off, or null if they start together
     * @param detour seconds the driver is willing to add
     */
    LiftPlanner(
            Timetable timetable,
            Planner planner,
            double[] from,
            double[] driverStart,
            double[] driverGoal,
            double[] to,
            int detour) {
        this.timetable = timetable;
        this.planner = planner;
        this.from = from;
        this.driverStart = startsTogether(from, driverStart) ? null : driverStart;
        this.driverGoal = driverGoal;
        this.to = to;
        this.detour = detour;
    }

    static boolean startsTogether(double[] from, double[] driverStart) {
        return driverStart == null || RideGuide.metresBetween(from, driverStart) <= SAME_PLACE_METRES;
    }

    /** From when on it makes sense to leave for a driver who sets off at a time. */
    static long earliestStart(long canLeaveAt, long driverLeavesAt) {
        return Math.max(canLeaveAt, driverLeavesAt - EARLIEST_START);
    }

    /** Margin for traffic: 15% of the drive, between 5 and 15 minutes. */
    static int spareSeconds(long drive) {
        return (int) Math.max(300, Math.min(900, drive * 15 / 100));
    }

    private boolean prepare(double[] start) {
        fromStart = Roads.drives(timetable, start, false);
        toGoal = Roads.drives(timetable, driverGoal, true);
        directDrive = Roads.secondsAt(timetable, fromStart, driverGoal);
        return directDrive < Roads.UNREACHABLE;
    }

    /**
     * Up to three places to get out when starting together, best first.
     *
     * <p>If {@code arriveBy} is false, {@code when} is the departure time and the soonest arrival
     * comes first. Otherwise it is the arrival time, and the latest departure comes first.
     */
    List<Lift> startingTogether(long when, boolean arriveBy, long now) {
        List<Lift> found = new ArrayList<>();
        if (!prepare(from)) {
            return found;
        }
        Lift allTheWay = allTheWay(when, arriveBy, now);
        boolean[] excluded = new boolean[timetable.stopCount()];
        for (int round = 0; round < 3; round++) {
            IntList candidates = new IntList(1024);
            for (int i = 0; i < excluded.length; i++) {
                if (!excluded[i] && timetable.isServed(i) && fromStart[i] + toGoal[i] <= directDrive + detour) {
                    candidates.add(i);
                }
            }
            if (candidates.size == 0) {
                break;
            }
            int[] stops = candidates.trim();
            long leave = when;
            if (arriveBy) {
                int[] secs = new int[stops.length];
                for (int i = 0; i < secs.length; i++) {
                    secs[i] = fromStart[stops[i]] + spareSeconds(fromStart[stops[i]]);
                }
                long[] latest = planner.latestDeparture(stops, secs, to[0], to[1], when, now);
                if (latest == null) {
                    break;
                }
                stops = new int[] {stops[(int) latest[0]]};
                leave = latest[1];
            }
            long[] times = new long[stops.length];
            for (int i = 0; i < times.length; i++) {
                times[i] = leave + fromStart[stops[i]] + spareSeconds(fromStart[stops[i]]);
            }
            Trip trip = planner.onward(stops, times, to[0], to[1], 0);
            if (trip == null) {
                break;
            }
            Lift lift = new Lift();
            lift.stop = trip.startStop;
            lift.leaveAt = leave;
            lift.carAt = leave;
            lift.driveSeconds = fromStart[lift.stop];
            lift.arriveAtStop = leave + lift.driveSeconds;
            lift.trip = trip;
            lift.detourSeconds = Math.max(0, fromStart[lift.stop] + toGoal[lift.stop] - directDrive);
            if (!found.isEmpty()
                    && (arriveBy
                            ? lift.leaveAt < found.get(0).leaveAt - WORTH_SHOWING
                            : lift.arrive() > found.get(0).arrive() + WORTH_SHOWING)) {
                break;
            }
            if (allTheWay != null
                    && (arriveBy
                            ? allTheWay.leaveAt + DOOR_TO_DOOR >= lift.leaveAt
                            : allTheWay.arrive() - DOOR_TO_DOOR <= lift.arrive())) {
                break;
            }
            found.add(lift);
            exclude(excluded, timetable.stopX[lift.stop], timetable.stopY[lift.stop]);
        }
        if (allTheWay != null && found.size() < 3) {
            found.add(allTheWay);
        }
        return found;
    }

    private Lift allTheWay(long when, boolean arriveBy, long now) {
        int drive = Roads.secondsAt(timetable, fromStart, to);
        int toEnd = Roads.secondsAt(timetable, toGoal, to);
        if (drive + toEnd > directDrive + detour) {
            return null;
        }
        Lift lift = new Lift();
        lift.leaveAt = arriveBy ? when - drive - spareSeconds(drive) : when;
        lift.carAt = lift.leaveAt;
        lift.driveSeconds = drive;
        lift.arriveAtStop = lift.leaveAt + drive;
        lift.detourSeconds = Math.max(0, drive + toEnd - directDrive);
        lift.arrival = lift.arriveAtStop + spareSeconds(drive);
        return lift.leaveAt < now ? null : lift;
    }

    private void exclude(boolean[] excluded, int x, int y) {
        IntList near = new IntList(512);
        timetable.stopsWithin(x, y, OTHER_PLACE_METRES, near);
        for (int i = 0; i < near.size; i += 2) {
            excluded[near.items[i]] = true;
        }
    }

    /**
     * Up to three ways to join a driver who starts elsewhere, best first. The soonest arrival counts,
     * then leaving late.
     *
     * @param leaves when the driver sets off
     * @param earliest from when on the user can leave
     */
    List<Lift> joining(long leaves, long earliest) {
        List<Lift> found = new ArrayList<>();
        if (!prepare(driverStart)) {
            return found;
        }
        Joining joining = new Joining(leaves, earliest);
        int n = timetable.stopCount();
        int driveOn = Roads.secondsAt(timetable, joining.ride, to);
        int toEnd = Roads.secondsAt(timetable, toGoal, to);
        long allTheWay =
                driveOn + toEnd <= directDrive + detour ? leaves + driveOn + spareSeconds(driveOn) : Long.MAX_VALUE;
        boolean[] excluded = new boolean[n];
        for (int round = 0; round < 3 && found.size() < 3; round++) {
            Trip trip = joining.onward(excluded);
            if (trip != null && allTheWay - DOOR_TO_DOOR <= trip.arrival()) {
                trip = null;
            }
            long arrival = trip == null ? allTheWay : trip.arrival();
            if (arrival == Long.MAX_VALUE
                    || !found.isEmpty() && arrival > found.get(0).arrive() + WORTH_SHOWING) {
                break;
            }
            Lift lift = joining.pickUp(trip, null);
            if (lift != null) {
                found.add(lift);
            }
            if (lift != null && round == 0) {
                boolean[] tooClose = new boolean[n];
                exclude(
                        tooClose,
                        lift.meetAt < 0 ? Timetable.toX(from[1]) : timetable.stopX[lift.meetAt],
                        lift.meetAt < 0 ? Timetable.toY(from[0]) : timetable.stopY[lift.meetAt]);
                Lift elsewhere = joining.pickUp(trip, tooClose);
                if (elsewhere != null && elsewhere.leaveAt >= lift.leaveAt - WORTH_SHOWING) {
                    found.add(elsewhere);
                }
            }
            if (trip == null) {
                break;
            }
            exclude(excluded, timetable.stopX[trip.startStop], timetable.stopY[trip.startStop]);
        }
        return found;
    }

    /** Times here are in seconds since the driver sets off. */
    private final class Joining {
        private final long leaves;
        private final long earliest;
        // Whether the user can be at each stop in time.
        private final boolean[] canMeet;
        private final int atDoor;
        /** When the car can be at each stop with the user in it. */
        final int[] ride;

        Joining(long leaves, long earliest) {
            this.leaves = leaves;
            this.earliest = earliest;
            int n = timetable.stopCount();
            canMeet = new boolean[n];
            int[] joinedAt = new int[n + 1];
            Arrays.fill(joinedAt, Roads.UNREACHABLE);
            long[] arrivals = planner.arrivals(from[0], from[1], earliest, leaves + directDrive + detour);
            for (int i = 0; i < n; i++) {
                canMeet[i] = timetable.isServed(i)
                        && fromStart[i] + toGoal[i] <= directDrive + detour
                        && arrivals[i] <= meetBy(fromStart[i]);
                joinedAt[i] = canMeet[i] ? fromStart[i] : Roads.UNREACHABLE;
            }
            int door = Roads.secondsAt(timetable, fromStart, from);
            atDoor =
                    leaves + door >= earliest && door + Roads.secondsAt(timetable, toGoal, from) <= directDrive + detour
                            ? door
                            : Roads.UNREACHABLE;
            joinedAt[n] = atDoor;
            ride = Roads.rides(timetable, joinedAt, from, SHORTEST_RIDE);
        }

        private long meetBy(int drive) {
            return leaves + drive - spareSeconds(drive);
        }

        /** The best way on from anywhere the car can bring the user, or null. */
        Trip onward(boolean[] excluded) {
            IntList candidates = new IntList(1024);
            for (int i = 0; i < excluded.length; i++) {
                if (!excluded[i] && timetable.isServed(i) && ride[i] + toGoal[i] <= directDrive + detour) {
                    candidates.add(i);
                }
            }
            if (candidates.size == 0) {
                return null;
            }
            int[] stops = candidates.trim();
            long[] times = new long[stops.length];
            for (int i = 0; i < times.length; i++) {
                int drive = ride[stops[i]];
                times[i] = leaves + drive + spareSeconds(drive);
            }
            return planner.onward(stops, times, to[0], to[1], 0);
        }

        /**
         * Chooses where to get in.
         *
         * @param trip the way on after the ride, or null if it goes all the way
         * @param excluded stops not to get in at, which also rules out the start, or null
         */
        Lift pickUp(Trip trip, boolean[] excluded) {
            int stop = trip == null ? -1 : trip.startStop;
            int[] toStop = trip == null ? Roads.drives(timetable, to, true) : Roads.drivesTo(timetable, stop);
            int toEnd = trip == null ? Roads.secondsAt(timetable, toGoal, to) : toGoal[stop];
            int soonest = trip == null ? Roads.secondsAt(timetable, ride, to) : ride[stop];
            int latest = soonest + SLACK;
            List<Trip.Leg> rides = trip == null ? new ArrayList<>() : trip.rides();
            if (!rides.isEmpty()) {
                // There may be time to spare before the bus.
                Trip.Leg first = trip.legs.get(0);
                long ready = rides.get(0).from - (first.walk ? first.seconds() : 0) - leaves;
                latest = (int) Math.max(soonest, ready - spareSeconds(ready));
            }
            int byEnd = Math.min(latest, directDrive + detour - toEnd);
            boolean[] isPossible = new boolean[canMeet.length];
            IntList stops = new IntList(1024);
            for (int i = 0; i < canMeet.length; i++) {
                isPossible[i] = canMeet[i]
                        && (excluded == null || !excluded[i])
                        && toStop[i] >= SHORTEST_RIDE
                        && fromStart[i] + toStop[i] <= byEnd;
                if (isPossible[i]) {
                    stops.add(i);
                }
            }
            int shortest = directDrive - toEnd;
            Trip before = stops.size == 0 ? null : wayTo(stops.trim(), toStop, shortest);
            if (before != null && before.rideCount() > 0) {
                meetOnTheWay(before, isPossible, toStop, shortest);
            }
            int fromDoor = Roads.secondsAt(timetable, toStop, from);
            boolean isDoorPossible = excluded == null
                    && atDoor < Roads.UNREACHABLE
                    && fromDoor >= SHORTEST_RIDE
                    && atDoor + fromDoor <= byEnd;
            if (before == null && !isDoorPossible) {
                return null;
            }
            Lift lift = new Lift();
            int joined = atDoor;
            int drive = fromDoor;
            if (before != null) {
                int meetAt = before.legs.get(before.legs.size() - 1).toStop;
                long doorLeaves = leaves + atDoor - costOf(atDoor + fromDoor - shortest);
                if (!isDoorPossible
                        || before.departure() - Planner.SMALL_CHANGE_COST * before.rideCount() > doorLeaves) {
                    lift.before = before;
                    lift.meetAt = meetAt;
                    joined = fromStart[meetAt];
                    drive = toStop[meetAt];
                }
            }
            lift.carAt = leaves + joined;
            lift.meetBy = lift.before == null ? lift.carAt : meetBy(joined);
            lift.leaveAt = lift.before == null ? lift.carAt : lift.before.departure();
            lift.stop = stop;
            lift.driveSeconds = drive;
            lift.arriveAtStop = lift.carAt + drive;
            lift.detourSeconds = Math.max(0, joined + drive + toEnd - directDrive);
            lift.trip = trip;
            lift.arrival = lift.arriveAtStop + spareSeconds(joined + drive);
            return lift;
        }

        /** The way to the stop that lets the user leave last. */
        private Trip wayTo(int[] stops, int[] toStop, int shortest) {
            long[] goals = new long[stops.length];
            long[] times = new long[stops.length];
            for (int i = 0; i < stops.length; i++) {
                int drive = fromStart[stops[i]];
                times[i] = meetBy(drive);
                goals[i] = times[i] - costOf(drive + toStop[stops[i]] - shortest);
            }
            Trip way = planner.latestTo(stops, goals, times, from[0], from[1], earliest);
            return way != null ? way : planner.latestTo(stops, times, times, from[0], from[1], earliest);
        }

        /**
         * After the last bus there may be time to walk to where the car passes anyway, such as the other
         * side of the road.
         */
        private void meetOnTheWay(Trip before, boolean[] isPossible, int[] toStop, int shortest) {
            Trip.Leg last = before.legs.get(before.legs.size() - 1);
            IntList walks = planner.walksFrom(last.fromStop);
            int best = Integer.MAX_VALUE;
            int chosen = -1;
            for (int i = 0; i < walks.size; i += 2) {
                int stop = walks.items[i];
                int walk = walks.items[i + 1];
                if (isPossible[stop] && last.from + walk <= meetBy(fromStart[stop])) {
                    int cost = walk + costOf(fromStart[stop] + toStop[stop] - shortest);
                    if (cost < best) {
                        best = cost;
                        chosen = i;
                    }
                }
            }
            if (chosen >= 0) {
                planner.endAt(before, walks.items[chosen], walks.items[chosen + 1]);
            }
        }

        private int costOf(int extra) {
            return extra + CROSSING_WEIGHT * Math.min(extra, CROSSING_SECONDS);
        }
    }
}

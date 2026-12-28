package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds when to leave for the least time on the way, within the hours after the first departure. */
final class BestTime {
    private static final int SECONDS_AHEAD = 7200;
    // A wait this long on the way, such as over Shabbat, is worth looking past.
    private static final int LONG_WAIT = 3600;
    // Four minutes of waiting have to save more than a minute on the way.
    private static final int WAIT_SHARE = 4;
    private static final int LEAST_SAVED = 300;
    private static final int MOST_ASKED = 900;
    // How much more walking, changes and risk a time may cost, in the seconds that the search counts.
    private static final int SPARE_COST = 120;
    private static final int MOST_DEPARTURES = 200;
    // Other kinds of route take longer to find than the fastest.
    private static final int MOST_OTHERS = 8;
    private static final int MOST_CHEAP = 2;

    /** The first departure. */
    Trip first;
    /** The best one, which can be the first. */
    Trip trip;
    /** Until when every departure was compared, or 0 if there were too many. */
    long until;

    private Timetable timetable;
    private Planner planner;
    private int aim;
    private int fareProfile;
    private double[] ends;

    /**
     * @param planner for the kind of route the user chose
     * @param firstTrip the first way to go, of that kind
     * @param fastest the first departures of the fastest kind
     * @return null if there is nothing to compare or the search was cancelled
     */
    static BestTime find(
            Timetable timetable,
            Planner planner,
            Planner.Options options,
            Trip firstTrip,
            List<Trip> fastest,
            double[] ends) {
        if (firstTrip.rideCount() == 0) {
            return null;
        }
        BestTime best = new BestTime();
        best.timetable = timetable;
        best.planner = planner;
        best.aim = options.aim;
        best.fareProfile = options.fareProfile;
        best.ends = ends;
        // The screen may be showing the original.
        best.first = best.trip = firstTrip.copy();
        best.until = endOfComparison(firstTrip);
        best.compare(best.laterDepartures(fastest));
        return planner.isCancelled() ? null : best;
    }

    private static long endOfComparison(Trip trip) {
        long end = trip.departure() + SECONDS_AHEAD;
        List<Trip.Leg> rides = trip.rides();
        for (int i = 1; i < rides.size(); i++) {
            if (rides.get(i).from - rides.get(i - 1).to >= LONG_WAIT) {
                end = Math.max(end, rides.get(i).from);
            }
        }
        return end;
    }

    /** The fastest trips that leave after the first one, soonest first. */
    private List<Trip> laterDepartures(List<Trip> fastest) {
        List<Trip> later = new ArrayList<>();
        long last = first.departure();
        for (Trip fast : fastest) {
            if (fast.rideCount() > 0 && !fast.fewerRides && fast.departure() > first.departure()) {
                last = Math.max(last, fast.departure());
                if (fast.departure() <= until) {
                    later.add(fast.copy());
                }
            }
        }
        if (last < until) {
            later.addAll(planner.helper(Planner.FAST)
                    .departures(ends[0], ends[1], ends[2], ends[3], last + 30, last + 30, until, MOST_DEPARTURES));
        }
        Collections.sort(later, (a, b) -> Long.compare(a.departure(), b.departure()));
        return later;
    }

    /**
     * Nothing that leaves in time for a fast trip, but after the one before it, takes less time than
     * that trip. So this starts with the most promising and stops once no other can be better.
     */
    private void compare(List<Trip> later) {
        List<Trip> promising = new ArrayList<>(later);
        Collections.sort(promising, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
        int left = aim == Planner.CHEAP ? MOST_CHEAP : MOST_OTHERS;
        for (Trip fast : promising) {
            if (planner.isCancelled() || lowestScore(fast) >= score(trip)) {
                return;
            }
            if (saved(first, fast) < leastSaved() || lowestScore(fast) >= lowestScore(first) || consider(fast)) {
                continue;
            }
            if (left <= 0) {
                until = 0;
                return;
            }
            int index = later.indexOf(fast);
            long start = (index == 0 ? first : later.get(index - 1)).departure() + 30;
            List<Trip> found = planner.departures(
                    ends[0], ends[1], ends[2], ends[3], first.departure(), start, fast.departure(), left);
            if (found.size() == left) {
                until = 0;
            }
            left -= Math.max(1, found.size());
            for (Trip other : found) {
                consider(other);
            }
        }
    }

    /** Returns whether the trip suits the user's choice as well as the first. Keeps it if it is the best so far. */
    private boolean consider(Trip candidate) {
        assess(first);
        assess(candidate);
        boolean suits = aim == Planner.CHEAP
                ? price(candidate) <= price(first)
                : planner.costForAim(candidate) <= planner.costForAim(first) + SPARE_COST;
        boolean isWorthTheWait = saved(first, candidate) >= leastSaved() && lowestScore(candidate) < lowestScore(first);
        if (suits && isWorthTheWait && score(candidate) < score(trip)) {
            trip = candidate;
        }
        return suits;
    }

    private void assess(Trip candidate) {
        if (!candidate.riskAssessed) {
            planner.assessRisks(candidate, ends[2], ends[3], 0, 0);
        }
    }

    private int price(Trip candidate) {
        return Fares.priceOf(timetable, candidate, 0).total(fareProfile);
    }

    private double score(Trip candidate) {
        assess(candidate);
        return lowestScore(candidate) + candidate.expectedMissDelay();
    }

    private double lowestScore(Trip candidate) {
        return candidate.seconds() + (double) (candidate.departure() - first.departure()) / WAIT_SHARE;
    }

    /** How much less time on the way is worth mentioning. */
    private long leastSaved() {
        return Math.max(LEAST_SAVED, Math.min(MOST_ASKED, first.seconds() / 10));
    }

    private static long saved(Trip first, Trip later) {
        return first.seconds() - later.seconds();
    }
}

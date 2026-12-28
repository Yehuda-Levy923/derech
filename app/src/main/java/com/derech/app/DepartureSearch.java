package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The departures on one day within a range of times, and how good each is for the chosen kind of route. */
final class DepartureSearch {
    // Times this close count as equal, and the earliest is best.
    static final int SAME = 60;
    private static final int MOST_DEPARTURES = 1000;
    private static final int LONGEST_WAIT = 4 * 3600;

    final Planner planner;
    /** Trips worth comparing. For other kinds than the fastest, {@link #lookAround} adds more. */
    final List<Trip> candidates = new ArrayList<>();

    private final Timetable timetable;
    private final Planner.Options options;
    private final double[] ends;
    private long from;
    private long until;
    private List<Trip> fastest = new ArrayList<>();
    private final Set<Integer> lookedAround = new HashSet<>();

    /**
     * @param planner for the kind of route the user chose
     */
    DepartureSearch(Timetable timetable, Planner planner, Planner.Options options, double[] ends) {
        this.timetable = timetable;
        this.planner = planner;
        this.options = options;
        this.ends = ends;
    }

    /** Finds every departure of the fastest kind. */
    void findFastest(long from, long until) {
        this.from = from;
        this.until = until;
        if (from > until) {
            return;
        }
        fastest = planner.helper(Planner.FAST)
                .departures(ends[0], ends[1], ends[2], ends[3], from, from, until, MOST_DEPARTURES);
        candidates.addAll(withoutStranded(fastest));
    }

    /** Finds departures of the chosen kind that leave with one of the fastest, or up to the one before it. */
    void lookAround(Trip trip) {
        int index = fastest.indexOf(trip);
        if (index < 0 || !lookedAround.add(index)) {
            return;
        }
        // Another kind of route can only leave between two of the fastest.
        long start = index == 0 ? from : fastest.get(index - 1).departure() + 30;
        search(start, trip.departure(), 2);
    }

    /** Finds a trip of the chosen kind for someone who leaves at this time or later. */
    void lookFrom(long start) {
        search(start, until, 1);
    }

    private void search(long start, long lastStart, int most) {
        // A new planner each time, since one that has searched for the cheapest keeps a lot of memory.
        List<Trip> found = planner.helper(options.aim)
                .departures(ends[0], ends[1], ends[2], ends[3], start - 1800, start, lastStart, most);
        candidates.addAll(withoutStranded(found));
    }

    /** Leaves out trips that wait for hours on the way, such as over Shabbat or until morning. */
    private static List<Trip> withoutStranded(List<Trip> all) {
        List<Trip> kept = new ArrayList<>();
        for (Trip trip : all) {
            List<Trip.Leg> rides = trip.rides();
            boolean isStranded = false;
            for (int i = 1; i < rides.size(); i++) {
                isStranded |= rides.get(i).from - rides.get(i - 1).to > LONGEST_WAIT;
            }
            if (!isStranded) {
                kept.add(trip);
            }
        }
        return kept;
    }

    /** The best trip. Its risk is only worked out for those that could win. */
    Trip bestOf(List<Trip> trips) {
        List<Trip> sorted = options.aim == Planner.CHEAP ? cheapestOf(trips) : new ArrayList<>(trips);
        Collections.sort(sorted, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
        double lowest = Double.MAX_VALUE;
        List<Trip> likely = new ArrayList<>();
        for (Trip trip : sorted) {
            if (lowestScore(trip) > lowest + SAME || planner.isCancelled()) {
                break;
            }
            assessRisks(trip);
            lowest = Math.min(lowest, score(trip));
            likely.add(trip);
        }
        Trip best = null;
        for (Trip trip : likely) {
            if (score(trip) <= lowest + SAME && (best == null || trip.departure() < best.departure())) {
                best = trip;
            }
        }
        return best == null ? sorted.get(0) : best;
    }

    private List<Trip> cheapestOf(List<Trip> trips) {
        int lowest = Integer.MAX_VALUE;
        List<Trip> cheapest = new ArrayList<>();
        for (Trip trip : trips) {
            int price = priceOf(trip);
            if (price < lowest) {
                lowest = price;
                cheapest.clear();
            }
            if (price == lowest) {
                cheapest.add(trip);
            }
        }
        return cheapest;
    }

    int priceOf(Trip trip) {
        return Fares.priceOf(timetable, trip, 0).total(options.fareProfile);
    }

    void assessRisks(Trip trip) {
        if (!trip.riskAssessed) {
            planner.assessRisks(trip, ends[2], ends[3], 0, 0);
        }
    }

    /** Counts the risk only where the screen warns of it. Otherwise a shorter trip would seem to lose for no reason. */
    private double score(Trip trip) {
        double missDelay = RouteAims.mainRisk(trip) == null ? 0 : trip.expectedMissDelay();
        return trip.seconds() + planner.costForAim(trip) + missDelay;
    }

    /** The score, or the least it can be while the risk isn't known. */
    double lowestScore(Trip trip) {
        return trip.riskAssessed ? score(trip) : trip.seconds() + planner.costForAim(trip);
    }
}

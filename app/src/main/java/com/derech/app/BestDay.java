package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds the best time in a whole day to leave the house: the one with the least time on the way. */
final class BestDay {
    // From this hour until midnight. Few people would choose to leave at night.
    private static final int FIRST_HOUR = 6;
    // A best time is found for each part of the day, in hours.
    private static final int PART = 3;
    private static final int PARTS = (24 - FIRST_HOUR) / PART;
    private static final int MOST_DEPARTURES = 1000;
    // Times this close count as equal, and the earliest is best.
    private static final int SAME = 60;
    // For the kinds of route that take longer to find: how many of the fastest departures to look around.
    private static final int LOOKS_PER_PART = 4;
    private static final int LOOKS_FOR_CHEAPEST = 3;
    // Far trips can take long, so stop looking after this. The most promising come first.
    private static final int MOST_LOOKING_MILLIS = 5000;

    int day;
    /** The best time, followed by the best ones in other parts of the day, soonest first. */
    final List<Trip> trips = new ArrayList<>();
    /** How long the fastest trips of that day usually take, in seconds. */
    long usualSeconds;

    private Timetable timetable;
    private Planner planner;
    private Planner.Options options;
    private double[] ends;

    /**
     * @param planner for the kind of route the user chose
     * @param now times before this are left out
     * @return null if nothing leaves in that day's hours, or the search was cancelled
     */
    static BestDay find(
            Timetable timetable, Planner planner, Planner.Options options, double[] ends, int day, long now) {
        BestDay best = new BestDay();
        best.day = day;
        best.timetable = timetable;
        best.planner = planner;
        best.options = options;
        best.ends = ends;
        best.search(Math.max(now, startOf(day)), IsraelTime.wallMidnight(day + 1) - 60);
        return best.trips.isEmpty() || planner.isCancelled() ? null : best;
    }

    static long startOf(int day) {
        return IsraelTime.wallMidnight(day) + FIRST_HOUR * 3600;
    }

    private void search(long from, long until) {
        if (from > until) {
            return;
        }
        List<Trip> fastest = planner.helper(Planner.FAST)
                .departures(ends[0], ends[1], ends[2], ends[3], from, from, until, MOST_DEPARTURES);
        if (fastest.isEmpty() || planner.isCancelled()) {
            return;
        }
        List<Trip> byLength = new ArrayList<>(fastest);
        Collections.sort(byLength, (a, b) -> Long.compare(a.seconds(), b.seconds()));
        usualSeconds = byLength.get(byLength.size() / 2).seconds();
        List<Trip> candidates = new ArrayList<>(fastest);
        if (options.aim != Planner.FAST) {
            Collections.sort(byLength, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
            long lookingSince = System.nanoTime();
            for (int index : placesToLook(fastest, byLength)) {
                if ((System.nanoTime() - lookingSince) / 1000000 > MOST_LOOKING_MILLIS) {
                    break;
                }
                // Another kind of route can only leave between two of the fastest.
                long start = index == 0 ? from : fastest.get(index - 1).departure() + 30;
                candidates.addAll(planner.departures(
                        ends[0],
                        ends[1],
                        ends[2],
                        ends[3],
                        start - 1800,
                        start,
                        fastest.get(index).departure(),
                        2));
            }
        }
        Trip best = bestOf(candidates);
        trips.add(best);
        for (int part = 0; part < PARTS && !planner.isCancelled(); part++) {
            if (part == partOf(best)) {
                continue;
            }
            List<Trip> inPart = new ArrayList<>();
            for (Trip trip : candidates) {
                if (partOf(trip) == part) {
                    inPart.add(trip);
                }
            }
            Trip other = inPart.isEmpty() ? null : bestOf(inPart);
            // Only a few places are searched for the cheapest, so a dearer one may not be the cheapest then.
            boolean isAsCheap = options.aim != Planner.CHEAP || other != null && priceOf(other) == priceOf(best);
            if (other != null && isAsCheap && other.seconds() <= 2 * best.seconds() + 1800) {
                trips.add(other);
            }
        }
    }

    private int partOf(Trip trip) {
        return Math.max(0, Math.min(PARTS - 1, (IsraelTime.hourOf(trip.departure()) - FIRST_HOUR) / PART));
    }

    private List<Integer> placesToLook(List<Trip> fastest, List<Trip> byLength) {
        List<Integer> places = new ArrayList<>();
        int[] looks = new int[PARTS];
        for (Trip trip : byLength) {
            boolean isRoomLeft = options.aim == Planner.CHEAP
                    ? places.size() < LOOKS_FOR_CHEAPEST
                    : looks[partOf(trip)] < LOOKS_PER_PART;
            if (isRoomLeft) {
                looks[partOf(trip)]++;
                places.add(fastest.indexOf(trip));
            }
        }
        return places;
    }

    /** The best trip. Its risk is only worked out for those that could win. */
    private Trip bestOf(List<Trip> candidates) {
        List<Trip> sorted = options.aim == Planner.CHEAP ? cheapestOf(candidates) : new ArrayList<>(candidates);
        Collections.sort(sorted, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
        double lowest = Double.MAX_VALUE;
        List<Trip> likely = new ArrayList<>();
        for (Trip trip : sorted) {
            if (lowestScore(trip) > lowest + SAME || planner.isCancelled()) {
                break;
            }
            if (!trip.riskAssessed) {
                planner.assessRisks(trip, ends[2], ends[3], 0, 0);
            }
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

    private List<Trip> cheapestOf(List<Trip> candidates) {
        int lowest = Integer.MAX_VALUE;
        List<Trip> cheapest = new ArrayList<>();
        for (Trip trip : candidates) {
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

    private int priceOf(Trip trip) {
        return Fares.priceOf(timetable, trip, 0).total(options.fareProfile);
    }

    /** Counts the risk only where the screen warns of it. Otherwise a shorter trip would seem to lose for no reason. */
    private double score(Trip trip) {
        double missDelay = RouteAims.mainRisk(trip) == null ? 0 : trip.expectedMissDelay();
        return trip.seconds() + planner.costForAim(trip) + missDelay;
    }

    private double lowestScore(Trip trip) {
        return trip.riskAssessed ? score(trip) : trip.seconds() + planner.costForAim(trip);
    }
}

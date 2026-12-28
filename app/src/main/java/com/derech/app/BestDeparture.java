package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds the best time to leave the house within a range of times: the one with the least time on the way. */
final class BestDeparture {
    // For the kinds of route that take longer to find: how many of the fastest departures to look around.
    private static final int LOOKS_PER_PART = 4;
    private static final int LOOKS_FOR_CHEAPEST = 3;
    // Far trips can take long, so stop looking after this. The most promising come first.
    private static final int MOST_LOOKING_MILLIS = 5000;

    TimeRange range;
    /** The best time, followed by the best ones in other parts of the range, soonest first. */
    final List<Trip> trips = new ArrayList<>();
    /** How long the fastest trips in the range usually take, in seconds. */
    long usualSeconds;

    private DepartureSearch search;
    private int aim;

    /**
     * @param planner for the kind of route the user chose
     * @param now times before this are left out
     * @return null if nothing leaves in the range, or the search was cancelled
     */
    static BestDeparture find(
            Timetable timetable, Planner planner, Planner.Options options, double[] ends, TimeRange range, long now) {
        BestDeparture best = new BestDeparture();
        best.range = range;
        best.aim = options.aim;
        best.search = new DepartureSearch(timetable, planner, options, ends);
        best.search.findFastest(Math.max(now, range.start()), range.end());
        if (!best.search.candidates.isEmpty() && !planner.isCancelled()) {
            best.compare();
        }
        return best.trips.isEmpty() || planner.isCancelled() ? null : best;
    }

    private void compare() {
        List<Trip> byLength = new ArrayList<>(search.candidates);
        Collections.sort(byLength, (a, b) -> Long.compare(a.seconds(), b.seconds()));
        usualSeconds = byLength.get(byLength.size() / 2).seconds();
        if (aim != Planner.FAST) {
            Collections.sort(byLength, (a, b) -> Double.compare(search.lowestScore(a), search.lowestScore(b)));
            long lookingSince = System.nanoTime();
            for (Trip trip : placesToLook(byLength)) {
                if ((System.nanoTime() - lookingSince) / 1000000 > MOST_LOOKING_MILLIS) {
                    break;
                }
                search.lookAround(trip);
            }
        }
        Trip best = search.bestOf(search.candidates);
        trips.add(best);
        for (int part = 0; part < TimeRange.MOST_PARTS && !search.planner.isCancelled(); part++) {
            if (part == partOf(best)) {
                continue;
            }
            List<Trip> inPart = new ArrayList<>();
            for (Trip trip : search.candidates) {
                if (partOf(trip) == part) {
                    inPart.add(trip);
                }
            }
            Trip other = inPart.isEmpty() ? null : search.bestOf(inPart);
            // Only a few places are searched for the cheapest, so a dearer one may not be the cheapest then.
            boolean isAsCheap = aim != Planner.CHEAP || other != null && search.priceOf(other) == search.priceOf(best);
            if (other != null && isAsCheap && other.seconds() <= 2 * best.seconds() + 1800) {
                trips.add(other);
            }
        }
    }

    private int partOf(Trip trip) {
        return range.partOf((int) (trip.departure() - range.start()) + range.from);
    }

    private List<Trip> placesToLook(List<Trip> byScore) {
        List<Trip> places = new ArrayList<>();
        int[] looks = new int[TimeRange.MOST_PARTS];
        for (Trip trip : byScore) {
            boolean isRoomLeft =
                    aim == Planner.CHEAP ? places.size() < LOOKS_FOR_CHEAPEST : looks[partOf(trip)] < LOOKS_PER_PART;
            if (isRoomLeft) {
                looks[partOf(trip)]++;
                places.add(trip);
            }
        }
        return places;
    }
}

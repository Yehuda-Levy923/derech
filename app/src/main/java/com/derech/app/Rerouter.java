package com.derech.app;

import java.util.List;

/** Plans a new route from the bus the rider is on. */
final class Rerouter {
    /**
     * The best route given the current delay: staying on, getting off earlier or transferring
     * elsewhere. It starts with the current bus. Returns null if there is none.
     */
    static Trip fromBus(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            Trip trip,
            int legIndex,
            LegTracker.LegTimes times,
            double[] to,
            long now) {
        Trip.Leg current = trip.legs.get(legIndex);
        StopsAhead ahead = StopsAhead.of(timetable, current, times, now);
        if (ahead == null) {
            return null;
        }
        Planner planner = Planner.withUsualDelays(timetable, options, liveTrips, now);
        if (options.aim == Planner.CHEAP) {
            planner.seedPrices = pricesSoFar(timetable, trip, legIndex, ahead.stops);
        }
        Trip onward = planner.onward(ahead.stops, ahead.times, to[0], to[1], options.changeSeconds);
        if (onward == null) {
            return null;
        }
        ahead.addBusTo(onward);
        return onward;
    }

    /** What the rides up to each of these stops on the current bus cost. */
    private static Fares.Price[] pricesSoFar(Timetable timetable, Trip trip, int legIndex, int[] stops) {
        Trip.Leg current = trip.legs.get(legIndex);
        Trip.Leg shortened = new Trip.Leg();
        shortened.line = current.line;
        shortened.day = current.day;
        shortened.from = current.from;
        shortened.fromStop = current.fromStop;
        Trip soFar = new Trip();
        soFar.legs.addAll(trip.legs.subList(0, legIndex));
        soFar.legs.add(shortened);
        Fares.Price[] prices = new Fares.Price[stops.length];
        for (int i = 0; i < prices.length; i++) {
            shortened.toStop = stops[i];
            prices[i] = Fares.priceOf(timetable, soFar, 0);
        }
        return prices;
    }

    static boolean continuesAs(Trip a, Trip b) {
        List<Trip.Leg> ridesA = a.rides();
        List<Trip.Leg> ridesB = b.rides();
        int ahead = ridesA.size() - ridesB.size();
        if (ahead < 0) {
            return false;
        }
        for (int i = 0; i < ridesB.size(); i++) {
            Trip.Leg rideA = ridesA.get(i + ahead);
            Trip.Leg rideB = ridesB.get(i);
            if (rideA.trip != rideB.trip || rideA.day != rideB.day || rideA.alight != rideB.alight) {
                return false;
            }
        }
        return true;
    }
}

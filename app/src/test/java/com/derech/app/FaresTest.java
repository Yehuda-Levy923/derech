package com.derech.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class FaresTest {
    /** Seven stops in a row, 11.1 km apart. */
    private static TestFeed feed() {
        TestFeed feed = new TestFeed();
        for (int i = 0; i < 7; i++) {
            feed.stop(i + 1, 31.0 + i * 0.1, 35.0);
        }
        return feed;
    }

    private static Trip plan(Timetable timetable, int toStop) {
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 7 * 3600;
        return new Planner(timetable, new Planner.Options(), null, when)
                .plan(31.0, 35.0, 31.0 + (toStop - 1) * 0.1, 35.0, when, false, 1, null)
                .get(0);
    }

    /** What each ride adds, without the walks. */
    private static int[] rides(Fares.Price price, Trip trip) {
        IntList rides = new IntList(8);
        for (int i = 0; i < trip.legs.size(); i++) {
            if (!trip.legs.get(i).walk) {
                rides.add(price.byLeg[i]);
            }
        }
        return rides.trim();
    }

    private static int[] rides(Timetable timetable, Trip trip) {
        return rides(Fares.priceOf(timetable, trip), trip);
    }

    @Test
    public void shortRidesWithin90MinutesCountAsOne() throws IOException {
        Timetable timetable = feed().prices()
                .line("1", "daily", new int[] {1, 2}, 20, "07:10")
                .line("2", "daily", new int[] {2, 3}, 20, "07:40")
                .line("3", "daily", new int[] {3, 4}, 20, "08:40")
                .line("4", "daily", new int[] {4, 5}, 20, "09:05")
                .build();

        assertArrayEquals(new int[] {800, 0, 0, 800}, rides(timetable, plan(timetable, 5)));
    }

    @Test
    public void aLongRideEndsTheFreeChange() throws IOException {
        // As the Ministry's own route planner has it: 8 + 19 + 8.
        Timetable timetable = feed().prices()
                .line("95", "daily", new int[] {1, 2}, 10, "07:10")
                .line("490", "daily", new int[] {2, 6}, 45, "07:25")
                .line("40", "daily", new int[] {6, 7}, 10, "08:15")
                .build();

        Trip trip = plan(timetable, 7);

        assertArrayEquals(new int[] {800, 1900, 800}, rides(timetable, trip));
        assertEquals(3500, Fares.priceOf(timetable, trip).total(Fares.FULL));
        assertEquals(1750, Fares.priceOf(timetable, trip).total(Fares.HALF));
        assertEquals(0, Fares.priceOf(timetable, trip).total(Fares.PASS));
    }

    @Test
    public void changingTrainsIsOneJourney() throws IOException {
        // Also from the Ministry's planner: 8 for light rail, 27 for both trains and 8 for a bus.
        Timetable timetable = feed().prices()
                .fareRule(213, "", "2", "6")
                .line("L1", "daily", new int[] {1, 2}, 10, "07:10")
                .train(new int[] {2, 4}, 15, "07:25")
                .train(new int[] {4, 6}, 15, "07:50")
                .line("116", "daily", new int[] {6, 7}, 10, "08:15")
                .build();

        Trip trip = plan(timetable, 7);

        assertArrayEquals(new int[] {800, 2700, 0, 800}, rides(timetable, trip));
        assertEquals(2700, Fares.priceOf(timetable, trip).total(Fares.PASS));
    }

    @Test
    public void someLinesHaveOnePriceForAnyDistance() throws IOException {
        Timetable timetable = feed().prices()
                .fareRule(201, "1", "", "")
                .line("1", "daily", new int[] {1, 3}, 30, "07:10")
                .build();

        assertArrayEquals(new int[] {800}, rides(timetable, plan(timetable, 3)));
    }

    @Test
    public void usesTheBuiltInPricesForOldTimetables() throws IOException {
        Timetable timetable =
                feed().line("1", "daily", new int[] {1, 3}, 30, "07:10").build();

        assertNull(timetable.fares);
        assertArrayEquals(new int[] {1450}, rides(timetable, plan(timetable, 3)));
    }

    @Test
    public void saysWhenAPriceIsUncertain() throws IOException {
        Timetable timetable = new TestFeed()
                .prices()
                .stop(1, 31.0, 35.0)
                .stop(2, 31.1345, 35.0)
                .stop(3, 31.2, 35.0)
                .line("1", "daily", new int[] {1, 2, 3}, 20, "07:10")
                .build();
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 7 * 3600;
        Planner planner = new Planner(timetable, new Planner.Options(), null, when);

        // 14.96 km and 22.2 km
        assertFalse(Fares.priceOf(
                        timetable,
                        planner.plan(31.0, 35.0, 31.1345, 35.0, when, false, 1, null)
                                .get(0))
                .exact);
        assertTrue(Fares.priceOf(
                        timetable,
                        planner.plan(31.0, 35.0, 31.2, 35.0, when, false, 1, null)
                                .get(0))
                .exact);
    }

    @Test
    public void formatsShekels() {
        assertEquals("₪8", Fares.format(800));
        assertEquals("₪14.50", Fares.format(1450));
    }
}

package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Against a stand-in for the walking server that answers in its documented format. */
public class DoorWalksTest {
    private static final double[] HOME = {31.5, 35.0};
    private static final double[] GOAL = {31.8, 35.0};
    private static final int RADIUS = 1000;

    private final Planner.Options options = new Planner.Options();
    private final List<String> asked = new ArrayList<>();
    private HttpServer server;
    private int status = 200;
    private int mostPoints = 100;
    private double offRoad = 5;
    private int silentRequests;

    @Before
    public void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String request = exchange.getRequestURI().toString();
            asked.add(request);
            if (silentRequests > 0) {
                silentRequests--;
                pause();
            }
            String points = request.replaceFirst("^/table/v1/foot/", "").replaceFirst("\\?.*", "");
            int count = points.split(";").length;
            int code = status != 200 ? status : count > mostPoints ? 400 : 200;
            byte[] answer = code != 200 ? new byte[0] : table(points.split(";")).getBytes("UTF-8");
            exchange.sendResponseHeaders(code, answer.length == 0 ? -1 : answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        WalkServer.url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        WalkServer.requestGapMillis = 1;
        WalkServer.reset();
        DoorWalks.isAllowed = true;
        DoorWalks.clear();
    }

    @After
    public void stopServer() {
        server.stop(0);
        DoorWalks.clear();
        WalkServer.reset();
    }

    /** There is a river north of the door: stops across it are a 1,200 m detour away. */
    private String table(String[] points) {
        double[] from = place(points[0]);
        StringBuilder row = new StringBuilder("0");
        StringBuilder snapped = new StringBuilder(waypoint(points[0]));
        for (int i = 1; i < points.length; i++) {
            double[] to = place(points[i]);
            int straight = RideGuide.metresBetween(from, to);
            boolean isAcross = to[0] > from[0] + 0.001;
            row.append(',').append(straight < 20 ? "null" : String.valueOf(straight * 1.1 + (isAcross ? 1200 : 0)));
            snapped.append(',').append(waypoint(points[i]));
        }
        return "{\"code\":\"Ok\",\"distances\":[[" + row + "]],\"sources\":[" + waypoint(points[0])
                + "],\"destinations\":[" + snapped + "]}";
    }

    private String waypoint(String point) {
        return "{\"hint\":\"x\",\"distance\":" + offRoad + ",\"name\":\"\",\"location\":[" + point + "]}";
    }

    private static double[] place(String point) {
        String[] parts = point.split(",");
        return new double[] {Double.parseDouble(parts[1]), Double.parseDouble(parts[0])};
    }

    /** Stop 1 is close to home but across the river, and stop 2 is farther on this side. */
    private static Timetable timetable() throws Exception {
        return new TestFeed()
                .stop(1, 31.503, 35.0)
                .stop(2, 31.494, 35.0)
                .stop(3, 31.8, 35.0)
                .line("across", "daily", new int[] {1, 3}, 30, "08:10", "08:40")
                .line("near", "daily", new int[] {2, 3}, 35, "08:15", "08:45")
                .build();
    }

    private Trip plan(Timetable timetable, String time) {
        long when = IsraelTime.midnight(TestFeed.SUNDAY)
                + Integer.parseInt(time.split(":")[0]) * 3600
                + Integer.parseInt(time.split(":")[1]) * 60;
        return new Planner(timetable, options, null, when)
                .plan(HOME[0], HOME[1], GOAL[0], GOAL[1], when, false, 3, null)
                .get(0);
    }

    private static String line(Timetable timetable, Trip trip) {
        return timetable.text(
                timetable.routeShortName[timetable.routeOf(trip.rides().get(0).line)]);
    }

    @Test
    public void theRealWalkDecidesWhichBusToTake() throws Exception {
        Timetable timetable = timetable();
        Trip guessed = plan(timetable, "08:00");
        assertEquals("across", line(timetable, guessed));
        assertTrue(Footpaths.hasGuess(timetable, guessed, ends()));

        assertTrue(DoorWalks.prepare(timetable, RADIUS, HOME, GOAL));
        Trip real = plan(timetable, "08:00");

        // The bus across the river leaves before anyone could get there.
        assertEquals("near", line(timetable, real));
        Trip.Leg walk = real.legs.get(0);
        assertEquals(667 * 1.1 + 10, walk.metres, 3);
        assertEquals(walk.metres / options.speed, walk.seconds(), 2);
        assertEquals(real.rides().get(0).from - walk.seconds(), real.departure());
        assertFalse(Footpaths.hasGuess(timetable, real, ends()));
    }

    private static double[] ends() {
        return new double[] {HOME[0], HOME[1], GOAL[0], GOAL[1]};
    }

    @Test
    public void aPlannedTripTakesOnTheRealWalk() throws Exception {
        Timetable timetable = timetable();
        Trip trip = plan(timetable, "08:00");
        long bus = trip.rides().get(0).from;
        assertTrue(DoorWalks.prepare(timetable, RADIUS, HOME, GOAL));
        assertTrue(Footpaths.isOutdated(timetable, trip.legs.get(0), ends()));
        assertTrue("still planned with a guess", Footpaths.isGuess(timetable, trip.legs.get(0), ends()));

        Footpaths.applyToTrip(timetable, options, trip, ends());

        assertEquals(333 * 1.1 + 1210, trip.legs.get(0).metres, 3);
        assertEquals(bus - (long) (trip.legs.get(0).metres / options.speed), trip.departure());
        assertFalse(Footpaths.isGuess(timetable, trip.legs.get(0), ends()));
    }

    @Test
    public void asksOnceAndOnlyWhenAllowed() throws Exception {
        Timetable timetable = timetable();
        DoorWalks.isAllowed = false;
        assertFalse(DoorWalks.prepare(timetable, RADIUS, HOME, GOAL));
        assertEquals(0, asked.size());
        DoorWalks.isAllowed = true;
        assertTrue(DoorWalks.prepare(timetable, RADIUS, HOME, GOAL));
        assertEquals(2, asked.size());
        assertEquals(
                "/table/v1/foot/35.00000,31.50000;35.00000,31.50300;35.00000,31.49400"
                        + "?sources=0&annotations=distance&generate_hints=false",
                asked.get(0));
        assertFalse(DoorWalks.prepare(timetable, RADIUS, new double[] {31.5002, 35.0}, GOAL));
        assertEquals("a few steps away is the same place", 2, asked.size());
    }

    @Test
    public void doesNotAskAgainAboutAWayThatIsNotThere() throws Exception {
        Timetable timetable = timetable();
        offRoad = 500;
        double[] near = {31.51, 35.0};
        assertTrue(DoorWalks.prepare(timetable, RADIUS, HOME, near));
        int requests = asked.size();

        assertFalse(DoorWalks.prepare(timetable, RADIUS, HOME, near));
        assertEquals(requests, asked.size());
    }

    private static void pause() {
        try {
            Thread.sleep(700);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    public void asksAgainIfARequestIsNeverAnswered() throws Exception {
        int[] usual = WalkServer.timeoutMillis;
        WalkServer.timeoutMillis = new int[] {150, 2000};
        try {
            silentRequests = 1;
            assertTrue(DoorWalks.prepare(timetable(), RADIUS, HOME));
            assertEquals(2, asked.size());
            assertEquals(asked.get(0), asked.get(1));
            assertFalse(WalkServer.isResting());
        } finally {
            WalkServer.timeoutMillis = usual;
        }
    }

    @Test
    public void aRefusalLeavesTheServerAloneAndKeepsTheGuess() throws Exception {
        Timetable timetable = timetable();
        status = 429;
        assertFalse(DoorWalks.prepare(timetable, RADIUS, HOME, GOAL));
        assertFalse(DoorWalks.prepare(timetable, RADIUS, HOME, GOAL));
        assertEquals(1, asked.size());
        assertTrue(WalkServer.isResting());
        assertTrue(Footpaths.hasGuess(timetable, plan(timetable, "08:00"), ends()));
    }

    @Test
    public void asksForLessWhenThatWasTooMuch() throws Exception {
        TestFeed feed = new TestFeed().stop(1000, 31.8, 35.0);
        for (int i = 0; i < 90; i++) {
            feed.stop(i + 1, 31.4995 - i * 0.00005, 35.001);
            feed.line(String.valueOf(i), "daily", new int[] {i + 1, 1000}, 30, "08:10");
        }
        Timetable timetable = feed.build();
        mostPoints = 60;
        assertTrue(DoorWalks.prepare(timetable, RADIUS, HOME));
        DoorWalks door = DoorWalks.around(HOME);
        for (int i = 0; i < 90; i++) {
            assertTrue(door.metresTo(i + 1) > 0);
        }
        assertEquals("one too large, then two", 3, asked.size());
    }

    @Test
    public void farFromAnyPathIsNotKnown() throws Exception {
        offRoad = 300;
        Timetable timetable = timetable();
        DoorWalks.prepare(timetable, RADIUS, HOME);
        assertEquals(DoorWalks.UNKNOWN, DoorWalks.around(HOME).metresTo(1));
    }

    @Test
    public void walkingAllTheWayIsMeasuredToo() throws Exception {
        Timetable timetable = timetable();
        double[] close = {31.507, 35.0};
        assertTrue(DoorWalks.prepare(timetable, RADIUS, HOME, close));
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 8 * 3600;
        Trip walk = new Planner(timetable, options, null, when)
                .plan(HOME[0], HOME[1], close[0], close[1], when, false, 3, null)
                .get(0);
        assertEquals(0, walk.rideCount());
        assertEquals(778 * 1.1 + 1210, walk.legs.get(0).metres, 3);
    }

    @Test
    public void whenEveryRealWalkIsTooLongTheClosestStopRemains() throws Exception {
        Timetable timetable = new TestFeed()
                .stop(1, 31.507, 35.0)
                .stop(3, 31.8, 35.0)
                .line("across", "daily", new int[] {1, 3}, 30, "08:40")
                .build();
        options.maxWalk = 1000;
        DoorWalks.prepare(timetable, RADIUS, HOME, GOAL);
        Trip trip = plan(timetable, "08:00");
        assertEquals(778 * 1.1 + 1210, trip.legs.get(0).metres, 3);
    }

    @Test
    public void isKeptOnThePhoneUntilTurnedOff() throws Exception {
        File file = File.createTempFile("doors", ".bin");
        assertTrue(file.delete());
        DoorWalks.load(file);
        DoorWalks.prepare(timetable(), RADIUS, HOME, GOAL);
        int metres = DoorWalks.around(HOME).metresTo(2);
        DoorWalks.load(new File(file.getPath() + "-none"));
        assertNull(DoorWalks.around(HOME));
        DoorWalks.load(file);
        assertEquals(metres, DoorWalks.around(HOME).metresTo(2));
        DoorWalks.clear();
        assertFalse(file.exists());
    }
}

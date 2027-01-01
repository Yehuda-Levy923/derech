package com.derech.app;

import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** A full-screen map of a line, a single run or a planned trip. */
public class MapActivity extends BaseActivity {
    static Trip requestedPlan;
    static double[] ends;

    private int pattern;
    private int trip;
    private int day;
    private Trip plan;
    private TileMap map;
    private TextView status;
    private boolean loading;
    private final LocationTracker location = new LocationTracker();

    @Override
    void onTimetableReady(Bundle state) {
        if (getIntent().getLongExtra("made", 0) != timetable.builtAt) {
            finish();
            return;
        }
        pattern = getIntent().getIntExtra("pattern", -1);
        trip = getIntent().getIntExtra("trip", -1);
        day = getIntent().getIntExtra("day", 0);
        if (pattern < 0) {
            plan = requestedPlan;
        }
        if (pattern < 0 && plan == null) {
            finish();
            return;
        }
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.BG);
        LinearLayout bar = ui.row();
        ui.pad(bar, 4, 4, 12, 4);
        bar.addView(ui.iconButton("‹", "Back", view -> finish()));
        if (plan == null) {
            bar.addView(ui.lineBadge(timetable, timetable.patternRoute[pattern], 18), ui.wrapContent(0, 0, 10, 0));
            bar.addView(ui.oneLine(ui.title("To " + Names.destination(timetable, pattern))), Ui.fillWeight());
        } else {
            bar.addView(ui.title("Your trip"), Ui.fillWeight());
        }
        root.addView(bar);
        status = ui.small("");
        ui.pad(status, 16, 0, 16, 8);
        root.addView(status);
        map = new TileMap(this);
        root.addView(map, new LinearLayout.LayoutParams(-1, 0, 1));
        ui.setContent(this, root);
        IntList all = new IntList(256);
        if (plan == null) {
            int[] shape = timetable.shapePoints(pattern);
            if (shape.length < 4) {
                shape = LegTracker.between(timetable, pattern, 0, timetable.patternLength(pattern) - 1);
            }
            map.tracks.add(
                    new TileMap.Track(shape, Names.operatorColor(timetable, timetable.patternRoute[pattern]), false));
            for (int coordinate : shape) {
                all.add(coordinate);
            }
        } else {
            drawPlan(map, timetable, ui, plan, ends, all);
        }
        map.fitTo(all.trim());
        map.listener = new TileMap.Listener() {
            @Override
            public void onTap(TileMap.Marker marker, double lat, double lon) {
                if (marker != null && marker.tag instanceof Integer) {
                    open(StopActivity.class, "code", timetable.stopCode[(Integer) marker.tag], "stop", (Integer)
                            marker.tag);
                }
            }

            @Override
            public void onMoved() {}
        };
        updateMarkers();
    }

    static void drawPlan(TileMap map, Timetable timetable, Ui ui, Trip plan, double[] ends, IntList all) {
        for (Trip.Leg leg : plan.legs) {
            int[] points;
            if (!leg.isBus()) {
                int fromLat = (int) ((leg.fromStop < 0 ? ends[0] : timetable.stopLat[leg.fromStop] / 1e6) * 1e6);
                int fromLon = (int) ((leg.fromStop < 0 ? ends[1] : timetable.stopLon[leg.fromStop] / 1e6) * 1e6);
                int toLat = (int) ((leg.toStop < 0 ? ends[2] : timetable.stopLat[leg.toStop] / 1e6) * 1e6);
                int toLon = (int) ((leg.toStop < 0 ? ends[3] : timetable.stopLon[leg.toStop] / 1e6) * 1e6);
                points = leg.walk ? Footpaths.pointsOf(timetable, leg, ends) : null;
                if (points != null) {
                    int[] withEnds = new int[points.length + 4];
                    withEnds[0] = fromLat;
                    withEnds[1] = fromLon;
                    System.arraycopy(points, 0, withEnds, 2, points.length);
                    withEnds[withEnds.length - 2] = toLat;
                    withEnds[withEnds.length - 1] = toLon;
                    points = withEnds;
                } else {
                    points = new int[] {fromLat, fromLon, toLat, toLon};
                }
                map.tracks.add(new TileMap.Track(points, leg.walk ? ui.INK : ui.ACCENT, true));
                if (!leg.walk || leg.metres >= 15) {
                    int[] middle = middlePoint(points);
                    String minutes = Names.formatMinutes(Math.max(60, leg.seconds()));
                    boolean isGuess = leg.walk && Footpaths.isGuess(timetable, leg, ends);
                    map.labels.add(new TileMap.Label(
                            middle[0] / 1e6,
                            middle[1] / 1e6,
                            leg.walk ? (isGuess ? "~" : "") + minutes : minutes + " by car",
                            leg.walk));
                }
            } else {
                points = LegTracker.between(timetable, timetable.linePattern[leg.line], leg.board, leg.alight);
                map.tracks.add(
                        new TileMap.Track(points, Names.operatorColor(timetable, timetable.routeOf(leg.line)), false));
            }
            if (all != null) {
                for (int coordinate : points) {
                    all.add(coordinate);
                }
            }
        }
    }

    /** The point halfway along a path. */
    static int[] middlePoint(int[] points) {
        double total = 0;
        double at = 0;
        for (int i = 2; i < points.length; i += 2) {
            total += Math.hypot(points[i] - points[i - 2], (points[i + 1] - points[i - 1]) * 0.85);
        }
        for (int i = 2; i < points.length; i += 2) {
            double length = Math.hypot(points[i] - points[i - 2], (points[i + 1] - points[i - 1]) * 0.85);
            if (length > 0 && at + length >= total / 2) {
                double fraction = (total / 2 - at) / length;
                return new int[] {
                    (int) (points[i - 2] + fraction * (points[i] - points[i - 2])),
                    (int) (points[i - 1] + fraction * (points[i + 1] - points[i - 1]))
                };
            }
            at += length;
        }
        return new int[] {points[0], points[1]};
    }

    private void updateMarkers() {
        List<TileMap.Marker> markers = new ArrayList<>();
        LiveFeed live = AppData.freshLiveFeed();
        long now = AppData.now();
        int n = 0;
        long oldest = 0;
        if (plan == null) {
            int color = Names.operatorColor(timetable, timetable.patternRoute[pattern]);
            for (int i = 0; i < timetable.patternLength(pattern); i++) {
                int stop = timetable.stopAt(pattern, i);
                markers.add(new TileMap.Marker(
                                timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6, color, 0, null, stop)
                        .withStopCode(timetable.stopCode[stop]));
            }
            if (live != null) {
                for (LiveFeed.Bus bus : live.buses) {
                    if (bus.line < 0 || bus.lat == 0) {
                        continue;
                    }
                    if (trip >= 0 ? bus.trip != trip || bus.day != day : timetable.linePattern[bus.line] != pattern) {
                        continue;
                    }
                    markers.add(busMarker(bus));
                    n++;
                    oldest = Math.max(oldest, now - bus.reportedAt);
                }
            }
        } else {
            for (Trip.Leg leg : plan.rides()) {
                int color = Names.operatorColor(timetable, timetable.routeOf(leg.line));
                markers.add(new TileMap.Marker(
                                timetable.stopLat[leg.fromStop] / 1e6,
                                timetable.stopLon[leg.fromStop] / 1e6,
                                color,
                                2,
                                null,
                                leg.fromStop)
                        .withStopCode(timetable.stopCode[leg.fromStop]));
                markers.add(new TileMap.Marker(
                                timetable.stopLat[leg.toStop] / 1e6,
                                timetable.stopLon[leg.toStop] / 1e6,
                                color,
                                2,
                                null,
                                leg.toStop)
                        .withStopCode(timetable.stopCode[leg.toStop]));
                LiveFeed.Bus bus = live == null ? null : live.busOn(leg.trip, leg.day);
                if (bus != null && bus.lat != 0) {
                    markers.add(busMarker(bus));
                    n++;
                    oldest = Math.max(oldest, now - bus.reportedAt);
                }
            }
        }
        map.markers = markers;
        map.invalidate();
        status.setText(
                live == null
                        ? (AppData.liveProblem == null ? "Finding the buses…" : AppData.liveProblem)
                        : n == 0
                                ? (trip >= 0
                                        ? "This bus isn't reporting where it is."
                                        : "No buses on the road right now.")
                                : (n == 1 ? "1 bus" : n + " buses") + ", seen up to " + oldest + " s ago");
    }

    private TileMap.Marker busMarker(LiveFeed.Bus bus) {
        int route = timetable.routeOf(bus.line);
        TileMap.Marker marker = new TileMap.Marker(
                bus.lat, bus.lon, Names.operatorColor(timetable, route), 1, Names.lineName(timetable, route), null);
        marker.bearing = bus.speed > 3 ? bus.bearing : -1;
        return marker;
    }

    @Override
    long refreshInterval() {
        return 15000;
    }

    @Override
    void refresh() {
        if (map == null || loading) {
            return;
        }
        loading = true;
        runInBackground(() -> AppData.refreshLiveFeed(), () -> {
            loading = false;
            updateMarkers();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        this.location.start(this, 5000, location -> {
            if (map != null) {
                map.userLat = location.getLatitude();
                map.userLon = location.getLongitude();
                map.userAccuracy = location.getAccuracy();
                map.invalidate();
            }
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        location.stop();
    }
}

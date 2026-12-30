package com.derech.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import org.brotli.dec.BrotliInputStream;

/** Process-wide state: the loaded timetable, the live feed and cached arrival predictions. */
final class AppData {
    static final Handler MAIN_THREAD = new Handler(Looper.getMainLooper());
    static final ExecutorService BACKGROUND = Executors.newFixedThreadPool(3);
    private static final Object NETWORK_LOCK = new Object();

    static volatile Timetable timetable;
    static volatile Lines lines;
    static volatile LiveFeed liveFeed;
    // Why there are no live times, or null.
    static volatile String liveProblem;

    static String openBusUrl = "https://open-bus-siri-requester.hasadna.org.il/";
    static String curlbusUrl = "https://curlbus.app/";

    static volatile UsualDelays usualDelays;

    private static File usualDelaysFile;
    private static volatile boolean learning;
    private static long lastLearnedAt;

    // Lets tests pretend it is another time.
    static long clockOffset;

    private static String snapshotId;
    private static long lastAskedAt;

    private static final Map<Integer, CachedEtas> etaCache = new ConcurrentHashMap<>();
    private static long restUntil;
    private static long restSeconds = 300;
    private static final List<Long> recentCalls = new ArrayList<>();

    interface OnDone {
        void onDone();
    }

    static File timetableFile(Context context) {
        return new File(context.getFilesDir(), "timetable.bin");
    }

    static long now() {
        return System.currentTimeMillis() / 1000 + clockOffset;
    }

    /** Test hook: drops all state. */
    static synchronized void reset() {
        timetable = null;
        lines = null;
        liveFeed = null;
        snapshotId = null;
        lastAskedAt = 0;
        liveProblem = null;
        etaCache.clear();
        restUntil = 0;
        restSeconds = 300;
        recentCalls.clear();
        usualDelays = null;
        lastLearnedAt = 0;
    }

    static boolean isIdle() {
        ThreadPoolExecutor pool = (ThreadPoolExecutor) BACKGROUND;
        return pool.getActiveCount() == 0 && pool.getQueue().isEmpty();
    }

    /** Loads the timetable if needed. Call off the main thread. Returns false if there is none. */
    static synchronized boolean load(Context context) {
        Names.hebrew = Prefs.hebrew(context);
        learning = Prefs.learnDelays(context);
        if (usualDelays == null) {
            usualDelaysFile = new File(context.getFilesDir(), "usual.bin");
            usualDelays = UsualDelays.load(usualDelaysFile);
        }
        Footpaths.load(new File(context.getFilesDir(), "paths.bin"));
        DoorWalks.isAllowed = Prefs.useFootpaths(context);
        DoorWalks.load(new File(context.getFilesDir(), "doors.bin"));
        if (timetable != null) {
            return true;
        }
        File file = timetableFile(context);
        if (!file.exists()) {
            return false;
        }
        try {
            useTimetable(Timetable.load(file));
            return true;
        } catch (IOException e) {
            file.delete();
            return false;
        }
    }

    static synchronized void useTimetable(Timetable newTimetable) {
        Lines newLines = new Lines(newTimetable);
        Footpaths.apply(newTimetable);
        liveFeed = null;
        snapshotId = null;
        etaCache.clear();
        timetable = newTimetable;
        lines = newLines;
        Lines ready = newLines;
        BACKGROUND.execute(() -> ready.prepareSearch());
    }

    static void learnDelays(Context context, boolean on) {
        Prefs.learnDelays(context, on);
        learning = on;
        if (!on) {
            usualDelays = new UsualDelays();
            new File(context.getFilesDir(), "usual.bin").delete();
        }
    }

    /** Samples are at least ten minutes apart so that one slow bus isn't counted every minute. */
    private static void learnDelays(Timetable timetable, LiveFeed feed) {
        UsualDelays delays = usualDelays;
        if (!learning || delays == null || Math.abs(feed.snapshotAt - lastLearnedAt) < 600) {
            return;
        }
        lastLearnedAt = feed.snapshotAt;
        delays.learn(timetable, feed);
        try {
            delays.save(usualDelaysFile);
        } catch (IOException e) {
            // Saved again after the next sample.
        }
    }

    /** Downloads the newest snapshot unless it is already loaded. Blocks on the network. */
    static LiveFeed refreshLiveFeed() {
        Timetable current = timetable;
        synchronized (NETWORK_LOCK) {
            long now = now();
            LiveFeed feed = liveFeed;
            if (current == null) {
                return null;
            }
            if (feed != null && now - feed.snapshotAt < 70 && now - lastAskedAt < 30) {
                return feed;
            }
            if (now - lastAskedAt < 8) {
                return freshLiveFeed();
            }
            lastAskedAt = now;
            try {
                Object status = new JsonReader(
                                new ByteArrayInputStream(Http.get(openBusUrl + "daemon_status.json", null, 8000, 4096)))
                        .value();
                String id = JsonReader.string(status, "last_snapshot_id");
                if (id == null || !id.matches("\\d{4}/\\d{2}/\\d{2}/\\d{2}/\\d{2}")) {
                    throw new IOException("the live feed is not answering properly");
                }
                if (!id.equals(snapshotId)) {
                    byte[] compressed = Http.get(openBusUrl + id + ".br", null, 15000, 16 << 20);
                    long snapshotTime = JsonReader.timestamp(id.substring(0, 10).replace('/', '-')
                            + "T"
                            + id.substring(11).replace('/', ':')
                            + ":00Z");
                    BrotliInputStream json = new BrotliInputStream(new ByteArrayInputStream(compressed), 1 << 16);
                    List<LiveFeed.Bus> buses;
                    try {
                        buses = LiveFeed.parse(json, now);
                    } finally {
                        json.close();
                    }
                    if (current != timetable) {
                        return null;
                    }
                    liveFeed = new LiveFeed(current, buses, snapshotTime, now());
                    snapshotId = id;
                    learnDelays(current, liveFeed);
                }
                LiveFeed fresh = freshLiveFeed();
                liveProblem = fresh == null
                        ? "The live feed stopped updating at "
                                + IsraelTime.formatTime(liveFeed == null ? now : liveFeed.snapshotAt)
                        : null;
            } catch (IOException e) {
                liveProblem = "No live times right now: " + describe(e);
            } catch (RuntimeException e) {
                liveProblem = "No live times right now: the feed could not be read";
            }
            return freshLiveFeed();
        }
    }

    static String describe(IOException e) {
        if (e instanceof UnknownHostException || e instanceof ConnectException) {
            return "no connection";
        }
        if (e instanceof SocketTimeoutException) {
            return "the server took too long";
        }
        String message = e.getMessage();
        return message == null ? "the connection failed" : message;
    }

    /** The live feed, or null if it is too old to use. */
    static LiveFeed freshLiveFeed() {
        LiveFeed feed = liveFeed;
        return feed != null && now() - feed.snapshotAt < 360 ? feed : null;
    }

    private static final class CachedEtas {
        long fetchedAt;
        List<LiveFeed.Eta> etas;
    }

    /**
     * Predicted arrivals at the given stop codes, cached for 25 seconds and fetched in one request.
     * Stops that can't be read are left out.
     */
    static List<LiveFeed.Eta> arrivalsAt(List<Integer> codes) {
        List<LiveFeed.Eta> out = new ArrayList<>();
        synchronized (etaCache) {
            long now = now();
            StringBuilder request = new StringBuilder();
            List<Integer> missing = new ArrayList<>();
            for (int code : codes) {
                CachedEtas cached = etaCache.get(code);
                if (code <= 0
                        || missing.contains(code)
                        || (cached != null && now - cached.fetchedAt < 25)
                        || missing.size() >= 30) {
                    continue;
                }
                missing.add(code);
                request.append(request.length() == 0 ? "" : "+").append(code);
            }
            // curlbus.app blocks clients that send more than five requests in ten seconds.
            while (!recentCalls.isEmpty() && now - recentCalls.get(0) >= 11) {
                recentCalls.remove(0);
            }
            if (!missing.isEmpty() && now >= restUntil && recentCalls.size() < 4) {
                recentCalls.add(now);
                try {
                    List<LiveFeed.Eta> arrivals = LiveFeed.parseArrivals(
                            new ByteArrayInputStream(Http.get(curlbusUrl + request, "application/json", 9000, 4 << 20)),
                            now);
                    for (int code : missing) {
                        CachedEtas entry = new CachedEtas();
                        entry.fetchedAt = now;
                        entry.etas = new ArrayList<>();
                        for (LiveFeed.Eta arrival : arrivals) {
                            if (arrival.stopCode == code) {
                                entry.etas.add(arrival);
                            }
                        }
                        etaCache.put(code, entry);
                    }
                    restSeconds = 300;
                } catch (Http.HttpError e) {
                    if (e.code == 403 || e.code == 429 || e.code == 503) {
                        restUntil = now + Math.max(restSeconds, Math.min(3600, e.retryAfter));
                        restSeconds = Math.min(3600, restSeconds * 2);
                    } else {
                        restUntil = now + 20;
                    }
                } catch (IOException e) {
                    restUntil = now + 20;
                } catch (RuntimeException e) {
                    restUntil = now + 60;
                }
            }
            for (int code : codes) {
                CachedEtas cached = etaCache.get(code);
                if (cached != null && now - cached.fetchedAt < 120) {
                    for (LiveFeed.Eta arrival : cached.etas) {
                        if (!out.contains(arrival)) {
                            out.add(arrival);
                        }
                    }
                }
            }
        }
        return out;
    }

    static void onMainThread(Runnable task) {
        MAIN_THREAD.post(task);
    }
}

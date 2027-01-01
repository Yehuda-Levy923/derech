package com.derech.app;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;

/**
 * FOSSGIS's walking directions on OpenStreetMap data. Its usage policy allows one request a second, so
 * all requests go through here, and it is left alone for a while when it refuses or doesn't answer.
 */
final class WalkServer {
    static String url = "https://routing.openstreetmap.de/routed-foot/";
    // Tests shorten this.
    static long requestGapMillis = 1100;

    // Now and then a request is never answered, while the same one works right after.
    static int[] timeoutMillis = {4000, 10000, 10000};

    private static final int LARGEST_ANSWER = 1 << 19;
    private static final long NO_CONNECTION_REST = 20000;
    private static final long BUSY_REST = 120000;
    private static final long REFUSED_REST = 900000;

    private static long sentAt;
    private static volatile long restUntil;
    private static int failures;
    // Epoch seconds of the last answer, or 0.
    private static volatile long answeredAt;

    static synchronized void reset() {
        sentAt = restUntil = failures = 0;
        answeredAt = 0;
    }

    static boolean isResting() {
        return System.currentTimeMillis() < restUntil;
    }

    static long answeredAt() {
        return answeredAt;
    }

    /**
     * Asks for a path such as "route/v1/foot/35.2,31.7;35.3,31.8". Waits for its turn.
     *
     * @throws Http.HttpError if the server refuses or can't work out this request
     */
    static byte[] ask(String request) throws IOException, InterruptedException {
        try {
            byte[] answer = get(request);
            noteAnswer();
            return answer;
        } catch (Http.HttpError e) {
            if (e.code == 400 || e.code == 404) {
                // It works, but not for this request.
                noteAnswer();
            } else {
                boolean isRefusal = e.code == 403 || e.code == 429;
                rest(Math.max(e.retryAfter * 1000L, isRefusal ? REFUSED_REST : BUSY_REST));
            }
            throw e;
        } catch (IOException e) {
            // Usually the phone's own connection, which can be back in a moment.
            rest(NO_CONNECTION_REST);
            throw e;
        }
    }

    private static byte[] get(String request) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            waitForTurn();
            try {
                return Http.get(url + request, "application/json", timeoutMillis[attempt], LARGEST_ANSWER);
            } catch (SocketTimeoutException | SocketException e) {
                boolean isOffline = e instanceof ConnectException || e instanceof NoRouteToHostException;
                if (isOffline || attempt == timeoutMillis.length - 1) {
                    throw e;
                }
            }
        }
    }

    /** The gap counts from when a request really goes out, which can be later than planned on a busy phone. */
    private static synchronized void waitForTurn() throws IOException, InterruptedException {
        if (isResting()) {
            throw new IOException("leaving the walking server alone");
        }
        long wait = sentAt + requestGapMillis - System.currentTimeMillis();
        if (wait > 0) {
            Thread.sleep(Math.min(wait, requestGapMillis));
        }
        sentAt = System.currentTimeMillis();
    }

    private static synchronized void noteAnswer() {
        failures = 0;
        answeredAt = System.currentTimeMillis() / 1000;
    }

    private static synchronized void rest(long millis) {
        failures++;
        restUntil = System.currentTimeMillis() + millis * Math.min(8, failures);
    }
}

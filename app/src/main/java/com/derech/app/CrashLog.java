package com.derech.app;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Keeps the reason for a crash on the phone, to show it the next time the app opens. */
final class CrashLog {
    // A crash this soon after the start may keep the app from opening at all.
    private static final long EARLY_MILLIS = 15000;
    private static final int MOST_LENGTH = 8000;
    private static final String EARLY = "early\n";

    static void watch(Context context) {
        long startedAt = SystemClock.elapsedRealtime();
        Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                save(context, error, SystemClock.elapsedRealtime() - startedAt < EARLY_MILLIS);
            } catch (IOException | RuntimeException e) {
                // The crash itself matters more.
            } finally {
                if (system != null) {
                    system.uncaughtException(thread, error);
                }
            }
        });
    }

    static void save(Context context, Throwable error, boolean isEarly) throws IOException {
        StringWriter trace = new StringWriter();
        error.printStackTrace(new PrintWriter(trace));
        String text = "Derech " + Renew.installedName(context) + ", Android " + Build.VERSION.RELEASE + ", "
                + Build.MODEL + "\n" + trace;
        String kept = (isEarly ? EARLY : "") + text.substring(0, Math.min(MOST_LENGTH, text.length()));
        Files.write(file(context).toPath(), kept.getBytes(StandardCharsets.UTF_8));
    }

    static boolean isAny(Context context) {
        return file(context).exists();
    }

    static boolean wasEarly(Context context) {
        return read(context).startsWith(EARLY);
    }

    /** Returns the reason and forgets it. */
    static String take(Context context) {
        String text = read(context);
        file(context).delete();
        return text.startsWith(EARLY) ? text.substring(EARLY.length()) : text;
    }

    private static String read(Context context) {
        try {
            return new String(Files.readAllBytes(file(context).toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static File file(Context context) {
        return new File(context.getFilesDir(), "crash.txt");
    }
}

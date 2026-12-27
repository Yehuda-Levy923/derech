package com.derech.app;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

/** Downloads and imports the national timetable. */
final class TimetableUpdater {
    /** The Ministry's file, with the Mobility Database's daily copy as a fallback. */
    static String[] SOURCES = {
        "https://gtfs.mot.gov.il/gtfsfiles/israel-public-transportation.zip",
        "https://files.mobilitydatabase.org/mdb-2519/latest.zip"
    };

    static final int DAYS_AHEAD = 35;

    static volatile boolean running;
    static volatile String stage = "";
    static volatile int percent;
    static volatile String problem;

    interface StopSignal {
        boolean isStopped();
    }

    /** Returns true if the device now has a current timetable. */
    static boolean run(Context context, boolean force, StopSignal stop) {
        synchronized (TimetableUpdater.class) {
            if (running) {
                return false;
            }
            running = true;
        }
        problem = null;
        percent = 0;
        stage = "Starting";
        try {
            AppData.load(context);
            IOException first = null;
            deleteLeftovers(context);
            for (String src : SOURCES) {
                GtfsImporter.GtfsSource zip = null;
                try {
                    // Import directly from the server, so the 150 MB file is never stored.
                    long stamp;
                    stage = "Connecting";
                    percent = 0;
                    try {
                        RemoteZip remote = new RemoteZip(src, stop);
                        stamp = remote.modifiedAt;
                        if (isCurrent(stamp, force)) {
                            Prefs.timetableCheckedAt(context, System.currentTimeMillis());
                            return true;
                        }
                        zip = remote;
                    } catch (RemoteZip.RangesUnsupported e) {
                        stamp = download(context, src, downloadFile(context), force, stop);
                        if (stamp < 0) {
                            Prefs.timetableCheckedAt(context, System.currentTimeMillis());
                            return true;
                        }
                        zip = new GtfsImporter.LocalZip(downloadFile(context));
                    }
                    Timetable timetable = GtfsImporter.build(
                            zip,
                            AppData.timetableFile(context),
                            IsraelTime.dayOf(AppData.now()) - 1,
                            DAYS_AHEAD,
                            stamp,
                            new GtfsImporter.Progress() {
                                @Override
                                public void onProgress(String newStage, int newPercent) {
                                    stage = newStage;
                                    percent = newPercent;
                                }

                                @Override
                                public boolean isCancelled() {
                                    return stop.isStopped();
                                }
                            });
                    AppData.useTimetable(timetable);
                    if (AppData.usualDelays != null) {
                        AppData.usualDelays.dropOldRoutes(timetable);
                    }
                    Alarms.rescheduleAll(context);
                    Prefs.timetableCheckedAt(context, System.currentTimeMillis());
                    return true;
                } catch (GtfsImporter.Cancelled e) {
                    problem = "Stopped";
                    return false;
                } catch (IOException e) {
                    if (first == null) {
                        first = e;
                    }
                    if (stop.isStopped()) {
                        problem = "Stopped";
                        return false;
                    }
                } finally {
                    if (zip != null) {
                        try {
                            zip.close();
                        } catch (IOException e) {
                            // Nothing was saved.
                        }
                    }
                    deleteLeftovers(context);
                }
            }
            problem = first == null ? "The download failed" : capitalize(AppData.describe(first));
            return false;
        } catch (OutOfMemoryError e) {
            problem = "The phone ran out of memory preparing the timetable. Close other apps and try again";
            return false;
        } finally {
            running = false;
        }
    }

    private static File downloadFile(Context context) {
        return new File(context.getCacheDir(), "timetable.zip");
    }

    private static void deleteLeftovers(Context context) {
        for (String suffix : new String[] {"", ".part", ".note"}) {
            File file = new File(downloadFile(context).getPath() + suffix);
            if (file.exists()) {
                file.delete();
            }
        }
    }

    /** True if this file is already imported and still covers at least a week. */
    private static boolean isCurrent(long stamp, boolean force) {
        Timetable timetable = AppData.timetable;
        return !force
                && timetable != null
                && stamp > 0
                && stamp == timetable.feedModifiedAt
                && timetable.lastDay() - IsraelTime.dayOf(AppData.now()) >= 7;
    }

    private static String capitalize(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * Downloads to a file, resuming if possible. Returns its modification time, or -1 if it is
     * already imported.
     */
    private static long download(Context context, String src, File target, boolean force, StopSignal stop)
            throws IOException {
        File part = new File(target.getPath() + ".part");
        File note = new File(target.getPath() + ".note");
        String tag = note.exists() ? new String(Http.read(new FileInputStream(note), 4096), "UTF-8") : "";
        long have = part.exists() && tag.startsWith(src + "\n") ? part.length() : 0;
        String mark = have > 0 ? tag.substring(src.length() + 1) : "";
        if (mark.length() == 0) {
            have = 0;
        }
        stage = "Downloading the timetable";
        HttpURLConnection connection = Http.open(src, 30000);
        try {
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (have > 0) {
                connection.setRequestProperty("Range", "bytes=" + have + "-");
                connection.setRequestProperty("If-Range", mark);
            }
            int code = connection.getResponseCode();
            if (code != 200 && code != 206) {
                part.delete();
                throw new Http.HttpError(code, 0);
            }
            if (code == 200) {
                have = 0;
            }
            long stamp = connection.getLastModified();
            if (isCurrent(stamp, force)) {
                return -1;
            }
            String newTag = connection.getHeaderField("ETag");
            if (newTag == null || newTag.startsWith("W/")) {
                newTag = connection.getHeaderField("Last-Modified");
            }
            FileOutputStream output = new FileOutputStream(note);
            output.write((src + "\n" + (newTag == null ? "" : newTag)).getBytes("UTF-8"));
            output.close();
            long len = connection.getContentLengthLong();
            long all = len < 0 ? -1 : have + len;
            long got = have;
            if (len > 0 && target.getParentFile().getUsableSpace() < len + (60L << 20)) {
                throw new IOException("not enough free space: " + (len + (60L << 20) >> 20) + " MB is needed");
            }
            InputStream in = connection.getInputStream();
            FileOutputStream out = new FileOutputStream(part, have > 0);
            try {
                byte[] chunk = new byte[1 << 16];
                int read;
                while ((read = in.read(chunk)) > 0) {
                    if (stop.isStopped()) {
                        throw new GtfsImporter.Cancelled();
                    }
                    out.write(chunk, 0, read);
                    got += read;
                    percent = all > 0 ? (int) (got * 100 / all) : 0;
                    stage = "Downloading the timetable, " + (got >> 20) + (all > 0 ? " of " + (all >> 20) : "") + " MB";
                }
            } finally {
                out.close();
            }
            if (all > 0 && got < all) {
                throw new IOException("the download was cut off");
            }
            target.delete();
            if (!part.renameTo(target)) {
                throw new IOException("could not save the download");
            }
            note.delete();
            return Math.max(0, stamp);
        } finally {
            connection.disconnect();
        }
    }
}

package com.derech.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import java.util.Calendar;

/** Updates the timetable every other day on Wi-Fi, and records delays once an hour. */
public class UpdateJob extends JobService {
    private volatile boolean stopped;

    static void schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (!Prefs.autoUpdate(context)) {
            scheduler.cancel(1);
            return;
        }
        if (scheduler.getPendingJob(1) != null) {
            return;
        }
        scheduler.schedule(new JobInfo.Builder(1, new ComponentName(context, UpdateJob.class))
                .setPeriodic(2 * 86400000L, 12 * 3600000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build());
    }

    static void scheduleLearning(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (!Prefs.learnDelays(context)) {
            scheduler.cancel(2);
            return;
        }
        if (scheduler.getPendingJob(2) != null) {
            return;
        }
        scheduler.schedule(new JobInfo.Builder(2, new ComponentName(context, UpdateJob.class))
                .setPeriodic(3600000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build());
    }

    @Override
    public boolean onStartJob(JobParameters job) {
        if (job.getJobId() == 2) {
            int hour = IsraelTime.calendar(AppData.now()).get(Calendar.HOUR_OF_DAY);
            if (hour >= 1 && hour < 5 || !AppData.timetableFile(this).exists()) {
                return false;
            }
            new Thread("usual delays") {
                @Override
                public void run() {
                    if (AppData.load(getApplicationContext())) {
                        AppData.refreshLiveFeed();
                    }
                    jobFinished(job, false);
                }
            }.start();
            return true;
        }
        if (TimetableUpdater.running) {
            return false;
        }
        stopped = false;
        new Thread("timetable") {
            @Override
            public void run() {
                boolean ok = TimetableUpdater.run(getApplicationContext(), false, () -> stopped);
                jobFinished(job, !ok);
            }
        }.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters job) {
        if (job.getJobId() == 1) {
            stopped = true;
        }
        return job.getJobId() == 1;
    }
}

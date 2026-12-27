package com.derech.app;

import android.app.AlarmManager;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Home screen widget with a stop's next departures. Refreshes about once a minute while the screen
 * is on, using an alarm that doesn't wake the device.
 */
public class StopWidget extends AppWidgetProvider {
    private static int[] widgetIds(Context context) {
        return AppWidgetManager.getInstance(context).getAppWidgetIds(new ComponentName(context, StopWidget.class));
    }

    static void refreshNow(Context context) {
        if (widgetIds(context).length > 0) {
            context.sendBroadcast(new Intent(context, Wake.class).setAction(Wake.WIDGET));
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        refreshNow(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        refreshNow(context);
    }

    @Override
    public void onDeleted(Context context, int[] ids) {
        for (int widgetId : ids) {
            Prefs.widgetStopCode(context, widgetId, 0);
            Prefs.widgetLineKey(context, widgetId, "");
        }
    }

    @Override
    public void onDisabled(Context context) {
        Alarms.cancel(context, Wake.WIDGET);
    }

    private static void scheduleNext(Context context) {
        context.getSystemService(AlarmManager.class)
                .set(
                        AlarmManager.ELAPSED_REALTIME,
                        SystemClock.elapsedRealtime() + 60000,
                        Alarms.pendingIntent(context, Wake.WIDGET));
    }

    /** Call off the main thread. */
    static void update(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length == 0) {
            return;
        }
        scheduleNext(context);
        PowerManager power = context.getSystemService(PowerManager.class);
        if (!power.isInteractive()) {
            return;
        }
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (!AppData.load(context)) {
            for (int widgetId : ids) {
                manager.updateAppWidget(
                        widgetId, messageView(context, "Derech", "Open the app once to get the timetable"));
            }
            return;
        }
        List<Integer> codes = new ArrayList<>();
        for (int widgetId : ids) {
            int stopCode = Prefs.widgetStopCode(context, widgetId);
            if (stopCode != 0 && !codes.contains(stopCode)) {
                codes.add(stopCode);
            }
        }
        AppData.refreshLiveFeed();
        List<LiveFeed.Eta> etas = codes.isEmpty() ? new ArrayList<LiveFeed.Eta>() : AppData.arrivalsAt(codes);
        for (int widgetId : ids) {
            int stopCode = Prefs.widgetStopCode(context, widgetId);
            if (stopCode == 0) {
                continue;
            }
            int high = manager.getAppWidgetOptions(widgetId).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 180);
            manager.updateAppWidget(
                    widgetId,
                    buildView(
                            context,
                            AppData.timetable,
                            AppData.lines,
                            stopCode,
                            Prefs.widgetLineKey(context, widgetId),
                            widgetId,
                            AppData.freshLiveFeed(),
                            etas,
                            AppData.now(),
                            Math.max(1, Math.min(8, (high - 50) / 38))));
        }
    }

    private static RemoteViews messageView(Context context, String title, String subtitle) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget);
        views.setTextViewText(R.id.w_name, title);
        views.setTextViewText(R.id.w_time, "");
        views.removeAllViews(R.id.w_rows);
        setNote(context, views, subtitle);
        views.setOnClickPendingIntent(
                R.id.w_root,
                Notifications.activityIntent(
                        context,
                        90,
                        new Intent(context, MainActivity.class)
                                .setAction(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)));
        views.setOnClickPendingIntent(R.id.w_again, Alarms.pendingIntent(context, Wake.WIDGET));
        return views;
    }

    private static void setNote(Context context, RemoteViews views, String text) {
        RemoteViews row = new RemoteViews(context.getPackageName(), R.layout.widget_row);
        row.setTextViewText(R.id.w_to, text);
        row.setViewVisibility(R.id.w_line, View.GONE);
        views.addView(R.id.w_rows, row);
    }

    static RemoteViews buildView(
            Context context,
            Timetable timetable,
            Lines lines,
            int code,
            String line,
            int id,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            long now,
            int rows) {
        int stop = -1;
        for (int i = 0; i < timetable.stopCount(); i++) {
            if (timetable.stopCode[i] == code && timetable.isServed(i)) {
                stop = i;
                break;
            }
        }
        if (stop < 0) {
            return messageView(context, "Stop " + code, "Not in the current timetable");
        }
        Map<Long, Long> arrivals = LiveFeed.arrivalsByTrip(timetable, etas, code);
        List<Lines.Departure> departures =
                lines.nextDepartures(stop, live, arrivals, now, line.length() > 0 ? 1000 : rows);
        if (line.length() > 0) {
            Lines.Line wantedLine = lines.lineByKey(line);
            List<Lines.Departure> only = new ArrayList<>();
            if (wantedLine != null) {
                for (Lines.Departure departure : departures) {
                    if (only.size() < rows && lines.byPattern[timetable.linePattern[departure.line]] == wantedLine.id) {
                        only.add(departure);
                    }
                }
            }
            departures = only;
        }
        RemoteViews views = messageView(context, Names.stopName(timetable, stop), "");
        views.setTextViewText(R.id.w_code, Names.CODE_PREFIX + code + ")");
        views.removeAllViews(R.id.w_rows);
        views.setTextViewText(
                R.id.w_time, (live == null && arrivals.isEmpty() ? "no live, " : "") + IsraelTime.formatTime(now));
        for (Lines.Departure departure : departures) {
            RemoteViews row = new RemoteViews(context.getPackageName(), R.layout.widget_row);
            int route = timetable.routeOf(departure.line);
            row.setTextViewText(R.id.w_line, Names.lineName(timetable, route));
            row.setInt(R.id.w_line, "setBackgroundColor", Names.operatorColor(timetable, route));
            row.setTextViewText(R.id.w_to, Names.destination(timetable, timetable.linePattern[departure.line]));
            row.setTextViewText(
                    R.id.w_at,
                    (IsraelTime.dayOf(departure.expected) != IsraelTime.dayOf(now)
                                    ? Names.shortDayName(IsraelTime.weekday(IsraelTime.dayOf(departure.expected))) + " "
                                    : "")
                            + IsraelTime.formatTime(departure.expected));
            MissChance.Doubt doubt = MissChance.doubtAbout(
                    timetable, live, departure.line, departure.trip, departure.day, departure.predicted, now);
            String time = departure.live
                    ? "● live, " + RowViews.describeDelay(departure.expected - departure.scheduled)
                    : doubt != null && doubt.isStrong() ? "○ may not come" : "○ scheduled";
            row.setTextViewText(R.id.w_note, time);
            int col = context.getColor(
                    departure.live
                            ? R.color.w_live
                            : doubt != null && doubt.isStrong() ? R.color.w_warn : R.color.w_muted);
            row.setTextColor(R.id.w_note, col);
            if (departure.live) {
                row.setTextColor(R.id.w_at, col);
            }
            views.addView(R.id.w_rows, row);
        }
        if (departures.isEmpty()) {
            setNote(context, views, "Nothing in the next 24 hours");
        }
        views.setOnClickPendingIntent(
                R.id.w_root,
                Notifications.activityIntent(
                        context,
                        1000000 + id,
                        new Intent(context, StopActivity.class)
                                .putExtra("code", code)
                                .putExtra("stop", stop)));
        return views;
    }
}

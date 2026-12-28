package com.derech.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.MotionEvent;

/** Base for screens that need the timetable: loads it, then refreshes while visible. */
abstract class BaseActivity extends Activity {
    Ui ui;
    Timetable timetable;
    Lines lines;
    private boolean started;
    final Stillness stillness = new Stillness();

    /** Lets a screen outside this hierarchy reuse the shared row views. */
    void adopt(Ui ui) {
        this.ui = ui;
        timetable = AppData.timetable;
        lines = AppData.lines;
    }

    private final Runnable refreshLoop = new Runnable() {
        @Override
        public void run() {
            if (started) {
                refresh();
                AppData.MAIN_THREAD.postDelayed(this, refreshInterval());
            }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        stillness.watch(getWindow().getDecorView());
        ui = new Ui(this);
        timetable = AppData.timetable;
        lines = AppData.lines;
        if (timetable != null) {
            onTimetableReady(state);
            return;
        }
        Bundle savedState = state;
        Context app = getApplicationContext();
        AppData.BACKGROUND.execute(() -> {
            boolean loaded = AppData.load(app);
            AppData.onMainThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!loaded) {
                    startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                    finish();
                    return;
                }
                timetable = AppData.timetable;
                lines = AppData.lines;
                onTimetableReady(savedState);
                if (started) {
                    AppData.MAIN_THREAD.removeCallbacks(refreshLoop);
                    refreshLoop.run();
                }
            });
        });
    }

    abstract void onTimetableReady(Bundle state);

    /**
     * Called on the main thread when the screen opens and every {@link #refreshInterval} after
     * that.
     */
    void refresh() {}

    long refreshInterval() {
        return 20000;
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        Ui.showPendingToast(this);
        GuideService.onAppVisible(this);
        if (timetable != null) {
            if (timetable != AppData.timetable && AppData.timetable != null) {
                recreate();
                return;
            }
            AppData.MAIN_THREAD.post(refreshLoop);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        AppData.MAIN_THREAD.removeCallbacks(refreshLoop);
    }

    boolean isShowing() {
        return started && !isFinishing();
    }

    void open(Class<?> screen, Object... extras) {
        Intent intent = new Intent(this, screen);
        for (int n = 0; n + 1 < extras.length; n += 2) {
            Object value = extras[n + 1];
            if (value instanceof Integer) {
                intent.putExtra((String) extras[n], (Integer) value);
            } else if (value instanceof Long) {
                intent.putExtra((String) extras[n], (Long) value);
            } else if (value instanceof Double) {
                intent.putExtra((String) extras[n], (Double) value);
            } else {
                intent.putExtra((String) extras[n], String.valueOf(value));
            }
        }
        startActivity(intent);
    }

    /** Runs one task in the background and then the other on the main thread. */
    void runInBackground(Runnable background, Runnable afterwards) {
        AppData.BACKGROUND.execute(() -> {
            background.run();
            AppData.onMainThread(() -> redraw(afterwards));
        });
    }

    /** Runs a redraw nobody asked for, once nothing moves. */
    void redraw(Runnable redraw) {
        stillness.run(() -> {
            if (!isFinishing() && !isDestroyed()) {
                redraw.run();
            }
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        stillness.onTouch(event);
        return super.dispatchTouchEvent(event);
    }
}

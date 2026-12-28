package com.derech.app;

import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayDeque;

/** Holds redraws back while a finger is down or a list is still moving, since they would interrupt it. */
final class Stillness {
    private static final long SETTLE_MILLIS = 150;

    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    private boolean isTouched;
    private long movedAt = -SETTLE_MILLIS;

    void watch(View root) {
        root.getViewTreeObserver().addOnScrollChangedListener(() -> movedAt = SystemClock.uptimeMillis());
    }

    void onTouch(MotionEvent event) {
        int action = event.getActionMasked();
        isTouched = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL;
        movedAt = SystemClock.uptimeMillis();
    }

    /** Runs a redraw now, or in the order given once nothing moves. */
    void run(Runnable redraw) {
        waiting.add(redraw);
        if (waiting.size() == 1) {
            runWaiting();
        }
    }

    private void runWaiting() {
        if (isTouched || SystemClock.uptimeMillis() - movedAt < SETTLE_MILLIS) {
            AppData.MAIN_THREAD.postDelayed(this::runWaiting, 50);
            return;
        }
        for (Runnable next = waiting.poll(); next != null; next = waiting.poll()) {
            next.run();
        }
    }

    /** Scrolls a new view as soon as it has a size, so that it's never drawn at the start first. */
    static void scrollWhenLaidOut(View scroller, Runnable scroll) {
        scroller.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View view, int l, int t, int r, int b, int oldL, int oldT, int oldR, int oldB) {
                view.removeOnLayoutChangeListener(this);
                scroll.run();
            }
        });
    }
}

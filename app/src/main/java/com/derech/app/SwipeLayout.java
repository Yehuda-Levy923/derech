package com.derech.app;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

/** Lets the user swipe sideways between items while vertical scrolling still works. */
final class SwipeLayout extends LinearLayout {
    Listener listener;
    // True while touched, when the content must not change.
    boolean isHeld;
    private final int touchSlop;
    private final boolean rightToLeft;
    private float x0;
    private float y0;
    private boolean moving;

    interface Listener {
        boolean canGo(int by);

        void onSwipe(int by);
    }

    SwipeLayout(Context context, boolean rtl) {
        super(context);
        this.rightToLeft = rtl;
        setOrientation(VERTICAL);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClipChildren(false);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            isHeld = true;
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            isHeld = false;
        }
        return handled;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        return track(event, false);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        track(event, true);
        return true;
    }

    private boolean track(MotionEvent event, boolean own) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = event.getX();
                y0 = event.getY();
                moving = false;
                return false;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getX() - x0;
                float dy = event.getY() - y0;
                if (!moving && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    moving = true;
                    x0 = event.getX();
                    dx = 0;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (moving) {
                    // Resist at either end.
                    moveTo(listener != null && listener.canGo(stepFor(dx)) ? dx : dx / 4);
                }
                return moving;
            case MotionEvent.ACTION_UP:
                if (!moving) {
                    return false;
                }
                moving = false;
                float distance = event.getX() - x0;
                int step = stepFor(distance);
                isHeld = false;
                if (listener != null
                        && Math.abs(distance)
                                > Math.min(getWidth() / 5f, 90 * getResources().getDisplayMetrics().density)
                        && listener.canGo(step)) {
                    moveTo(0);
                    listener.onSwipe(step);
                    slideIn(distance < 0 ? 1 : -1);
                } else {
                    settleBack();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (moving) {
                    settleBack();
                }
                moving = false;
                return true;
            default:
                return moving;
        }
    }

    private int stepFor(float dx) {
        return dx < 0 == rightToLeft ? -1 : 1;
    }

    private void moveTo(float distance) {
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).setTranslationX(distance);
        }
    }

    private void settleBack() {
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).animate().translationX(0).setDuration(120);
        }
    }

    void slideIn(int side) {
        for (int i = 0; i < getChildCount(); i++) {
            View view = getChildAt(i);
            view.setTranslationX(side * getWidth() / 3f);
            view.animate().translationX(0).setDuration(140);
        }
    }
}

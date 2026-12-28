package com.derech.app;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;

/** A vertical wheel picker. A fling stops at round minutes; a slow drag stops at any. */
final class WheelPicker extends View {
    private final Ui ui;
    private final String label;
    private final int roundMinutes;
    private String[] rows = {""};
    private float offset;
    private int selected;
    private Listener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private VelocityTracker velocity;
    private float touchY;
    private float lastTouchY;
    private boolean dragging;
    private ValueAnimator animator;

    interface Listener {
        void onSelected(int index);
    }

    WheelPicker(Ui ui, String label, int roundMinutes, Listener on) {
        super(ui.context);
        this.ui = ui;
        this.label = label;
        this.roundMinutes = roundMinutes;
        this.listener = on;
        paint.setTextAlign(Paint.Align.CENTER);
        setFocusable(true);
    }

    void setRows(String[] newRows, int index) {
        rows = newRows;
        selected = index;
        if (animator == null) {
            offset = index;
        }
        announce();
        invalidate();
    }

    private void announce() {
        setContentDescription(label + " " + rows[selected]);
    }

    private float rowHeight() {
        return ui.dp(46);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (int) (rowHeight() * 5));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float step = rowHeight();
        float mid = getHeight() / 2f;
        float scaledDensity = getResources().getDisplayMetrics().scaledDensity;
        for (int i = Math.max(0, (int) offset - 3); i < rows.length && i < offset + 4; i++) {
            float off = i - offset;
            float far = Math.min(1, Math.abs(off) / 2.6f);
            paint.setTypeface(Math.abs(off) < 0.5f ? Ui.BOLD : Ui.REGULAR);
            paint.setTextSize((22 - 5 * Math.min(1, Math.abs(off))) * scaledDensity);
            paint.setColor(Math.abs(off) < 0.5f ? ui.ACCENT : ui.INK);
            float textWidth = paint.measureText(rows[i]);
            float room = getWidth() - ui.dp(6);
            if (textWidth > room) {
                paint.setTextSize(paint.getTextSize() * room / textWidth);
            }
            paint.setAlpha((int) (255 * (1 - far * far * 0.85f)));
            canvas.drawText(rows[i], getWidth() / 2f, mid + off * step - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (velocity == null) {
            velocity = VelocityTracker.obtain();
        }
        velocity.addMovement(event);
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (animator != null) {
                    ValueAnimator animation = animator;
                    animator = null;
                    animation.cancel();
                }
                touchY = lastTouchY = y;
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.abs(y - touchY) < ui.dp(6)) {
                    return true;
                }
                dragging = true;
                offset = Math.max(-0.4f, Math.min(rows.length - 0.6f, offset - (y - lastTouchY) / rowHeight()));
                lastTouchY = y;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                velocity.computeCurrentVelocity(1000);
                float speed = velocity.getYVelocity();
                velocity.recycle();
                velocity = null;
                if (!dragging) {
                    performClick();
                    scrollToRow(Math.round(offset + (y - getHeight() / 2f) / rowHeight()));
                    return true;
                }
                int to = Math.round(offset - speed / rowHeight() * 0.22f);
                if (Math.abs(speed) > ui.dp(350) && roundMinutes > 1) {
                    to = nearestTo(to);
                }
                scrollToRow(to);
                return true;
            case MotionEvent.ACTION_CANCEL:
                velocity.recycle();
                velocity = null;
                scrollToRow(Math.round(offset));
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private int nearestTo(int index) {
        index = Math.max(0, Math.min(rows.length - 1, index));
        for (int distance = 0; distance < rows.length; distance++) {
            for (int candidate : new int[] {index - distance, index + distance}) {
                if (candidate >= 0 && candidate < rows.length && isRound(rows[candidate])) {
                    return candidate;
                }
            }
        }
        return index;
    }

    /** Takes minutes such as "05", times such as "9:30", and "Now". */
    private boolean isRound(String row) {
        String minutes = row.substring(row.indexOf(':') + 1);
        return !Character.isDigit(minutes.charAt(0)) || Integer.parseInt(minutes) % roundMinutes == 0;
    }

    private void scrollToRow(int index) {
        int to = Math.max(0, Math.min(rows.length - 1, index));
        // Select at once; the animation only catches up.
        if (to != selected) {
            selected = to;
            announce();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        ValueAnimator animation = ValueAnimator.ofFloat(offset, to);
        animation.setDuration(Math.min(450, 160 + (int) (Math.abs(offset - to) * 30)));
        animation.setInterpolator(new DecelerateInterpolator());
        animator = animation;
        animation.addUpdateListener(current -> {
            if (animator != animation) {
                return;
            }
            offset = (Float) current.getAnimatedValue();
            invalidate();
            if (current.getAnimatedFraction() >= 1) {
                animator = null;
                offset = selected;
            }
        });
        listener.onSelected(to);
        animation.start();
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setScrollable(true);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            scrollToRow(selected + 1);
            return true;
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            scrollToRow(selected - 1);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }
}

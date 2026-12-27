package com.derech.app;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Lays out children in rows, wrapping when a row is full. */
final class FlowLayout extends ViewGroup {
    private final int gapX;
    private final int gapY;

    FlowLayout(Context context, int gapX, int gapY) {
        super(context);
        this.gapX = gapX;
        this.gapY = gapY;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int x = 0;
        int y = 0;
        int rowHeight = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            measureChild(
                    child,
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            if (x > 0 && x + child.getMeasuredWidth() > width) {
                x = 0;
                y += rowHeight + gapY;
                rowHeight = 0;
            }
            x += child.getMeasuredWidth() + gapX;
            rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
        }
        setMeasuredDimension(width, y + rowHeight);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int x = 0;
        int y = 0;
        for (int i = 0; i < getChildCount(); ) {
            int rowEnd = i;
            int rowHeight = 0;
            int rowWidth = 0;
            while (rowEnd < getChildCount()
                    && (rowWidth == 0 || rowWidth + getChildAt(rowEnd).getMeasuredWidth() <= width)) {
                rowWidth += getChildAt(rowEnd).getMeasuredWidth() + gapX;
                rowHeight = Math.max(rowHeight, getChildAt(rowEnd).getMeasuredHeight());
                rowEnd++;
            }
            x = 0;
            for (; i < rowEnd; i++) {
                View child = getChildAt(i);
                int childTop = y + (rowHeight - child.getMeasuredHeight()) / 2;
                child.layout(x, childTop, x + child.getMeasuredWidth(), childTop + child.getMeasuredHeight());
                x += child.getMeasuredWidth() + gapX;
            }
            y += rowHeight + gapY;
        }
    }
}

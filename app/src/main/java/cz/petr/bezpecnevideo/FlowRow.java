package cz.petr.bezpecnevideo;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/**
 * Lays children out left to right and starts a new row when the next one does not fit, so a profile
 * with many channel tabs keeps every tab on screen. Children use MarginLayoutParams.
 */
final class FlowRow extends ViewGroup {
    private final int rowGap;
    /** Each row is centred (profile tiles) instead of starting at the left edge (tabs). */
    private boolean centered;

    FlowRow(Context context, int rowGap) {
        super(context);
        this.rowGap = rowGap;
    }

    FlowRow centered() { centered = true; return this; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int maxWidth = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE : MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        int x = 0, rowHeight = 0, height = 0, widest = 0;
        boolean anyInRow = false;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            measureChildWithMargins(child, MeasureSpec.makeMeasureSpec(Math.max(0, maxWidth), MeasureSpec.AT_MOST), 0,
                    heightSpec, 0);
            MarginLayoutParams params = (MarginLayoutParams) child.getLayoutParams();
            int w = child.getMeasuredWidth() + params.leftMargin + params.rightMargin;
            int h = child.getMeasuredHeight() + params.topMargin + params.bottomMargin;
            if (anyInRow && x + w > maxWidth) {
                height += rowHeight + rowGap;
                x = 0; rowHeight = 0;
            }
            x += w;
            anyInRow = true;
            widest = Math.max(widest, x);
            rowHeight = Math.max(rowHeight, h);
        }
        height += rowHeight + getPaddingTop() + getPaddingBottom();
        int width = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(widthSpec)
                : widest + getPaddingLeft() + getPaddingRight();
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int maxWidth = right - left - getPaddingLeft() - getPaddingRight();
        int x = 0, y = getPaddingTop(), rowHeight = 0;
        boolean anyInRow = false;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            MarginLayoutParams params = (MarginLayoutParams) child.getLayoutParams();
            int w = child.getMeasuredWidth() + params.leftMargin + params.rightMargin;
            int h = child.getMeasuredHeight() + params.topMargin + params.bottomMargin;
            if (anyInRow && x + w > maxWidth) {
                y += rowHeight + rowGap;
                x = 0; rowHeight = 0;
            }
            int shift = centered ? (maxWidth - rowWidth(i, maxWidth)) / 2 : 0;
            int childLeft = getPaddingLeft() + shift + x + params.leftMargin, childTop = y + params.topMargin;
            child.layout(childLeft, childTop, childLeft + child.getMeasuredWidth(), childTop + child.getMeasuredHeight());
            x += w;
            anyInRow = true;
            rowHeight = Math.max(rowHeight, h);
        }
    }

    /** Width of the row that starts at child {@code first} (only called for the row's first child's row). */
    private int rowWidth(int index, int maxWidth) {
        // find the start of the row containing index
        int x = 0, start = 0;
        boolean anyInRow = false;
        for (int i = 0; i <= index; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int w = width(child);
            if (anyInRow && x + w > maxWidth) { x = 0; start = i; }
            x += w;
            anyInRow = true;
        }
        int width = 0;
        for (int i = start; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int w = width(child);
            if (width > 0 && width + w > maxWidth) break;
            width += w;
        }
        return width;
    }

    private static int width(View child) {
        MarginLayoutParams params = (MarginLayoutParams) child.getLayoutParams();
        return child.getMeasuredWidth() + params.leftMargin + params.rightMargin;
    }

    @Override protected boolean checkLayoutParams(LayoutParams params) { return params instanceof MarginLayoutParams; }
    @Override protected LayoutParams generateDefaultLayoutParams() {
        return new MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }
    @Override protected LayoutParams generateLayoutParams(LayoutParams params) {
        return params instanceof MarginLayoutParams ? new MarginLayoutParams((MarginLayoutParams) params)
                : new MarginLayoutParams(params);
    }
    @Override public LayoutParams generateLayoutParams(android.util.AttributeSet attrs) {
        return new MarginLayoutParams(getContext(), attrs);
    }
}

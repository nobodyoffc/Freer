package com.fc.freer.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.Nullable;

import com.fc.freer.R;
import com.google.android.material.textfield.TextInputEditText;

/**
 * Multi-line input whose icon row ({@link IoIconsView}, id scanIcon) floats over its bottom-right corner.
 *
 * The XML paddingBottom keeps the last line clear of the icons. That is fine while the box is tall, but
 * on a weighted page with the keyboard up (adjustResize) the box can shrink to ~60dp, and the bottom
 * reserve plus the outlined box's top padding then leave less than one visible line. When fewer than
 * {@link #MIN_VISIBLE_LINES} lines would show, the reserve moves to the end side instead: the text gets
 * the full height and wraps short of the icons.
 */
public class IconAwareEditText extends TextInputEditText {
    private static final int MIN_VISIBLE_LINES = 2;

    private int xmlPaddingEnd = -1;
    private int xmlPaddingBottom = -1;
    private View icons;
    private final View.OnLayoutChangeListener iconsListener =
            (v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol) post(this::updateReserve); };

    public IconAwareEditText(Context context) {
        super(context);
    }

    public IconAwareEditText(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public IconAwareEditText(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (xmlPaddingBottom < 0) {
            xmlPaddingEnd = getPaddingEnd();
            xmlPaddingBottom = getPaddingBottom();
        }
        icons = findIcons();
        if (icons != null) icons.addOnLayoutChangeListener(iconsListener);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (icons != null) icons.removeOnLayoutChangeListener(iconsListener);
        icons = null;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (h != oldh) post(this::updateReserve);
    }

    /** The icons are a sibling of the TextInputLayout, a few levels up. */
    @Nullable
    private View findIcons() {
        ViewParent p = getParent();
        for (int i = 0; i < 4 && p instanceof ViewGroup; i++, p = p.getParent()) {
            View v = ((ViewGroup) p).findViewById(R.id.scanIcon);
            if (v instanceof IoIconsView) return v;
        }
        return null;
    }

    private void updateReserve() {
        if (xmlPaddingBottom < 0 || getHeight() == 0) return;
        int small = getPaddingStart();
        int textRoomWithBottomReserve = getHeight() - getPaddingTop() - xmlPaddingBottom;
        boolean sideMode = icons != null
                && icons.getVisibility() == VISIBLE
                && icons.getWidth() > 0
                && textRoomWithBottomReserve < getLineHeight() * MIN_VISIBLE_LINES;

        int end;
        int bottom;
        if (sideMode) {
            ViewGroup.LayoutParams lp = icons.getLayoutParams();
            int margin = lp instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) lp).getMarginEnd() : 0;
            end = Math.max(xmlPaddingEnd, icons.getWidth() + margin);
            bottom = small;
        } else {
            end = xmlPaddingEnd;
            bottom = xmlPaddingBottom;
        }
        if (end != getPaddingEnd() || bottom != getPaddingBottom()) {
            setPaddingRelative(getPaddingStart(), getPaddingTop(), end, bottom);
        }
    }
}

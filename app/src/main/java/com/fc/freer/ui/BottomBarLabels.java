package com.fc.freer.ui;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fc.freer.R;

/**
 * Puts a short label under each round icon button in a page's bottom bar, so a newcomer can
 * read what a button does before tapping it. The label is the button's contentDescription,
 * which the layouts already carry for screen readers, so the two never drift apart. Every
 * labelled button also gets the same text as its long-press tooltip.
 * <p>
 * Applied from {@code FreerApplication}'s lifecycle callbacks on every resume, so no layout
 * has to change and buttons added after onCreate are picked up the next time the page shows.
 * A bottom-bar button is an {@code @style/ImageButtonStyle} button (a 46dp square
 * ImageButton) sitting in a horizontal LinearLayout that holds no input field: the same style
 * is also used for inline "choose" buttons beside a text field, and those stay bare.
 * <p>
 * The button keeps its id and its listeners; it just moves into a small {@link Cell} with the
 * label under it. The cell follows the button: it collapses when the button is GONE, the label
 * hides when the button is INVISIBLE and dims when it is disabled.
 * <p>
 * Settings → "Button labels" turns them off for people who know the icons.
 */
public final class BottomBarLabels {

    private static final String PREFS = "ui_prefs";
    private static final String KEY_SHOW = "show_button_labels";

    private static final int BUTTON_DP = 46;
    private static final float LABEL_SP = 11f;
    private static final int LABEL_MAX_LINES = 2;

    private BottomBarLabels() {}

    public static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_SHOW, true);
    }

    public static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_SHOW, enabled).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Labels the activity's bottom bars, or hides labels already added if the setting is off. */
    public static void apply(@NonNull Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) return;
        boolean show = isEnabled(activity);
        int buttonPx = dp(activity, BUTTON_DP);
        scan((ViewGroup) content, show, buttonPx);
    }

    private static void scan(ViewGroup group, boolean show, int buttonPx) {
        if (group instanceof AdapterView || group instanceof RecyclerView) return;
        if (group instanceof Cell) {
            ((Cell) group).setLabelShown(show);
            return;
        }
        // Copy first: wrapping a child changes the group's children while we walk them.
        int n = group.getChildCount();
        View[] children = new View[n];
        for (int i = 0; i < n; i++) children[i] = group.getChildAt(i);
        boolean isBar = group instanceof LinearLayout
                && ((LinearLayout) group).getOrientation() == LinearLayout.HORIZONTAL
                && !holdsInput(group);
        for (View child : children) {
            if (isBar && show && isBarButton(child, buttonPx)) {
                wrap((LinearLayout) group, (ImageButton) child);
            } else if (child instanceof ViewGroup) {
                scan((ViewGroup) child, show, buttonPx);
            }
        }
    }

    private static boolean isBarButton(View v, int buttonPx) {
        if (!(v instanceof ImageButton)) return false;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null || Math.abs(lp.width - buttonPx) > 1 || Math.abs(lp.height - buttonPx) > 1) {
            return false;
        }
        return !TextUtils.isEmpty(v.getContentDescription());
    }

    private static boolean holdsInput(View v) {
        if (v instanceof EditText || v instanceof Spinner) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (holdsInput(g.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void wrap(LinearLayout bar, ImageButton button) {
        ViewParent parent = button.getParent();
        if (parent != bar) return;
        int index = bar.indexOfChild(button);
        LinearLayout.LayoutParams old = (LinearLayout.LayoutParams) button.getLayoutParams();

        Cell cell = new Cell(bar.getContext(), button);

        // The cell takes the button's place and its horizontal room (width plus side margins),
        // so the label can use the full width; the button keeps its own margins inside it.
        LinearLayout.LayoutParams cellLp;
        if (old.width > 0 && old.weight == 0) {
            cellLp = new LinearLayout.LayoutParams(
                    old.width + old.getMarginStart() + old.getMarginEnd(),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        } else {
            cellLp = new LinearLayout.LayoutParams(old.width, ViewGroup.LayoutParams.WRAP_CONTENT,
                    old.weight);
        }
        cellLp.gravity = old.gravity;

        LinearLayout.LayoutParams buttonLp = new LinearLayout.LayoutParams(old.width > 0 ? old.width
                : ViewGroup.LayoutParams.WRAP_CONTENT, old.height);
        buttonLp.setMargins(old.leftMargin, old.topMargin, old.rightMargin, 0);
        buttonLp.setMarginStart(old.getMarginStart());
        buttonLp.setMarginEnd(old.getMarginEnd());
        buttonLp.gravity = Gravity.CENTER_HORIZONTAL;

        bar.removeViewAt(index);
        cell.addView(button, buttonLp);
        cell.addLabel(old.bottomMargin);
        bar.addView(cell, index, cellLp);

        // A taller cell must not push a plain text Button in the same bar off its baseline.
        bar.setBaselineAligned(false);
        bar.setGravity((bar.getGravity() & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
                | Gravity.CENTER_VERTICAL);
    }

    private static int dp(Context c, float dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                c.getResources().getDisplayMetrics()));
    }

    /** One icon button with its label under it; mirrors the button's state. */
    static final class Cell extends LinearLayout {
        private final ImageButton button;
        private TextView label;
        private boolean labelShown = true;
        private final ViewTreeObserver.OnPreDrawListener sync = () -> {
            syncLabel();
            return true;
        };

        Cell(Context context, ImageButton button) {
            super(context);
            this.button = button;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setClipChildren(false);
            setClipToPadding(false);
        }

        void addLabel(int bottomMarginPx) {
            label = new TextView(getContext());
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, LABEL_SP);
            label.setTextColor(resolveColor(android.R.attr.textColorSecondary));
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            label.setMaxLines(LABEL_MAX_LINES);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setIncludeFontPadding(false);
            label.setLineSpacing(0f, 0.95f);
            // The button already speaks its description; don't read it twice.
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            label.setOnClickListener(v -> {
                if (button.getVisibility() == VISIBLE && button.isEnabled()) button.performClick();
            });
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(getContext(), 2);
            lp.bottomMargin = Math.max(bottomMarginPx / 2, dp(getContext(), 2));
            addView(label, lp);
            syncLabel();
        }

        void setLabelShown(boolean shown) {
            if (labelShown == shown) return;
            labelShown = shown;
            syncLabel();
            requestLayout();
        }

        private void syncLabel() {
            if (label == null) return;
            CharSequence desc = button.getContentDescription();
            if (!TextUtils.equals(label.getText(), desc)) label.setText(desc);
            if (!TextUtils.equals(button.getTooltipText(), desc)) button.setTooltipText(desc);
            int want = labelShown ? VISIBLE : GONE;
            if (label.getVisibility() != want) label.setVisibility(want);
            float alpha = button.getVisibility() != VISIBLE ? 0f : button.isEnabled() ? 1f : 0.4f;
            if (label.getAlpha() != alpha) label.setAlpha(alpha);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (button.getVisibility() == GONE) {
                // Collapse with the button, as if the cell were not there.
                setMeasuredDimension(0, 0);
                return;
            }
            syncLabel();
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            if (button.getVisibility() == GONE) return;
            super.onLayout(changed, l, t, r, b);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnPreDrawListener(sync);
        }

        @Override
        protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnPreDrawListener(sync);
            super.onDetachedFromWindow();
        }

        private int resolveColor(int attr) {
            TypedValue tv = new TypedValue();
            if (getContext().getTheme().resolveAttribute(attr, tv, true)) {
                if (tv.resourceId != 0) {
                    return getContext().getColorStateList(tv.resourceId).getDefaultColor();
                }
                return tv.data;
            }
            return 0xFF888888;
        }
    }
}

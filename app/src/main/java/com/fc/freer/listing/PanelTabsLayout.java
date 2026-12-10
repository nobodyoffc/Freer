package com.fc.freer.listing;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fc.freer.R;
import com.google.android.material.tabs.TabLayout;

/**
 * Holds a record list's panel and, below it, its tab row, and draws one
 * hairline around the panel and the selected tab together, open where they
 * join, so the tab reads as part of the panel. With the tab row gone the
 * outline is the panel's rounded rectangle.
 */
public class PanelTabsLayout extends LinearLayout {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF arc = new RectF();
    private final float radius;
    private View panel;
    private TabLayout tabs;

    public PanelTabsLayout(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        setWillNotDraw(false);
        float density = getResources().getDisplayMetrics().density;
        radius = 10 * density; // matches record_panel / record_tab_indicator corners
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, density * 0.75f));
        paint.setColor(context.getColor(R.color.record_panel_outline));
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        panel = findViewById(R.id.record_panel);
        tabs = findViewById(R.id.record_tabs);
        if (tabs != null) {
            // Scrolling the tab row moves the selected tab under the panel.
            tabs.setOnScrollChangeListener((v, x, y, ox, oy) -> invalidate());
            tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
                @Override public void onTabSelected(TabLayout.Tab t) { invalidate(); }
                @Override public void onTabUnselected(TabLayout.Tab t) {}
                @Override public void onTabReselected(TabLayout.Tab t) {}
            });
        }
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        super.dispatchDraw(canvas);
        if (panel == null || panel.getVisibility() != VISIBLE) return;
        float h = paint.getStrokeWidth() / 2f;
        float pl = panel.getLeft() + h, pt = panel.getTop() + h;
        float pr = panel.getRight() - h, pb = panel.getBottom();

        TabLayout.Tab selected = tabs == null || tabs.getVisibility() != VISIBLE
                ? null : tabs.getTabAt(tabs.getSelectedTabPosition());
        if (selected == null) {
            canvas.drawRoundRect(pl, pt, pr, pb - h, radius, radius, paint);
            return;
        }

        // The selected tab's span, in this layout's coordinates, clipped to the panel.
        View tabView = selected.view;
        View strip = (View) tabView.getParent();
        float offset = tabs.getLeft() + strip.getLeft() - tabs.getScrollX();
        float tl = Math.max(pl, offset + tabView.getLeft());
        float tr = Math.min(pr, offset + tabView.getRight());
        float tb = tabs.getTop() + tabView.getBottom() - h;

        path.reset();
        path.moveTo(pl, pb);
        path.lineTo(pl, pt + radius);
        arcTo(pl, pt, 180);
        path.lineTo(pr - radius, pt);
        arcTo(pr - 2 * radius, pt, 270);
        path.lineTo(pr, pb);
        if (tr - tl > 1) {
            float r = Math.min(radius, Math.min((tr - tl) / 2f, tb - pb));
            path.lineTo(tr, pb);
            path.lineTo(tr, tb - r);
            arc.set(tr - 2 * r, tb - 2 * r, tr, tb);
            path.arcTo(arc, 0, 90);
            path.lineTo(tl + r, tb);
            arc.set(tl, tb - 2 * r, tl + 2 * r, tb);
            path.arcTo(arc, 90, 90);
            path.lineTo(tl, pb);
        }
        path.close();
        canvas.drawPath(path, paint);
    }

    /** A quarter-circle top corner whose bounding box starts at (left, top). */
    private void arcTo(float left, float top, float startAngle) {
        arc.set(left, top, left + 2 * radius, top + 2 * radius);
        path.arcTo(arc, startAngle, 90);
    }
}

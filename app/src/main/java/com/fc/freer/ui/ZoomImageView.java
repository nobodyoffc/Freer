package com.fc.freer.ui;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import androidx.appcompat.widget.AppCompatImageView;

/**
 * A picture that starts fitted to the view and can be pinched (up to 8×), dragged, and
 * double-tapped to zoom in or back out. A single tap is reported to {@link #setOnTapListener}.
 * The picture never drifts off: while it is smaller than the view it stays centred.
 */
public class ZoomImageView extends AppCompatImageView {
    private static final float MAX_ZOOM = 8f;
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final RectF bounds = new RectF();
    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;
    private float fitScale = 1f;
    private Runnable onTap;

    public ZoomImageView(Context context) {
        this(context, null);
    }

    public ZoomImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        scaler = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                zoomBy(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                matrix.postTranslate(-dx, -dy);
                settle();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (onTap != null) onTap.run();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (zoom() > fitScale * 1.05f) fit();
                else zoomBy(fitScale * DOUBLE_TAP_ZOOM / zoom(), e.getX(), e.getY());
                return true;
            }
        });
    }

    /** Called on a single tap (not on the first tap of a double tap). */
    public void setOnTapListener(Runnable onTap) {
        this.onTap = onTap;
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        fit();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getDrawable() == null) return super.onTouchEvent(event);
        scaler.onTouchEvent(event);
        if (!scaler.isInProgress()) gestures.onTouchEvent(event);
        // While zoomed in, keep the drag to ourselves.
        if (zoom() > fitScale * 1.01f && getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        return true;
    }

    /** Back to the whole picture, centred. */
    public void fit() {
        Drawable d = getDrawable();
        int vw = getWidth() - getPaddingLeft() - getPaddingRight();
        int vh = getHeight() - getPaddingTop() - getPaddingBottom();
        if (d == null || vw <= 0 || vh <= 0 || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) {
            return;
        }
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        fitScale = Math.min((float) vw / dw, (float) vh / dh);
        matrix.reset();
        matrix.postScale(fitScale, fitScale);
        matrix.postTranslate(getPaddingLeft() + (vw - dw * fitScale) / 2f,
                getPaddingTop() + (vh - dh * fitScale) / 2f);
        setImageMatrix(matrix);
    }

    private float zoom() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private void zoomBy(float factor, float x, float y) {
        float now = zoom();
        float target = Math.max(fitScale, Math.min(fitScale * MAX_ZOOM, now * factor));
        matrix.postScale(target / now, target / now, x, y);
        settle();
    }

    /** Centres an axis the picture does not fill; otherwise keeps its edges outside the view. */
    private void settle() {
        Drawable d = getDrawable();
        if (d == null) return;
        bounds.set(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        matrix.mapRect(bounds);
        float left = getPaddingLeft();
        float top = getPaddingTop();
        float right = getWidth() - getPaddingRight();
        float bottom = getHeight() - getPaddingBottom();
        float dx = 0;
        float dy = 0;
        if (bounds.width() <= right - left) dx = (left + right) / 2f - bounds.centerX();
        else if (bounds.left > left) dx = left - bounds.left;
        else if (bounds.right < right) dx = right - bounds.right;
        if (bounds.height() <= bottom - top) dy = (top + bottom) / 2f - bounds.centerY();
        else if (bounds.top > top) dy = top - bounds.top;
        else if (bounds.bottom < bottom) dy = bottom - bounds.bottom;
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
    }
}

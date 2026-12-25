package com.fc.freer.game;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The faces of those who support one side (GAME_SPEC §5), the latest first and as many as fit. */
public class SupportersView extends View {

    private static final int MAX_FACES = 12;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF place = new RectF();
    private List<String> fids = List.of();
    private final Map<String, Bitmap> faces = new LinkedHashMap<>();

    public SupportersView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public void setSupporters(Collection<String> supporters) {
        List<String> all = new ArrayList<>(supporters);
        List<String> shown = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && shown.size() < MAX_FACES; i--) shown.add(all.get(i));
        setVisibility(shown.isEmpty() ? GONE : VISIBLE);
        if (shown.equals(fids)) return;
        fids = shown;
        faces.keySet().retainAll(shown);
        for (String fid : shown) {
            if (!faces.containsKey(fid)) GameText.loadFace(this, fid, face -> {
                if (face == null || !fids.contains(fid)) return;
                faces.put(fid, face);
                invalidate();
            });
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float size = getHeight(), step = size * 0.8f, x = 0;
        for (String fid : fids) {
            if (x + size > getWidth()) return;
            Bitmap face = faces.get(fid);
            if (face != null) {
                place.set(x, 0, x + size, size);
                canvas.drawBitmap(face, null, place, paint);
            }
            x += step;
        }
    }
}

package com.fc.freer.game;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;

import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;

import java.util.Random;

/** The end of a game, across the whole screen: confetti for a win, a quiet grey for a loss. A tap closes it. */
final class GameResultView extends View {

    private static final long SHOWN_MS = 5000;
    private static final int PIECES = 110;
    private static final int[] COLOURS = {0xFFFFC107, 0xFFE53935, 0xFF43A047, 0xFF1E88E5, 0xFF8E24AA, 0xFFFF7043};

    private final GameText.Outcome outcome;
    private final String title, reason;
    private final int accent;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint words = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float[][] confetti = new float[PIECES][5];
    private final ValueAnimator clock = ValueAnimator.ofFloat(0, SHOWN_MS / 1000f);
    /** Seconds since it appeared. */
    private float time;

    GameResultView(Context context, SquareGames.Game game, String me) {
        super(context);
        outcome = GameText.outcome(game, me);
        title = GameText.resultTitle(context, game, me);
        reason = GameText.resultReason(context, game, me);
        accent = context.getColor(GameText.colourOf(outcome));
        setContentDescription(title + ". " + reason);
        Random random = new Random();
        for (float[] c : confetti) for (int i = 0; i < c.length; i++) c[i] = random.nextFloat();
        setOnClickListener(v -> close());
        clock.setDuration(SHOWN_MS);
        clock.setInterpolator(new LinearInterpolator());
        clock.addUpdateListener(a -> {
            setTime((float) a.getAnimatedValue());
            if (a.getAnimatedFraction() >= 1) close();
        });
    }

    /** Cover {@code root} with the result. */
    void showOver(ViewGroup root) {
        root.addView(this, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        performHapticFeedback(Build.VERSION.SDK_INT < 30 ? HapticFeedbackConstants.LONG_PRESS
                : outcome == GameText.Outcome.LOST ? HapticFeedbackConstants.REJECT : HapticFeedbackConstants.CONFIRM);
        announceForAccessibility(getContentDescription());
        if (ValueAnimator.areAnimatorsEnabled()) {
            clock.start();
        } else {
            setTime(1);
            postDelayed(this::close, SHOWN_MS);
        }
    }

    void setTime(float seconds) {
        time = seconds;
        invalidate();
    }

    private void close() {
        if (getParent() instanceof ViewGroup parent) parent.post(() -> parent.removeView(this));
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        clock.cancel();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float shown = Math.min(1, time / 0.25f), leaving = Math.min(1, Math.max(0, SHOWN_MS / 1000f - time) / 0.4f);
        float alpha = Math.min(shown, leaving), w = getWidth(), h = getHeight(), dp = getResources().getDisplayMetrics().density;
        canvas.drawColor(Math.round((outcome == GameText.Outcome.LOST ? 190 : 150) * alpha) << 24);

        // Behind the words, which must stay readable.
        if (outcome == GameText.Outcome.WON || outcome == GameText.Outcome.WATCHED) drawConfetti(canvas, w, h, dp, leaving);

        // It grows a little too large, then settles.
        float t = Math.min(1, time / 0.45f) - 1;
        float scale = 1 + 2.7f * t * t * t + 1.7f * t * t;
        words.setTypeface(Typeface.DEFAULT_BOLD);
        words.setTextSize(46 * dp);
        float room = w - 48 * dp;
        words.setTextSize(Math.max(26 * dp, Math.min(46 * dp, 46 * dp * room / Math.max(room, words.measureText(title)))));
        StaticLayout big = lines(title, words, room);
        TextPaint small = new TextPaint(words);
        small.setTypeface(Typeface.DEFAULT);
        small.setTextSize(17 * dp);
        StaticLayout sub = lines(reason, small, room);
        float pad = 26 * dp, gap = reason.isEmpty() ? 0 : 10 * dp, high = big.getHeight() + gap + sub.getHeight() + 2 * pad;

        canvas.save();
        canvas.translate(0, h * 0.42f);
        canvas.scale(scale, scale, w / 2, 0);
        paint.setColor(accent);
        paint.setAlpha(Math.round(255 * alpha));
        canvas.drawRect(0, -high / 2, w, high / 2, paint);
        words.setColor(0xFFFFFFFF);
        words.setAlpha(Math.round(255 * alpha));
        small.setColor(0xFFFFFFFF);
        small.setAlpha(Math.round(255 * alpha));
        canvas.translate((w - room) / 2, -high / 2 + pad);
        big.draw(canvas);
        canvas.translate(0, big.getHeight() + gap);
        sub.draw(canvas);
        canvas.restore();
    }

    private void drawConfetti(Canvas canvas, float w, float h, float dp, float alpha) {
        for (int i = 0; i < PIECES; i++) {
            float[] c = confetti[i];
            float age = time - c[2] * 1.2f;
            if (age < 0) continue;
            float y = -20 * dp + age * h * (0.28f + 0.3f * c[1]);
            if (y > h) continue;
            float x = c[0] * w + (float) Math.sin(age * 3 + c[3] * 6) * 18 * dp, size = (6 + 6 * c[4]) * dp;
            paint.setColor(COLOURS[i % COLOURS.length]);
            paint.setAlpha(Math.round(255 * alpha));
            canvas.save();
            canvas.rotate(c[3] * 360 + age * 220 * (c[4] - 0.5f) * 2, x, y);
            canvas.drawRect(x - size / 2, y - size / 4, x + size / 2, y + size / 4, paint);
            canvas.restore();
        }
    }

    private static StaticLayout lines(String text, TextPaint paint, float width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.max(1, Math.round(width)))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).build();
    }
}

package com.fc.freer.game;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.fc.fc_ajdk.game.Gomoku;
import com.fc.freer.R;

import java.util.HashSet;
import java.util.Set;

/** A Gomoku board: the stones of a move list, the last one marked, and the winning line. */
public class GomokuBoardView extends View {

    public interface OnPointListener {
        /** An empty or taken point was tapped; two letters as in {@link Gomoku}. */
        void onPoint(String point);
    }

    private static final int[] STARS = {3, 7, 11};

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int boardColor, blackColor, whiteColor;

    private String moves = "";
    private Set<String> winning = Set.of();
    /** A stone chosen or on its way, drawn see-through. */
    @Nullable private String ghost;
    private boolean ghostChosen;
    private int maxSize = Integer.MAX_VALUE;
    @Nullable private OnPointListener listener;

    public GomokuBoardView(Context context) {
        this(context, null);
    }

    public GomokuBoardView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        boardColor = context.getColor(R.color.game_board);
        blackColor = context.getColor(R.color.game_stone_black);
        whiteColor = context.getColor(R.color.game_stone_white);
        line.setColor(context.getColor(R.color.game_board_line));
        edge.setColor(context.getColor(R.color.game_stone_edge));
        edge.setStyle(Paint.Style.STROKE);
        mark.setColor(context.getColor(R.color.game_mark));
    }

    public void setMoves(String moves) {
        if (this.moves.equals(moves)) return;
        this.moves = moves;
        Set<String> points = new HashSet<>();
        String won = Gomoku.winningLine(moves);
        for (int i = 0; i < won.length(); i += 2) points.add(won.substring(i, i + 2));
        winning = points;
        setContentDescription(getContext().getString(R.string.game_board_description, Gomoku.count(moves)));
        invalidate();
    }

    /** Draw the next stone at {@code point} see-through; {@code chosen} rings it as the user's pick. Null: none. */
    public void setGhost(@Nullable String point, boolean chosen) {
        if (java.util.Objects.equals(ghost, point) && ghostChosen == chosen) return;
        ghost = point;
        ghostChosen = chosen;
        invalidate();
    }

    public void setOnPointListener(@Nullable OnPointListener listener) {
        this.listener = listener;
        setClickable(listener != null);
    }

    /** The largest side allowed, so the board gives way to the keyboard. */
    public void setMaxSize(int px) {
        if (maxSize == px) return;
        maxSize = px;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int size = Math.min(MeasureSpec.getSize(widthSpec), maxSize);
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
            size = Math.min(size, MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cell = getWidth() / (float) Gomoku.SIZE;
        float first = cell / 2, last = getWidth() - cell / 2;
        fill.setStyle(Paint.Style.FILL);
        fill.setAlpha(255);
        fill.setColor(boardColor);
        canvas.drawRoundRect(0, 0, getWidth(), getHeight(), cell / 4, cell / 4, fill);
        line.setStrokeWidth(Math.max(1f, cell / 28));
        for (int i = 0; i < Gomoku.SIZE; i++) {
            float at = first + i * cell;
            canvas.drawLine(first, at, last, at, line);
            canvas.drawLine(at, first, at, last, line);
        }
        for (int c : STARS) {
            for (int r : STARS) {
                if ((c == 7) == (r == 7)) canvas.drawCircle(first + c * cell, first + r * cell, cell / 10, line);
            }
        }

        edge.setStrokeWidth(Math.max(1f, cell / 24));
        int n = Gomoku.count(moves);
        for (int i = 0; i < n; i++) {
            String point = moves.substring(2 * i, 2 * i + 2);
            stone(canvas, point, Gomoku.isBlack(i), 255, cell);
            if (winning.contains(point) || (i == n - 1 && winning.isEmpty())) {
                canvas.drawCircle(x(point, cell), y(point, cell), cell / 7, mark);
            }
        }
        if (ghost != null) {
            stone(canvas, ghost, Gomoku.isBlack(n), 140, cell);
            if (ghostChosen) {
                Paint ring = new Paint(mark);
                ring.setStyle(Paint.Style.STROKE);
                ring.setStrokeWidth(cell / 10);
                canvas.drawCircle(x(ghost, cell), y(ghost, cell), cell * 0.48f, ring);
            }
        }
    }

    private void stone(Canvas canvas, String point, boolean black, int alpha, float cell) {
        fill.setColor(black ? blackColor : whiteColor);
        fill.setAlpha(alpha);
        canvas.drawCircle(x(point, cell), y(point, cell), cell * 0.44f, fill);
        canvas.drawCircle(x(point, cell), y(point, cell), cell * 0.44f, edge);
    }

    private static float x(String point, float cell) {
        return (point.charAt(0) - 'a' + 0.5f) * cell;
    }

    private static float y(String point, float cell) {
        return (point.charAt(1) - 'a' + 0.5f) * cell;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (listener == null) return super.onTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_UP) {
            float cell = getWidth() / (float) Gomoku.SIZE;
            int c = (int) (event.getX() / cell), r = (int) (event.getY() / cell);
            if (event.getX() >= 0 && event.getY() >= 0 && c < Gomoku.SIZE && r < Gomoku.SIZE) {
                performClick();
                listener.onPoint(Gomoku.point(c, r));
            }
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}

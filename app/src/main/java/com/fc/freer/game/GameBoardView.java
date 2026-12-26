package com.fc.freer.game;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.Go;
import com.fc.fc_ajdk.game.Gomoku;
import com.fc.fc_ajdk.game.PieceGame;
import com.fc.freer.R;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** The board of any game after a list of moves, with the last move marked. */
public class GameBoardView extends View {

    public interface OnPointListener {
        /** A point or square was tapped, named as in the game's moves. */
        void onPoint(String point);
    }

    private static final String CHESS_PIECES = "KQRBNP";
    private static final String CHESS_GLYPHS = "♚♛♜♝♞♟";
    /** Without it, phones draw the pawn as an emoji. */
    private static final String AS_TEXT = "\uFE0E";
    private static final String XIANGQI_PIECES = "KAEHRCPkaehrcp";
    private static final String XIANGQI_GLYPHS = "帥仕相傌俥炮兵將士象馬車砲卒";

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int boardColor, darkColor, blackColor, whiteColor, redColor, discColor;

    private GameKind kind = GameKind.GOMOKU;
    private String moves = "";
    private boolean flipped;
    /** Null for Gomoku and Go. */
    @Nullable private PieceGame.Position position;
    private String winning = "";
    /** Go: the dead stones, and the count with them taken off; null while it is not counted. */
    @Nullable private String dead;
    @Nullable private Go.Score count;
    /** A move chosen or on its way, drawn see-through. */
    @Nullable private String ghost;
    private boolean ghostChosen;
    /** A piece picked up, and where it may go. */
    @Nullable private String selected;
    private Collection<String> targets = List.of();
    private int maxSize = Integer.MAX_VALUE;
    @Nullable private OnPointListener listener;

    public GameBoardView(Context context) {
        this(context, null);
    }

    public GameBoardView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        boardColor = context.getColor(R.color.game_board);
        darkColor = context.getColor(R.color.game_board_dark);
        blackColor = context.getColor(R.color.game_stone_black);
        whiteColor = context.getColor(R.color.game_stone_white);
        redColor = context.getColor(R.color.game_piece_red);
        discColor = context.getColor(R.color.game_disc);
        line.setColor(context.getColor(R.color.game_board_line));
        edge.setColor(context.getColor(R.color.game_stone_edge));
        edge.setStyle(Paint.Style.STROKE);
        mark.setColor(context.getColor(R.color.game_mark));
        glyph.setTextAlign(Paint.Align.CENTER);
    }

    /** @param flipped seen from the second player's side; Gomoku and Go have no sides */
    public void show(GameKind kind, String moves, boolean flipped) {
        if (this.kind == kind && this.moves.equals(moves) && this.flipped == flipped && getContentDescription() != null) return;
        boolean reshaped = this.kind != kind;
        this.kind = kind;
        this.moves = moves;
        this.flipped = flipped && kind.pieces() != null;
        position = kind.pieces() == null ? null : kind.pieces().position(moves);
        dead = null;
        count = null;
        winning = kind == GameKind.GOMOKU ? Gomoku.winningLine(moves) : "";
        setContentDescription(getContext().getString(R.string.game_board_description,
                GameText.gameName(getContext(), kind), kind.rules.count(moves)));
        if (reshaped) requestLayout();
        invalidate();
    }

    /** Go: show the count with these stones dead. Null: no count. Call after {@link #show}. */
    public void setCount(@Nullable String dead) {
        if (kind.go() == null || Objects.equals(this.dead, dead)) return;
        this.dead = dead;
        count = dead == null ? null : kind.go().position(moves).score(dead);
        invalidate();
    }

    /** Draw the next move see-through; {@code chosen} rings it as the user's pick. Null: none. */
    public void setGhost(@Nullable String move, boolean chosen) {
        if (Objects.equals(ghost, move) && ghostChosen == chosen) return;
        ghost = move;
        ghostChosen = chosen;
        invalidate();
    }

    /** Mark the piece picked up and where it may go. Null: none. */
    public void setSelected(@Nullable String square, Collection<String> targets) {
        if (Objects.equals(selected, square) && this.targets.equals(targets)) return;
        selected = square;
        this.targets = targets;
        invalidate();
    }

    public void setOnPointListener(@Nullable OnPointListener listener) {
        this.listener = listener;
        setClickable(listener != null);
    }

    /** The largest height allowed, so the board gives way to the keyboard. */
    public void setMaxSize(int px) {
        if (maxSize == px) return;
        maxSize = px;
        requestLayout();
    }

    private int columns() {
        return kind.go() != null ? kind.go().size : kind.pieces() == null ? Gomoku.SIZE : kind.pieces().files;
    }

    private int rows() {
        return kind.pieces() == null ? columns() : kind.pieces().ranks;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int height = maxSize;
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
            height = Math.min(height, MeasureSpec.getSize(heightSpec));
        }
        float cell = Math.min(MeasureSpec.getSize(widthSpec) / (float) columns(), height / (float) rows());
        setMeasuredDimension(Math.round(cell * columns()), Math.round(cell * rows()));
    }

    // ---- drawing ----

    @Override
    protected void onDraw(Canvas canvas) {
        float cell = getWidth() / (float) columns();
        color(boardColor, 255);
        canvas.drawRoundRect(0, 0, getWidth(), getHeight(), cell / 4, cell / 4, fill);
        line.setStrokeWidth(Math.max(1f, cell / 28));
        edge.setStrokeWidth(Math.max(1f, cell / 24));
        switch (kind) {
            case GOMOKU, GO9, GO19 -> drawStones(canvas, cell);
            case CHESS -> drawChessBoard(canvas, cell);
            case XIANGQI -> drawXiangqiBoard(canvas, cell);
        }
        if (position != null) drawPieces(canvas, cell);
    }

    /** Gomoku and Go: stones on the crossings of a square grid. */
    private void drawStones(Canvas canvas, float cell) {
        int size = columns();
        float first = cell / 2, last = getWidth() - cell / 2;
        for (int i = 0; i < size; i++) {
            float at = first + i * cell;
            canvas.drawLine(first, at, last, at, line);
            canvas.drawLine(at, first, at, last, line);
        }
        int edgeStar = size == 9 ? 2 : 3, middle = size / 2;
        for (int c : new int[]{edgeStar, middle, size - 1 - edgeStar}) {
            for (int r : new int[]{edgeStar, middle, size - 1 - edgeStar}) {
                // Only the large Go board has a star in the middle of each side.
                if (size == 19 || (c == middle) == (r == middle)) canvas.drawCircle(first + c * cell, first + r * cell, cell / 10, line);
            }
        }
        int n = kind.rules.count(moves);
        String lastMove = n == 0 ? "" : moves.substring(2 * n - 2);
        if (kind.go() != null) {
            Go.Position now = kind.go().position(moves);
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    String point = kind.go().point(c, r);
                    GameContent.Side stone = now.stoneAt(point), owner = count == null ? null : count.owner()[r * size + c];
                    boolean isDead = dead != null && isOn(dead, point);
                    if (stone != null) stone(canvas, point, stone == GameContent.Side.FIRST, isDead ? 90 : 255, cell);
                    if (owner != null && (stone == null || isDead)) held(canvas, point, owner == GameContent.Side.FIRST, cell);
                }
            }
            if (count == null && !lastMove.isEmpty() && !lastMove.equals(Go.PASS)) {
                canvas.drawCircle(x(lastMove, cell), y(lastMove, cell), cell / 7, mark);
            }
        } else {
            for (int i = 0; i < n; i++) {
                String point = moves.substring(2 * i, 2 * i + 2);
                stone(canvas, point, i % 2 == 0, 255, cell);
                if (winning.isEmpty() ? i == n - 1 : isOn(winning, point)) {
                    canvas.drawCircle(x(point, cell), y(point, cell), cell / 7, mark);
                }
            }
        }
        if (ghost != null && !ghost.equals(Go.PASS)) {
            stone(canvas, ghost, n % 2 == 0, 140, cell);
            if (ghostChosen) ring(canvas, ghost, cell * 0.48f, cell);
        }
    }

    /** A small square: whose point it is in the count. */
    private void held(Canvas canvas, String point, boolean black, float cell) {
        float x = x(point, cell), y = y(point, cell), half = cell * 0.15f;
        color(black ? blackColor : whiteColor, 255);
        canvas.drawRect(x - half, y - half, x + half, y + half, fill);
        canvas.drawRect(x - half, y - half, x + half, y + half, edge);
    }

    private static boolean isOn(String points, String point) {
        for (int i = 0; i < points.length(); i += 2) if (points.startsWith(point, i)) return true;
        return false;
    }

    private void stone(Canvas canvas, String point, boolean black, int alpha, float cell) {
        color(black ? blackColor : whiteColor, alpha);
        canvas.drawCircle(x(point, cell), y(point, cell), cell * 0.44f, fill);
        canvas.drawCircle(x(point, cell), y(point, cell), cell * 0.44f, edge);
    }

    private void drawChessBoard(Canvas canvas, float cell) {
        color(darkColor, 255);
        // a1 is dark, and stays so when the board is turned.
        for (int c = 0; c < 8; c++) {
            for (int r = 0; r < 8; r++) {
                if ((c + r) % 2 == 1) canvas.drawRect(c * cell, r * cell, (c + 1) * cell, (r + 1) * cell, fill);
            }
        }
    }

    private void drawXiangqiBoard(Canvas canvas, float cell) {
        float first = cell / 2, right = getWidth() - cell / 2, bottom = getHeight() - cell / 2;
        for (int r = 0; r < 10; r++) canvas.drawLine(first, first + r * cell, right, first + r * cell, line);
        for (int c = 0; c < 9; c++) {
            float at = first + c * cell;
            if (c == 0 || c == 8) {
                canvas.drawLine(at, first, at, bottom, line);
            } else {
                canvas.drawLine(at, first, at, first + 4 * cell, line);
                canvas.drawLine(at, first + 5 * cell, at, bottom, line);
            }
        }
        for (float top : new float[]{first, first + 7 * cell}) {
            canvas.drawLine(first + 3 * cell, top, first + 5 * cell, top + 2 * cell, line);
            canvas.drawLine(first + 5 * cell, top, first + 3 * cell, top + 2 * cell, line);
        }
        glyph.setTypeface(Typeface.SERIF);
        glyph.setStyle(Paint.Style.FILL);
        glyph.setColor(line.getColor());
        text(canvas, "楚 河", getWidth() * 0.28f, getHeight() / 2f, cell * 0.5f);
        text(canvas, "漢 界", getWidth() * 0.72f, getHeight() / 2f, cell * 0.5f);
    }

    private void drawPieces(Canvas canvas, float cell) {
        int n = kind.rules.count(moves);
        String last = n == 0 ? null : moves.substring(kind.rules.first(moves, n - 1).length());
        if (last != null) {
            tint(canvas, last.substring(0, 2), cell);
            tint(canvas, last.substring(2, 4), cell);
        }
        if (selected != null) tint(canvas, selected, cell);
        if (position.check) ring(canvas, position.kingSquare(), cell * 0.47f, cell);

        String from = ghost == null ? null : ghost.substring(0, 2), to = ghost == null ? null : ghost.substring(2, 4);
        PieceGame game = kind.pieces();
        for (int r = 0; r < game.ranks; r++) {
            for (int f = 0; f < game.files; f++) {
                String square = game.square(f, r);
                char piece = position.pieceAt(square);
                if (piece == 0 || square.equals(to)) continue;
                piece(canvas, piece, square, square.equals(from) ? 70 : 255, cell);
            }
        }
        if (ghost != null) {
            char piece = position.pieceAt(from);
            if (ghost.length() > 4) {
                char promoted = ghost.charAt(4);
                piece = piece < 'a' ? promoted : Character.toLowerCase(promoted);
            }
            piece(canvas, piece, to, 170, cell);
            if (ghostChosen) ring(canvas, to, cell * 0.47f, cell);
        }
        for (String square : targets) {
            if (position.pieceAt(square) != 0) {
                ring(canvas, square, cell * 0.47f, cell);
            } else {
                canvas.drawCircle(x(square, cell), y(square, cell), cell / 8, mark);
            }
        }
    }

    private void tint(Canvas canvas, String square, float cell) {
        color(mark.getColor(), 60);
        float x = x(square, cell), y = y(square, cell);
        if (kind == GameKind.CHESS) canvas.drawRect(x - cell / 2, y - cell / 2, x + cell / 2, y + cell / 2, fill);
        else canvas.drawCircle(x, y, cell * 0.5f, fill);
    }

    private void piece(Canvas canvas, char piece, String square, int alpha, float cell) {
        boolean first = piece < 'a';
        float x = x(square, cell), y = y(square, cell);
        if (kind == GameKind.XIANGQI) {
            color(discColor, alpha);
            canvas.drawCircle(x, y, cell * 0.44f, fill);
            glyph.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            glyph.setStyle(Paint.Style.STROKE);
            glyph.setStrokeWidth(Math.max(1f, cell / 28));
            glyph.setColor(first ? redColor : blackColor);
            glyph.setAlpha(alpha);
            canvas.drawCircle(x, y, cell * 0.44f, glyph);
            glyph.setStyle(Paint.Style.FILL);
            text(canvas, String.valueOf(XIANGQI_GLYPHS.charAt(XIANGQI_PIECES.indexOf(piece))), x, y, cell * 0.58f);
            return;
        }
        String shape = CHESS_GLYPHS.charAt(CHESS_PIECES.indexOf(Character.toUpperCase(piece))) + AS_TEXT;
        glyph.setTypeface(Typeface.DEFAULT);
        glyph.setStyle(Paint.Style.STROKE);
        glyph.setStrokeWidth(cell / 14);
        glyph.setColor(first ? blackColor : whiteColor);
        glyph.setAlpha(alpha);
        text(canvas, shape, x, y, cell * 0.8f);
        glyph.setStyle(Paint.Style.FILL);
        glyph.setColor(first ? whiteColor : blackColor);
        glyph.setAlpha(alpha);
        text(canvas, shape, x, y, cell * 0.8f);
    }

    /** Text with its middle at a point. */
    private void text(Canvas canvas, String text, float x, float y, float size) {
        glyph.setTextSize(size);
        Paint.FontMetrics m = glyph.getFontMetrics();
        canvas.drawText(text, x, y - (m.ascent + m.descent) / 2, glyph);
    }

    private void ring(Canvas canvas, String point, float radius, float cell) {
        Paint ring = new Paint(mark);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(cell / 14);
        canvas.drawCircle(x(point, cell), y(point, cell), radius, ring);
    }

    private void color(int color, int alpha) {
        fill.setColor(color);
        fill.setAlpha(alpha);
    }

    // ---- where things are ----

    private float x(String point, float cell) {
        int c = point.charAt(0) - 'a';
        return ((flipped ? columns() - 1 - c : c) + 0.5f) * cell;
    }

    private float y(String point, float cell) {
        int r = kind.pieces() == null ? point.charAt(1) - 'a'
                : point.charAt(1) - kind.pieces().square(0, 0).charAt(1);
        // Gomoku and Go count rows from the top, the others ranks from the first player's side.
        return ((kind.pieces() == null || flipped ? r : rows() - 1 - r) + 0.5f) * cell;
    }

    /** The point in a column and row as drawn, both from 0. */
    private String pointAt(int c, int r) {
        if (kind.go() != null) return kind.go().point(c, r);
        if (kind.pieces() == null) return Gomoku.point(c, r);
        return kind.pieces().square(flipped ? columns() - 1 - c : c, flipped ? r : rows() - 1 - r);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (listener == null) return super.onTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_UP && event.getX() >= 0 && event.getY() >= 0) {
            float cell = getWidth() / (float) columns();
            int c = (int) (event.getX() / cell), r = (int) (event.getY() / cell);
            if (c < columns() && r < rows()) {
                performClick();
                listener.onPoint(pointAt(c, r));
            }
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}

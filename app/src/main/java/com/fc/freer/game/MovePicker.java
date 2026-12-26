package com.fc.freer.game;

import com.fc.fc_ajdk.game.Chess;
import com.fc.fc_ajdk.game.PieceGame;
import com.fc.fc_ajdk.game.SquareGames;

import java.util.ArrayList;
import java.util.List;

/**
 * The taps that make a move. There is no undo, so a move is chosen first and made
 * by another tap: a point in Gomoku; a piece and then its square in the others.
 */
final class MovePicker {

    enum Tap {
        /** Nothing, or only what is marked on the board changed. */
        MARKED,
        /** Make the {@link #chosen()} move. */
        MAKE,
        /** A pawn's last step: ask what it becomes, then {@link #promote}. */
        PROMOTE
    }

    private String chosen;
    private String picked;
    private String promoting;
    /** Whether the pieces that can move are being shown. */
    private boolean hinting;

    /** The move to be confirmed, or null. */
    String chosen() { return chosen; }

    /** The square of the piece picked up, or null. */
    String picked() { return picked; }

    Tap tap(SquareGames.Game game, String me, String point, long now) {
        hinting = false;
        if (game == null || me == null || !me.equals(game.toMove())) return Tap.MARKED;
        PieceGame pieces = game.kind.pieces();
        if (pieces == null) {
            if (point.equals(chosen)) return Tap.MAKE;
            if (game.movesWith(me, point, now) != null) chosen = point;
            return Tap.MARKED;
        }
        if (chosen != null && chosen.startsWith(point, 2)) return Tap.MAKE;
        PieceGame.Position position = pieces.position(game.moves());
        if (picked != null && position.targets(picked).contains(point)) {
            boolean promotes = pieces instanceof Chess chess && chess.isPromotion(position, picked, point);
            chosen = promotes ? null : picked + point;
            promoting = promotes ? picked + point : null;
            return promotes ? Tap.PROMOTE : Tap.MARKED;
        }
        chosen = null;
        picked = point.equals(picked) || position.targets(point).isEmpty() ? null : point;
        return Tap.MARKED;
    }

    /** @param piece one of {@link Chess#PROMOTIONS} */
    void promote(char piece) {
        if (promoting != null) chosen = promoting + piece;
        promoting = null;
    }

    /** Show which pieces can move, until the next tap. */
    void hint() {
        hinting = picked == null;
    }

    /** The squares to mark: where the piece picked up may go, or the pieces that can move when asked for. */
    List<String> targets(SquareGames.Game game) {
        if (chosen != null || game == null || game.kind.pieces() == null) return List.of();
        PieceGame pieces = game.kind.pieces();
        PieceGame.Position position = pieces.position(game.moves());
        if (picked != null) return position.targets(picked);
        List<String> movable = new ArrayList<>();
        if (!hinting) return movable;
        for (int r = 0; r < pieces.ranks; r++) {
            for (int f = 0; f < pieces.files; f++) {
                String square = pieces.square(f, r);
                if (!position.targets(square).isEmpty()) movable.add(square);
            }
        }
        return movable;
    }

    /** Drop what can no longer be played. {@code myTurn}: whether I may move at all. */
    void keepValid(SquareGames.Game game, String me, boolean myTurn, long now) {
        if (myTurn && chosen != null && game.movesWith(me, chosen, now) == null) chosen = null;
        if (myTurn && picked != null && game.kind.pieces().position(game.moves()).targets(picked).isEmpty()) picked = null;
        if (!myTurn) clear();
    }

    void clear() {
        chosen = null;
        picked = null;
        promoting = null;
        hinting = false;
    }
}

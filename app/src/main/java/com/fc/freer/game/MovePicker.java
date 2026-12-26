package com.fc.freer.game;

import com.fc.fc_ajdk.game.Chess;
import com.fc.fc_ajdk.game.PieceGame;
import com.fc.fc_ajdk.game.SquareGames;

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

    /** The move to be confirmed, or null. */
    String chosen() { return chosen; }

    /** The square of the piece picked up, or null. */
    String picked() { return picked; }

    Tap tap(SquareGames.Game game, String me, String point, long now) {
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

    /** Where the piece picked up may go, while that is still to be chosen. */
    List<String> targets(SquareGames.Game game) {
        if (picked == null || chosen != null || game == null || game.kind.pieces() == null) return List.of();
        return game.kind.pieces().position(game.moves()).targets(picked);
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
    }
}

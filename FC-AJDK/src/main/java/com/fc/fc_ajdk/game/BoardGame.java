package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.Side;

/**
 * The rules of one game (GAME_SPEC §5). A position is its move list, a string
 * of moves written one after the other. Nothing here knows who plays, or when.
 */
public interface BoardGame {

    /** How a game ended on the board, and who won: null for a draw. */
    record Result(SquareGames.End end, Side winner) {}

    /** The longest list there can be, in moves. */
    int maxMoves();

    /** How many moves a legal list, or "", has. */
    int count(String moves);

    /** The first {@code n} moves of a legal list. */
    String first(String moves, int n);

    /**
     * Whether {@code moves} could be a game: at least one move, each allowed
     * where it was made, and the game not over before the last.
     */
    boolean isLegal(String moves);

    /** How the game ended with the last move of a legal list, or null while it goes on. */
    Result result(String moves);

    /** Whose move number {@code index} is, from 0. */
    static Side sideOf(int index) {
        return index % 2 == 0 ? Side.FIRST : Side.SECOND;
    }
}

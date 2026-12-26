package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.Side;
import com.fc.fc_ajdk.game.SquareGames.End;

/**
 * Xiangqi, Chinese chess (GAME_SPEC §5). Red is the first player, on ranks 0 to
 * 4. Pieces: K general, A advisor, E elephant, H horse, R chariot, C cannon, P
 * soldier.
 */
public final class Xiangqi extends PieceGame {

    Xiangqi() {
        super(9, 10, '0', 120);
    }

    @Override
    Position start() {
        return of("rheakaehr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RHEAKAEHR", true);
    }

    Position of(String fen, boolean redToMove) {
        return new Position(board(fen), redToMove, "", -1, 0, 0, null);
    }

    private static boolean inPalace(int square, boolean red) {
        int file = square % 9, rank = square / 9;
        return file >= 3 && file <= 5 && (red ? rank <= 2 : rank >= 7);
    }

    /** Whether a square is on a player's own side of the river. */
    private static boolean isHome(int square, boolean red) {
        return square / 9 <= 4 == red;
    }

    @Override
    boolean attacks(char[] board, int f, int t) {
        boolean red = board[f] < 'a';
        int ff = f % 9, fr = f / 9, tf = t % 9, tr = t / 9;
        int df = Math.abs(tf - ff), dr = Math.abs(tr - fr);
        return switch (board[f]) {
            // Two generals may not face each other on an open file.
            case 'K', 'k' -> inPalace(t, red) ? df + dr == 1
                    : board[t] == king(!red) && df == 0 && between(board, f, t) == 0;
            case 'A', 'a' -> df == 1 && dr == 1 && inPalace(t, red);
            case 'E', 'e' -> df == 2 && dr == 2 && isHome(t, red) && board[(f + t) / 2] == 0;
            case 'H', 'h' -> df * dr == 2
                    && board[dr == 2 ? (fr + tr) / 2 * 9 + ff : fr * 9 + (ff + tf) / 2] == 0;
            case 'R', 'r' -> (df == 0 || dr == 0) && between(board, f, t) == 0;
            case 'C', 'c' -> (df == 0 || dr == 0) && between(board, f, t) == (board[t] == 0 ? 0 : 1);
            case 'P', 'p' -> df == 0 ? tr - fr == (red ? 1 : -1) : df == 1 && dr == 0 && !isHome(f, red);
            default -> false;
        };
    }

    @Override
    boolean reaches(Position p, int f, int t) {
        return attacks(p.board, f, t);
    }

    @Override
    char[] moved(Position p, int f, int t) {
        char[] board = p.board.clone();
        board[t] = board[f];
        board[f] = 0;
        return board;
    }

    @Override
    Position move(Position p, int f, int t, String suffix) {
        if (!suffix.isEmpty()) return null;
        boolean progress = p.board[t] != 0;
        return new Position(moved(p, f, t), !p.firstToMove, "", -1, p.count + 1,
                progress ? 0 : p.sinceProgress + 1, progress ? null : p);
    }

    /** A player who cannot move loses, in check or not. */
    @Override
    Result stuck(Position p) {
        return new Result(p.check ? End.CHECKMATE : End.STALEMATE, waiting(p));
    }

    /** Nothing left that can cross the river. */
    @Override
    boolean cannotBeWon(char[] board) {
        for (char piece : board) if (piece != 0 && "RHCP".indexOf(Character.toUpperCase(piece)) >= 0) return false;
        return true;
    }

    /** Only one player giving check all the way round loses; anything else, chasing too, is a draw. */
    @Override
    Result repetition(boolean firstAlwaysChecked, boolean secondAlwaysChecked) {
        if (firstAlwaysChecked == secondAlwaysChecked) return new Result(End.REPETITION, null);
        return new Result(End.PERPETUAL_CHECK, firstAlwaysChecked ? Side.SECOND : Side.FIRST);
    }

    @Override
    int endOfMove(String moves, int at) {
        return at + 4;
    }
}

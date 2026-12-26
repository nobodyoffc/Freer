package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.SquareGames.End;

/**
 * The board rules of Gomoku (GAME_SPEC §5): 15×15, black first, five or more
 * in a row wins, no forbidden moves.
 *
 * <p>A position is its move list: two letters per move, column then row, each
 * {@code a} to {@code o}. {@code "hhihhi"} is three moves.
 */
public final class Gomoku implements BoardGame {

    public static final int SIZE = 15;
    public static final int MAX_MOVES = SIZE * SIZE;

    /** Right, down, down-right, up-right: the order in which a winning line is looked for. */
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};

    Gomoku() {}

    @Override
    public int maxMoves() {
        return MAX_MOVES;
    }

    @Override
    public int count(String moves) {
        return moves.length() / 2;
    }

    @Override
    public String first(String moves, int n) {
        return moves.substring(0, 2 * n);
    }

    @Override
    public Result result(String moves) {
        if (!winningLine(moves).isEmpty()) return new Result(End.FIVE, BoardGame.sideOf(count(moves) - 1));
        return count(moves) == MAX_MOVES ? new Result(End.FULL, null) : null;
    }

    public static String point(int column, int row) {
        if (!onBoard(column, row)) throw new IllegalArgumentException("Not on the board: " + column + "," + row);
        return "" + (char) ('a' + column) + (char) ('a' + row);
    }

    /** Every point on the board and used once, and nobody had won before the last move. */
    @Override
    public boolean isLegal(String moves) {
        if (moves == null || moves.isEmpty() || moves.length() % 2 != 0 || moves.length() / 2 > MAX_MOVES) return false;
        int[][] board = new int[SIZE][SIZE];
        int n = moves.length() / 2;
        for (int i = 0; i < n; i++) {
            int c = moves.charAt(2 * i) - 'a', r = moves.charAt(2 * i + 1) - 'a';
            if (!onBoard(c, r) || board[c][r] != 0) return false;
            board[c][r] = 1 + i % 2;
            if (i < n - 1 && !lineThrough(board, c, r).isEmpty()) return false;
        }
        return true;
    }

    /**
     * The winning line made by the last move, as points in order, or "" if it
     * did not win. All of a line longer than five is returned.
     *
     * @param moves a legal list, or ""
     */
    public static String winningLine(String moves) {
        if (moves.isEmpty()) return "";
        int[][] board = new int[SIZE][SIZE];
        int c = 0, r = 0;
        for (int i = 0; i < moves.length() / 2; i++) {
            c = moves.charAt(2 * i) - 'a';
            r = moves.charAt(2 * i + 1) - 'a';
            board[c][r] = 1 + i % 2;
        }
        return lineThrough(board, c, r);
    }

    private static String lineThrough(int[][] board, int c, int r) {
        int colour = board[c][r];
        for (int[] d : DIRECTIONS) {
            int sc = c, sr = r;
            while (onBoard(sc - d[0], sr - d[1]) && board[sc - d[0]][sr - d[1]] == colour) {
                sc -= d[0];
                sr -= d[1];
            }
            StringBuilder line = new StringBuilder();
            while (onBoard(sc, sr) && board[sc][sr] == colour) {
                line.append(point(sc, sr));
                sc += d[0];
                sr += d[1];
            }
            if (line.length() >= 2 * 5) return line.toString();
        }
        return "";
    }

    private static boolean onBoard(int c, int r) {
        return c >= 0 && c < SIZE && r >= 0 && r < SIZE;
    }
}

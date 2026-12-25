package com.fc.fc_ajdk.game;

/**
 * The board rules of Gomoku (GAME_SPEC §5): 15×15, black first, five or more
 * in a row wins, no forbidden moves.
 *
 * <p>A position is its move list: two letters per move, column then row, each
 * {@code a} to {@code o}. {@code "hhihhi"} is three moves.
 */
public final class Gomoku {

    public static final int SIZE = 15;
    public static final int MAX_MOVES = SIZE * SIZE;

    /** Right, down, down-right, up-right: the order in which a winning line is looked for. */
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};

    private Gomoku() {}

    public static int count(String moves) {
        return moves.length() / 2;
    }

    /** Whether move number {@code index}, from 0, is black's. */
    public static boolean isBlack(int index) {
        return index % 2 == 0;
    }

    public static String point(int column, int row) {
        if (!onBoard(column, row)) throw new IllegalArgumentException("Not on the board: " + column + "," + row);
        return "" + (char) ('a' + column) + (char) ('a' + row);
    }

    /**
     * Whether {@code moves} could be a game: at least one move, every point on
     * the board and used once, and nobody had won before the last move.
     */
    public static boolean isLegal(String moves) {
        if (moves == null || moves.isEmpty() || moves.length() % 2 != 0 || count(moves) > MAX_MOVES) return false;
        int[][] board = new int[SIZE][SIZE];
        int n = count(moves);
        for (int i = 0; i < n; i++) {
            int c = moves.charAt(2 * i) - 'a', r = moves.charAt(2 * i + 1) - 'a';
            if (!onBoard(c, r) || board[c][r] != 0) return false;
            board[c][r] = isBlack(i) ? 1 : 2;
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
        for (int i = 0; i < count(moves); i++) {
            c = moves.charAt(2 * i) - 'a';
            r = moves.charAt(2 * i + 1) - 'a';
            board[c][r] = isBlack(i) ? 1 : 2;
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
            if (count(line.toString()) >= 5) return line.toString();
        }
        return "";
    }

    private static boolean onBoard(int c, int r) {
        return c >= 0 && c < SIZE && r >= 0 && r < SIZE;
    }
}

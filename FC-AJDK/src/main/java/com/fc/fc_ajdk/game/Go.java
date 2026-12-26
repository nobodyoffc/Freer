package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.Side;
import com.fc.fc_ajdk.game.SquareGames.End;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The board rules of Go (GAME_SPEC §5): area scoring with 7.5 points for White,
 * no suicide, and no move may bring back an earlier position of the whole board.
 *
 * <p>A move is two letters, column then row, each from {@code a}; {@code "tt"}
 * is a pass. The first time both players pass in a row the players may agree
 * which stones are dead, which {@link SquareGames} sees to. The second time
 * ends the game, and every stone on the board counts as alive.
 */
public final class Go implements BoardGame {

    public static final String PASS = "tt";
    /** White's points for moving second, in half points, so nothing is ever equal. */
    public static final int KOMI_HALVES = 15;
    static final int MAX_MOVES = 800;
    private static final int KEPT_POSITIONS = 64;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    public final int size;

    /** Lists read lately, so that a list one move longer is not played from the start again. */
    private final Map<String, Position> recent = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Position> eldest) {
            return size() > KEPT_POSITIONS;
        }
    };

    Go(int size) {
        this.size = size;
    }

    /** The points each player holds. {@code owner} has a side for each point, or null where it is nobody's. */
    public record Score(int first, int second, Side[] owner) {
        /** By how much the first player leads, in half points; never 0. */
        public int leadHalves() {
            return 2 * (first - second) - KOMI_HALVES;
        }

        public Side winner() {
            return leadHalves() > 0 ? Side.FIRST : Side.SECOND;
        }
    }

    /** A board after some moves. Never changed once made. */
    public final class Position {
        /** 0, 1 for the first player and 2 for the second. */
        private final byte[] board;
        private final int hash, count;
        private final Position before;
        /** The last move was a pass that could be the first of two. */
        private final boolean passed;
        /** How many times both have passed in a row. */
        private final int pauses;

        private Position(byte[] board, int count, Position before, boolean passed, int pauses) {
            this.board = board;
            this.hash = Arrays.hashCode(board);
            this.count = count;
            this.before = before;
            this.passed = passed;
            this.pauses = pauses;
        }

        /** Whose stone is on a point, or null. */
        public Side stoneAt(String point) {
            int at = index(point);
            return at < 0 ? null : sideOf(board[at]);
        }

        /** Whether both have just passed for the first time, so that dead stones can be marked. */
        public boolean isPause() {
            return pauses == 1 && count > 1 && !passed && before.passed && Arrays.equals(board, before.board);
        }

        /** Whether the next two passes in a row end the game. */
        public boolean isLastStage() {
            return pauses == 1 && !isPause();
        }

        /** The point and all stones of its colour connected to it, in order; "" for an empty point. */
        public String chain(String point) {
            int at = index(point);
            if (at < 0 || board[at] == 0) return "";
            return points(connected(board, at));
        }

        /** Whether {@code dead} names whole chains, each point once and in order. "" does. */
        public boolean isDead(String dead) {
            if (!isPoints(dead)) return false;
            boolean[] named = new boolean[board.length];
            for (int i = 0; i < dead.length(); i += 2) named[index(dead.substring(i, i + 2))] = true;
            for (int at = 0; at < board.length; at++) {
                if (!named[at]) continue;
                if (board[at] == 0) return false;
                for (int next : beside(at)) if (board[next] == board[at] && !named[next]) return false;
            }
            return true;
        }

        /** The count with these stones taken off as dead. */
        public Score score(String dead) {
            byte[] left = board.clone();
            for (int i = 0; i < dead.length(); i += 2) left[index(dead.substring(i, i + 2))] = 0;
            Side[] owner = new Side[left.length];
            boolean[] seen = new boolean[left.length];
            int[] held = new int[3];
            for (int at = 0; at < left.length; at++) {
                if (left[at] != 0) {
                    owner[at] = sideOf(left[at]);
                    held[left[at]]++;
                }
                if (left[at] != 0 || seen[at]) continue;
                boolean[] region = connected(left, at);
                int touches = 0, points = 0;
                for (int p = 0; p < left.length; p++) {
                    if (!region[p]) continue;
                    seen[p] = true;
                    points++;
                    for (int next : beside(p)) touches |= left[next];
                }
                if (touches != 1 && touches != 2) continue;
                held[touches] += points;
                for (int p = 0; p < left.length; p++) if (region[p]) owner[p] = sideOf((byte) touches);
            }
            return new Score(held[1], held[2], owner);
        }

        private Result result() {
            if (pauses == 2) return new Result(End.SCORE, score("").winner());
            return count == MAX_MOVES ? new Result(End.TOO_LONG, null) : null;
        }

        /** The board after one move, or null when it is not allowed. */
        private Position play(String move) {
            if (result() != null) return null;
            if (move.equals(PASS)) return new Position(board, count + 1, this, !passed, passed ? pauses + 1 : pauses);
            int at = index(move);
            if (at < 0 || board[at] != 0) return null;
            byte own = (byte) (1 + count % 2);
            byte[] next = board.clone();
            next[at] = own;
            for (int n : beside(at)) {
                if (next[n] == 0 || next[n] == own) continue;
                boolean[] chain = connected(next, n);
                if (hasLiberty(next, chain)) continue;
                for (int p = 0; p < next.length; p++) if (chain[p]) next[p] = 0;
            }
            if (!hasLiberty(next, connected(next, at))) return null;
            Position made = new Position(next, count + 1, this, false, pauses);
            for (Position p = this; p != null; p = p.before) {
                if (p.hash == made.hash && Arrays.equals(p.board, next)) return null;
            }
            return made;
        }
    }

    // ---- the board ----

    private int index(String point) {
        if (point == null || point.length() != 2) return -1;
        int c = point.charAt(0) - 'a', r = point.charAt(1) - 'a';
        return c < 0 || c >= size || r < 0 || r >= size ? -1 : r * size + c;
    }

    /** @param column from the left, and {@code row} from the top, both from 0 */
    public String point(int column, int row) {
        return "" + (char) ('a' + column) + (char) ('a' + row);
    }

    private static Side sideOf(byte stone) {
        return stone == 0 ? null : stone == 1 ? Side.FIRST : Side.SECOND;
    }

    private int[] beside(int at) {
        int[] found = new int[4];
        int n = 0, c = at % size, r = at / size;
        for (int[] d : SIDES) {
            int nc = c + d[0], nr = r + d[1];
            if (nc >= 0 && nc < size && nr >= 0 && nr < size) found[n++] = nr * size + nc;
        }
        return Arrays.copyOf(found, n);
    }

    /** Every point like this one that can be reached from it through such points. */
    private boolean[] connected(byte[] board, int from) {
        boolean[] in = new boolean[board.length];
        int[] todo = new int[board.length];
        int n = 0;
        in[from] = true;
        todo[n++] = from;
        while (n > 0) {
            for (int next : beside(todo[--n])) {
                if (in[next] || board[next] != board[from]) continue;
                in[next] = true;
                todo[n++] = next;
            }
        }
        return in;
    }

    private boolean hasLiberty(byte[] board, boolean[] chain) {
        for (int p = 0; p < board.length; p++) {
            if (!chain[p]) continue;
            for (int next : beside(p)) if (board[next] == 0) return true;
        }
        return false;
    }

    private String points(boolean[] in) {
        StringBuilder s = new StringBuilder();
        for (int p = 0; p < in.length; p++) if (in[p]) s.append(point(p % size, p / size));
        return s.toString();
    }

    /** Whether this is a list of points on the board, row by row and none twice. "" is. */
    boolean isPoints(String list) {
        if (list == null || list.length() % 2 != 0) return false;
        int last = -1;
        for (int i = 0; i < list.length(); i += 2) {
            int at = index(list.substring(i, i + 2));
            if (at <= last) return false;
            last = at;
        }
        return true;
    }

    /** {@code dead} with the chain on a point added, or taken out if it was there. */
    public String toggle(String moves, String dead, String point) {
        Position p = position(moves);
        String chain = p.chain(point);
        if (chain.isEmpty()) return dead;
        boolean[] in = new boolean[size * size];
        for (int i = 0; i < dead.length(); i += 2) in[index(dead.substring(i, i + 2))] = true;
        boolean was = in[index(point)];
        for (int i = 0; i < chain.length(); i += 2) in[index(chain.substring(i, i + 2))] = !was;
        return points(in);
    }

    // ---- the list ----

    /** The board after a legal list, or ""; null when the list is not legal. */
    public Position position(String moves) {
        if (moves == null || moves.length() % 2 != 0 || moves.length() > 2 * MAX_MOVES) return null;
        synchronized (recent) {
            Position p = recent.get(moves);
            if (p != null) return p;
            int at = moves.length();
            while (at > 0 && p == null) p = recent.get(moves.substring(0, at -= 2));
            if (p == null) p = new Position(new byte[size * size], 0, null, false, 0);
            for (; at < moves.length() && p != null; at += 2) p = p.play(moves.substring(at, at + 2));
            if (p != null) recent.put(moves, p);
            return p;
        }
    }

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
    public boolean isLegal(String moves) {
        return moves != null && !moves.isEmpty() && position(moves) != null;
    }

    @Override
    public Result result(String moves) {
        return position(moves).result();
    }
}

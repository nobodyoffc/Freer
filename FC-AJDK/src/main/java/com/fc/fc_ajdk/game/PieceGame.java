package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.Side;
import com.fc.fc_ajdk.game.SquareGames.End;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What Chess and Xiangqi share: pieces that move from square to square, a king
 * that may not be left in check, repetition and the limits on a long game.
 *
 * <p>A move is the square it leaves and the square it reaches, two characters
 * each: the file from {@code a}, counted from the first player's left, and the
 * rank as a digit, counted from the first player's side. Chess adds a letter
 * for a promotion. Pieces are letters, upper case for the first player.
 */
public abstract class PieceGame implements BoardGame {

    /** A game this long is drawn, so that a list always fits in a message. */
    static final int MAX_MOVES = 800;
    private static final int KEPT_POSITIONS = 64;

    public final int files, ranks;
    /** The digit of the first rank. */
    private final char firstRank;
    /** Moves by either player without progress that make a draw. */
    private final int noProgress;

    /** Lists read lately, so that a list one move longer is not played from the start again. */
    private final Map<String, Position> recent = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Position> eldest) {
            return size() > KEPT_POSITIONS;
        }
    };

    PieceGame(int files, int ranks, char firstRank, int noProgress) {
        this.files = files;
        this.ranks = ranks;
        this.firstRank = firstRank;
        this.noProgress = noProgress;
    }

    /** A board after some moves. Never changed once made. */
    public final class Position {
        final char[] board;
        final boolean firstToMove;
        /** Chess: castling still allowed, K Q k q; and the square passed by a pawn's double step, or -1. */
        final String castling;
        final int passed;
        final int count, sinceProgress;
        /** Whether the player to move is in check. */
        public final boolean check;
        /** Null at the start and after progress, which no position from before can follow. */
        private final Position before;
        private Result result;
        private boolean judged;

        Position(char[] board, boolean firstToMove, String castling, int passed, int count, int sinceProgress,
                 Position before) {
            this.board = board;
            this.firstToMove = firstToMove;
            this.count = count;
            this.sinceProgress = sinceProgress;
            this.before = before;
            this.castling = castling;
            check = isAttacked(board, find(board, king(firstToMove)), !firstToMove);
            // It counts only while it can be used, or the same position would look different.
            this.passed = passed >= 0 && canTakePassing(this, passed) ? passed : -1;
        }

        /** The piece on a square, or 0. */
        public char pieceAt(String square) {
            int at = index(square);
            return at < 0 ? 0 : board[at];
        }

        /** The side to move's king, which {@link #check} is about. */
        public String kingSquare() {
            return square(find(board, king(firstToMove)));
        }

        /** Where the piece on {@code from} may go; empty when it is not that player's turn or the game is over. */
        public List<String> targets(String from) {
            List<String> targets = new ArrayList<>();
            int f = index(from);
            if (f < 0 || result() != null) return targets;
            for (int t = 0; t < board.length; t++) if (isLegalMove(this, f, t)) targets.add(square(t));
            return targets;
        }

        /** How the game ended here, or null while it goes on. */
        public Result result() {
            synchronized (this) {
                if (!judged) {
                    result = judge();
                    judged = true;
                }
                return result;
            }
        }

        private Result judge() {
            if (!hasMove()) return stuck(this);
            if (cannotBeWon(board)) return new Result(End.MATERIAL, null);
            Result repeated = repeated();
            if (repeated != null) return repeated;
            if (sinceProgress >= noProgress) return new Result(End.NO_PROGRESS, null);
            return count >= MAX_MOVES ? new Result(End.TOO_LONG, null) : null;
        }

        private boolean hasMove() {
            for (int f = 0; f < board.length; f++) {
                if (!belongs(board[f], firstToMove)) continue;
                for (int t = 0; t < board.length; t++) if (isLegalMove(this, f, t)) return true;
            }
            return false;
        }

        /** The third time round, or null. */
        private Result repeated() {
            int times = 1;
            // Whether every move since that player last stood here gave check.
            boolean first = true, second = true, firstSoFar = true, secondSoFar = true;
            for (Position p = this; p.before != null; p = p.before) {
                if (p.firstToMove) secondSoFar &= p.check;
                else firstSoFar &= p.check;
                if (!p.before.isSame(this)) continue;
                times++;
                first = firstSoFar;
                second = secondSoFar;
            }
            return times < 3 ? null : repetition(first, second);
        }

        private boolean isSame(Position p) {
            return firstToMove == p.firstToMove && passed == p.passed && castling.equals(p.castling)
                    && java.util.Arrays.equals(board, p.board);
        }

        /** After one more move, or null when it is not allowed. */
        Position play(String move) {
            if (result() != null || move.length() < 4) return null;
            int f = index(move.substring(0, 2)), t = index(move.substring(2, 4));
            return f < 0 || t < 0 || !isLegalMove(this, f, t) ? null : move(this, f, t, move.substring(4));
        }
    }

    // ---- what each game says for itself ----

    abstract Position start();

    /** The letter of a player's king. */
    static char king(boolean first) {
        return first ? 'K' : 'k';
    }

    /** Whether the piece on {@code f} strikes {@code t}, whoever stands there. */
    abstract boolean attacks(char[] board, int f, int t);

    /** Whether the piece on {@code f} may go to {@code t}, its king's safety aside. The square is not its own side's. */
    abstract boolean reaches(Position p, int f, int t);

    /** The board after a move that {@link #reaches}. */
    abstract char[] moved(Position p, int f, int t);

    /** The position after a legal move, or null when {@code suffix} is not what it needs. */
    abstract Position move(Position p, int f, int t, String suffix);

    /** Whether a pawn may be taken on the square it passed over. */
    boolean canTakePassing(Position p, int passed) {
        return false;
    }

    /** The end when the player to move has no legal move. */
    abstract Result stuck(Position p);

    /** Neither player has what it takes to win. */
    abstract boolean cannotBeWon(char[] board);

    /** The end at the third repetition, by who gave check with every move of it. */
    abstract Result repetition(boolean firstAlwaysChecked, boolean secondAlwaysChecked);

    /** Where the move at {@code at} ends in {@code moves}. */
    abstract int endOfMove(String moves, int at);

    // ---- shared ----

    final boolean isLegalMove(Position p, int f, int t) {
        if (f == t || !belongs(p.board[f], p.firstToMove) || belongs(p.board[t], p.firstToMove)
                || !reaches(p, f, t)) {
            return false;
        }
        char[] after = moved(p, f, t);
        return !isAttacked(after, find(after, king(p.firstToMove)), !p.firstToMove);
    }

    static boolean belongs(char piece, boolean first) {
        return piece != 0 && (piece < 'a') == first;
    }

    static int find(char[] board, char piece) {
        for (int i = 0; i < board.length; i++) if (board[i] == piece) return i;
        return -1;
    }

    final boolean isAttacked(char[] board, int square, boolean byFirst) {
        if (square < 0) return false;
        for (int f = 0; f < board.length; f++) {
            if (belongs(board[f], byFirst) && f != square && attacks(board, f, square)) return true;
        }
        return false;
    }

    /** How many pieces stand between two squares of one line, or -1 if they share none. */
    final int between(char[] board, int f, int t) {
        int df = t % files - f % files, dr = t / files - f / files;
        if (df != 0 && dr != 0 && Math.abs(df) != Math.abs(dr)) return -1;
        int step = Integer.signum(df) + files * Integer.signum(dr), n = 0;
        for (int i = f + step; i != t; i += step) if (board[i] != 0) n++;
        return n;
    }

    /** The index of a square, or -1 when it is not on the board. */
    final int index(String square) {
        if (square == null || square.length() != 2) return -1;
        int f = square.charAt(0) - 'a', r = square.charAt(1) - firstRank;
        return f < 0 || f >= files || r < 0 || r >= ranks ? -1 : r * files + f;
    }

    /** The name of the square on a file and rank, both from 0. */
    public final String square(int file, int rank) {
        if (file < 0 || file >= files || rank < 0 || rank >= ranks) {
            throw new IllegalArgumentException("Not on the board: " + file + "," + rank);
        }
        return "" + (char) ('a' + file) + (char) (firstRank + rank);
    }

    private String square(int index) {
        return square(index % files, index / files);
    }

    /** A board written as in FEN: ranks from the far side, digits for empty squares. */
    final char[] board(String fen) {
        char[] board = new char[files * ranks];
        int file = 0, rank = ranks - 1;
        for (char c : fen.toCharArray()) {
            if (c == '/') {
                file = 0;
                rank--;
            } else if (c >= '1' && c <= '9') {
                file += c - '0';
            } else {
                board[rank * files + file++] = c;
            }
        }
        return board;
    }

    /** The board after a legal list, or ""; null when the list is not legal. */
    public final Position position(String moves) {
        if (moves == null || moves.length() > MAX_MOVES * 5) return null;
        synchronized (recent) {
            Position known = recent.get(moves);
            if (known != null) return known;
            List<Integer> ends = new ArrayList<>();
            for (int at = 0; at < moves.length(); ) ends.add(at = endOfMove(moves, at));
            int i = ends.size();
            Position p = null;
            while (i > 0 && p == null) p = recent.get(moves.substring(0, --i == 0 ? 0 : ends.get(i - 1)));
            if (p == null) p = start();
            for (; i < ends.size() && p != null; i++) {
                if (ends.get(i) > moves.length()) return null;
                p = p.play(moves.substring(i == 0 ? 0 : ends.get(i - 1), ends.get(i)));
            }
            if (p != null) recent.put(moves, p);
            return p;
        }
    }

    @Override
    public final int maxMoves() {
        return MAX_MOVES;
    }

    @Override
    public final int count(String moves) {
        int n = 0;
        for (int at = 0; at < moves.length(); n++) at = endOfMove(moves, at);
        return n;
    }

    @Override
    public final String first(String moves, int n) {
        int at = 0;
        for (int i = 0; i < n; i++) at = endOfMove(moves, at);
        return moves.substring(0, at);
    }

    @Override
    public final boolean isLegal(String moves) {
        return moves != null && !moves.isEmpty() && position(moves) != null;
    }

    @Override
    public final Result result(String moves) {
        return position(moves).result();
    }

    /** The side whose turn it is not. */
    static Side waiting(Position p) {
        return p.firstToMove ? Side.SECOND : Side.FIRST;
    }
}

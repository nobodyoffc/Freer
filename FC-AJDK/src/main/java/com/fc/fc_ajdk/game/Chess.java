package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.SquareGames.End;

/**
 * Chess (GAME_SPEC §5). White is the first player. A king castles by its own
 * two-square step, {@code e1g1}; a promotion adds {@code Q}, {@code R},
 * {@code B} or {@code N}: {@code e7e8Q}.
 */
public final class Chess extends PieceGame {

    public static final String PROMOTIONS = "QRBN";
    private static final int[] CORNERS_AND_KINGS = {0, 4, 7, 56, 60, 63};
    /** What each of those squares takes from the castling rights when a piece leaves it or is taken there. */
    private static final String[] RIGHTS = {"Q", "KQ", "K", "q", "kq", "k"};

    Chess() {
        super(8, 8, '1', 100);
    }

    @Override
    Position start() {
        return of("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR", true, "KQkq", -1);
    }

    Position of(String fen, boolean whiteToMove, String castling, int passed) {
        return new Position(board(fen), whiteToMove, castling, passed, 0, 0, null);
    }

    /** Whether this move needs a promotion letter. */
    public boolean isPromotion(Position p, String from, String to) {
        int f = index(from), t = index(to);
        return f >= 0 && t >= 0 && isPromotion(p.board, f, t);
    }

    private static boolean isPromotion(char[] board, int f, int t) {
        return board[f] == 'P' && t / 8 == 7 || board[f] == 'p' && t / 8 == 0;
    }

    @Override
    boolean attacks(char[] board, int f, int t) {
        int df = Math.abs(t % 8 - f % 8), dr = t / 8 - f / 8, far = Math.max(df, Math.abs(dr));
        return switch (board[f]) {
            case 'P' -> df == 1 && dr == 1;
            case 'p' -> df == 1 && dr == -1;
            case 'N', 'n' -> df * Math.abs(dr) == 2;
            case 'K', 'k' -> far == 1;
            case 'R', 'r' -> (df == 0 || dr == 0) && between(board, f, t) == 0;
            case 'B', 'b' -> df == Math.abs(dr) && between(board, f, t) == 0;
            case 'Q', 'q' -> between(board, f, t) == 0;
            default -> false;
        };
    }

    @Override
    boolean reaches(Position p, int f, int t) {
        char piece = p.board[f];
        if (piece == 'P' || piece == 'p') {
            int up = piece == 'P' ? 8 : -8;
            if (t == f + up) return p.board[t] == 0;
            if (t == f + 2 * up) return f / 8 == (piece == 'P' ? 1 : 6) && p.board[f + up] == 0 && p.board[t] == 0;
            return attacks(p.board, f, t) && (p.board[t] != 0 || t == p.passed);
        }
        if ((piece == 'K' || piece == 'k') && isCastling(f, t)) return canCastle(p, f, t);
        return attacks(p.board, f, t);
    }

    private static boolean isCastling(int f, int t) {
        return f % 8 == 4 && Math.abs(t - f) == 2;
    }

    private boolean canCastle(Position p, int f, int t) {
        boolean kingside = t > f;
        char right = p.firstToMove ? kingside ? 'K' : 'Q' : kingside ? 'k' : 'q';
        if (p.castling.indexOf(right) < 0 || p.check) return false;
        int rook = kingside ? f + 3 : f - 4;
        // Where it lands is checked like every king's move.
        return between(p.board, f, rook) == 0 && !isAttacked(p.board, (f + t) / 2, !p.firstToMove);
    }

    @Override
    char[] moved(Position p, int f, int t) {
        char[] board = p.board.clone();
        char piece = board[f];
        board[t] = piece;
        board[f] = 0;
        if ((piece == 'P' || piece == 'p') && t % 8 != f % 8 && p.board[t] == 0) {
            board[f / 8 * 8 + t % 8] = 0;
        } else if ((piece == 'K' || piece == 'k') && isCastling(f, t)) {
            int rook = t > f ? f + 3 : f - 4;
            board[(f + t) / 2] = board[rook];
            board[rook] = 0;
        }
        return board;
    }

    @Override
    Position move(Position p, int f, int t, String suffix) {
        boolean promotes = isPromotion(p.board, f, t);
        if (promotes ? suffix.length() != 1 || PROMOTIONS.indexOf(suffix) < 0 : !suffix.isEmpty()) return null;
        char piece = p.board[f];
        boolean pawn = piece == 'P' || piece == 'p';
        char[] board = moved(p, f, t);
        if (promotes) board[t] = p.firstToMove ? suffix.charAt(0) : Character.toLowerCase(suffix.charAt(0));

        String castling = p.castling;
        for (int i = 0; i < RIGHTS.length; i++) {
            if (CORNERS_AND_KINGS[i] != f && CORNERS_AND_KINGS[i] != t) continue;
            for (char lost : RIGHTS[i].toCharArray()) castling = castling.replace(String.valueOf(lost), "");
        }
        boolean progress = pawn || p.board[t] != 0;
        return new Position(board, !p.firstToMove, castling, pawn && Math.abs(t - f) == 16 ? (f + t) / 2 : -1,
                p.count + 1, progress ? 0 : p.sinceProgress + 1, progress ? null : p);
    }

    @Override
    boolean canTakePassing(Position p, int passed) {
        char pawn = p.firstToMove ? 'P' : 'p';
        int victim = passed + (p.firstToMove ? -8 : 8);
        for (int f = 0; f < 64; f++) {
            if (p.board[f] != pawn || !attacks(p.board, f, passed)) continue;
            char[] after = p.board.clone();
            after[passed] = pawn;
            after[f] = 0;
            after[victim] = 0;
            if (!isAttacked(after, find(after, king(p.firstToMove)), !p.firstToMove)) return true;
        }
        return false;
    }

    @Override
    Result stuck(Position p) {
        return p.check ? new Result(End.CHECKMATE, waiting(p)) : new Result(End.STALEMATE, null);
    }

    /** Bare kings, or with one knight, or with bishops that all stand on squares of one colour. */
    @Override
    boolean cannotBeWon(char[] board) {
        int knights = 0, light = 0, dark = 0;
        for (int i = 0; i < 64; i++) {
            switch (board[i]) {
                case 0, 'K', 'k' -> { }
                case 'N', 'n' -> knights++;
                case 'B', 'b' -> {
                    if ((i / 8 + i % 8) % 2 == 0) dark++;
                    else light++;
                }
                default -> { return false; }
            }
        }
        return knights == 0 ? light == 0 || dark == 0 : knights == 1 && light + dark == 0;
    }

    @Override
    Result repetition(boolean firstAlwaysChecked, boolean secondAlwaysChecked) {
        return new Result(End.REPETITION, null);
    }

    @Override
    int endOfMove(String moves, int at) {
        // Files are lower case, so an upper case letter can only be a promotion.
        return at + (at + 4 < moves.length() && PROMOTIONS.indexOf(moves.charAt(at + 4)) >= 0 ? 5 : 4);
    }
}

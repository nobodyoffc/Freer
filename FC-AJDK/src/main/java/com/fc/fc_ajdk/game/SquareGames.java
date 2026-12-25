package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.BlackIs;
import com.fc.fc_ajdk.game.GameContent.Clock;
import com.fc.fc_ajdk.game.GameContent.Side;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Works out the games of one Square from its {@code GAME} messages
 * (GAME_SPEC §4 and §5). There is no game server: every app runs this over the
 * same items and must reach the same result, so nothing here reads a clock,
 * the network or the order in which items happened to arrive.
 */
public final class SquareGames {

    public static final long ABANDONED_MS = 7 * 24 * 3_600_000L;
    /** Held lists kept for each player of a game. */
    static final int MAX_HELD = 8;

    /**
     * One GAME message as the Square's DOCK stored it. The caller has verified
     * its signature and that the sender is a member of the Square.
     *
     * @param time      the DOCK's {@code createTime}, not the sender's timestamp
     * @param sender    the FID that signed the message
     * @param messageId unique for that sender
     */
    public record Item(String dockId, long time, String sender, String messageId, String content) {}

    public enum Status {
        /** Waiting for someone to accept. */
        OPEN,
        /** Nobody accepted in time. Only {@link Game#statusAt} returns it. */
        LAPSED,
        CANCELLED,
        /** The challenger opened another game instead. */
        REPLACED,
        PLAYING,
        ENDED,
        /** Nothing happened for a week. Only {@link Game#statusAt} returns it. */
        ABANDONED,
        /** A game or rules version this app does not know. */
        UNSUPPORTED
    }

    public enum End { FIVE, FULL, RESIGN, TIMEOUT }

    /** One game. Read-only outside this class. */
    public static final class Game {
        public final String id;
        public final String challenger;
        public final long challengedAt;
        /** Null when unsupported, like {@link #blackIs}. */
        public final Clock clock;
        public final BlackIs blackIs;
        /** The only FID that may accept, or null for anyone. */
        public final String to;

        private Status status;
        private String black, white;
        private String moves = "";
        private long lastTime;
        private End end;
        private String winner;
        private final Set<String> blackSupporters = new LinkedHashSet<>();
        private final Set<String> whiteSupporters = new LinkedHashSet<>();
        private final List<String> heldBlack = new ArrayList<>();
        private final List<String> heldWhite = new ArrayList<>();

        private Game(GameContent c, long time) {
            id = c.gameId;
            challenger = GameContent.challengerOf(c.gameId);
            challengedAt = time;
            clock = c.clock;
            blackIs = c.black;
            to = c.to;
            lastTime = time;
            status = c.supported ? Status.OPEN : Status.UNSUPPORTED;
        }

        /** The status the messages alone give; see {@link #statusAt} for what to show. */
        public Status status() { return status; }

        /** FID, null until accepted. */
        public String black() { return black; }

        /** FID, null until accepted. */
        public String white() { return white; }

        /** Every move that counts so far, as in {@link Gomoku}. */
        public String moves() { return moves; }

        /** When the latest event of the game itself was stored: challenge, accept, move or end. */
        public long lastTime() { return lastTime; }

        /** Null unless ended. */
        public End end() { return end; }

        /** FID; null for a draw or a game not ended. */
        public String winner() { return winner; }

        public Set<String> supporters(Side side) {
            return Collections.unmodifiableSet(side == Side.BLACK ? blackSupporters : whiteSupporters);
        }

        /** Moves are known that cannot count yet, because some between are missing. */
        public boolean isCatchingUp() {
            return status == Status.PLAYING && !(heldBlack.isEmpty() && heldWhite.isEmpty());
        }

        public boolean isPlayer(String fid) {
            return fid != null && (fid.equals(black) || fid.equals(white));
        }

        /** The FID to move, or null when nobody is. */
        public String toMove() {
            if (status != Status.PLAYING) return null;
            return Gomoku.isBlack(Gomoku.count(moves)) ? black : white;
        }

        /** When the wait for an accept or a move runs out, or null when nothing is waited for. */
        public Long deadline() {
            if (status == Status.OPEN) return challengedAt + clock.acceptMs;
            if (status == Status.PLAYING) return lastTime + clock.moveMs;
            return null;
        }

        public Status statusAt(long now) {
            if (status == Status.OPEN && now > deadline()) return Status.LAPSED;
            if (status == Status.PLAYING && now > lastTime + ABANDONED_MS) return Status.ABANDONED;
            return status;
        }

        public boolean canAccept(String fid, long now) {
            return fid != null && statusAt(now) == Status.OPEN && !fid.equals(challenger)
                    && (to == null || to.equals(fid));
        }

        /** The list to send for {@code fid} playing {@code point}, or null if they may not. */
        public String movesWith(String fid, String point, long now) {
            if (fid == null || point == null || point.length() != 2
                    || statusAt(now) != Status.PLAYING || !fid.equals(toMove())) {
                return null;
            }
            String list = moves + point;
            return Gomoku.isLegal(list) ? list : null;
        }

        /** Whether {@code fid} may claim the win because the other player ran out of time. */
        public boolean canClaim(String fid, long now) {
            return statusAt(now) == Status.PLAYING && isPlayer(fid) && !fid.equals(toMove()) && now > deadline();
        }

        public boolean canSupport(String fid, long now) {
            return fid != null && statusAt(now) == Status.PLAYING && !isPlayer(fid);
        }

        /** Who should play black in a rematch: the loser, or white after a draw. Null unless ended. */
        public String blackInRematch() {
            if (status != Status.ENDED) return null;
            return winner == null || winner.equals(black) ? white : black;
        }

        // ---- applying ----

        private void apply(GameContent c, String sender, long time) {
            switch (c.op) {
                case CANCEL -> {
                    if (sender.equals(challenger) && statusAt(time) == Status.OPEN) status = Status.CANCELLED;
                }
                case ACCEPT -> {
                    if (!canAccept(sender, time)) return;
                    black = blackIs == BlackIs.ACCEPTER ? sender : challenger;
                    white = blackIs == BlackIs.ACCEPTER ? challenger : sender;
                    status = Status.PLAYING;
                    lastTime = time;
                }
                case MOVE -> {
                    if (statusAt(time) == Status.PLAYING && isPlayer(sender)) applyMove(c.moves, sender, time);
                }
                case RESIGN -> {
                    if (statusAt(time) == Status.PLAYING && isPlayer(sender)) {
                        finish(End.RESIGN, sender.equals(black) ? white : black, time);
                    }
                }
                case CLAIM -> {
                    if (canClaim(sender, time) && c.n == Gomoku.count(moves)) finish(End.TIMEOUT, sender, time);
                }
                case SUPPORT -> {
                    if (!canSupport(sender, time)) return;
                    (c.side == Side.BLACK ? whiteSupporters : blackSupporters).remove(sender);
                    (c.side == Side.BLACK ? blackSupporters : whiteSupporters).add(sender);
                }
                default -> { }
            }
        }

        private void applyMove(String list, String sender, long time) {
            boolean lastIsBlack = Gomoku.isBlack(Gomoku.count(list) - 1);
            if (!sender.equals(lastIsBlack ? black : white)) return;
            if (list.length() <= moves.length() || !list.startsWith(moves)) return;
            List<String> own = lastIsBlack ? heldBlack : heldWhite;
            if (own.contains(list)) return;
            own.add(list);
            if (own.size() > MAX_HELD) own.remove(0);

            String next;
            while (status == Status.PLAYING && (next = nextProven()) != null) {
                moves = next;
                lastTime = time;
                heldBlack.removeIf(this::isPast);
                heldWhite.removeIf(this::isPast);
                if (!Gomoku.winningLine(moves).isEmpty()) {
                    finish(End.FIVE, Gomoku.isBlack(Gomoku.count(moves) - 1) ? black : white, time);
                } else if (Gomoku.count(moves) == Gomoku.MAX_MOVES) {
                    finish(End.FULL, null, time);
                }
            }
        }

        private boolean isPast(String list) {
            return list.length() <= moves.length() || !list.startsWith(moves);
        }

        /**
         * A held list whose every new move is signed by the player who made it:
         * either it adds one move, or the other player signed all of it but the
         * last. The shortest such list, then black's, then the oldest.
         */
        private String nextProven() {
            String best = null;
            for (List<String> held : List.of(heldBlack, heldWhite)) {
                List<String> others = held == heldBlack ? heldWhite : heldBlack;
                for (String list : held) {
                    boolean proven = list.length() == moves.length() + 2
                            || others.contains(list.substring(0, list.length() - 2));
                    if (proven && (best == null || list.length() < best.length())) best = list;
                }
            }
            return best;
        }

        private void finish(End how, String who, long time) {
            status = Status.ENDED;
            end = how;
            winner = who;
            lastTime = time;
        }
    }

    private SquareGames() {}

    /** The games of one Square by id, in the order they were opened. Items may come in any order. */
    public static Map<String, Game> replay(Collection<Item> items) {
        List<Item> ordered = new ArrayList<>(items);
        ordered.sort(Comparator.comparingLong(Item::time).thenComparing(Item::dockId));

        Map<String, Game> games = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (Item item : ordered) {
            // Anyone can store a signed message again: only its earliest item counts.
            if (!seen.add(item.sender() + "|" + item.messageId())) continue;
            GameContent c = GameContent.parse(item.content());
            if (c == null) continue;

            Game game = games.get(c.gameId);
            if (c.op != GameContent.Op.CHALLENGE) {
                if (game != null) game.apply(c, item.sender(), item.time());
                continue;
            }
            if (game != null || !item.sender().equals(GameContent.challengerOf(c.gameId))) continue;
            for (Game other : games.values()) {
                if (other.challenger.equals(item.sender()) && other.statusAt(item.time()) == Status.OPEN) {
                    other.status = Status.REPLACED;
                }
            }
            games.put(c.gameId, new Game(c, item.time()));
        }
        return games;
    }
}

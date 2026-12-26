package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.FirstIs;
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

    public enum End {
        /** Gomoku. */
        FIVE, FULL,
        /** Chess and Xiangqi. In Xiangqi a stalemate is lost, and so is perpetual check. */
        CHECKMATE, STALEMATE, MATERIAL, REPETITION, PERPETUAL_CHECK, NO_PROGRESS, TOO_LONG,
        SCORE, RESIGN, TIMEOUT, AGREED
    }

    /** One game. Read-only outside this class. */
    public static final class Game {
        public final String id;
        public final String challenger;
        public final long challengedAt;
        /** Null when unsupported, like {@link #clock} and {@link #firstIs}. */
        public final GameKind kind;
        public final Clock clock;
        public final FirstIs firstIs;
        /** The only FID that may accept, or null for anyone. */
        public final String to;

        private Status status;
        private String first, second;
        private String moves = "";
        private long lastTime;
        private End end;
        private String winner;
        private boolean firstOffers, secondOffers;
        /** Whose offer was declined since the last move. */
        private boolean firstDeclined, secondDeclined;
        /** Go: the dead stones marked in this position, or null; and whether they were disputed. */
        private String dead;
        private boolean disputed;
        private final Set<String> firstSupporters = new LinkedHashSet<>();
        private final Set<String> secondSupporters = new LinkedHashSet<>();
        private final List<String> heldFirst = new ArrayList<>();
        private final List<String> heldSecond = new ArrayList<>();

        private Game(GameContent c, long time) {
            id = c.gameId;
            challenger = GameContent.challengerOf(c.gameId);
            challengedAt = time;
            kind = c.kind;
            clock = c.clock;
            firstIs = c.first;
            to = c.to;
            lastTime = time;
            status = c.kind != null ? Status.OPEN : Status.UNSUPPORTED;
        }

        /** The status the messages alone give; see {@link #statusAt} for what to show. */
        public Status status() { return status; }

        /** The FID that moves first, null until accepted. */
        public String first() { return first; }

        /** The FID that moves second, null until accepted. */
        public String second() { return second; }

        /** Every move that counts so far, as {@link #kind} writes them. */
        public String moves() { return moves; }

        public int moveCount() {
            return kind == null ? 0 : kind.rules.count(moves);
        }

        /** The FID whose offer of a draw stands, or null. */
        public String drawOfferedBy() {
            return status != Status.PLAYING ? null : firstOffers ? first : secondOffers ? second : null;
        }

        /** Go: the dead stones marked and not disputed, even after the end; or null. */
        public String dead() { return disputed ? null : dead; }

        /** Go: the two players could not agree in this position, and play goes on. */
        public boolean isDisputed() { return disputed; }

        /** Go: the dead stones are marked, and the other player is to agree or not. */
        public boolean isMarked() { return status == Status.PLAYING && dead() != null; }

        /** Go: whether {@code fid} may mark the dead stones. They may also play on. */
        public boolean canMark(String fid, long now) {
            return statusAt(now) == Status.PLAYING && kind.go() != null && dead == null
                    && kind.go().position(moves).isPause() && fid != null && fid.equals(toMove());
        }

        /** Go: whether {@code fid} may agree to the dead stones marked, or dispute them. */
        public boolean canJudge(String fid, long now) {
            return statusAt(now) == Status.PLAYING && isMarked() && fid != null && fid.equals(toMove());
        }

        /** Whether {@code fid} may offer a draw, or agree to the other player's offer. Go has none: its count is never equal. */
        public boolean canDraw(String fid, long now) {
            return statusAt(now) == Status.PLAYING && kind.go() == null && isPlayer(fid) && !fid.equals(drawOfferedBy())
                    && (drawOfferedBy() != null || !isDrawDeclined(fid));
        }

        /** Whether {@code fid} may decline the other player's offer, on either player's turn. */
        public boolean canDecline(String fid, long now) {
            return statusAt(now) == Status.PLAYING && isPlayer(fid) && drawOfferedBy() != null
                    && !fid.equals(drawOfferedBy());
        }

        /** Whether {@code fid}'s offer was declined in this position: it may not be repeated before a move. */
        public boolean isDrawDeclined(String fid) {
            return status == Status.PLAYING && fid != null
                    && (fid.equals(first) ? firstDeclined : fid.equals(second) && secondDeclined);
        }

        /** When the latest event of the game itself was stored: challenge, accept, move or end. */
        public long lastTime() { return lastTime; }

        /** Null unless ended. */
        public End end() { return end; }

        /** FID; null for a draw or a game not ended. */
        public String winner() { return winner; }

        public Set<String> supporters(Side side) {
            return Collections.unmodifiableSet(side == Side.FIRST ? firstSupporters : secondSupporters);
        }

        /** Moves are known that cannot count yet, because some between are missing. */
        public boolean isCatchingUp() {
            return status == Status.PLAYING && !(heldFirst.isEmpty() && heldSecond.isEmpty());
        }

        public boolean isPlayer(String fid) {
            return fid != null && (fid.equals(first) || fid.equals(second));
        }

        /** The FID waited for: to move, or in Go to judge the dead stones marked. Null when nobody is. */
        public String toMove() {
            if (status != Status.PLAYING) return null;
            return (BoardGame.sideOf(moveCount()) == Side.FIRST) != isMarked() ? first : second;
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

        /** The list to send for {@code fid} making {@code move}, or null if they may not. */
        public String movesWith(String fid, String move, long now) {
            if (fid == null || move == null || statusAt(now) != Status.PLAYING || isMarked()
                    || !fid.equals(toMove())) return null;
            String list = moves + move;
            return kind.rules.isLegal(list) && kind.rules.count(list) == moveCount() + 1 ? list : null;
        }

        /** Whether {@code fid} may claim the win because the other player ran out of time. */
        public boolean canClaim(String fid, long now) {
            return statusAt(now) == Status.PLAYING && isPlayer(fid) && !fid.equals(toMove()) && now > deadline();
        }

        public boolean canSupport(String fid, long now) {
            return fid != null && statusAt(now) == Status.PLAYING && !isPlayer(fid);
        }

        /** Who should move first in a rematch: the loser, or whoever was second after a draw. Null unless ended. */
        public String firstInRematch() {
            if (status != Status.ENDED) return null;
            return winner == null || winner.equals(first) ? second : first;
        }

        // ---- applying ----

        private void apply(GameContent c, String sender, long time) {
            // A game's id belongs to the game it was opened for.
            if (c.kind != kind) return;
            switch (c.op) {
                case CANCEL -> {
                    if (sender.equals(challenger) && statusAt(time) == Status.OPEN) status = Status.CANCELLED;
                }
                case ACCEPT -> {
                    if (!canAccept(sender, time)) return;
                    first = firstIs == FirstIs.ACCEPTER ? sender : challenger;
                    second = firstIs == FirstIs.ACCEPTER ? challenger : sender;
                    status = Status.PLAYING;
                    lastTime = time;
                }
                case MOVE -> {
                    if (statusAt(time) == Status.PLAYING && isPlayer(sender)) applyMove(c.moves, sender, time);
                }
                case RESIGN -> {
                    if (statusAt(time) == Status.PLAYING && isPlayer(sender)) {
                        finish(End.RESIGN, sender.equals(first) ? second : first, time);
                    }
                }
                case DRAW -> {
                    if (!canDraw(sender, time) || c.n != moveCount()) return;
                    if (sender.equals(first)) firstOffers = true;
                    else secondOffers = true;
                    if (firstOffers && secondOffers) finish(End.AGREED, null, time);
                }
                case DECLINE -> {
                    if (!canDecline(sender, time) || c.n != moveCount()) return;
                    if (firstOffers) firstDeclined = true;
                    else secondDeclined = true;
                    firstOffers = secondOffers = false;
                }
                case MARK -> {
                    if (!canMark(sender, time) || c.n != moveCount()
                            || !kind.go().position(moves).isDead(c.dead)) return;
                    dead = c.dead;
                    lastTime = time;
                }
                case AGREE -> {
                    if (!canJudge(sender, time) || c.n != moveCount()) return;
                    finish(End.SCORE, kind.go().position(moves).score(dead).winner() == Side.FIRST ? first : second, time);
                }
                case DISPUTE -> {
                    if (!canJudge(sender, time) || c.n != moveCount()) return;
                    disputed = true;
                    lastTime = time;
                }
                case CLAIM -> {
                    if (canClaim(sender, time) && c.n == moveCount()) finish(End.TIMEOUT, sender, time);
                }
                case SUPPORT -> {
                    if (!canSupport(sender, time)) return;
                    (c.side == Side.FIRST ? secondSupporters : firstSupporters).remove(sender);
                    (c.side == Side.FIRST ? firstSupporters : secondSupporters).add(sender);
                }
                default -> { }
            }
        }

        private void applyMove(String list, String sender, long time) {
            BoardGame rules = kind.rules;
            boolean byFirst = BoardGame.sideOf(rules.count(list) - 1) == Side.FIRST;
            if (!sender.equals(byFirst ? first : second)) return;
            if (list.length() <= moves.length() || !list.startsWith(moves)) return;
            List<String> own = byFirst ? heldFirst : heldSecond;
            if (own.contains(list)) return;
            own.add(list);
            if (own.size() > MAX_HELD) own.remove(0);

            String next;
            while (status == Status.PLAYING && (next = nextProven()) != null) {
                int count = rules.count(next);
                boolean several = count > moveCount() + 1;
                boolean firstMoved = BoardGame.sideOf(count - 1) == Side.FIRST;
                // An offer stands until the other player moves.
                if (several || firstMoved) secondOffers = false;
                if (several || !firstMoved) firstOffers = false;
                firstDeclined = secondDeclined = false;
                dead = null;
                disputed = false;
                moves = next;
                lastTime = time;
                heldFirst.removeIf(this::isPast);
                heldSecond.removeIf(this::isPast);
                BoardGame.Result result = rules.result(moves);
                if (result != null) {
                    finish(result.end(), result.winner() == null ? null
                            : result.winner() == Side.FIRST ? first : second, time);
                }
            }
        }

        private boolean isPast(String list) {
            return list.length() <= moves.length() || !list.startsWith(moves);
        }

        /**
         * A held list whose every new move is signed by the player who made it:
         * either it adds one move, or the other player signed all of it but the
         * last. The shortest such list, then the first
         * player's, then the oldest.
         */
        private String nextProven() {
            BoardGame rules = kind.rules;
            String best = null;
            for (List<String> held : List.of(heldFirst, heldSecond)) {
                List<String> others = held == heldFirst ? heldSecond : heldFirst;
                for (String list : held) {
                    int count = rules.count(list);
                    boolean proven = count == moveCount() + 1 || others.contains(rules.first(list, count - 1));
                    if (proven && (best == null || count < rules.count(best))) best = list;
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

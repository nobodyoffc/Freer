package com.fc.freer.game;

import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.SquareGames;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * The games of every Square of one identity: the GAME messages taken in, kept
 * on this device, and what {@link SquareGames} makes of them. The state is
 * always worked out from the messages and never stored itself.
 */
public final class GameBoard {

    /** Where the messages are kept: one map of strings per Square. */
    public interface Store {
        Map<String, String> load(String squareId);
        void put(String squareId, String key, String value);
        void clear(String squareId);
    }

    /** A game changed, or something of ours for it was sent or failed. On the main thread. */
    public interface Listener {
        void onGameChanged(String squareId, String gameId);
    }

    public enum Noted {
        /** Not valid, or known already. */
        IGNORED,
        /** A game this device had not seen: its CHALLENGE becomes a card in the chat. */
        OPENED,
        CHANGED
    }

    /** Something we sent that the DOCK has not returned yet. */
    public record Pending(String messageId, String squareId, GameContent content, long sentAt) {}

    private static final class Square {
        /** By game, then by sender and message id. */
        final Map<String, Map<String, SquareGames.Item>> items = new HashMap<>();
        /** Every challenge by its challenger: a newer one replaces an open one. */
        final Map<String, List<SquareGames.Item>> challenges = new HashMap<>();
        final Map<String, SquareGames.Game> games = new LinkedHashMap<>();
        final DockClock clock = new DockClock();
    }

    private final Store store;
    private final Executor listenerExecutor;
    private final Map<String, Square> squares = new HashMap<>();
    /** By game: one act of ours at a time. */
    private final Map<String, Pending> pending = new HashMap<>();
    /** By game: the message id of our last act there, if it was given up. */
    private final Map<String, String> unsent = new HashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    public GameBoard(Store store, Executor listenerExecutor) {
        this.store = store;
        this.listenerExecutor = listenerExecutor;
    }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    /**
     * Take in a GAME message as the Square's DOCK stored it. The caller has
     * verified its signature and that its sender is a member.
     *
     * @param now this phone's clock
     */
    public Noted note(String squareId, SquareGames.Item item, long now) {
        GameContent c = GameContent.parse(item.content());
        if (c == null) return Noted.IGNORED;
        boolean opened;
        synchronized (this) {
            Square square = square(squareId);
            square.clock.arrived(item.time(), now);
            Pending mine = pending.get(c.gameId);
            if (mine != null && mine.messageId.equals(item.messageId())) {
                square.clock.sent(item.time(), mine.sentAt);
                pending.remove(c.gameId);
            }
            // Given up, yet it had arrived.
            unsent.remove(c.gameId, item.messageId());
            opened = c.op == GameContent.Op.CHALLENGE && item.sender().equals(GameContent.challengerOf(c.gameId))
                    && !hasChallenge(square, c.gameId);
            if (!add(square, c, item)) return Noted.IGNORED;
            JsonObject o = new JsonObject();
            o.addProperty("dockId", item.dockId());
            o.addProperty("time", item.time());
            o.addProperty("sender", item.sender());
            o.addProperty("messageId", item.messageId());
            o.addProperty("content", item.content());
            store.put(squareId, key(item), o.toString());
        }
        changed(squareId, c.gameId);
        return opened ? Noted.OPENED : Noted.CHANGED;
    }

    /** The game as its messages have it, or null when its challenge is not known. */
    public synchronized SquareGames.Game game(String squareId, String gameId) {
        Square square = square(squareId);
        SquareGames.Game known = square.games.get(gameId);
        if (known != null) return known;
        Map<String, SquareGames.Item> own = square.items.get(gameId);
        if (own == null) return null;
        // Only the challenger's other challenges can touch this game: they replace it while it is open.
        Map<String, SquareGames.Item> all = new HashMap<>(own);
        for (SquareGames.Item i : square.challenges.getOrDefault(GameContent.challengerOf(gameId), List.of())) {
            all.put(key(i), i);
        }
        SquareGames.Game game = SquareGames.replay(all.values()).get(gameId);
        if (game != null) square.games.put(gameId, game);
        return game;
    }

    /** The games of a Square that wait for {@code fid} to move. */
    public synchronized List<SquareGames.Game> awaiting(String squareId, String fid, long now) {
        List<SquareGames.Game> result = new ArrayList<>();
        long dockNow = dockTime(squareId, now);
        for (String gameId : new ArrayList<>(square(squareId).items.keySet())) {
            SquareGames.Game g = game(squareId, gameId);
            if (g != null && fid != null && fid.equals(g.toMove()) && !pending.containsKey(gameId)
                    && g.statusAt(dockNow) == SquareGames.Status.PLAYING) {
                result.add(g);
            }
        }
        return result;
    }

    /** The games of a Square being played, then those waiting for a player; the latest active first. */
    public synchronized List<SquareGames.Game> running(String squareId, long now) {
        List<SquareGames.Game> playing = new ArrayList<>(), open = new ArrayList<>();
        long dockNow = dockTime(squareId, now);
        for (String gameId : new ArrayList<>(square(squareId).items.keySet())) {
            SquareGames.Game g = game(squareId, gameId);
            if (g == null) continue;
            SquareGames.Status s = g.statusAt(dockNow);
            if (s == SquareGames.Status.PLAYING) playing.add(g);
            else if (s == SquareGames.Status.OPEN) open.add(g);
        }
        Comparator<SquareGames.Game> latest = Comparator.comparingLong(SquareGames.Game::lastTime).reversed()
                .thenComparing(g -> g.id);
        playing.sort(latest);
        open.sort(latest);
        playing.addAll(open);
        return playing;
    }

    /** The Square's DOCK's time when this phone's clock says {@code now}. */
    public synchronized long dockTime(String squareId, long now) {
        return square(squareId).clock.at(now);
    }

    public synchronized void forget(String squareId) {
        squares.remove(squareId);
        store.clear(squareId);
    }

    // ---- ours, on the way ----

    /** One of ours is being sent. False when another for the same game still is. */
    public boolean sending(String squareId, String messageId, GameContent c, long now) {
        synchronized (this) {
            if (pending.containsKey(c.gameId)) return false;
            pending.put(c.gameId, new Pending(messageId, squareId, c, now));
            unsent.remove(c.gameId);
        }
        changed(squareId, c.gameId);
        return true;
    }

    /** One of ours was given up. */
    public void failed(String messageId) {
        Pending gone = null;
        synchronized (this) {
            for (Pending p : pending.values()) if (p.messageId.equals(messageId)) gone = p;
            if (gone == null) return;
            pending.remove(gone.content.gameId);
            unsent.put(gone.content.gameId, messageId);
        }
        changed(gone.squareId, gone.content.gameId);
    }

    /** What of ours is on its way for a game, or null. */
    public synchronized Pending pending(String gameId) {
        return pending.get(gameId);
    }

    /** Whether our last act in a game was given up, so the user must do it again. */
    public synchronized boolean isUnsent(String gameId) {
        return unsent.containsKey(gameId);
    }

    // ---- inside ----

    private void changed(String squareId, String gameId) {
        listenerExecutor.execute(() -> {
            for (Listener l : listeners) l.onGameChanged(squareId, gameId);
        });
    }

    private Square square(String squareId) {
        Square square = squares.get(squareId);
        if (square != null) return square;
        square = new Square();
        for (String value : store.load(squareId).values()) {
            try {
                JsonObject o = JsonParser.parseString(value).getAsJsonObject();
                SquareGames.Item item = new SquareGames.Item(o.get("dockId").getAsString(), o.get("time").getAsLong(),
                        o.get("sender").getAsString(), o.get("messageId").getAsString(), o.get("content").getAsString());
                GameContent c = GameContent.parse(item.content());
                if (c != null) add(square, c, item);
            } catch (RuntimeException ignored) {
                // One unreadable record must not take the others with it.
            }
        }
        squares.put(squareId, square);
        return square;
    }

    private static boolean add(Square square, GameContent c, SquareGames.Item item) {
        if (square.items.computeIfAbsent(c.gameId, k -> new HashMap<>()).putIfAbsent(key(item), item) != null) {
            return false;
        }
        square.games.remove(c.gameId);
        String challenger = GameContent.challengerOf(c.gameId);
        if (c.op == GameContent.Op.CHALLENGE && item.sender().equals(challenger)) {
            square.challenges.computeIfAbsent(challenger, k -> new ArrayList<>()).add(item);
            square.games.keySet().removeIf(id -> GameContent.challengerOf(id).equals(challenger));
        }
        return true;
    }

    private static boolean hasChallenge(Square square, String gameId) {
        for (SquareGames.Item i : square.challenges.getOrDefault(GameContent.challengerOf(gameId), List.of())) {
            GameContent c = GameContent.parse(i.content());
            if (c != null && c.gameId.equals(gameId)) return true;
        }
        return false;
    }

    private static String key(SquareGames.Item item) {
        return item.sender() + "|" + item.messageId();
    }
}

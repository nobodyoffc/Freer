package com.fc.fc_ajdk.game;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The content of a {@code GAME} message (GAME_SPEC §3): JSON with an
 * {@code op}. The Swift twin must accept and refuse exactly the same content,
 * or two apps would show different games.
 */
public final class GameContent {

    public enum Op { CHALLENGE, CANCEL, ACCEPT, MOVE, DRAW, DECLINE, MARK, AGREE, DISPUTE, RESIGN, CLAIM, SUPPORT }

    public enum Clock {
        LIVE(10 * 60_000L, 2 * 60_000L),
        SLOW(24 * 3_600_000L, 24 * 3_600_000L);

        /** How long a challenge stays open. */
        public final long acceptMs;
        /** How long a player has for each move. */
        public final long moveMs;

        Clock(long acceptMs, long moveMs) {
            this.acceptMs = acceptMs;
            this.moveMs = moveMs;
        }
    }

    /** Who moves first: black in Gomoku and Go, white in Chess, red in Xiangqi. */
    public enum Side { FIRST, SECOND }

    public enum FirstIs { ACCEPTER, CHALLENGER }

    public static final int VERSION = 1;
    public static final int MAX_BYTES = 4096;

    private static final int MAX_DEPTH = 8;
    private static final String MARKS = "{}[],:";
    private static final Pattern WORD = Pattern.compile("true|false|null|0|[1-9][0-9]{0,14}");
    private static final Pattern GAME_ID = Pattern.compile("[1-9A-HJ-NP-Za-km-z]{1,64}\\.[0-9a-f]{16}");
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();

    public final Op op;
    public final String gameId;
    /** Null for a CHALLENGE to a game or rules version this app does not know; only op and gameId are then read. */
    public final GameKind kind;
    /** CHALLENGE. */
    public final Clock clock;
    /** CHALLENGE: the only FID that may accept, or null for anyone. */
    public final String to;
    /** CHALLENGE. */
    public final FirstIs first;
    /** MOVE: the whole legal move list. */
    public final String moves;
    /** CLAIM, DRAW, DECLINE, MARK, AGREE and DISPUTE: how many moves had been played. */
    public final int n;
    /** SUPPORT. */
    public final Side side;
    /** MARK: the dead stones, as points in order. */
    public final String dead;

    private GameContent(Op op, String gameId, GameKind kind, Clock clock, String to, FirstIs first,
                        String moves, int n, Side side, String dead) {
        this.op = op;
        this.gameId = gameId;
        this.kind = kind;
        this.clock = clock;
        this.to = to;
        this.first = first;
        this.moves = moves;
        this.n = n;
        this.side = side;
        this.dead = dead;
    }

    public static boolean isGameId(String id) {
        return id != null && GAME_ID.matcher(id).matches();
    }

    /** The FID that opened the game. */
    public static String challengerOf(String gameId) {
        return gameId.substring(0, gameId.indexOf('.'));
    }

    public static String newGameId(String challenger) {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder id = new StringBuilder(challenger).append('.');
        for (byte x : b) id.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff));
        return id.toString();
    }

    // ---- writing ----

    public static String challenge(GameKind kind, String gameId, Clock clock, String to, FirstIs first) {
        JsonObject o = base(kind, Op.CHALLENGE, gameId);
        o.addProperty("clock", clock.name());
        if (to != null && !to.isEmpty()) o.addProperty("to", to);
        if (first != null) o.addProperty("first", first.name());
        return GSON.toJson(o);
    }

    public static String cancel(GameKind kind, String gameId) {
        return GSON.toJson(base(kind, Op.CANCEL, gameId));
    }

    public static String accept(GameKind kind, String gameId) {
        return GSON.toJson(base(kind, Op.ACCEPT, gameId));
    }

    /** @param moves the whole list, ending with the new move */
    public static String move(GameKind kind, String gameId, String moves) {
        JsonObject o = base(kind, Op.MOVE, gameId);
        o.addProperty("moves", moves);
        return GSON.toJson(o);
    }

    /** Offers a draw, or agrees to the one offered. */
    public static String draw(GameKind kind, String gameId, int n) {
        JsonObject o = base(kind, Op.DRAW, gameId);
        o.addProperty("n", n);
        return GSON.toJson(o);
    }

    /** Turns down the draw the other player offered. */
    public static String decline(GameKind kind, String gameId, int n) {
        JsonObject o = base(kind, Op.DECLINE, gameId);
        o.addProperty("n", n);
        return GSON.toJson(o);
    }

    /** Go: which stones are dead, now that both have passed. */
    public static String mark(GameKind kind, String gameId, int n, String dead) {
        JsonObject o = base(kind, Op.MARK, gameId);
        o.addProperty("n", n);
        o.addProperty("dead", dead);
        return GSON.toJson(o);
    }

    /** Go: agrees to the dead stones the other player marked, or disputes them. */
    public static String judge(GameKind kind, String gameId, int n, boolean agree) {
        JsonObject o = base(kind, agree ? Op.AGREE : Op.DISPUTE, gameId);
        o.addProperty("n", n);
        return GSON.toJson(o);
    }

    public static String resign(GameKind kind, String gameId) {
        return GSON.toJson(base(kind, Op.RESIGN, gameId));
    }

    public static String claim(GameKind kind, String gameId, int n) {
        JsonObject o = base(kind, Op.CLAIM, gameId);
        o.addProperty("n", n);
        return GSON.toJson(o);
    }

    public static String support(GameKind kind, String gameId, Side side) {
        JsonObject o = base(kind, Op.SUPPORT, gameId);
        o.addProperty("side", side.name());
        return GSON.toJson(o);
    }

    private static JsonObject base(GameKind kind, Op op, String gameId) {
        JsonObject o = new JsonObject();
        o.addProperty("game", kind.id);
        o.addProperty("v", VERSION);
        o.addProperty("op", op.name());
        o.addProperty("gameId", gameId);
        return o;
    }

    // ---- reading ----

    /** The content of a GAME message, or null when it must be ignored. */
    public static GameContent parse(String json) {
        if (json == null || !isPlain(json.getBytes(StandardCharsets.UTF_8))) return null;
        try {
            // Read strictly to the end: JsonParser would also take JSON that is not valid.
            JsonReader reader = new JsonReader(new StringReader(json));
            JsonElement root = GSON.getAdapter(JsonElement.class).read(reader);
            if (root == null || !root.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) return null;
            JsonObject o = root.getAsJsonObject();

            String game = text(o, "game");
            Long v = integer(o, "v");
            Op op = constant(Op.class, text(o, "op"));
            String gameId = text(o, "gameId");
            if (game == null || v == null || op == null || gameId == null || !GAME_ID.matcher(gameId).matches()) {
                return null;
            }
            GameKind kind = v == VERSION ? GameKind.of(game) : null;
            if (kind == null) {
                return op == Op.CHALLENGE
                        ? new GameContent(op, gameId, null, null, null, null, null, 0, null, null) : null;
            }

            // Every listed field is read whatever the op, so a wrong type is refused the same way everywhere.
            String clockText = text(o, "clock"), to = text(o, "to"), firstText = text(o, "first");
            String moves = text(o, "moves"), sideText = text(o, "side"), dead = text(o, "dead");
            Long n = integer(o, "n");

            Clock clock = null;
            FirstIs first = null;
            Side side = null;
            switch (op) {
                case CHALLENGE -> {
                    clock = constant(Clock.class, clockText);
                    first = firstText == null ? FirstIs.ACCEPTER : constant(FirstIs.class, firstText);
                    if (to != null && to.isEmpty()) to = null;
                    if (clock == null || first == null || challengerOf(gameId).equals(to)) return null;
                }
                case MOVE -> {
                    if (!kind.rules.isLegal(moves)) return null;
                }
                case CLAIM, DRAW, DECLINE -> {
                    if (n == null || n < 0 || n > kind.rules.maxMoves()) return null;
                }
                case MARK, AGREE, DISPUTE -> {
                    if (kind.go() == null || n == null || n < 0 || n > kind.rules.maxMoves()) return null;
                    if (op == Op.MARK && !kind.go().isPoints(dead)) return null;
                }
                case SUPPORT -> {
                    side = constant(Side.class, sideText);
                    if (side == null) return null;
                }
                default -> { }
            }
            return new GameContent(op, gameId, kind, clock, to, first, moves, n == null ? 0 : n.intValue(), side, dead);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The JSON libraries of the two platforms disagree about JSON that is
     * slightly wrong, so whatever they could read differently is refused here
     * first: control characters, backslashes, trailing commas, a field name
     * used twice, deep nesting, numbers other than whole ones from 0, and
     * anything but an object.
     */
    private static boolean isPlain(byte[] json) {
        if (json.length < 2 || json.length > MAX_BYTES || json[0] != '{' || json[json.length - 1] != '}') return false;
        Set<String> names = new HashSet<>();
        String lastText = null;
        int textStart = -1, depth = 0;
        byte previous = 0;
        for (int i = 0; i < json.length; i++) {
            byte b = json[i];
            if ((b >= 0 && b < 0x20) || b == '\\') return false;
            if (textStart >= 0) {
                if (b != '"') continue;
                lastText = new String(json, textStart, i - textStart, StandardCharsets.UTF_8);
                textStart = -1;
                previous = b;
                continue;
            }
            if (b == ' ') continue;
            boolean mark = MARKS.indexOf(b) >= 0;
            if (!mark && "{[:,".indexOf(previous) < 0) return false;
            if (b == '"') {
                textStart = i + 1;
                continue;
            }
            if (!mark) {
                int start = i;
                while (i + 1 < json.length && json[i + 1] != ' ' && MARKS.indexOf(json[i + 1]) < 0) i++;
                if (!WORD.matcher(new String(json, start, i + 1 - start, StandardCharsets.UTF_8)).matches()) return false;
                previous = b;
                continue;
            }
            if (b == ':' && (previous != '"' || !names.add(lastText))) return false;
            if ((b == '}' || b == ']') && previous == ',') return false;
            if ((b == '{' || b == '[') && ++depth > MAX_DEPTH) return false;
            if (b == '}' || b == ']') depth--;
            previous = b;
        }
        return textStart < 0;
    }

    /** Null when absent or JSON null; throws on any other type. */
    private static String text(JsonObject o, String key) {
        JsonPrimitive p = primitive(o, key);
        if (p == null) return null;
        if (!p.isString()) throw new IllegalArgumentException(key + " is not text");
        return p.getAsString();
    }

    private static Long integer(JsonObject o, String key) {
        JsonPrimitive p = primitive(o, key);
        if (p == null) return null;
        if (!p.isNumber()) throw new IllegalArgumentException(key + " is not a number");
        return p.getAsBigDecimal().longValueExact();
    }

    private static JsonPrimitive primitive(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return null;
        if (!e.isJsonPrimitive()) throw new IllegalArgumentException(key + " is not a plain value");
        return e.getAsJsonPrimitive();
    }

    private static <E extends Enum<E>> E constant(Class<E> type, String name) {
        if (name == null) return null;
        for (E e : type.getEnumConstants()) if (e.name().equals(name)) return e;
        return null;
    }
}

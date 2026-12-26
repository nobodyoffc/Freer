package com.fc.fc_ajdk.game;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Square games engine (GAME_SPEC §5) against gameVectors.json, the same
 * file FreerForMac's GameVectorTests reads.
 */
public class GameVectorTest {

    static final String ALICE = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK";
    static final String BOB = "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW";
    static final String CAROL = "FTqiqAyXHnK7uDTXzMap3acvqADK4ZGzts";

    @TestFactory
    List<DynamicTest> vectors() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        try (InputStream in = GameVectorTest.class.getClassLoader().getResourceAsStream("gameVectors.json")) {
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement e : root.getAsJsonArray("cases")) {
                JsonObject c = e.getAsJsonObject();
                tests.add(DynamicTest.dynamicTest(c.get("name").getAsString(),
                        () -> assertEquals(c.get("games"), run(c))));
            }
        }
        assertFalse(tests.isEmpty());
        return tests;
    }

    static JsonArray run(JsonObject c) {
        List<SquareGames.Item> items = new ArrayList<>();
        for (JsonElement i : c.getAsJsonArray("items")) items.add(new Gson().fromJson(i, SquareGames.Item.class));
        long now = c.get("now").getAsLong();
        JsonArray games = new JsonArray();
        for (SquareGames.Game g : SquareGames.replay(items).values()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", g.id);
            o.addProperty("status", g.statusAt(now).name());
            o.addProperty("first", g.first());
            o.addProperty("second", g.second());
            o.addProperty("moves", g.moves());
            o.addProperty("lastTime", g.lastTime());
            o.addProperty("end", g.end() == null ? null : g.end().name());
            o.addProperty("winner", g.winner());
            o.addProperty("line", g.kind == GameKind.GOMOKU ? Gomoku.winningLine(g.moves()) : "");
            o.addProperty("draw", g.drawOfferedBy());
            o.add("firstSupporters", new Gson().toJsonTree(g.supporters(GameContent.Side.FIRST).toArray()));
            o.add("secondSupporters", new Gson().toJsonTree(g.supporters(GameContent.Side.SECOND).toArray()));
            o.addProperty("catchingUp", g.isCatchingUp());
            if (g.kind != null && g.kind.go() != null) {
                o.addProperty("mark", g.dead());
                o.addProperty("toMove", g.toMove());
            }
            games.add(o);
        }
        return games;
    }

    /** A whole game through the functions the app will call: what one writes, the other reads. */
    @Test
    void playsThroughTheWriters() {
        String id = GameContent.newGameId(ALICE);
        List<SquareGames.Item> items = new ArrayList<>();
        add(items, ALICE, GameContent.challenge(GameKind.GOMOKU, id, GameContent.Clock.LIVE, null, null));
        assertTrue(game(items, id).canAccept(BOB, 2));
        assertFalse(game(items, id).canAccept(ALICE, 2));

        add(items, BOB, GameContent.accept(GameKind.GOMOKU, id));
        add(items, CAROL, GameContent.support(GameKind.GOMOKU, id, GameContent.Side.SECOND));
        assertFalse(game(items, id).canSupport(BOB, 5));

        SquareGames.Game g = game(items, id);
        assertNull(g.movesWith(ALICE, "hh", 5), "not the second player's turn");
        assertNull(g.movesWith(BOB, "hp", 5), "off the board");
        String moves = g.movesWith(BOB, Gomoku.point(7, 7), 5);
        assertEquals("hh", moves);
        add(items, BOB, GameContent.move(GameKind.GOMOKU, id, moves));

        g = game(items, id);
        assertEquals(ALICE, g.toMove());
        assertNull(g.movesWith(ALICE, "hh", 6), "occupied");
        long late = g.deadline() + 1;
        assertTrue(g.canClaim(BOB, late));
        assertFalse(g.canClaim(BOB, late - 1));
        assertFalse(g.canClaim(ALICE, late));

        items.add(new SquareGames.Item("z", late, BOB, "claim", GameContent.claim(GameKind.GOMOKU, id, 1)));
        g = game(items, id);
        assertEquals(SquareGames.End.TIMEOUT, g.end());
        assertEquals(BOB, g.winner());
        assertEquals(ALICE, g.firstInRematch());

        String agreed = GameContent.draw(GameKind.GOMOKU, id, 0);
        List<SquareGames.Item> drawn = new ArrayList<>(items.subList(0, 2));
        add(drawn, BOB, agreed);
        assertEquals(BOB, game(drawn, id).drawOfferedBy());
        assertFalse(game(drawn, id).canDraw(BOB, 5));
        assertTrue(game(drawn, id).canDraw(ALICE, 5));
        add(drawn, ALICE, agreed);
        assertEquals(SquareGames.End.AGREED, game(drawn, id).end());
        assertEquals(ALICE, game(drawn, id).firstInRematch());

        GameContent c = GameContent.parse(GameContent.challenge(GameKind.GOMOKU, GameContent.newGameId(BOB),
                GameContent.Clock.SLOW, ALICE, GameContent.FirstIs.CHALLENGER));
        assertEquals(ALICE, c.to);
        assertEquals(GameContent.FirstIs.CHALLENGER, c.first);
        assertEquals(GameContent.Op.CANCEL, GameContent.parse(GameContent.cancel(GameKind.GOMOKU, id)).op);
        assertEquals(GameContent.Op.RESIGN, GameContent.parse(GameContent.resign(GameKind.GOMOKU, id)).op);
    }

    private static void add(List<SquareGames.Item> items, String sender, String content) {
        int n = items.size() + 1;
        items.add(new SquareGames.Item("d" + n, n, sender, "m" + n, content));
    }

    private static SquareGames.Game game(List<SquareGames.Item> items, String id) {
        return SquareGames.replay(items).get(id);
    }
}

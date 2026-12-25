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
            o.addProperty("black", g.black());
            o.addProperty("white", g.white());
            o.addProperty("moves", g.moves());
            o.addProperty("lastTime", g.lastTime());
            o.addProperty("end", g.end() == null ? null : g.end().name());
            o.addProperty("winner", g.winner());
            o.addProperty("line", Gomoku.winningLine(g.moves()));
            o.add("blackSupporters", new Gson().toJsonTree(g.supporters(GameContent.Side.BLACK).toArray()));
            o.add("whiteSupporters", new Gson().toJsonTree(g.supporters(GameContent.Side.WHITE).toArray()));
            o.addProperty("catchingUp", g.isCatchingUp());
            games.add(o);
        }
        return games;
    }

    /** A whole game through the functions the app will call: what one writes, the other reads. */
    @Test
    void playsThroughTheWriters() {
        String id = GameContent.newGameId(ALICE);
        List<SquareGames.Item> items = new ArrayList<>();
        add(items, ALICE, GameContent.challenge(id, GameContent.Clock.LIVE, null, null));
        assertTrue(game(items, id).canAccept(BOB, 2));
        assertFalse(game(items, id).canAccept(ALICE, 2));

        add(items, BOB, GameContent.accept(id));
        add(items, CAROL, GameContent.support(id, GameContent.Side.WHITE));
        assertFalse(game(items, id).canSupport(BOB, 5));

        SquareGames.Game g = game(items, id);
        assertNull(g.movesWith(ALICE, "hh", 5), "not white's turn");
        assertNull(g.movesWith(BOB, "hp", 5), "off the board");
        String moves = g.movesWith(BOB, Gomoku.point(7, 7), 5);
        assertEquals("hh", moves);
        add(items, BOB, GameContent.move(id, moves));

        g = game(items, id);
        assertEquals(ALICE, g.toMove());
        assertNull(g.movesWith(ALICE, "hh", 6), "occupied");
        long late = g.deadline() + 1;
        assertTrue(g.canClaim(BOB, late));
        assertFalse(g.canClaim(BOB, late - 1));
        assertFalse(g.canClaim(ALICE, late));

        items.add(new SquareGames.Item("z", late, BOB, "claim", GameContent.claim(id, 1)));
        g = game(items, id);
        assertEquals(SquareGames.End.TIMEOUT, g.end());
        assertEquals(BOB, g.winner());
        assertEquals(ALICE, g.blackInRematch());

        GameContent c = GameContent.parse(GameContent.challenge(GameContent.newGameId(BOB),
                GameContent.Clock.SLOW, ALICE, GameContent.BlackIs.CHALLENGER));
        assertEquals(ALICE, c.to);
        assertEquals(GameContent.BlackIs.CHALLENGER, c.black);
        assertEquals(GameContent.Op.CANCEL, GameContent.parse(GameContent.cancel(id)).op);
        assertEquals(GameContent.Op.RESIGN, GameContent.parse(GameContent.resign(id)).op);
    }

    private static void add(List<SquareGames.Item> items, String sender, String content) {
        int n = items.size() + 1;
        items.add(new SquareGames.Item("d" + n, n, sender, "m" + n, content));
    }

    private static SquareGames.Game game(List<SquareGames.Item> items, String id) {
        return SquareGames.replay(items).get(id);
    }
}

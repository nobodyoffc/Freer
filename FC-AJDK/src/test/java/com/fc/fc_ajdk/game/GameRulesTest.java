package com.fc.fc_ajdk.game;

import com.fc.fc_ajdk.game.GameContent.Side;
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
 * Chess and Xiangqi against gameRules.json, the same file FreerForMac reads:
 * the published numbers of move sequences from known positions, and whole games
 * with how they end.
 */
public class GameRulesTest {

    static JsonObject file() throws Exception {
        try (InputStream in = GameRulesTest.class.getClassLoader().getResourceAsStream("gameRules.json")) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @TestFactory
    List<DynamicTest> countsOfMoveSequences() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonElement e : file().getAsJsonArray("perft")) {
            JsonObject c = e.getAsJsonObject();
            String board = c.get("board").getAsString(), name = c.get("game").getAsString();
            boolean first = c.get("first").getAsBoolean();
            tests.add(DynamicTest.dynamicTest(name + " " + board, () -> {
                PieceGame.Position p = GameKind.of(name).rules instanceof Chess chess
                        ? chess.of(board, first, c.get("castling").getAsString(), -1)
                        : ((Xiangqi) GameKind.XIANGQI.rules).of(board, first);
                JsonArray counts = c.getAsJsonArray("counts");
                for (int depth = 1; depth <= counts.size(); depth++) {
                    assertEquals(counts.get(depth - 1).getAsLong(), sequences(GameKind.of(name).pieces(), p, depth),
                            "depth " + depth);
                }
            }));
        }
        assertFalse(tests.isEmpty());
        return tests;
    }

    /** Draws by the board aside: the published counts go on past them. */
    private static long sequences(PieceGame game, PieceGame.Position p, int depth) {
        long n = 0;
        int squares = game.files * game.ranks;
        for (int f = 0; f < squares; f++) {
            for (int t = 0; t < squares; t++) {
                if (!game.isLegalMove(p, f, t)) continue;
                boolean promotes = game.move(p, f, t, "") == null;
                for (String suffix : promotes ? List.of("Q", "R", "B", "N") : List.of("")) {
                    n += depth == 1 ? 1 : sequences(game, game.move(p, f, t, suffix), depth - 1);
                }
            }
        }
        return n;
    }

    @TestFactory
    List<DynamicTest> wholeGames() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonElement e : file().getAsJsonArray("playouts")) {
            JsonObject c = e.getAsJsonObject();
            String moves = c.get("moves").getAsString();
            tests.add(DynamicTest.dynamicTest(c.get("game").getAsString() + " " + c.get("end").getAsString(), () -> {
                PieceGame game = GameKind.of(c.get("game").getAsString()).pieces();
                int n = game.count(moves);
                long legal = 0;
                for (int i = 0; i < n; i++) {
                    PieceGame.Position p = game.position(game.first(moves, i));
                    assertNotNull(p, "move " + i);
                    assertNull(p.result(), "over after " + i);
                    legal += moveCount(game, p);
                }
                assertEquals(c.get("legal").getAsLong(), legal);
                assertTrue(game.isLegal(moves));
                BoardGame.Result r = game.result(moves);
                assertEquals(c.get("end").getAsString(), r.end().name());
                assertEquals(c.get("winner").isJsonNull() ? null : Side.valueOf(c.get("winner").getAsString()), r.winner());
                assertFalse(game.isLegal(moves + moves.substring(0, 4)), "nothing follows the end");
            }));
        }
        assertFalse(tests.isEmpty());
        return tests;
    }

    static long moveCount(PieceGame game, PieceGame.Position p) {
        long n = 0;
        for (int r = 0; r < game.ranks; r++) {
            for (int f = 0; f < game.files; f++) {
                String from = game.square(f, r);
                for (String to : p.targets(from)) {
                    n += game instanceof Chess chess && chess.isPromotion(p, from, to) ? 4 : 1;
                }
            }
        }
        return n;
    }

    @Test
    void aMoveIsReadStrictly() {
        BoardGame chess = GameKind.CHESS.rules, xiangqi = GameKind.XIANGQI.rules;
        assertTrue(chess.isLegal("e2e4"));
        for (String bad : new String[]{"", "e2", "e2e5", "e7e5", "e2e4e", "e2e4Q", "E2E4", "e2e4 ", "e2e2", "i1i2", "e0e1"}) {
            assertFalse(chess.isLegal(bad), bad);
        }
        assertFalse(chess.isLegal(null));
        assertTrue(xiangqi.isLegal("h2e2h9g7"));
        for (String bad : new String[]{"h2h9h", "e0e3", "a3a5", "c0e3", "h9g7", "h2e2h2e2"}) {
            assertFalse(xiangqi.isLegal(bad), bad);
        }
    }

    /** The same list read cold and move by move gives the same board. */
    @Test
    void readingAListLongerDoesNotDependOnWhatWasReadBefore() {
        PieceGame cold = new Chess(), warm = new Chess();
        String moves = "e2e4d7d5e4d5d8d5b1c3d5a5";
        for (int i = 4; i <= moves.length(); i += 4) assertNotNull(warm.position(moves.substring(0, i)));
        assertArrayEquals(cold.position(moves).board, warm.position(moves).board);
        assertEquals(cold.position(moves).castling, warm.position(moves).castling);
    }

    /** Against another library: every legal move, the captures, the end and the count. */
    @TestFactory
    List<DynamicTest> gamesOfGo() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonElement e : file().getAsJsonArray("go")) {
            JsonObject c = e.getAsJsonObject();
            String moves = c.get("moves").getAsString(), dead = c.get("dead").getAsString();
            tests.add(DynamicTest.dynamicTest(c.get("game").getAsString() + " " + moves.substring(0, 12), () -> {
                Go go = GameKind.of(c.get("game").getAsString()).go();
                long legal = 0;
                for (int i = 0; i < go.count(moves); i++) {
                    String so = go.first(moves, i);
                    if (i > 0) assertNull(go.result(so), "over after " + i);
                    for (int r = 0; r < go.size; r++) {
                        for (int f = 0; f < go.size; f++) if (go.isLegal(so + go.point(f, r))) legal++;
                    }
                }
                assertEquals(c.get("legal").getAsLong(), legal);
                assertTrue(new Go(go.size).isLegal(moves), "read cold");
                Go.Position p = go.position(moves);
                StringBuilder board = new StringBuilder();
                for (int r = 0; r < go.size; r++) {
                    for (int f = 0; f < go.size; f++) {
                        Side s = p.stoneAt(go.point(f, r));
                        board.append(s == null ? '.' : s == Side.FIRST ? 'X' : 'O');
                    }
                }
                assertEquals(c.get("board").getAsString(), board.toString());
                int lead = c.get("lead").getAsInt();
                assertEquals(2 * lead - 15, p.score("").leadHalves());
                assertTrue(p.isDead(dead));
                assertEquals(2 * c.get("leadWithDead").getAsInt() - 15, p.score(dead).leadHalves());
                assertEquals(new BoardGame.Result(SquareGames.End.SCORE, lead >= 8 ? Side.FIRST : Side.SECOND), go.result(moves));
                assertFalse(go.isLegal(moves + Go.PASS), "nothing follows the end");
            }));
        }
        assertFalse(tests.isEmpty());
        return tests;
    }

    @Test
    void goTakesBackAndCounts() {
        Go go = GameKind.GO9.go();
        // White at bb takes cb; Black may not take back at once, but may after a move elsewhere.
        String taken = "bacaabdbbccccbbb";
        assertTrue(go.isLegal(taken));
        assertNull(go.position(taken).stoneAt("cb"));
        assertFalse(go.isLegal(taken + "cb"), "that would bring the position back");
        assertTrue(go.isLegal(taken + "hhhgcb"));
        assertEquals("", go.toggle("eett", "ee", "ee"));
        assertEquals("ee", go.toggle("eett", "", "ee"));
        assertEquals("", go.toggle("eett", "", "aa"));
        Go.Score s = go.position("ee").score("");
        assertEquals(81, s.first());
        assertEquals(147, s.leadHalves());
        assertEquals(Side.SECOND, go.position("ee").score("ee").winner());
    }
}

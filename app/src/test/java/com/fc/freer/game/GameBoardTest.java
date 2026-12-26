package com.fc.freer.game;

import static org.junit.Assert.*;

import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.SquareGames;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class GameBoardTest {

    private static final String A = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK";
    private static final String B = "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW";
    private static final String SQ = "square";
    private static final String G1 = A + ".00000000000000a1", G2 = A + ".00000000000000a2";

    private final Map<String, Map<String, String>> disk = new HashMap<>();
    private final GameBoard.Store store = new GameBoard.Store() {
        @Override public Map<String, String> load(String s) { return disk.getOrDefault(s, new HashMap<>()); }
        @Override public void put(String s, String k, String v) { disk.computeIfAbsent(s, x -> new HashMap<>()).put(k, v); }
        @Override public void clear(String s) { disk.remove(s); }
    };
    private final GameBoard board = new GameBoard(store, Runnable::run);

    private static SquareGames.Item item(long time, String sender, String content) {
        return new SquareGames.Item("d" + time, time, sender, "m" + time, content);
    }

    private GameBoard.Noted note(long time, String sender, String content) {
        return board.note(SQ, item(time, sender, content), time);
    }

    private void start() {
        note(1, A, GameContent.challenge(GameKind.GOMOKU, G1, GameContent.Clock.LIVE, null, null));
        note(2, B, GameContent.accept(GameKind.GOMOKU, G1));
    }

    @Test
    public void onlyAValidNewChallengeOpensAGame() {
        String challenge = GameContent.challenge(GameKind.GOMOKU, G1, GameContent.Clock.LIVE, null, null);
        assertEquals(GameBoard.Noted.IGNORED, note(1, A, "nonsense"));
        assertEquals("not its own game id", GameBoard.Noted.CHANGED, note(2, B, challenge));
        assertNull(board.game(SQ, G1));
        assertEquals(GameBoard.Noted.OPENED, note(3, A, challenge));
        assertEquals("the same message again", GameBoard.Noted.IGNORED, note(3, A, challenge));
        assertEquals("the same game again", GameBoard.Noted.CHANGED, note(4, A, challenge));
        assertEquals(SquareGames.Status.OPEN, board.game(SQ, G1).status());
    }

    @Test
    public void aNewerChallengeReplacesACachedOne() {
        note(1, A, GameContent.challenge(GameKind.GOMOKU, G1, GameContent.Clock.LIVE, null, null));
        assertEquals(SquareGames.Status.OPEN, board.game(SQ, G1).status());
        note(2, A, GameContent.challenge(GameKind.GOMOKU, G2, GameContent.Clock.LIVE, null, null));
        assertEquals(SquareGames.Status.REPLACED, board.game(SQ, G1).status());
        assertEquals(SquareGames.Status.OPEN, board.game(SQ, G2).status());
    }

    @Test
    public void gamesSurviveARestartAndForgettingRemovesThem() {
        start();
        note(3, B, GameContent.move(GameKind.GOMOKU, G1, "hh"));
        GameBoard again = new GameBoard(store, Runnable::run);
        assertEquals("hh", again.game(SQ, G1).moves());
        assertEquals(1, again.awaiting(SQ, A, 4).size());
        assertEquals(0, again.awaiting(SQ, B, 4).size());
        again.forget(SQ);
        assertNull(again.game(SQ, G1));
        assertTrue(disk.isEmpty());
    }

    @Test
    public void oursIsPendingUntilTheDockReturnsItOrItFails() {
        start();
        List<String> heard = new ArrayList<>();
        board.addListener((s, g) -> heard.add(g));
        GameContent move = GameContent.parse(GameContent.move(GameKind.GOMOKU, G1, "hh"));
        assertTrue(board.sending(SQ, "m9", move, 5));
        assertFalse("one at a time", board.sending(SQ, "m10", move, 5));
        assertEquals("nothing to do while it is sent", 0, board.awaiting(SQ, B, 5).size());
        board.failed("other");
        assertNotNull(board.pending(G1));
        assertFalse(board.isUnsent(G1));
        board.failed("m9");
        assertNull(board.pending(G1));
        assertTrue("and the user is told", board.isUnsent(G1));
        assertEquals("", board.game(SQ, G1).moves());

        assertTrue(board.sending(SQ, "m9", move, 5));
        assertFalse("tried again", board.isUnsent(G1));
        note(9, B, GameContent.move(GameKind.GOMOKU, G1, "hh"));
        assertNull(board.pending(G1));
        assertEquals("hh", board.game(SQ, G1).moves());
        assertEquals(List.of(G1, G1, G1, G1), heard);
    }

    @Test
    public void theDockClockIsThePhonesUntilItemsSayOtherwise() {
        DockClock clock = new DockClock();
        assertEquals(1000, clock.at(1000));
        clock.arrived(900, 1000);
        clock.sent(1050, 1000);
        assertEquals("both agree with the phone", 2000, clock.at(2000));
        clock.arrived(5030, 5000);
        assertEquals("the phone is slow", 6030, clock.at(6000));

        DockClock fast = new DockClock();
        fast.sent(700, 1000);
        assertEquals("the phone is fast", 1700, fast.at(2000));
        fast.arrived(9100, 9000);
        assertEquals("the phone's clock was set", 9200, fast.at(9100));
    }

    @Test
    public void runningListsGamesInPlayThenOpenOnes() {
        String g3 = B + ".00000000000000b1";
        start();
        note(3, A, GameContent.challenge(GameKind.GOMOKU, G2, GameContent.Clock.LIVE, null, null));
        note(4, B, GameContent.challenge(GameKind.GOMOKU, g3, GameContent.Clock.SLOW, null, null));
        assertEquals(List.of(G1, g3, G2), ids(5));
        note(6, A, GameContent.accept(GameKind.GOMOKU, g3));
        assertEquals("the latest active first", List.of(g3, G1, G2), ids(7));
        note(8, B, GameContent.resign(GameKind.GOMOKU, G1));
        assertEquals(List.of(g3, G2), ids(9));
        assertEquals("nobody accepted in time", List.of(g3), ids(3 + GameContent.Clock.LIVE.acceptMs + 1));
    }

    private List<String> ids(long now) {
        List<String> ids = new ArrayList<>();
        for (SquareGames.Game g : board.running(SQ, now)) ids.add(g.id);
        return ids;
    }

    /** What a later Freer adds must still show here as a card asking for an update. */
    @Test
    public void aGameNotKnownHereStillOpensACard() {
        String unknown = GameContent.challenge(GameKind.GOMOKU, G1, GameContent.Clock.LIVE, null, null).replace("gomoku", "go");
        assertEquals(GameBoard.Noted.OPENED, note(1, A, unknown));
        assertEquals(SquareGames.Status.UNSUPPORTED, board.game(SQ, G1).status());
        assertEquals(0, board.running(SQ, 2).size());
    }

    @Test
    public void aRoomNamedLikeASquareIsAnotherChat() {
        String square = GameBoard.chatKey(ImType.SQUARE, SQ), room = GameBoard.chatKey(ImType.ROOM, SQ);
        board.note(square, item(1, A, GameContent.challenge(GameKind.GOMOKU, G1, GameContent.Clock.LIVE, null, null)), 1);
        assertNotNull(board.game(square, G1));
        assertNull(board.game(room, G1));
    }
}

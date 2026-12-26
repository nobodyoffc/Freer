package com.fc.freer.game;

import static org.junit.Assert.*;

import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.game.MovePicker.Tap;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class MovePickerTest {

    private static final String A = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK", B = "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW";
    private static final String ID = A + ".00000000000000a1";

    private final MovePicker picker = new MovePicker();

    /** B moves first. */
    private static SquareGames.Game game(GameKind kind, String... lists) {
        List<SquareGames.Item> items = new ArrayList<>();
        add(items, A, GameContent.challenge(kind, ID, GameContent.Clock.SLOW, null, null));
        add(items, B, GameContent.accept(kind, ID));
        for (String moves : lists) {
            add(items, kind.rules.count(moves) % 2 == 1 ? B : A, GameContent.move(kind, ID, moves));
        }
        return SquareGames.replay(items).get(ID);
    }

    private static void add(List<SquareGames.Item> items, String sender, String content) {
        int n = items.size() + 1;
        items.add(new SquareGames.Item("d" + n, n, sender, "m" + n, content));
    }

    @Test
    public void aStoneTakesTwoTaps() {
        SquareGames.Game g = game(GameKind.GOMOKU);
        assertEquals(Tap.MARKED, picker.tap(g, A, "hh", 9));
        assertNull("not A's turn", picker.chosen());
        assertEquals(Tap.MARKED, picker.tap(g, B, "hh", 9));
        assertEquals(Tap.MARKED, picker.tap(g, B, "gg", 9));
        assertEquals("gg", picker.chosen());
        assertEquals(Tap.MAKE, picker.tap(g, B, "gg", 9));
    }

    @Test
    public void aStoneInGoGoesOnlyWhereItMay() {
        SquareGames.Game g = game(GameKind.GO9, "ba", "batt", "battab");
        picker.tap(g, A, "aa", 9);
        assertNull("no liberty", picker.chosen());
        picker.tap(g, A, "ba", 9);
        assertNull("taken", picker.chosen());
        picker.tap(g, A, "cc", 9);
        assertEquals("cc", picker.chosen());
        assertEquals(List.of(), picker.targets(g));
        assertEquals(Tap.MAKE, picker.tap(g, A, "cc", 9));
    }

    @Test
    public void aPieceIsPickedThenItsSquareThenMade() {
        SquareGames.Game g = game(GameKind.CHESS);
        picker.tap(g, B, "e7", 9);
        assertNull("not our piece", picker.picked());
        picker.tap(g, B, "a1", 9);
        assertNull("a rook that cannot move", picker.picked());
        picker.tap(g, B, "e2", 9);
        assertEquals("e2", picker.picked());
        assertEquals(Set.of("e3", "e4"), Set.copyOf(picker.targets(g)));
        picker.tap(g, B, "e4", 9);
        assertEquals("e2e4", picker.chosen());
        assertEquals(List.of(), picker.targets(g));
        picker.tap(g, B, "e3", 9);
        assertEquals("another square for the same piece", "e2e3", picker.chosen());
        assertEquals(Tap.MAKE, picker.tap(g, B, "e3", 9));

        picker.tap(g, B, "g1", 9);
        assertNull("another piece drops the choice", picker.chosen());
        assertEquals("g1", picker.picked());
        picker.tap(g, B, "g1", 9);
        assertNull("the same piece puts it down", picker.picked());
    }

    @Test
    public void askedForAHintItShowsThePiecesThatCanMove() {
        SquareGames.Game g = game(GameKind.CHESS);
        assertEquals(List.of(), picker.targets(g));
        picker.hint();
        assertEquals("eight pawns and two knights", 10, picker.targets(g).size());
        assertTrue(picker.targets(g).containsAll(List.of("b1", "g1", "e2")));
        picker.tap(g, B, "e2", 9);
        assertEquals(Set.of("e3", "e4"), Set.copyOf(picker.targets(g)));
        picker.tap(g, B, "e2", 9);
        assertEquals("not again by itself", List.of(), picker.targets(g));
    }

    @Test
    public void aPromotionAsksForThePiece() {
        String moves = "e2e4a7a6e4e5d7d5e5d6a6a5d6c7a5a4";
        List<String> lists = new ArrayList<>();
        for (int i = 4; i <= moves.length(); i += 4) lists.add(moves.substring(0, i));
        SquareGames.Game g = game(GameKind.CHESS, lists.toArray(new String[0]));
        assertEquals(moves, g.moves());
        picker.tap(g, B, "c7", 9);
        assertEquals(Tap.PROMOTE, picker.tap(g, B, "b8", 9));
        assertNull("nothing yet", picker.chosen());
        picker.promote('N');
        assertEquals("c7b8N", picker.chosen());
        assertEquals(Tap.MAKE, picker.tap(g, B, "b8", 9));
        assertNotNull(g.movesWith(B, picker.chosen(), 9));
    }

    @Test
    public void whatIsNoLongerPossibleIsDropped() {
        SquareGames.Game g = game(GameKind.XIANGQI);
        picker.tap(g, B, "h2", 9);
        picker.tap(g, B, "e2", 9);
        picker.keepValid(g, B, true, 9);
        assertEquals("h2e2", picker.chosen());
        picker.keepValid(game(GameKind.XIANGQI, "h2e2"), B, false, 9);
        assertNull(picker.chosen());
        assertNull(picker.picked());
    }
}

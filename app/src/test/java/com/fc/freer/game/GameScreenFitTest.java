package com.fc.freer.game;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GameScreenFitTest {
    @Test
    public void boardKeepsItsShareWhenThereIsRoom() {
        assertEquals(384, GameScreenFit.boardSize(800, 280, 72, 96));
    }

    @Test
    public void boardGivesWaySoTheMessageRowStays() {
        int size = GameScreenFit.boardSize(480, 220, 72, 96);
        assertEquals(188, size);
        assertTrue(size + 220 + 72 <= 480);
    }

    @Test
    public void unreadableBoardIsHidden() {
        assertEquals(0, GameScreenFit.boardSize(300, 220, 72, 96));
    }
}

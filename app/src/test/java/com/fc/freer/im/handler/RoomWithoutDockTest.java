package com.fc.freer.im.handler;

import static org.junit.Assert.assertEquals;

import com.fc.freer.im.MessageQueue.SendResult;

import org.junit.Test;

import java.util.Map;

/** A room's message waits for the room's DOCK or fails; it never settles for the sender's own. */
public class RoomWithoutDockTest {

    @Test
    public void aNamedDockIsTriedAgainAndAMissingOneFails() {
        assertEquals(SendResult.RETRY_TRANSIENT, RoomHandler.withoutDock(Map.of("DOCK@No1_NrC7", "some-sid")));
        assertEquals(SendResult.FAIL_PERMANENT, RoomHandler.withoutDock(Map.of("CALL@No1_NrC7", "fudp://call:1")));
        assertEquals(SendResult.FAIL_PERMANENT, RoomHandler.withoutDock(Map.of("DOCK@No1_NrC7", "")));
        assertEquals(SendResult.FAIL_PERMANENT, RoomHandler.withoutDock(null));
    }
}

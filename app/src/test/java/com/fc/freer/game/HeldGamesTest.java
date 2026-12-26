package com.fc.freer.game;

import static org.junit.Assert.*;

import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImMessageBody;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.freer.im.SealedRow;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class HeldGamesTest {

    private static final String A = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK";
    private static final String B = "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW";
    private static final String ROOM = "ROOM_r1";
    private static final byte[] KEY = new byte[32];
    static {
        Arrays.fill(KEY, (byte) 5);
    }

    private final Map<String, Map<String, String>> disk = new HashMap<>();
    private final HeldGames held = new HeldGames(new HeldGames.Store() {
        @Override public Map<String, String> load(String c) { return disk.get(c); }
        @Override public void put(String c, String k, String v) { disk.computeIfAbsent(c, x -> new HashMap<>()).put(k, v); }
        @Override public void remove(String c, String k) { disk.get(c).remove(k); }
        @Override public void clear(String c) { disk.remove(c); }
    });

    private static ImMessage message(String sender, int id, long time) {
        ImMessage m = ImMessage.createGame(ImType.ROOM, sender, "r1", GameContent.accept(GameKind.GOMOKU, A + ".00000000000000a1"));
        m.setId(String.format("%016x", id));
        m.setDockId("d" + id);
        m.setDockTime(time);
        return m;
    }

    @Test
    public void aSealedMessageComesBackWholeAndOpens() {
        ImMessage sent = message(A, 1, 1000);
        String content = sent.getContent();
        assertTrue(ImMessageBody.sealWithSymkey(sent, KEY, 3L));
        sent.setContent(SealedRow.placeholder(3));
        assertTrue(held.hold(ROOM, sent));

        ImMessage back = held.held(ROOM, 2000).get(0);
        assertEquals("d1", back.getDockId());
        assertEquals(Long.valueOf(1000), back.getDockTime());
        assertEquals(ImType.ROOM, back.getType());
        assertFalse(ImMessageBody.openWithSymkey(back, new byte[32]));
        assertTrue(ImMessageBody.openWithSymkey(back, KEY));
        assertEquals(content, back.getContent());
    }

    @Test
    public void oldestFirstUntilReleasedOrTooOld() {
        held.hold(ROOM, message(A, 1, 3000));
        held.hold(ROOM, message(B, 2, 2000));
        List<ImMessage> all = held.held(ROOM, 4000);
        assertEquals("d2", all.get(0).getDockId());
        assertEquals(2, all.size());
        held.release(ROOM, all.get(0));
        assertEquals(1, held.held(ROOM, 4000).size());
        assertTrue(held.held(ROOM, 3001 + HeldGames.KEEP_MS).isEmpty());
        assertTrue(disk.get(ROOM).isEmpty());
        assertTrue(held.held("ROOM_other", 0).isEmpty());
    }

    @Test
    public void oneSenderCannotFillIt() {
        for (int i = 0; i < HeldGames.MAX_PER_SENDER; i++) assertTrue(held.hold(ROOM, message(A, i, 1)));
        assertFalse(held.hold(ROOM, message(A, 9999, 1)));
        assertTrue("one held already", held.hold(ROOM, message(A, 0, 1)));
        assertTrue(held.hold(ROOM, message(B, 9999, 1)));
    }
}

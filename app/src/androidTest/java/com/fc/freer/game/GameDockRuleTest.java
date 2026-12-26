package com.fc.freer.game;

import static org.junit.Assert.*;

import android.util.Base64;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.fc.fc_ajdk.core.crypto.KeyTools;
import com.fc.fc_ajdk.data.fcData.DockItem;
import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.freer.im.InboundGuard;
import com.fc.freer.im.dock.DockItemRouter;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A game message counts only from its chat's own DOCK, whose clock runs the game (GAME_SPEC §4). */
@RunWith(AndroidJUnit4.class)
public class GameDockRuleTest {

    private static final String ME = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK";
    /** A key made for this test only. */
    private static final byte[] BOB_KEY = new byte[32];
    static {
        BOB_KEY[31] = 7;
    }
    private static final String BOB = KeyTools.prikeyToFid(BOB_KEY);
    private static final String SQUARE = "8e7d6c5b00000000000000000000000000000000000000000000000000000001";

    @SuppressWarnings("unchecked")
    private static LocalDB<Object> memoryDb() {
        Map<String, Object> map = new HashMap<>();
        return (LocalDB<Object>) Proxy.newProxyInstance(
                LocalDB.class.getClassLoader(), new Class<?>[] {LocalDB.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "putInMap": map.put((String) args[1], args[2]); return null;
                        case "getFromMap": return map.get((String) args[1]);
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static DockItem item(String id, ImMessage message) {
        DockItem item = new DockItem();
        item.setId(id);
        item.setDataType("IM");
        item.setCreateTime(1000L);
        item.setRecipients(List.of(SQUARE));
        item.setDataBase64(Base64.encodeToString(message.toWireBytes(BOB_KEY), Base64.NO_WRAP));
        return item;
    }

    @Test
    public void aCopyOnAnotherDockIsDroppedAndDoesNotBlockTheRealOne() {
        check(ImType.SQUARE);
    }

    @Test
    public void theSameInARoom() {
        check(ImType.ROOM);
    }

    /** After a login the first fetches run before the chats' DOCKs are known. */
    @Test
    public void whileTheDockIsNotKnownTheItemIsKeptAndCountsLater() {
        ImMessage move = ImMessage.createGame(ImType.ROOM, BOB, SQUARE, GameContent.accept(GameKind.GOMOKU, ME + ".00000000000000a1"));
        move.setId("0000000000000008");
        InboundGuard guard = new InboundGuard(ME, memoryDb());
        DockItemRouter router = new DockItemRouter(ME);
        router.setInboundGuard(guard);
        String[] dock = {null};
        java.util.List<DockItem> kept = new java.util.ArrayList<>();
        router.setGameDockCheck((m, url) -> dock[0] == null ? null : (Boolean) dock[0].equals(url),
                (i, url) -> kept.add(new com.google.gson.Gson().fromJson(new com.google.gson.Gson().toJson(i), DockItem.class)));

        router.routeItems(List.of(item("d1", move)), "fudp://room");
        assertEquals(1, kept.size());
        assertFalse(guard.isReplay(move));
        assertFalse("still not known", router.routeKept(kept.get(0), "fudp://room"));

        dock[0] = "fudp://room";
        assertTrue(router.routeKept(kept.get(0), "fudp://room"));
        assertTrue("taken in", guard.isReplay(move));
    }

    /** Logging out while items come in: what was not taken in must not be remembered as seen. */
    @Test
    public void nothingIsTakenInAfterTheRouterIsClosed() {
        ImMessage move = ImMessage.createGame(ImType.ROOM, BOB, SQUARE, GameContent.accept(GameKind.GOMOKU, ME + ".00000000000000a1"));
        move.setId("0000000000000009");
        LocalDB<Object> seen = memoryDb();
        InboundGuard guard = new InboundGuard(ME, seen);
        DockItemRouter router = new DockItemRouter(ME);
        router.setInboundGuard(guard);
        router.setGameDockCheck((m, url) -> true, null);
        assertFalse(router.isClosed());
        router.close();
        assertTrue(router.isClosed());
        router.routeItems(List.of(item("d1", move)), "fudp://room");
        assertFalse(router.routeKept(item("d1", move), "fudp://room"));
        assertFalse("the next login must still get it", guard.isReplay(move));
    }

    /** A game's lost message is fetched again although its id was seen; anything else is not taken twice. */
    @Test
    public void onlyAGameMessageMayComeAgain() {
        InboundGuard guard = new InboundGuard(ME, memoryDb());
        ImMessage move = ImMessage.createGame(ImType.ROOM, BOB, SQUARE, GameContent.accept(GameKind.GOMOKU, ME + ".00000000000000a1"));
        move.setId("000000000000000a");
        assertTrue(guard.admit(move, List.of(SQUARE)));
        assertTrue(guard.admit(move, List.of(SQUARE)));
        ImMessage text = ImMessage.createText(ImType.ROOM, BOB, SQUARE, "hello");
        text.setId("000000000000000b");
        assertTrue(guard.admit(text, List.of(SQUARE)));
        assertFalse(guard.admit(text, List.of(SQUARE)));
    }

    private static void check(ImType type) {
        ImMessage move = ImMessage.createGame(type, BOB, SQUARE, GameContent.accept(GameKind.GOMOKU, ME + ".00000000000000a1"));
        move.setId("0000000000000007");
        InboundGuard guard = new InboundGuard(ME, memoryDb());
        DockItemRouter router = new DockItemRouter(ME);
        router.setInboundGuard(guard);
        router.setGameDockCheck((m, url) -> m.getType() == type && SQUARE.equals(m.getTargetId()) && "fudp://square".equals(url), null);

        router.routeItems(List.of(item("d1", move)), "fudp://other");
        assertFalse(guard.isReplay(move));
        router.routeItems(List.of(item("d2", move)), "fudp://square");
        assertTrue(guard.isReplay(move));
    }
}

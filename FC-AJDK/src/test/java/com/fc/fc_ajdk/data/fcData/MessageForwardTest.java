package com.fc.fc_ajdk.data.fcData;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class MessageForwardTest {

    static final String ALICE = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK";
    static final String BOB = "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW";
    static final String ME = "FPL44YJRwPdd2ipziFvqq6y2tw4VnVvpAv";
    static final String TEAM = "a1b2c3";

    static ImMessage received(ImMessage m) {
        m.setId("00000000000000a1");
        m.setStatus(MessageStatus.DELIVERED);
        return m;
    }

    static Hat fileHat(String key, String... locas) {
        Hat hat = new Hat();
        hat.setId("hat1");
        hat.setName("photo.jpg");
        hat.setKey(key);
        hat.setCipherIds(Arrays.asList("cipher1"));
        hat.setLocas(Arrays.asList(locas));
        return hat;
    }

    @Test
    public void textIsCopiedAsANewTextFromTheForwarder() {
        ImMessage src = received(ImMessage.createText(ImType.P2P, ALICE, BOB, "hello"));
        src.setReplyToId("00000000000000b2");
        ImMessage copy = MessageForward.copyFor(src, ImType.TEAM, ME, TEAM);
        assertNotNull(copy);
        assertEquals(ContentType.TEXT, copy.getContentType());
        assertEquals("hello", copy.getContent());
        assertEquals(ImType.TEAM, copy.getType());
        assertEquals(ME, copy.getSenderId());
        assertEquals(TEAM, copy.getTargetId());
        assertEquals(MessageStatus.PENDING, copy.getStatus());
        assertNull(copy.getId());
        assertNull(copy.getReplyToId());
    }

    @Test
    public void fileKeepsKeyAndRemoteLocationsButDropsLocalOnes() {
        Hat hat = fileHat("00ff", "local:///data/user/0/x/photo.jpg", "https://disk.example/abc");
        ImMessage src = received(ImMessage.createHat(ImType.ROOM, ALICE, "room1", hat));
        ImMessage copy = MessageForward.copyFor(src, ImType.P2P, ME, BOB);
        assertNotNull(copy);
        assertEquals(ContentType.HAT, copy.getContentType());
        Hat out = Hat.fromJson(copy.getContent(), Hat.class);
        assertEquals("00ff", out.getKey());
        assertEquals(Arrays.asList("https://disk.example/abc"), out.getLocas());
        assertFalse(copy.getContent().contains("local://"));
    }

    @Test
    public void fileIsNeverForwardedToAnUnencryptedSquare() {
        ImMessage file = received(ImMessage.createHat(ImType.P2P, ALICE, BOB,
                fileHat("00ff", "https://disk.example/abc")));
        assertNull(MessageForward.copyFor(file, ImType.SQUARE, ME, "sq1"));
        assertNotNull(MessageForward.copyFor(file, ImType.TEAM, ME, TEAM));
        assertNotNull(MessageForward.copyFor(file, ImType.ROOM, ME, "room1"));
        assertNotNull(MessageForward.copyFor(file, ImType.P2P, ME, ALICE));

        // Text still goes, so a mixed batch to a Square keeps only the text.
        ImMessage text = received(ImMessage.createText(ImType.P2P, ALICE, BOB, "hi"));
        List<ImMessage> out = MessageForward.copiesFor(Arrays.asList(text, file), ImType.SQUARE, ME, "sq1", 1L);
        assertEquals(1, out.size());
        assertEquals(ContentType.TEXT, out.get(0).getContentType());
    }

    @Test
    public void encryptedFileWithoutKeyIsNotForwardable() {
        ImMessage src = received(ImMessage.createHat(ImType.P2P, ALICE, BOB,
                fileHat(null, "https://disk.example/abc")));
        assertFalse(MessageForward.isForwardable(src));
    }

    @Test
    public void ourFileStillUploadingIsNotForwardable() {
        ImMessage src = ImMessage.createHat(ImType.P2P, ME, BOB, fileHat("00ff", "https://disk.example/abc"));
        assertEquals(MessageStatus.PENDING, src.getStatus());
        assertFalse(MessageForward.isForwardable(src));
        src.setStatus(MessageStatus.SENT);
        assertTrue(MessageForward.isForwardable(src));
    }

    @Test
    public void voiceCopiesItsAudio() {
        byte[] audio = {1, 2, 3};
        ImMessage src = received(ImMessage.createVoice(ImType.P2P, ALICE, BOB, "{\"duration\":3}", audio));
        ImMessage copy = MessageForward.copyFor(src, ImType.P2P, ME, ALICE);
        assertEquals(ContentType.VOICE, copy.getContentType());
        assertArrayEquals(audio, copy.getData());
        assertNotSame(audio, copy.getData());
        assertEquals("{\"duration\":3}", copy.getContent());
    }

    @Test
    public void notForwardable() {
        ImMessage withdrawn = received(ImMessage.createText(ImType.P2P, ALICE, BOB, "x"));
        withdrawn.setWithdrawn(true);
        assertFalse(MessageForward.isForwardable(withdrawn));

        assertFalse(MessageForward.isForwardable(received(ImMessage.createText(ImType.P2P, ALICE, BOB, "  "))));
        assertFalse(MessageForward.isForwardable(received(ImMessage.createVoice(ImType.P2P, ALICE, BOB, "{}", null))));
        assertFalse(MessageForward.isForwardable(received(ImMessage.createCall(ImType.P2P, ALICE, BOB, "{}"))));
        assertFalse(MessageForward.isForwardable(null));

        ImMessage quarantined = received(ImMessage.createText(ImType.P2P, ALICE, BOB, "x"));
        quarantined.setStatus(MessageStatus.QUARANTINED);
        assertFalse(MessageForward.isForwardable(quarantined));
    }

    @Test
    public void batchKeepsOrderWithRisingTimestampsAndSkipsTheUnforwardable() {
        ImMessage a = received(ImMessage.createText(ImType.P2P, ALICE, BOB, "one"));
        ImMessage call = received(ImMessage.createCall(ImType.P2P, ALICE, BOB, "{}"));
        ImMessage b = received(ImMessage.createText(ImType.P2P, ALICE, BOB, "two"));
        List<ImMessage> out = MessageForward.copiesFor(Arrays.asList(a, call, b), ImType.P2P, ME, BOB, 1000L);
        assertEquals(2, out.size());
        assertEquals("one", out.get(0).getContent());
        assertEquals("two", out.get(1).getContent());
        assertEquals(1000L, out.get(0).getTimestamp());
        assertEquals(1001L, out.get(1).getTimestamp());
    }
}

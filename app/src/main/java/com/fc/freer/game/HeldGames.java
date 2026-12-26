package com.fc.freer.game;

import com.fc.fc_ajdk.data.fcData.ImMessage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * GAME messages of a Room that cannot count yet: their key is not here, or this
 * device's copy of the Room does not name their sender (GAME_SPEC §4). Kept as
 * they came, with the DOCK's id and time, until one or the other arrives.
 */
public final class HeldGames {

    /** One map of strings per chat, by {@link GameBoard#chatKey}. */
    public interface Store {
        Map<String, String> load(String chat);
        void put(String chat, String key, String value);
        void remove(String chat, String key);
        void clear(String chat);
    }

    /** The DOCK checks no membership, so a stranger could post here without end. */
    static final int MAX_PER_SENDER = 128, MAX_PER_CHAT = 512;
    /** As long as a slow game's first messages are kept on the DOCK. */
    static final long KEEP_MS = 30 * 24 * 3_600_000L;

    private final Store store;

    public HeldGames(Store store) {
        this.store = store;
    }

    /** @return false when it is not kept because there are too many already */
    public boolean hold(String chat, ImMessage message) {
        String key = key(message);
        Map<String, String> kept = store.load(chat);
        if (kept != null && !kept.containsKey(key)) {
            String sender = message.getSenderId() + "|";
            long theirs = kept.keySet().stream().filter(k -> k.startsWith(sender)).count();
            if (kept.size() >= MAX_PER_CHAT || theirs >= MAX_PER_SENDER) return false;
        }
        store.put(chat, key, message.toJson());
        return true;
    }

    /** What is held for a chat, the oldest first; anything too old to matter goes. */
    public List<ImMessage> held(String chat, long now) {
        List<ImMessage> result = new ArrayList<>();
        Map<String, String> kept = store.load(chat);
        if (kept == null) return result;
        for (Map.Entry<String, String> e : new ArrayList<>(kept.entrySet())) {
            ImMessage m = null;
            try {
                m = ImMessage.fromJson(e.getValue());
            } catch (RuntimeException ignored) {
                // unreadable: dropped below
            }
            if (m == null || m.getDockTime() == null || now - m.getDockTime() > KEEP_MS) {
                store.remove(chat, e.getKey());
            } else {
                result.add(m);
            }
        }
        result.sort(Comparator.comparingLong(ImMessage::getDockTime));
        return result;
    }

    public void release(String chat, ImMessage message) {
        store.remove(chat, key(message));
    }

    public void forget(String chat) {
        store.clear(chat);
    }

    private static String key(ImMessage message) {
        return message.getSenderId() + "|" + message.getId();
    }
}

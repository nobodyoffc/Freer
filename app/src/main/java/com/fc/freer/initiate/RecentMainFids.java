package com.fc.freer.initiate;

import android.content.Context;
import android.content.SharedPreferences;

import com.fc.fc_ajdk.data.fcData.KeyInfo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Remembers which main FIDs were entered most recently, so the chooser can put
 * the last one where the thumb is (the bottom) and the password screen can go
 * straight in when there is only one identity.
 *
 * The list of identities lives in the password-locked Configure; this file is
 * readable without the password, so it keeps only SHA-256 hashes of the FIDs,
 * never the FIDs themselves.
 */
public final class RecentMainFids {
    private static final String PREFS = "recent_main_fids";
    private static final String KEY_ORDER = "order"; // hashes, most recent first
    private static final int MAX = 50;

    private RecentMainFids() {}

    /** Records that {@code fid} was just entered as the main FID. */
    public static void touch(Context context, String fid) {
        if (fid == null || fid.isEmpty()) return;
        String h = hash(fid);
        List<String> order = load(context);
        order.remove(h);
        order.add(0, h);
        while (order.size() > MAX) order.remove(order.size() - 1);
        prefs(context).edit().putString(KEY_ORDER, String.join(",", order)).apply();
    }

    /**
     * Sorts {@code keys} in place for the chooser: never-used identities first
     * (by FID, for a stable order), then used ones oldest to newest, so the
     * last-entered FID is the bottom card. Returns that FID, or null if none of
     * them has been entered before.
     */
    public static String sortForChooser(Context context, List<KeyInfo> keys) {
        List<String> order = load(context);
        Map<String, Integer> rank = new HashMap<>(); // fid -> recency, 0 = latest
        for (KeyInfo k : keys) {
            if (k == null || k.getId() == null) continue;
            int i = order.indexOf(hash(k.getId()));
            if (i >= 0) rank.put(k.getId(), i);
        }
        Collections.sort(keys, (a, b) -> {
            Integer ra = a == null ? null : rank.get(a.getId());
            Integer rb = b == null ? null : rank.get(b.getId());
            if (ra == null && rb == null) return compareIds(a, b);
            if (ra == null) return -1;
            if (rb == null) return 1;
            return Integer.compare(rb, ra); // older (bigger rank) above newer
        });
        if (keys.isEmpty()) return null;
        KeyInfo last = keys.get(keys.size() - 1);
        return last != null && rank.containsKey(last.getId()) ? last.getId() : null;
    }

    private static int compareIds(KeyInfo a, KeyInfo b) {
        String ia = a == null || a.getId() == null ? "" : a.getId();
        String ib = b == null || b.getId() == null ? "" : b.getId();
        return ia.compareTo(ib);
    }

    private static List<String> load(Context context) {
        String raw = prefs(context).getString(KEY_ORDER, "");
        List<String> list = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return list;
        for (String s : raw.split(",")) if (!s.isEmpty()) list.add(s);
        return list;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String hash(String fid) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(("freer-recent-main:" + fid).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(fid.hashCode());
        }
    }
}

package com.fc.freer.favorite;

import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.manager.DatabaseManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * This identity's favorites, in its encrypted database: one list per {@link FavoriteKind}, in
 * the order the user chose. Each keeps the record as last read from the chain, so the list shows
 * offline and before a refresh answers. Nothing here leaves the phone. See FAVORITES_SPEC.md.
 */
public final class FavoriteStore {

    /** Per kind. The next one is refused rather than something else dropped. */
    public static final int MAX_PER_KIND = 200;

    public enum AddResult { ADDED, ALREADY, FULL }

    /** One favorite. Its DB key, and its {@code id}, is {@code "<kind>:<itemId>"}. */
    public static class FavoriteItem extends FcEntity {
        private String kind;
        private String itemId;
        private Long addedAt;
        /** Smaller first. */
        private Long position;
        /** The record's JSON as the chain index last served it. */
        private String snapshot;
        /** The last refresh did not find the record. */
        private Boolean missing;

        public FavoriteKind kind() { return FavoriteKind.from(kind); }
        public String getItemId() { return itemId; }
        public long getAddedAt() { return addedAt == null ? 0 : addedAt; }
        public long getPosition() { return position == null ? 0 : position; }
        public String getSnapshot() { return snapshot; }
        public boolean isMissing() { return Boolean.TRUE.equals(missing); }

        /** The snapshot as its record class, or null if it does not parse. */
        public <T> T record(Class<T> type) {
            try {
                return snapshot == null ? null : JsonUtils.fromJson(snapshot, type);
            } catch (Exception e) {
                return null;
            }
        }
    }

    private final LocalDB<FavoriteItem> db;

    public FavoriteStore(String fid) {
        db = DatabaseManager.getInstance().getEntityDatabase(fid, FavoriteItem.class, FavoriteItem.class);
    }

    static String key(FavoriteKind kind, String itemId) {
        return kind.name() + ":" + itemId;
    }

    /** This kind's favorites, in the user's order. */
    public List<FavoriteItem> list(FavoriteKind kind) {
        List<FavoriteItem> out = new ArrayList<>();
        if (db == null) return out;
        Map<String, FavoriteItem> all = db.getAll();
        if (all == null) return out;
        for (FavoriteItem item : all.values()) {
            if (item != null && item.itemId != null && item.kind() == kind) out.add(item);
        }
        out.sort((a, b) -> {
            int byPosition = Long.compare(a.getPosition(), b.getPosition());
            return byPosition != 0 ? byPosition : Long.compare(b.getAddedAt(), a.getAddedAt());
        });
        return out;
    }

    public boolean contains(FavoriteKind kind, String itemId) {
        return db != null && itemId != null && db.get(key(kind, itemId)) != null;
    }

    /** Adds {@code record} at the top of its list. One already there stays where it is. */
    public AddResult add(FavoriteKind kind, String itemId, Object record) {
        if (db == null || itemId == null) return AddResult.FULL;
        if (contains(kind, itemId)) return AddResult.ALREADY;
        List<FavoriteItem> current = list(kind);
        if (current.size() >= MAX_PER_KIND) return AddResult.FULL;
        FavoriteItem item = new FavoriteItem();
        item.setId(key(kind, itemId));
        item.kind = kind.name();
        item.itemId = itemId;
        item.addedAt = System.currentTimeMillis();
        item.position = current.isEmpty() ? 0 : current.get(0).getPosition() - 1;
        item.snapshot = record == null ? null : JsonUtils.toJson(record);
        db.put(item.getId(), item);
        return AddResult.ADDED;
    }

    public void remove(FavoriteKind kind, String itemId) {
        if (db != null && itemId != null) db.remove(key(kind, itemId));
    }

    /** Saves {@code itemIds} as the kind's order; ids not in the list keep their place after them. */
    public void reorder(FavoriteKind kind, List<String> itemIds) {
        if (db == null) return;
        long position = 0;
        List<String> placed = new ArrayList<>();
        for (String id : itemIds) {
            FavoriteItem item = db.get(key(kind, id));
            if (item == null) continue;
            item.position = position++;
            db.put(item.getId(), item);
            placed.add(id);
        }
        for (FavoriteItem item : list(kind)) {
            if (placed.contains(item.itemId)) continue;
            item.position = position++;
            db.put(item.getId(), item);
        }
    }

    /**
     * Takes a refresh: each id in {@code found} gets its new snapshot, and each favorite missing
     * from it is marked, keeping the snapshot it had.
     */
    public void refreshed(FavoriteKind kind, Map<String, ?> found) {
        if (db == null || found == null) return;
        for (FavoriteItem item : list(kind)) {
            Object record = found.get(item.itemId);
            if (record != null) {
                item.snapshot = JsonUtils.toJson(record);
                item.missing = null;
            } else {
                item.missing = true;
            }
            db.put(item.getId(), item);
        }
    }
}

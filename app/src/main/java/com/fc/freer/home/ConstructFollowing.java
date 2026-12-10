package com.fc.freer.home;

import android.content.Context;

import com.fc.fc_ajdk.data.apipData.FcQuery;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.manager.DatabaseManager;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.work.WorkFollowing;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The Following feed of App, Service, Protocol and Code: the records owned by the contacts this
 * identity follows for that kind ({@code Contact.isFollowed}), as Text, Image and Video have for works.
 *
 * <p>It is read only when the list asks — on opening the page, or pulling it down — never in the
 * background. Each pass reads the records its followed owners changed since the cursor and says
 * what happened to each: <b>new</b> when published since the last pass, <b>updated</b> when
 * updated or recovered, <b>stopped</b> when stopped or closed. A change that is none of these (a
 * rating) only refreshes the kept copy. The op comes from the kind's {@code <index>_history}; when
 * that cannot be read, the record's own fields decide.
 *
 * <p>An owner newly followed is not news all at once: their latest few records arrive read.
 * What is kept stays on this phone, in the identity's encrypted database.
 */
public final class ConstructFollowing {
    private static final String TAG = "ConstructFollowing";
    public static final int BACKLOG_SIZE = 10;
    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 10;
    /** The cursor may advance to the chain tip less this, on a pass that read everything. */
    static final long BEST_HEIGHT_SLACK = 20;

    private ConstructFollowing() {}

    /** What happened to a followed record since it was last seen. */
    public enum Change { NEW, UPDATED, STOPPED }

    /** A record owned by someone this identity follows, as last read from the chain. */
    public static class FollowedRecord extends FcEntity {
        private String kind;
        /** The record, as JSON of the kind's entity class. */
        private String record;
        private String change;
        private Boolean unread;
        private Long noticedAt;

        public FavoriteKind kind() {
            for (FavoriteKind k : FavoriteKind.values()) if (k.name().equals(kind)) return k;
            return null;
        }
        public void setKind(FavoriteKind kind) { this.kind = kind.name(); }
        public <T> T record(Class<T> type) {
            try {
                return record == null ? null : JsonUtils.fromJson(record, type);
            } catch (Exception e) {
                return null;
            }
        }
        public void setRecord(Object r) { this.record = JsonUtils.toJson(r); }
        public Change change() {
            try {
                return change == null ? Change.NEW : Change.valueOf(change);
            } catch (IllegalArgumentException e) {
                return Change.NEW;
            }
        }
        public void setChange(Change change) { this.change = change.name(); }
        public boolean isUnread() { return Boolean.TRUE.equals(unread); }
        public void setUnread(boolean unread) { this.unread = unread; }
        public long getNoticedAt() { return noticedAt == null ? 0 : noticedAt; }
        public void setNoticedAt(long noticedAt) { this.noticedAt = noticedAt; }
    }

    /** How far one kind's feed has read: rows below {@code height}, by the owners in {@code fids}. */
    public static class ConstructFollowCursor extends FcEntity {
        private Long height;
        private List<String> fids;

        public long getHeight() { return height == null ? 0 : height; }
        public void setHeight(long height) { this.height = height; }
        public List<String> getFids() { return fids == null ? Collections.emptyList() : fids; }
        public void setFids(List<String> fids) { this.fids = fids; }
    }

    // ---- the kept feed ----

    /** One identity's kept feeds. */
    public static final class Store {
        private final LocalDB<FollowedRecord> followed;
        private final LocalDB<ConstructFollowCursor> cursors;

        public Store(String fid) {
            DatabaseManager db = DatabaseManager.getInstance();
            followed = db.getEntityDatabase(fid, FollowedRecord.class, FollowedRecord.class);
            cursors = db.getEntityDatabase(fid, ConstructFollowCursor.class, ConstructFollowCursor.class);
        }

        static String key(FavoriteKind kind, String id) {
            return kind.name() + ":" + id;
        }

        /** This kind's followed records: unread first, then most recently noticed. */
        public List<FollowedRecord> list(FavoriteKind kind) {
            List<FollowedRecord> out = new ArrayList<>();
            if (followed == null) return out;
            Map<String, FollowedRecord> all = followed.getAll();
            if (all == null) return out;
            for (FollowedRecord row : all.values()) {
                if (row != null && row.kind() == kind) out.add(row);
            }
            out.sort((a, b) -> {
                if (a.isUnread() != b.isUnread()) return a.isUnread() ? -1 : 1;
                return Long.compare(b.getNoticedAt(), a.getNoticedAt());
            });
            return out;
        }

        public FollowedRecord get(FavoriteKind kind, String id) {
            return followed == null || id == null ? null : followed.get(key(kind, id));
        }

        void put(FollowedRecord row) {
            if (followed != null && row != null && row.getId() != null) followed.put(row.getId(), row);
        }

        void remove(FollowedRecord row) {
            if (followed != null && row != null && row.getId() != null) followed.remove(row.getId());
        }

        public int unreadCount(FavoriteKind kind) {
            int n = 0;
            for (FollowedRecord row : list(kind)) if (row.isUnread()) n++;
            return n;
        }

        public void markRead(FavoriteKind kind, String id) {
            FollowedRecord row = get(kind, id);
            if (row == null || !row.isUnread()) return;
            row.setUnread(false);
            put(row);
        }

        public void markAllRead(FavoriteKind kind) {
            for (FollowedRecord row : list(kind)) {
                if (!row.isUnread()) continue;
                row.setUnread(false);
                put(row);
            }
        }

        ConstructFollowCursor cursor(FavoriteKind kind) {
            ConstructFollowCursor cursor = cursors == null ? null : cursors.get(kind.name());
            if (cursor == null) {
                cursor = new ConstructFollowCursor();
                cursor.setId(kind.name());
            }
            return cursor;
        }

        void putCursor(FavoriteKind kind, ConstructFollowCursor cursor) {
            if (cursors == null) return;
            cursor.setId(kind.name());
            cursors.put(kind.name(), cursor);
        }
    }

    // ---- one pass ----

    /** One row of a {@code <index>_history} index: all the feed needs is which op it was. */
    public static class HistoryOp {
        public String op;
    }

    /**
     * One pass of {@code kind}'s feed. Returns how many rows became unread, or -1 when the chain
     * could not be read (what was kept stays as it was). Blocking.
     */
    public static int sync(Context context, String fid, FavoriteKind kind) {
        Store store = new Store(fid);
        Set<String> followed = WorkFollowing.followedFids(context, fid, kind.index);
        Class<? extends FcEntity> type = kind.entityClass;

        for (FollowedRecord row : store.list(kind)) {
            FcEntity r = row.record(type);
            if (r == null || !followed.contains(str(r, "getOwner"))) store.remove(row);
        }

        ConstructFollowCursor cursor = store.cursor(kind);
        long from = cursor.getHeight();
        Set<String> known = new TreeSet<>(followed);
        known.retainAll(cursor.getFids());
        Set<String> newcomers = new TreeSet<>(followed);
        newcomers.removeAll(cursor.getFids());

        long maxSeen = from;
        Long bestHeight = null;
        int noticed = 0;
        boolean capped = !known.isEmpty();

        if (!known.isEmpty()) {
            List<String> after = null;
            // Rows whose change needs its op to be told: a kept row that moved, or one first seen
            // that was born before the cursor (an update of a record from before this phone followed).
            List<FcEntity> changed = new ArrayList<>();
            for (int i = 0; i < MAX_PAGES; i++) {
                Fcdsl fcdsl = new Fcdsl();
                fcdsl.addSize(PAGE_SIZE);
                FcQuery query = fcdsl.addNewQuery();
                query.addNewEquals().addNewFields("owner").addNewValues(known.toArray(new String[0]));
                if (from > 0) query.addNewRange().addNewFields("lastHeight").addGte(String.valueOf(from));
                fcdsl.addSort("lastHeight", "asc").addSort("id", "asc");
                if (after != null) fcdsl.addAfter(after);
                ChainPage<? extends FcEntity> page = ChainPage.search(kind.index, fcdsl, type);
                if (page == null) return -1;
                Long best = cachedBestHeight();
                if (best != null) bestHeight = best;
                for (FcEntity row : page.rows) {
                    if (row.getId() == null || !followed.contains(str(row, "getOwner"))) continue;
                    maxSeen = Math.max(maxSeen, num(row, "getLastHeight"));
                    FollowedRecord existing = store.get(kind, row.getId());
                    if (existing != null) {
                        FcEntity old = existing.record(type);
                        if (old != null && num(row, "getLastHeight") <= num(old, "getLastHeight")) continue;
                        changed.add(row);
                    } else if (num(row, "getBirthHeight") >= from) {
                        // Born since the last pass: plainly new. Published and stopped between two
                        // passes is still news.
                        store.put(make(kind, row, stopped(row) ? Change.STOPPED : Change.NEW, true));
                        noticed++;
                    } else {
                        changed.add(row);
                    }
                }
                if (page.rows.size() < PAGE_SIZE) {
                    capped = false;
                    break;
                }
                FcEntity last = page.rows.get(page.rows.size() - 1);
                after = Arrays.asList(String.valueOf(num(last, "getLastHeight")), last.getId());
            }
            noticed += resolve(kind, changed, store);
        }

        for (String newcomer : newcomers) {
            Fcdsl fcdsl = new Fcdsl();
            fcdsl.addSize(BACKLOG_SIZE);
            FcQuery query = fcdsl.addNewQuery();
            query.addNewEquals().addNewFields("owner").addNewValues(newcomer);
            query.addNewTerms().addNewFields("active").addNewValues("true");
            fcdsl.addSort("lastHeight", "desc").addSort("id", "desc");
            ChainPage<? extends FcEntity> page = ChainPage.search(kind.index, fcdsl, type);
            if (page == null) return -1;
            Long best = cachedBestHeight();
            if (best != null) bestHeight = best;
            for (FcEntity row : page.rows) {
                if (row.getId() == null || !newcomer.equals(str(row, "getOwner"))) continue;
                maxSeen = Math.max(maxSeen, num(row, "getLastHeight"));
                if (store.get(kind, row.getId()) == null) store.put(make(kind, row, Change.NEW, false));
            }
        }

        TimberLogger.i(TAG, "%s: following %d, %d new to the feed, %d unread now, from height %d",
                kind, followed.size(), newcomers.size(), noticed, from);
        cursor.setHeight(nextCursor(maxSeen, capped ? null : bestHeight, from));
        cursor.setFids(new ArrayList<>(followed));
        store.putCursor(kind, cursor);
        return noticed;
    }

    /** Says what each changed row's last op was, and keeps it. Returns how many became unread. */
    private static int resolve(FavoriteKind kind, List<FcEntity> rows, Store store) {
        if (rows.isEmpty()) return 0;
        List<String> txids = new ArrayList<>();
        for (FcEntity row : rows) {
            String tx = str(row, "getLastTxId");
            if (tx != null) txids.add(tx);
        }
        Map<String, String> ops = historyOps(kind, txids);
        int noticed = 0;
        for (FcEntity row : rows) {
            FollowedRecord existing = store.get(kind, row.getId());
            String tx = str(row, "getLastTxId");
            Change change = changeOf(tx == null ? null : ops.get(tx), row,
                    existing == null ? null : existing.record(kind.entityClass));
            if (change == null) {
                // A rating, or an op that is no news: refresh the kept copy, keep what it said.
                if (existing != null) {
                    FollowedRecord next = make(kind, row, existing.change(), existing.isUnread());
                    next.setNoticedAt(existing.getNoticedAt());
                    store.put(next);
                }
                continue;
            }
            if (existing == null || !existing.isUnread()) noticed++;
            store.put(make(kind, row, change, true));
        }
        return noticed;
    }

    /** The news in {@code op}, or, when the op is unknown, in how {@code row} differs from {@code old}. */
    static Change changeOf(String op, FcEntity row, FcEntity old) {
        if (op != null) {
            switch (op) {
                case "update":
                case "recover":
                    return Change.UPDATED;
                case "stop":
                case "close":
                    return Change.STOPPED;
                case "publish":
                case "register":
                    return Change.NEW;
                default:
                    return null;
            }
        }
        if (old == null) return null;
        if (stopped(row) && !stopped(old)) return Change.STOPPED;
        if (!stopped(row) && stopped(old)) return Change.UPDATED;
        String ver = str(row, "getVer");
        if (ver != null && !ver.equals(str(old, "getVer"))) return Change.UPDATED;
        return null;
    }

    static long nextCursor(long maxSeen, Long bestHeight, long old) {
        long quiet = Math.max(0, (bestHeight == null ? 0 : bestHeight) - BEST_HEIGHT_SLACK);
        return Math.max(old, Math.max(maxSeen, quiet));
    }

    private static FollowedRecord make(FavoriteKind kind, FcEntity record, Change change, boolean unread) {
        FollowedRecord row = new FollowedRecord();
        row.setKind(kind);
        row.setRecord(record);
        row.setChange(change);
        row.setUnread(unread);
        row.setNoticedAt(System.currentTimeMillis());
        row.setId(Store.key(kind, record.getId()));
        return row;
    }

    private static Map<String, String> historyOps(FavoriteKind kind, List<String> txids) {
        Map<String, String> out = new LinkedHashMap<>();
        FapiClient client = fapiClient();
        if (client == null || txids.isEmpty()) return out;
        for (int start = 0; start < txids.size(); start += 100) {
            List<String> chunk = txids.subList(start, Math.min(start + 100, txids.size()));
            try {
                Map<String, HistoryOp> rows = client.entityByIds(kind.index + "_history", HistoryOp.class,
                        new ArrayList<>(chunk));
                if (rows == null) continue;
                for (Map.Entry<String, HistoryOp> e : rows.entrySet()) {
                    if (e.getValue() != null && e.getValue().op != null) out.put(e.getKey(), e.getValue().op);
                }
            } catch (Exception e) {
                TimberLogger.w(TAG, "historyOps %s: %s", kind, e.getMessage());
            }
        }
        return out;
    }

    private static FapiClient fapiClient() {
        Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        return client instanceof FapiClient fapi ? fapi : null;
    }

    private static Long cachedBestHeight() {
        FapiClient client = fapiClient();
        return client == null ? null : client.getCachedBestHeight();
    }

    /** Stopped or closed: not live any more. */
    static boolean stopped(FcEntity r) {
        Object active = get(r, "isActive");
        if (active == null) active = get(r, "getActive");
        Object closed = get(r, "isClosed");
        if (closed == null) closed = get(r, "getClosed");
        return Boolean.FALSE.equals(active) || Boolean.TRUE.equals(closed);
    }

    // App, Service, Protocol and Code share these getters but no type, so they are read by name.

    private static Object get(FcEntity r, String getter) {
        try {
            Method m = r.getClass().getMethod(getter);
            return m.invoke(r);
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(FcEntity r, String getter) {
        Object v = get(r, getter);
        return v == null ? null : v.toString();
    }

    private static long num(FcEntity r, String getter) {
        Object v = get(r, getter);
        return v instanceof Number n ? n.longValue() : 0;
    }
}

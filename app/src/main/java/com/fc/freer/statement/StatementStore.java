package com.fc.freer.statement;

import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.data.feipData.Statement;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.freer.manager.DatabaseManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * What this identity keeps of Statements on the phone, in its encrypted database: drafts (the
 * only form of a statement that can still change), the statements of the contacts it follows,
 * and how far the Following feed has read the chain. Nothing here leaves the phone.
 */
public final class StatementStore {

    /** A statement not carved yet. */
    public static class StatementDraft extends FcEntity {
        private String title;
        private String content;
        private Long addedAt;
        private Long updatedAt;

        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }
        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public Long getAddedAt() { return addedAt; }
        public void setAddedAt(Long addedAt) { this.addedAt = addedAt; }
        public Long getUpdatedAt() { return updatedAt; }
        public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }

        /** As a statement row, for the list. */
        public Statement asStatement() {
            Statement s = new Statement();
            s.setId(getId());
            s.setTitle(title);
            s.setContent(content);
            return s;
        }
    }

    /** A statement by someone this identity follows. Statements never change, so it is only ever new. */
    public static class FollowedStatement extends FcEntity {
        private Statement statement;
        private Boolean unread;
        private Long noticedAt;

        public Statement getStatement() { return statement; }
        public void setStatement(Statement statement) { this.statement = statement; }
        public boolean isUnread() { return Boolean.TRUE.equals(unread); }
        public void setUnread(boolean unread) { this.unread = unread; }
        public long getNoticedAt() { return noticedAt == null ? 0 : noticedAt; }
        public void setNoticedAt(long noticedAt) { this.noticedAt = noticedAt; }
    }

    /** How far the feed has read: rows below {@code height}, by the publishers in {@code fids}. */
    public static class StatementFollowCursor extends FcEntity {
        private Long height;
        private List<String> fids;

        public long getHeight() { return height == null ? 0 : height; }
        public void setHeight(long height) { this.height = height; }
        public List<String> getFids() { return fids == null ? Collections.emptyList() : fids; }
        public void setFids(List<String> fids) { this.fids = fids; }
    }

    private static final String CURSOR_KEY = "statement";

    private final LocalDB<StatementDraft> drafts;
    private final LocalDB<FollowedStatement> followed;
    private final LocalDB<StatementFollowCursor> cursors;

    public StatementStore(String fid) {
        DatabaseManager db = DatabaseManager.getInstance();
        drafts = db.getEntityDatabase(fid, StatementDraft.class, StatementDraft.class);
        followed = db.getEntityDatabase(fid, FollowedStatement.class, FollowedStatement.class);
        cursors = db.getEntityDatabase(fid, StatementFollowCursor.class, StatementFollowCursor.class);
    }

    // ---- drafts ----

    /** Drafts, most recently saved first. */
    public List<StatementDraft> drafts() {
        List<StatementDraft> out = new ArrayList<>();
        if (drafts == null) return out;
        Map<String, StatementDraft> all = drafts.getAll();
        if (all == null) return out;
        for (StatementDraft d : all.values()) if (d != null && d.getId() != null) out.add(d);
        out.sort((a, b) -> Long.compare(nz(b.getUpdatedAt()), nz(a.getUpdatedAt())));
        return out;
    }

    public StatementDraft draft(String id) {
        return drafts == null || id == null ? null : drafts.get(id);
    }

    public void putDraft(StatementDraft draft) {
        if (drafts == null || draft == null || draft.getId() == null) return;
        long now = System.currentTimeMillis();
        if (draft.getAddedAt() == null) draft.setAddedAt(now);
        draft.setUpdatedAt(now);
        drafts.put(draft.getId(), draft);
    }

    public void removeDraft(String id) {
        if (drafts != null && id != null) drafts.remove(id);
    }

    // ---- following ----

    /** Followed statements: unread first, then most recently noticed. */
    public List<FollowedStatement> followed() {
        List<FollowedStatement> out = new ArrayList<>();
        if (followed == null) return out;
        Map<String, FollowedStatement> all = followed.getAll();
        if (all == null) return out;
        for (FollowedStatement row : all.values()) if (row != null && row.getStatement() != null) out.add(row);
        out.sort((a, b) -> {
            if (a.isUnread() != b.isUnread()) return a.isUnread() ? -1 : 1;
            return Long.compare(b.getNoticedAt(), a.getNoticedAt());
        });
        return out;
    }

    public FollowedStatement followed(String id) {
        return followed == null || id == null ? null : followed.get(id);
    }

    public void putFollowed(FollowedStatement row) {
        if (followed == null || row == null || row.getStatement() == null) return;
        row.setId(row.getStatement().getId());
        followed.put(row.getId(), row);
    }

    public void removeFollowed(FollowedStatement row) {
        if (followed != null && row != null && row.getId() != null) followed.remove(row.getId());
    }

    public int unreadCount() {
        int n = 0;
        for (FollowedStatement row : followed()) if (row.isUnread()) n++;
        return n;
    }

    public void markRead(String id) {
        FollowedStatement row = followed(id);
        if (row == null || !row.isUnread()) return;
        row.setUnread(false);
        putFollowed(row);
    }

    public void markAllRead() {
        for (FollowedStatement row : followed()) {
            if (!row.isUnread()) continue;
            row.setUnread(false);
            putFollowed(row);
        }
    }

    public StatementFollowCursor cursor() {
        StatementFollowCursor cursor = cursors == null ? null : cursors.get(CURSOR_KEY);
        if (cursor == null) {
            cursor = new StatementFollowCursor();
            cursor.setId(CURSOR_KEY);
        }
        return cursor;
    }

    public void putCursor(StatementFollowCursor cursor) {
        if (cursors == null) return;
        cursor.setId(CURSOR_KEY);
        cursors.put(CURSOR_KEY, cursor);
    }

    private static long nz(Long value) {
        return value == null ? 0 : value;
    }
}

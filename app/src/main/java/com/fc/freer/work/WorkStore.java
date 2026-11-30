package com.fc.freer.work;

import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.freer.manager.DatabaseManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * What this identity keeps of the Publish panes on the phone, in its encrypted database: drafts
 * (nothing uploaded, nothing carved), the works of the contacts it follows, and how far each
 * kind's Following feed has read the chain. Nothing here leaves the phone.
 */
public final class WorkStore {

    /** A work not yet published: its fields, and the file or typed text it will publish. */
    public static class PublishDraft extends FcEntity {
        private String kind;
        private Work work;
        /** The text typed on the phone, for a Text written here. */
        private String body;
        /** A {@code content://} document this app holds a persistable read grant on. */
        private String fileUri;
        private String fileName;
        /** A new cover picture to publish as an Image first, also a persisted grant. */
        private String coverUri;
        private Long addedAt;
        private Long updatedAt;

        public WorkKind kind() { return WorkKind.from(kind); }
        public void setKind(WorkKind kind) { this.kind = kind.name(); }
        public Work getWork() { return work; }
        public void setWork(Work work) { this.work = work; }
        public String getBody() { return body; }
        public void setBody(String body) { this.body = body; }
        public String getFileUri() { return fileUri; }
        public void setFileUri(String fileUri) { this.fileUri = fileUri; }
        public String getFileName() { return fileName; }
        public void setFileName(String fileName) { this.fileName = fileName; }
        public String getCoverUri() { return coverUri; }
        public void setCoverUri(String coverUri) { this.coverUri = coverUri; }
        public Long getAddedAt() { return addedAt; }
        public void setAddedAt(Long addedAt) { this.addedAt = addedAt; }
        public Long getUpdatedAt() { return updatedAt; }
        public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }
    }

    /** What happened to a followed work since it was last seen. */
    public enum Change { NEW, UPDATED, DELETED }

    /** A work by someone this identity follows, as last read from the chain. */
    public static class FollowedWork extends FcEntity {
        private String kind;
        private Work work;
        private String change;
        private Boolean unread;
        private Long noticedAt;

        public WorkKind kind() { return WorkKind.from(kind); }
        public void setKind(WorkKind kind) { this.kind = kind.name(); }
        public Work getWork() { return work; }
        public void setWork(Work work) { this.work = work; }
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

    /**
     * How far one kind's feed has read: rows below {@code height} were seen, by the publishers
     * in {@code fids}. A FID not in the list is new to the feed and gets a backlog instead.
     */
    public static class WorkFollowCursor extends FcEntity {
        private Long height;
        private List<String> fids;

        public long getHeight() { return height == null ? 0 : height; }
        public void setHeight(long height) { this.height = height; }
        public List<String> getFids() { return fids == null ? Collections.emptyList() : fids; }
        public void setFids(List<String> fids) { this.fids = fids; }
    }

    private final LocalDB<PublishDraft> drafts;
    private final LocalDB<FollowedWork> followed;
    private final LocalDB<WorkFollowCursor> cursors;

    public WorkStore(String fid) {
        DatabaseManager db = DatabaseManager.getInstance();
        drafts = db.getEntityDatabase(fid, PublishDraft.class, PublishDraft.class);
        followed = db.getEntityDatabase(fid, FollowedWork.class, FollowedWork.class);
        cursors = db.getEntityDatabase(fid, WorkFollowCursor.class, WorkFollowCursor.class);
    }

    // ---- drafts ----

    /** This kind's drafts, most recently saved first. */
    public List<PublishDraft> drafts(WorkKind kind) {
        List<PublishDraft> out = new ArrayList<>();
        if (drafts == null) return out;
        Map<String, PublishDraft> all = drafts.getAll();
        if (all == null) return out;
        for (PublishDraft draft : all.values()) {
            if (draft != null && draft.getWork() != null && draft.kind() == kind) out.add(draft);
        }
        out.sort((a, b) -> Long.compare(nz(b.getUpdatedAt()), nz(a.getUpdatedAt())));
        return out;
    }

    public PublishDraft draft(String id) {
        return drafts == null || id == null ? null : drafts.get(id);
    }

    public void putDraft(PublishDraft draft) {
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

    static String followedKey(WorkKind kind, String workId) {
        return kind.name() + ":" + workId;
    }

    /** This kind's followed works: unread first, then most recently noticed. */
    public List<FollowedWork> followed(WorkKind kind) {
        List<FollowedWork> out = new ArrayList<>();
        if (followed == null) return out;
        Map<String, FollowedWork> all = followed.getAll();
        if (all == null) return out;
        for (FollowedWork row : all.values()) {
            if (row != null && row.getWork() != null && row.kind() == kind) out.add(row);
        }
        out.sort((a, b) -> {
            if (a.isUnread() != b.isUnread()) return a.isUnread() ? -1 : 1;
            return Long.compare(b.getNoticedAt(), a.getNoticedAt());
        });
        return out;
    }

    public FollowedWork followed(WorkKind kind, String workId) {
        return followed == null || workId == null ? null : followed.get(followedKey(kind, workId));
    }

    public void putFollowed(FollowedWork row) {
        if (followed == null || row == null || row.getWork() == null) return;
        row.setId(followedKey(row.kind(), row.getWork().getId()));
        followed.put(row.getId(), row);
    }

    public void removeFollowed(FollowedWork row) {
        if (followed != null && row != null && row.getId() != null) followed.remove(row.getId());
    }

    public int unreadCount(WorkKind kind) {
        int n = 0;
        for (FollowedWork row : followed(kind)) if (row.isUnread()) n++;
        return n;
    }

    public void markRead(WorkKind kind, String workId) {
        FollowedWork row = followed(kind, workId);
        if (row == null || !row.isUnread()) return;
        row.setUnread(false);
        putFollowed(row);
    }

    public void markAllRead(WorkKind kind) {
        for (FollowedWork row : followed(kind)) {
            if (!row.isUnread()) continue;
            row.setUnread(false);
            putFollowed(row);
        }
    }

    public WorkFollowCursor cursor(WorkKind kind) {
        WorkFollowCursor cursor = cursors == null ? null : cursors.get(kind.name());
        if (cursor == null) {
            cursor = new WorkFollowCursor();
            cursor.setId(kind.name());
        }
        return cursor;
    }

    public void putCursor(WorkKind kind, WorkFollowCursor cursor) {
        if (cursors == null) return;
        cursor.setId(kind.name());
        cursors.put(kind.name(), cursor);
    }

    private static long nz(Long value) {
        return value == null ? 0 : value;
    }
}

package com.fc.freer.work;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fc.fc_ajdk.data.feipData.Work;

import org.junit.Test;

public class WorkFollowingTest {

    private static Work work(long lastHeight, String ver, boolean deleted) {
        Work w = new Work();
        w.setId("id");
        w.setPublisher("FID");
        w.setLastHeight(lastHeight);
        w.setVer(ver);
        w.setDeleted(deleted);
        return w;
    }

    private static WorkStore.FollowedWork kept(Work w, WorkStore.Change change, boolean unread) {
        WorkStore.FollowedWork f = new WorkStore.FollowedWork();
        f.setKind(WorkKind.TEXT);
        f.setWork(w);
        f.setChange(change);
        f.setUnread(unread);
        f.setNoticedAt(5);
        return f;
    }

    @Test
    public void aRowNoNewerThanTheKeptCopyChangesNothing() {
        assertNull(WorkFollowing.classify(work(100, "2", false), kept(work(100, "1", false), WorkStore.Change.NEW, false)));
    }

    @Test
    public void aNewEditionIsAnUnreadUpdate() {
        WorkStore.FollowedWork next = WorkFollowing.classify(work(200, "2", false),
                kept(work(100, "1", false), WorkStore.Change.NEW, false));
        assertEquals(WorkStore.Change.UPDATED, next.change());
        assertTrue(next.isUnread());
        assertEquals("2", next.getWork().getVer());
    }

    @Test
    public void deletionAndRecoveryAreNews() {
        assertEquals(WorkStore.Change.DELETED, WorkFollowing.classify(work(200, "1", true),
                kept(work(100, "1", false), WorkStore.Change.NEW, false)).change());
        assertEquals(WorkStore.Change.UPDATED, WorkFollowing.classify(work(300, "1", false),
                kept(work(200, "1", true), WorkStore.Change.DELETED, false)).change());
    }

    @Test
    public void aRatingRefreshesTheCopyAndKeepsItsState() {
        Work rated = work(200, "1", false);
        rated.settRate(4.5f);
        WorkStore.FollowedWork next = WorkFollowing.classify(rated, kept(work(100, "1", false), WorkStore.Change.NEW, false));
        assertFalse(next.isUnread());
        assertEquals(WorkStore.Change.NEW, next.change());
        assertEquals(5, next.getNoticedAt());
        assertEquals(4.5f, next.getWork().gettRate(), 0f);
    }

    @Test
    public void theCursorNeverGoesBackAndStopsShortOfTheTip() {
        assertEquals(500, WorkFollowing.nextCursor(400, null, 500));
        assertEquals(600, WorkFollowing.nextCursor(600, null, 500));
        assertEquals(980, WorkFollowing.nextCursor(600, 1000L, 500));
    }
}

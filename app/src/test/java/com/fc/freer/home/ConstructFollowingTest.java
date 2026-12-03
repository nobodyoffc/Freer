package com.fc.freer.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fc.fc_ajdk.data.feipData.App;
import com.fc.fc_ajdk.data.feipData.Service;

import org.junit.Test;

public class ConstructFollowingTest {

    private static App app(Boolean active, Boolean closed, String ver) {
        App a = new App();
        a.setActive(active);
        a.setClosed(closed);
        a.setVer(ver);
        return a;
    }

    @Test
    public void theHistoryOpDecides() {
        assertEquals(ConstructFollowing.Change.UPDATED, ConstructFollowing.changeOf("update", app(true, false, "1"), null));
        assertEquals(ConstructFollowing.Change.UPDATED, ConstructFollowing.changeOf("recover", app(true, false, "1"), null));
        assertEquals(ConstructFollowing.Change.STOPPED, ConstructFollowing.changeOf("stop", app(false, false, "1"), null));
        assertEquals(ConstructFollowing.Change.STOPPED, ConstructFollowing.changeOf("close", app(false, true, "1"), null));
        assertNull("a rating is no news", ConstructFollowing.changeOf("rate", app(true, false, "1"), app(true, false, "1")));
    }

    @Test
    public void withoutTheOpTheFieldsDecide() {
        assertEquals(ConstructFollowing.Change.STOPPED,
                ConstructFollowing.changeOf(null, app(false, false, "1"), app(true, false, "1")));
        assertEquals(ConstructFollowing.Change.UPDATED,
                ConstructFollowing.changeOf(null, app(true, false, "1"), app(false, false, "1")));
        assertEquals(ConstructFollowing.Change.UPDATED,
                ConstructFollowing.changeOf(null, app(true, false, "2"), app(true, false, "1")));
        assertNull(ConstructFollowing.changeOf(null, app(true, false, "1"), app(true, false, "1")));
        assertNull("first seen, op unknown: not news", ConstructFollowing.changeOf(null, app(true, false, "2"), null));
    }

    @Test
    public void stoppedReadsBothGetterStyles() {
        assertTrue(ConstructFollowing.stopped(app(false, false, null)));
        assertTrue(ConstructFollowing.stopped(app(true, true, null)));
        assertFalse(ConstructFollowing.stopped(app(true, false, null)));
        Service s = new Service();
        s.setActive(false);
        assertTrue(ConstructFollowing.stopped(s));
        s.setActive(true);
        assertFalse(ConstructFollowing.stopped(s));
    }

    @Test
    public void theCursorNeverGoesBack() {
        assertEquals(500, ConstructFollowing.nextCursor(500, null, 100));
        assertEquals(980, ConstructFollowing.nextCursor(500, 1000L, 100));
        assertEquals(2000, ConstructFollowing.nextCursor(500, 1000L, 2000));
    }
}

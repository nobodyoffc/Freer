package com.fc.fc_ajdk.data.feipData;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fc.fc_ajdk.utils.JsonUtils;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** FEIP12 follow / followMute, and the reading of the older seeStatement / seeWritings. */
public class ContactFollowTest {

    @Test
    public void followWithMute() {
        Contact c = new Contact();
        assertFalse(c.isFollowed(Contact.FOLLOW_TEXT));
        c.setFollow(true);
        for (String kind : Contact.FOLLOW_KINDS) assertTrue(kind, c.isFollowed(kind));
        c.setFollowMute(Arrays.asList("video", "somethingNew"));
        assertFalse(c.isFollowed("video"));
        assertTrue(c.isFollowed("code"));
        assertFalse(c.isFollowed("somethingNew"));
        c.setActive(false);
        assertFalse(c.isFollowed(Contact.FOLLOW_STATEMENT));
    }

    @Test
    public void olderFlagsReadAsFollow() {
        Contact c = JsonUtils.fromJson("{\"fid\":\"F\",\"seeStatement\":true}", Contact.class);
        assertTrue(c.isFollowed(Contact.FOLLOW_STATEMENT));
        assertFalse(c.isFollowed(Contact.FOLLOW_TEXT));
        c.normalizeFollow();
        assertEquals(Boolean.TRUE, c.getFollow());
        List<String> others = new ArrayList<>(Contact.FOLLOW_KINDS);
        others.remove(Contact.FOLLOW_STATEMENT);
        assertEquals(others, c.getFollowMute());
        assertFalse(c.toJson().contains("seeStatement"));

        Contact w = JsonUtils.fromJson("{\"fid\":\"F\",\"seeStatement\":false,\"seeWritings\":true}", Contact.class);
        w.normalizeFollow();
        assertEquals(Arrays.asList(Contact.FOLLOW_STATEMENT), w.getFollowMute());
        assertTrue(w.isFollowed(Contact.FOLLOW_APP));

        Contact none = JsonUtils.fromJson("{\"fid\":\"F\",\"seeStatement\":false,\"seeWritings\":false}", Contact.class);
        none.normalizeFollow();
        assertEquals(Boolean.FALSE, none.getFollow());
        assertNull(none.getFollowMute());
    }
}

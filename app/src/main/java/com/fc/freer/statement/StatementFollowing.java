package com.fc.freer.statement;

import android.content.Context;

import com.fc.fc_ajdk.data.feipData.Contact;
import com.fc.fc_ajdk.data.feipData.Statement;
import com.fc.freer.work.WorkFollowing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The Statement Following feed: statements by the contacts this identity follows for
 * statements ({@link Contact#isFollowed}), as on Freer Mac's {@code FollowingSync.syncStatements}.
 * A statement is never updated or deleted, so every row is new; a FID newly followed gets its
 * latest few, already read.
 */
public final class StatementFollowing {

    private StatementFollowing() {}

    /** One pass. Returns how many rows became unread, or -1 when the chain could not be read. Blocking. */
    public static int sync(Context context, String fid) {
        StatementStore store = new StatementStore(fid);
        Set<String> followed = WorkFollowing.followedFids(context, fid, Contact.FOLLOW_STATEMENT);

        for (StatementStore.FollowedStatement row : store.followed()) {
            if (!followed.contains(row.getStatement().getPublisher())) store.removeFollowed(row);
        }

        StatementStore.StatementFollowCursor cursor = store.cursor();
        long from = cursor.getHeight();
        Set<String> known = new TreeSet<>(followed);
        known.retainAll(cursor.getFids());
        Set<String> newcomers = new TreeSet<>(followed);
        newcomers.removeAll(cursor.getFids());

        long maxSeen = from;
        Long bestHeight = null;
        int noticed = 0;
        // Stays set when the read stops at its page cap with more to come: the cursor may then
        // go no further than what was read.
        boolean capped = !known.isEmpty();

        if (!known.isEmpty()) {
            List<String> after = null;
            for (int i = 0; i < WorkFollowing.MAX_PAGES; i++) {
                StatementManager.FeedPage page = StatementManager.followedPage(
                        new ArrayList<>(known), from, after, WorkFollowing.PAGE_SIZE);
                if (page == null) return -1;
                if (page.bestHeight != null) bestHeight = page.bestHeight;
                for (Statement row : page.rows) {
                    if (row.getId() == null || !followed.contains(row.getPublisher())) continue;
                    maxSeen = Math.max(maxSeen, nz(row.getBirthHeight()));
                    if (store.followed(row.getId()) != null) continue;
                    store.putFollowed(make(row, true));
                    noticed++;
                }
                if (page.rows.size() < WorkFollowing.PAGE_SIZE) {
                    capped = false;
                    break;
                }
                Statement last = page.rows.get(page.rows.size() - 1);
                after = Arrays.asList(String.valueOf(nz(last.getBirthHeight())), last.getId());
            }
        }

        for (String newcomer : newcomers) {
            StatementManager.FeedPage page = StatementManager.latest(newcomer, WorkFollowing.BACKLOG_SIZE);
            if (page == null) return -1;
            if (page.bestHeight != null) bestHeight = page.bestHeight;
            for (Statement row : page.rows) {
                if (row.getId() == null || !newcomer.equals(row.getPublisher())) continue;
                maxSeen = Math.max(maxSeen, nz(row.getBirthHeight()));
                if (store.followed(row.getId()) == null) store.putFollowed(make(row, false));
            }
        }

        cursor.setHeight(WorkFollowing.nextCursor(maxSeen, capped ? null : bestHeight, from));
        cursor.setFids(new ArrayList<>(followed));
        store.putCursor(cursor);
        return noticed;
    }

    private static StatementStore.FollowedStatement make(Statement statement, boolean unread) {
        StatementStore.FollowedStatement row = new StatementStore.FollowedStatement();
        row.setStatement(statement);
        row.setUnread(unread);
        row.setNoticedAt(System.currentTimeMillis());
        row.setId(statement.getId());
        return row;
    }

    private static long nz(Long value) {
        return value == null ? 0 : value;
    }
}

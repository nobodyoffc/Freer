package com.fc.freer.work;

import android.content.Context;

import com.fc.fc_ajdk.data.feipData.Contact;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.freer.manager.ContactManager;
import com.fc.freer.manager.WorkManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The Following feed of one kind: works by the contacts this identity follows for that kind
 * ({@link Contact#isFollowed}), as on Freer Mac's {@code FollowingSync}.
 *
 * <p>Each pass reads the rows its followed FIDs changed since the cursor, and classifies them
 * against what was kept: <b>new</b> when born since the last pass, <b>updated</b> when its edition
 * rose or it came back from deleted, <b>deleted</b> when it was retired. A row that changed for
 * another reason (a rating) only refreshes the kept copy. A row seen for the first time but born
 * before the cursor is ambiguous — an update of a work published before this phone followed —
 * and its history index says which op carved it.
 *
 * <p>A FID newly followed is not news all at once: its latest few works arrive read.
 */
public final class WorkFollowing {
    public static final int BACKLOG_SIZE = 10;
    public static final int PAGE_SIZE = 100;
    public static final int MAX_PAGES = 10;
    /** The cursor may advance to the chain tip less this, on a pass that read everything. */
    static final long BEST_HEIGHT_SLACK = 20;

    private WorkFollowing() {}

    /**
     * The FIDs this identity follows for {@code kind} (one of {@code Contact.FOLLOW_KINDS}, the
     * kind's index name), from its contacts' {@code follow} / {@code followMute}. Blocking.
     */
    public static Set<String> followedFids(Context context, String fid, String kind) {
        Set<String> out = new TreeSet<>();
        ContactManager contacts = ContactManager.getInstance(context, fid);
        List<Contact> all = contacts.getPaginatedContacts(10_000, null, false, context);
        if (all == null) return out;
        for (Contact contact : all) {
            if (contact == null || !contact.isFollowed(kind)) continue;
            String followed = contact.getFid();
            if (followed != null && !followed.isEmpty() && !followed.equals(fid)) out.add(followed);
        }
        return out;
    }

    /**
     * One pass of {@code kind}'s feed. Returns how many rows became unread, or -1 when the chain
     * could not be read (what was kept stays as it was). Blocking.
     */
    public static int sync(Context context, String fid, WorkKind kind) {
        WorkStore store = new WorkStore(fid);
        Set<String> followed = followedFids(context, fid, kind.index);

        for (WorkStore.FollowedWork row : store.followed(kind)) {
            if (!followed.contains(row.getWork().getPublisher())) store.removeFollowed(row);
        }

        WorkStore.WorkFollowCursor cursor = store.cursor(kind);
        long from = cursor.getHeight();
        Set<String> known = new TreeSet<>(followed);
        known.retainAll(cursor.getFids());
        Set<String> newcomers = new TreeSet<>(followed);
        newcomers.removeAll(cursor.getFids());

        long maxSeen = from;
        Long bestHeight = null;
        int noticed = 0;
        // Stays set when the incremental read stops at its page cap with more to come: the
        // cursor may then go no further than what was read.
        boolean capped = !known.isEmpty();

        if (!known.isEmpty()) {
            List<String> after = null;
            List<Work> ambiguous = new ArrayList<>();
            for (int i = 0; i < MAX_PAGES; i++) {
                WorkManager.FeedPage page = WorkManager.followedPage(kind, new ArrayList<>(known), from, after, PAGE_SIZE);
                if (page == null) return -1;
                if (page.bestHeight != null) bestHeight = page.bestHeight;
                for (Work row : page.rows) {
                    if (row.getId() == null || !followed.contains(row.getPublisher())) continue;
                    maxSeen = Math.max(maxSeen, nz(row.getLastHeight()));
                    WorkStore.FollowedWork existing = store.followed(kind, row.getId());
                    if (existing != null) {
                        WorkStore.FollowedWork next = classify(row, existing);
                        if (next != null) {
                            if (next.isUnread() && !existing.isUnread()) noticed++;
                            store.putFollowed(next);
                        }
                    } else if (nz(row.getBirthHeight()) >= from) {
                        // Born since the last pass: plainly new. Published and deleted between
                        // two passes is still news.
                        store.putFollowed(make(kind, row, deleted(row) ? WorkStore.Change.DELETED
                                : WorkStore.Change.NEW, true));
                        noticed++;
                    } else if (!deleted(row)) {
                        ambiguous.add(row);
                    }
                }
                if (page.rows.size() < PAGE_SIZE) {
                    capped = false;
                    break;
                }
                Work last = page.rows.get(page.rows.size() - 1);
                after = Arrays.asList(String.valueOf(nz(last.getLastHeight())), last.getId());
            }
            noticed += resolveAmbiguous(kind, ambiguous, store);
        }

        for (String newcomer : newcomers) {
            WorkManager.FeedPage page = WorkManager.latest(kind, newcomer, BACKLOG_SIZE);
            if (page == null) return -1;
            if (page.bestHeight != null) bestHeight = page.bestHeight;
            for (Work row : page.rows) {
                if (row.getId() == null || !newcomer.equals(row.getPublisher())) continue;
                maxSeen = Math.max(maxSeen, nz(row.getLastHeight()));
                if (store.followed(kind, row.getId()) == null) {
                    store.putFollowed(make(kind, row, WorkStore.Change.NEW, false));
                }
            }
        }

        cursor.setHeight(nextCursor(maxSeen, capped ? null : bestHeight, from));
        cursor.setFids(new ArrayList<>(followed));
        store.putCursor(kind, cursor);
        return noticed;
    }

    /** Rows first seen with a birth before the cursor: an update or a recover is news. */
    private static int resolveAmbiguous(WorkKind kind, List<Work> ambiguous, WorkStore store) {
        if (ambiguous.isEmpty()) return 0;
        List<String> txids = new ArrayList<>();
        for (Work row : ambiguous) if (row.getLastTxId() != null) txids.add(row.getLastTxId());
        Map<String, String> ops = WorkManager.historyOps(kind, txids);
        int noticed = 0;
        for (Work row : ambiguous) {
            String op = row.getLastTxId() == null ? null : ops.get(row.getLastTxId());
            if (!"update".equals(op) && !"recover".equals(op)) continue;
            store.putFollowed(make(kind, row, WorkStore.Change.UPDATED, true));
            noticed++;
        }
        return noticed;
    }

    /** The kept row brought up to {@code row}, or null when {@code row} is not newer. */
    static WorkStore.FollowedWork classify(Work row, WorkStore.FollowedWork existing) {
        Work old = existing.getWork();
        if (nz(row.getLastHeight()) <= nz(old.getLastHeight())) return null;
        WorkStore.FollowedWork next = make(existing.kind(), row, existing.change(), existing.isUnread());
        next.setNoticedAt(existing.getNoticedAt());
        if (deleted(row) && !deleted(old)) {
            next.setChange(WorkStore.Change.DELETED);
        } else if ((!deleted(row) && deleted(old)) || edition(row) > edition(old)) {
            next.setChange(WorkStore.Change.UPDATED);
        } else {
            // A rating, or nothing at all: refresh the copy, keep what the row was saying.
            return next;
        }
        next.setUnread(true);
        next.setNoticedAt(System.currentTimeMillis());
        return next;
    }

    public static long nextCursor(long maxSeen, Long bestHeight, long old) {
        long quiet = Math.max(0, (bestHeight == null ? 0 : bestHeight) - BEST_HEIGHT_SLACK);
        return Math.max(old, Math.max(maxSeen, quiet));
    }

    private static WorkStore.FollowedWork make(WorkKind kind, Work work, WorkStore.Change change, boolean unread) {
        WorkStore.FollowedWork row = new WorkStore.FollowedWork();
        row.setKind(kind);
        row.setWork(work);
        row.setChange(change);
        row.setUnread(unread);
        row.setNoticedAt(System.currentTimeMillis());
        row.setId(WorkStore.followedKey(kind, work.getId()));
        return row;
    }

    private static boolean deleted(Work work) {
        return Boolean.TRUE.equals(work.getDeleted());
    }

    /** The edition number, or 1 for rows from before the indexer kept one. */
    private static int edition(Work work) {
        try {
            return Integer.parseInt(work.getVer());
        } catch (Exception e) {
            return 1;
        }
    }

    private static long nz(Long value) {
        return value == null ? 0 : value;
    }
}

package com.fc.freer.work;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.FreerApplication;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteButtons;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.favorite.FavoriteStore;
import com.fc.freer.favorite.FavoriteSync;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.TokenLogoManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Published Texts, Images or Videos ({@link WorkKind#EXTRA}), as on Freer Mac and iOS:
 * <ul>
 *   <li><b>Following</b> — works by the contacts this FID follows for this kind, new and
 *   changed ones unread first;</li>
 *   <li><b>Favorites</b> — works this FID chose to keep, in its own order (FAVORITES_SPEC.md);</li>
 *   <li><b>Mine</b>, <b>Discover</b>, <b>Deleted</b> — this FID's works, everyone's, this FID's
 *   deleted ones, read from the chain;</li>
 *   <li><b>Drafts</b> — works kept only on this phone, not yet uploaded or carved.</li>
 * </ul>
 * The list, search, sort chips and multi-select are {@link RecordListActivity}'s. With
 * {@link #EXTRA_PICK} only Mine is listed and the chosen id is returned, for a field that names
 * a work (a token's logo, a work's cover).
 */
public class WorksActivity extends RecordListActivity<WorksActivity.Row> {
    public static final String EXTRA_PICK = "pick";
    public static final String EXTRA_WORK_ID = "work_id";

    private static final TabSpec FOLLOWING = new TabSpec("following", R.string.work_tab_following, false);
    private static final TabSpec FAVORITES = new TabSpec("favorites", R.string.favorites_tab, false);
    private static final TabSpec MINE = new TabSpec("mine", R.string.images_tab_mine, true);
    private static final TabSpec DISCOVER = new TabSpec("discover", R.string.images_tab_discover, true);
    private static final TabSpec DELETED = new TabSpec("deleted", R.string.images_tab_deleted, true);
    private static final TabSpec DRAFTS = new TabSpec("drafts", R.string.work_tab_drafts, false);

    /** One list row: a chain record, a followed one, a favorite, or a draft. */
    static final class Row {
        final Work work;
        final WorkStore.FollowedWork followed;
        final WorkStore.PublishDraft draft;
        final FavoriteStore.FavoriteItem favorite;

        Row(Work work, WorkStore.FollowedWork followed, WorkStore.PublishDraft draft,
            FavoriteStore.FavoriteItem favorite) {
            this.work = work;
            this.followed = followed;
            this.draft = draft;
            this.favorite = favorite;
        }

        String key() {
            if (draft != null) return "draft:" + draft.getId();
            return String.valueOf(work.getId());
        }
    }

    private WorkKind kind;
    private boolean pick;
    private String fid;
    private List<WorkManager.SearchField> fields;
    /** Following and Favorites are read from the chain once per visit; pulling down reads again. */
    private boolean followingSynced;
    private boolean favoritesSynced;
    private ImageButton readAllButton;

    private ActivityResultLauncher<Intent> publishLauncher;
    private ActivityResultLauncher<Intent> detailLauncher;
    private ActivityResultLauncher<Intent> viewerLauncher;
    /**
     * A picture that arrives while this list exists — most often a cover the viewer kept
     * fetching after it closed — is drawn at once rather than on the next redraw. Held for the
     * activity's life, not only while it is visible, since the viewer covers it.
     */
    private final java.util.function.Consumer<String> pictureArrived =
            did -> { if (adapter != null) adapter.notifyDataSetChanged(); };

    /** Opens the list of {@code kind}. */
    public static Intent intent(Context context, WorkKind kind) {
        return new Intent(context, WorksActivity.class).putExtra(WorkKind.EXTRA, kind.name());
    }

    /** Opens {@code kind}'s Mine to choose one; the id comes back as {@link #EXTRA_WORK_ID}. */
    public static Intent pickIntent(Context context, WorkKind kind) {
        return intent(context, kind).putExtra(EXTRA_PICK, true);
    }

    @Override
    protected String getActivityTitle() {
        if (getIntent().getBooleanExtra(EXTRA_PICK, false)) return getString(R.string.images_pick_title);
        return getString(WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA)).listTitle);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        kind = WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA));
        pick = getIntent().getBooleanExtra(EXTRA_PICK, false);
        fields = WorkManager.SearchField.of(kind);
        fid = FidManager.getInstance().getLiveFid();
        publishLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK) {
                if (tab == DRAFTS) reload();
                return;
            }
            String id = result.getData() == null ? null : result.getData().getStringExtra(EXTRA_WORK_ID);
            if (pick && id != null) {
                finishWith(id);
                return;
            }
            reload();
        });
        detailLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                result -> reload());
        // Back from the viewer: a played Video's cover may be on the phone now.
        viewerLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                result -> { if (adapter != null) adapter.notifyDataSetChanged(); });
        TokenLogoManager.getInstance(this).addArrivalListener(pictureArrived);
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (fid == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            finish();
            return;
        }
        // Pulling down reads the chain again for Following and Favorites; nothing else does.
        refresh.setOnRefreshListener(() -> {
            if (tab == FOLLOWING) followingSynced = false;
            if (tab == FAVORITES) favoritesSynced = false;
            reload();
        });
        reload();
    }

    // ---- what this list is ----

    @Override
    protected List<TabSpec> tabs() {
        if (pick) return Arrays.asList(MINE);
        return Arrays.asList(FOLLOWING, FAVORITES, MINE, DISCOVER, DELETED, DRAFTS);
    }

    @Override
    protected TabSpec initialTab() {
        return pick ? MINE : FOLLOWING;
    }

    @Override
    protected List<SortSpec<Row>> sorts(TabSpec t) {
        List<SortSpec<Row>> out = new ArrayList<>();
        Comparator<Row> byTitle = (a, b) -> compareText(a.work.getTitle(), b.work.getTitle());
        if (t == DRAFTS) {
            out.add(new SortSpec<>("saved", R.string.sort_saved, null, null, false));
            out.add(new SortSpec<>("title", R.string.sort_title, null, byTitle, true));
            return out;
        }
        if (t == FOLLOWING) out.add(new SortSpec<>("default", R.string.sort_default, null, null, false));
        if (t == FAVORITES) out.add(new SortSpec<>("mine", R.string.sort_my_order, null, null, false));
        out.add(new SortSpec<>("updated", R.string.sort_updated, "lastHeight",
                (a, b) -> compareNumber(a.work.getLastHeight(), b.work.getLastHeight()), false));
        out.add(new SortSpec<>("created", R.string.sort_created, "birthHeight",
                (a, b) -> compareNumber(a.work.getBirthHeight(), b.work.getBirthHeight()), false));
        // Title is full text in the index, which cannot sort by it: loaded rows only.
        out.add(new SortSpec<>("title", R.string.sort_title, null, byTitle, true));
        out.add(new SortSpec<>("publisher", R.string.sort_publisher, "publisher",
                (a, b) -> compareText(a.work.getPublisher(), b.work.getPublisher()), true));
        out.add(new SortSpec<>("cdd", R.string.sort_cdd, "tCdd",
                (a, b) -> compareNumber(a.work.gettCdd(), b.work.gettCdd()), false));
        out.add(new SortSpec<>("rating", R.string.sort_rating, "tRate",
                (a, b) -> compareNumber(a.work.gettRate(), b.work.gettRate()), false));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        List<String> labels = new ArrayList<>();
        for (WorkManager.SearchField f : fields) labels.add(getString(fieldLabel(f)));
        return labels;
    }

    @Override
    protected String idOf(Row row) {
        return row.key();
    }

    @Override
    protected boolean isFavoritesTab() {
        return tab == FAVORITES;
    }

    @Override
    protected boolean canSelect() {
        return !pick && super.canSelect();
    }

    @Override
    protected List<BatchAction<Row>> batchActions() {
        List<BatchAction<Row>> out = new ArrayList<>();
        if (pick) return out;
        if (tab == FAVORITES) {
            out.add(new BatchAction<>(R.string.favorites_remove, null, this::removeFavorites));
        } else if (tab == DRAFTS) {
            out.add(new BatchAction<>(R.string.discard, null, this::discardDrafts));
        } else {
            if (tab == MINE) {
                out.add(new BatchAction<>(R.string.delete, r -> WorkManager.isOwner(r.work, fid),
                        rows -> confirmSetDeleted(rows, true)));
            }
            if (tab == DELETED) {
                out.add(new BatchAction<>(R.string.recover, r -> WorkManager.isOwner(r.work, fid),
                        rows -> setDeleted(rows, false)));
            } else {
                out.add(new BatchAction<>(R.string.favorites_add, r -> r.work.getId() != null, this::addFavorites));
            }
        }
        return out;
    }

    @Override
    protected void onTabChanged() {
        if (readAllButton != null) readAllButton.setVisibility(View.GONE);
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        readAllButton = bottomButton(R.drawable.ic_check, R.string.work_mark_all_read);
        readAllButton.setVisibility(View.GONE);
        readAllButton.setOnClickListener(v -> new Thread(() -> {
            new WorkStore(fid).markAllRead(kind);
            runOnUiThread(this::reload);
        }).start());
        if (!pick) {
            ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
            select.setOnClickListener(v -> toggleSelection());
        }
        ImageButton create = bottomButton(R.drawable.ic_plus, kind.publishTitle);
        create.setOnClickListener(v -> publishLauncher.launch(
                new Intent(this, PublishWorkActivity.class).putExtra(WorkKind.EXTRA, kind.name())));
    }

    private static int fieldLabel(WorkManager.SearchField field) {
        switch (field) {
            case TITLE: return R.string.image_field_title;
            case SUMMARY: return R.string.image_field_summary;
            case PUBLISHER: return R.string.image_field_publisher;
            case AUTHORS: return R.string.image_field_authors;
            case TYPE: return R.string.text_field_type;
            case LANG: return R.string.image_field_lang;
            case ID:
            default: return R.string.work_search_field_id;
        }
    }

    // ---- loading ----

    @Override
    protected void reload() {
        if (fid == null) return;
        super.reload();
    }

    @Override
    protected void load(boolean more, int gen) {
        if (tab.chain) {
            loadChain(more, gen);
        } else {
            loadLocal(gen);
        }
    }

    private void loadChain(boolean more, int gen) {
        WorkManager.Tab chainTab = tab == MINE ? WorkManager.Tab.MINE
                : tab == DELETED ? WorkManager.Tab.DELETED : WorkManager.Tab.DISCOVER;
        String query = chainQuery;
        WorkManager.SearchField field = chainField >= 0 && chainField < fields.size() ? fields.get(chainField) : null;
        String sortField = chainSortField();
        boolean asc = ascending;
        List<String> after = more ? cursor : null;
        boolean defaultOrder = sortField == null || ("lastHeight".equals(sortField) && !asc);
        int size = FreerApplication.DEFAULT_PAGE_SIZE;
        new Thread(() -> {
            ChainPage<Work> page = WorkManager.page(kind, chainTab, fid, query, field, sortField, asc, after, size);
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (page == null) {
                    deliverFailed(gen, getString(R.string.images_load_failed));
                    return;
                }
                cursor = page.last;
                List<Work> listed = !more && query == null && defaultOrder && chainTab == WorkManager.Tab.MINE
                        ? WorkManager.withRecent(kind, fid, page.rows) : page.rows;
                List<Row> out = new ArrayList<>();
                for (Work work : listed) out.add(new Row(work, null, null, null));
                deliver(gen, out, more, page.served >= size && page.last != null);
            });
        }).start();
    }

    /** Following, Favorites or Drafts, from this phone — and for the first two, then from the chain. */
    private void loadLocal(int gen) {
        TabSpec requestTab = tab;
        boolean sync = (requestTab == FOLLOWING && !followingSynced)
                || (requestTab == FAVORITES && !favoritesSynced);
        new Thread(() -> {
            List<Row> local = localRows(requestTab);
            int unread = new WorkStore(fid).unreadCount(kind);
            runOnUiThread(() -> {
                if (gen != generation) return;
                showLocal(gen, requestTab, local, unread, sync);
            });
            if (!sync) return;
            boolean failed;
            if (requestTab == FAVORITES) {
                failed = !FavoriteSync.refresh(fid, FavoriteKind.of(kind));
            } else {
                failed = WorkFollowing.sync(this, fid, kind) < 0;
            }
            List<Row> synced = localRows(requestTab);
            int unreadAfter = new WorkStore(fid).unreadCount(kind);
            runOnUiThread(() -> {
                if (requestTab == FAVORITES) favoritesSynced = true; else followingSynced = true;
                if (gen != generation) return;
                if (failed) ToastUtils.makeText(this, requestTab == FAVORITES
                        ? R.string.favorites_refresh_failed : R.string.work_following_failed);
                showLocal(gen, requestTab, synced, unreadAfter, false);
            });
        }).start();
    }

    private void showLocal(int gen, TabSpec requestTab, List<Row> local, int unread, boolean stillSyncing) {
        setFollowingLabel(unread);
        readAllButton.setVisibility(requestTab == FOLLOWING && unread > 0 ? View.VISIBLE : View.GONE);
        deliver(gen, local, false, false);
        if (stillSyncing) refresh.setRefreshing(true);
    }

    private List<Row> localRows(TabSpec requestTab) {
        WorkStore store = new WorkStore(fid);
        List<Row> out = new ArrayList<>();
        if (requestTab == FOLLOWING) {
            for (WorkStore.FollowedWork row : store.followed(kind)) out.add(new Row(row.getWork(), row, null, null));
        } else if (requestTab == FAVORITES) {
            for (FavoriteStore.FavoriteItem item : new FavoriteStore(fid).list(FavoriteKind.of(kind))) {
                Work work = item.record(Work.class);
                if (work == null) {
                    work = new Work();
                    work.setId(item.getItemId());
                }
                out.add(new Row(work, null, null, item));
            }
        } else {
            for (WorkStore.PublishDraft draft : store.drafts(kind)) out.add(new Row(draft.getWork(), null, draft, null));
        }
        return out;
    }

    private void setFollowingLabel(int unread) {
        if (pick || tabs.getTabCount() == 0) return;
        com.google.android.material.tabs.TabLayout.Tab following = tabs.getTabAt(0);
        if (following == null) return;
        String label = getString(R.string.work_tab_following);
        following.setText(unread > 0 ? String.format(Locale.ROOT, "%s (%d)", label, unread) : label);
    }

    @Override
    protected void onFavoritesReordered(List<Row> order) {
        List<String> ids = new ArrayList<>();
        for (Row row : order) if (row.favorite != null) ids.add(row.favorite.getItemId());
        new Thread(() -> new FavoriteStore(fid).reorder(FavoriteKind.of(kind), ids)).start();
    }

    @Override
    protected String emptyText() {
        if (tab == FOLLOWING) return getString(R.string.work_empty_following);
        if (tab == FAVORITES) return getString(R.string.favorites_empty_work);
        if (tab == MINE) return getString(kind.emptyMine);
        if (tab == DISCOVER) return getString(kind.emptyDiscover);
        if (tab == DELETED) return getString(kind.emptyDeleted);
        return getString(R.string.work_empty_drafts);
    }

    @Override
    protected boolean matches(Row row, String needle, int fieldIndex) {
        Work work = row.work;
        if (work == null) return false;
        WorkManager.SearchField field = fieldIndex >= 0 && fieldIndex < fields.size() ? fields.get(fieldIndex) : null;
        if (field != null) {
            switch (field) {
                case TITLE: return hit(work.getTitle(), needle);
                case SUMMARY: return hit(work.getSummary(), needle);
                case PUBLISHER: return hit(work.getPublisher(), needle);
                case AUTHORS: return work.getAuthors() != null && hit(String.join(" ", work.getAuthors()), needle);
                case TYPE: return hit(work.getType(), needle);
                case LANG: return hit(work.getLang(), needle);
                case ID: return hit(work.getId(), needle);
            }
        }
        return hit(work.getTitle(), needle) || hit(work.getSummary(), needle) || hit(work.getPublisher(), needle)
                || hit(work.getId(), needle) || hit(work.getType(), needle) || hit(work.getLang(), needle)
                || hit(work.getDid(), needle)
                || (work.getAuthors() != null && hit(String.join(" ", work.getAuthors()), needle));
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    // ---- rows ----

    @Override
    protected void bindRow(RowViews v, Row row) {
        Work work = row.work;
        v.title.setText(work.getTitle() == null || work.getTitle().isEmpty()
                ? getString(R.string.image_untitled) : work.getTitle());
        v.title.setTypeface(null, row.followed != null && row.followed.isUnread()
                ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        v.summary.setText(work.getSummary() == null ? "" : work.getSummary());
        v.summary.setVisibility(work.getSummary() == null || work.getSummary().isEmpty() ? View.GONE : View.VISIBLE);

        StringBuilder line = new StringBuilder();
        if (row.followed != null) {
            if (row.followed.isUnread()) line.append("● ");
            line.append(changeLabel(row.followed)).append(" · ");
        }
        if (row.draft != null) line.append(getString(R.string.work_draft_chip)).append(" · ");
        if (row.favorite != null && row.favorite.isMissing()) {
            line.append(getString(R.string.favorites_not_found)).append(" · ");
        } else if (row.favorite != null && Boolean.TRUE.equals(work.getDeleted())) {
            line.append(getString(R.string.work_change_deleted)).append(" · ");
        }
        if (tab != MINE && tab != DELETED && tab != DRAFTS && work.getPublisher() != null) {
            line.append(shortId(work.getPublisher())).append(" · ");
        }
        if (kind.hasType() && work.getType() != null && !work.getType().isEmpty()) {
            line.append(work.getType()).append(" · ");
        }
        if (row.draft == null) {
            if (work.getVer() != null) line.append("v").append(work.getVer()).append(" · ");
            line.append(shortId(work.getId()));
            // CDD and rating last, as on a Construct (protocol) card: the line is one line cut in
            // the middle, so the end is what always shows. A draft has neither yet.
            line.append(" · ").append(getString(R.string.sort_cdd)).append(' ').append(formatNumber(work.gettCdd()));
            Float rate = work.gettRate();
            line.append(String.format(Locale.ROOT, " · ★%.1f", rate == null ? 0f : rate));
        } else if (row.draft.getFileName() != null) {
            line.append(row.draft.getFileName());
        } else if (line.length() >= 3) {
            line.setLength(line.length() - 3);
        }
        v.meta.setText(line);

        ImageView thumb = v.thumb;
        thumb.setImageResource(kind.icon);
        thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        String tag = String.valueOf(work.getId());
        thumb.setTag(tag);
        int sizePx = dp(56);
        // Other people's pictures are fetched when their thumbnail is tapped, not for a whole list;
        // favorites are few and chosen, so theirs are fetched too.
        boolean download = tab == MINE || tab == DELETED || tab == DRAFTS || tab == FAVORITES;
        TokenLogoManager.Callback show = bitmap -> {
            if (bitmap != null && tag.equals(thumb.getTag())) {
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setImageBitmap(bitmap);
            }
        };
        if (kind == WorkKind.IMAGE) {
            if (row.draft == null) TokenLogoManager.getInstance(this).loadImage(work, sizePx, download, show);
        } else if (work.getCover() != null) {
            TokenLogoManager.getInstance(this).loadCover(work.getCover(), sizePx, download, show);
        }

        // A published work's thumbnail opens its content on the viewer (a Video or Sound plays,
        // with a ▶ to say so; a Text has a document badge); the rest of the row opens its detail page.
        if (row.draft == null && !pick && !selecting && WorkViewerActivity.validDid(work.getDid())) {
            thumb.setOnClickListener(x -> viewWork(row));
            if (kind.plays()) {
                v.play.setVisibility(View.VISIBLE);
                v.play.setOnClickListener(x -> viewWork(row));
            } else if (kind == WorkKind.TEXT) {
                v.badge.setImageResource(R.drawable.ic_article);
                v.badge.setImageTintList(android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE));
                v.badge.setContentDescription(getString(R.string.work_read));
                v.badge.setVisibility(View.VISIBLE);
            }
        }

        // Rate and Remarks straight from the card, for a work on chain. Rule 13 of FEIP21/24/25:
        // the publisher's own rating is ignored, so it is not offered on their own work.
        boolean onChain = !pick && !selecting && row.draft == null && work.getId() != null
                && !(row.favorite != null && row.favorite.isMissing());
        if (onChain && fid != null && !WorkManager.isOwner(work, fid) && !Boolean.TRUE.equals(work.getDeleted())) {
            v.rate.setVisibility(View.VISIBLE);
            v.rate.setImageResource(R.drawable.ic_good);
            v.rate.setContentDescription(getString(R.string.work_rate));
            v.rate.setOnClickListener(x -> startActivity(new Intent(this, com.fc.freer.home.RateActivity.class)
                    .putExtra(com.fc.freer.home.RateActivity.EXTRA_WORK_JSON, JsonUtils.toJson(work))
                    .putExtra(WorkKind.EXTRA, kind.name())));
        }
        if (onChain) {
            v.remark.setVisibility(View.VISIBLE);
            v.remark.setOnClickListener(x -> RemarkThreadActivity.open(this, work.getId(), work.getTitle(), null));
        }

        // A bookmark on every published row but the Favorites tab's own, which has the drag
        // handle there instead.
        boolean bookmark = !pick && !selecting && row.draft == null && row.favorite == null;
        FavoriteButtons.bind(v.favorite, bookmark ? FavoriteKind.of(kind) : null, work.getId(), null, work);
    }

    private String changeLabel(WorkStore.FollowedWork followed) {
        switch (followed.change()) {
            case UPDATED: return getString(R.string.work_change_updated);
            case DELETED: return getString(R.string.work_change_deleted);
            case NEW:
            default: return getString(R.string.work_change_new);
        }
    }

    @Override
    protected void openRow(Row row) {
        if (row.draft != null) {
            publishLauncher.launch(new Intent(this, PublishWorkActivity.class)
                    .putExtra(WorkKind.EXTRA, kind.name())
                    .putExtra(PublishWorkActivity.EXTRA_DRAFT_ID, row.draft.getId()));
            return;
        }
        if (pick) {
            finishWith(row.work.getId());
            return;
        }
        markRead(row);
        Intent intent = new Intent(this, WorkDetailActivity.class);
        intent.putExtra(WorkKind.EXTRA, kind.name());
        intent.putExtra(WorkDetailActivity.EXTRA_WORK, JsonUtils.toJson(row.work));
        detailLauncher.launch(intent);
    }

    /** Opens a published row's content on the viewer, downloading it if need be. */
    @Override
    protected void onDestroy() {
        TokenLogoManager.getInstance(this).removeArrivalListener(pictureArrived);
        super.onDestroy();
    }

    private void viewWork(Row row) {
        markRead(row);
        viewerLauncher.launch(WorkViewerActivity.intent(this, kind, row.work));
    }

    private void markRead(Row row) {
        if (row.followed != null && row.followed.isUnread()) {
            String id = row.work.getId();
            new Thread(() -> new WorkStore(fid).markRead(kind, id)).start();
        }
    }

    // ---- batch actions ----

    private void addFavorites(List<Row> targets) {
        FavoriteStore store = new FavoriteStore(fid);
        int added = 0;
        boolean full = false;
        for (int i = targets.size() - 1; i >= 0; i--) {
            Work work = targets.get(i).work;
            FavoriteStore.AddResult result = store.add(FavoriteKind.of(kind), work.getId(), work);
            if (result == FavoriteStore.AddResult.ADDED) added++;
            if (result == FavoriteStore.AddResult.FULL) full = true;
        }
        ToastUtils.makeText(this, full ? getString(R.string.favorites_full, FavoriteStore.MAX_PER_KIND)
                : getString(R.string.favorites_added_count, added));
        endSelection();
    }

    private void removeFavorites(List<Row> targets) {
        FavoriteStore store = new FavoriteStore(fid);
        for (Row row : targets) store.remove(FavoriteKind.of(kind), row.work.getId());
        ToastUtils.makeText(this, R.string.favorites_removed);
        endSelection();
        reload();
    }

    private void discardDrafts(List<Row> targets) {
        new AlertDialog.Builder(this)
                .setMessage(R.string.work_discard_draft_confirm)
                .setPositiveButton(R.string.delete, (d, w) -> new Thread(() -> {
                    WorkStore store = new WorkStore(fid);
                    for (Row row : targets) store.removeDraft(row.draft.getId());
                    runOnUiThread(() -> {
                        endSelection();
                        reload();
                    });
                }).start())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmSetDeleted(List<Row> targets, boolean delete) {
        new AlertDialog.Builder(this)
                .setMessage(targets.size() == 1 ? getString(kind.deleteConfirm)
                        : getString(R.string.work_delete_many_confirm, targets.size()))
                .setPositiveButton(R.string.delete, (d, w) -> setDeleted(targets, delete))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Deletes or recovers {@code targets} in one carve — one miner fee for the batch. */
    private void setDeleted(List<Row> targets, boolean delete) {
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (keyInfo == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            return;
        }
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(keyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(this, R.string.failed_to_get_private_key);
            return;
        }
        List<String> ids = new ArrayList<>();
        for (Row row : targets) ids.add(row.work.getId());
        String json = delete ? WorkManager.deleteJson(kind, ids) : WorkManager.recoverJson(kind, ids);
        if (!WorkManager.fitsOpReturn(json)) {
            ToastUtils.makeText(this, R.string.work_batch_too_large);
            return;
        }
        new Thread(() -> WorkManager.carve(this, keyInfo.getId(), prikey, json, new WorkManager.CarveCallback() {
            @Override
            public void onCarved(String txId) {
                ToastUtils.makeText(WorksActivity.this, delete ? kind.deletedDone : kind.recoveredDone);
                endSelection();
                reload();
            }

            @Override
            public void onFailed(String message) {
                ToastUtils.makeText(WorksActivity.this, getString(R.string.image_carve_failed) + ": " + message);
            }
        })).start();
    }

    private void finishWith(String workId) {
        Intent data = new Intent();
        data.putExtra(EXTRA_WORK_ID, workId);
        setResult(RESULT_OK, data);
        finish();
    }
}

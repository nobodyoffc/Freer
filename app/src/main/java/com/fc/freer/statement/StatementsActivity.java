package com.fc.freer.statement;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.feipData.Statement;
import com.fc.freer.FreerApplication;
import com.fc.freer.R;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.FidManager;
import com.fc.freer.ui.DetailActivity;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * FEIP8 Statements, as on Freer Mac and iOS:
 * <ul>
 *   <li><b>Following</b> — statements by the contacts this FID follows for statements, new ones
 *   unread first, read from the chain when the page opens or is pulled down;</li>
 *   <li><b>Mine</b>, <b>Discover</b> — this FID's statements and everyone's, from the chain;</li>
 *   <li><b>Drafts</b> — statements kept only on this phone, the only form that can still change.</li>
 * </ul>
 * A carved statement can never be edited or deleted, so there is no Deleted tab and no batch
 * delete.
 */
public class StatementsActivity extends RecordListActivity<StatementsActivity.Row> {

    private static final TabSpec FOLLOWING = new TabSpec("following", R.string.work_tab_following, false);
    private static final TabSpec MINE = new TabSpec("mine", R.string.images_tab_mine, true);
    private static final TabSpec DISCOVER = new TabSpec("discover", R.string.images_tab_discover, true);
    private static final TabSpec DRAFTS = new TabSpec("drafts", R.string.work_tab_drafts, false);

    /** One list row: a chain statement, a followed one, or a draft. */
    static final class Row {
        final Statement statement;
        final StatementStore.FollowedStatement followed;
        final StatementStore.StatementDraft draft;

        Row(Statement statement, StatementStore.FollowedStatement followed, StatementStore.StatementDraft draft) {
            this.statement = statement;
            this.followed = followed;
            this.draft = draft;
        }
    }

    private String fid;
    /** Following is read from the chain once per visit; pulling down reads again. */
    private boolean followingSynced;
    private ImageButton readAllButton;
    private ActivityResultLauncher<Intent> composeLauncher;

    @Override
    protected String getActivityTitle() {
        return getString(R.string.statements_title);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        fid = FidManager.getInstance().getLiveFid();
        composeLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                result -> reload());
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (fid == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            finish();
            return;
        }
        refresh.setOnRefreshListener(() -> {
            if (tab == FOLLOWING) followingSynced = false;
            reload();
        });
        reload();
    }

    // ---- what this list is ----

    @Override
    protected List<TabSpec> tabs() {
        return Arrays.asList(FOLLOWING, MINE, DISCOVER, DRAFTS);
    }

    @Override
    protected TabSpec initialTab() {
        return FOLLOWING;
    }

    @Override
    protected List<SortSpec<Row>> sorts(TabSpec t) {
        List<SortSpec<Row>> out = new ArrayList<>();
        Comparator<Row> byTitle = (a, b) -> compareText(StatementManager.label(a.statement),
                StatementManager.label(b.statement));
        if (t == DRAFTS) {
            out.add(new SortSpec<>("saved", R.string.sort_saved, null, null, false));
            out.add(new SortSpec<>("title", R.string.sort_title, null, byTitle, true));
            return out;
        }
        if (t == FOLLOWING) out.add(new SortSpec<>("default", R.string.sort_default, null, null, false));
        out.add(new SortSpec<>("created", R.string.sort_created, "birthHeight",
                (a, b) -> compareNumber(a.statement.getBirthHeight(), b.statement.getBirthHeight()), false));
        // Title is full text in the index, which cannot sort by it: loaded rows only.
        out.add(new SortSpec<>("title", R.string.sort_title, null, byTitle, true));
        out.add(new SortSpec<>("publisher", R.string.sort_publisher, "publisher",
                (a, b) -> compareText(a.statement.getPublisher(), b.statement.getPublisher()), true));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        List<String> labels = new ArrayList<>();
        for (StatementManager.SearchField f : StatementManager.SearchField.values()) labels.add(getString(fieldLabel(f)));
        return labels;
    }

    private static int fieldLabel(StatementManager.SearchField field) {
        switch (field) {
            case TITLE: return R.string.image_field_title;
            case CONTENT: return R.string.statement_field_content;
            case PUBLISHER: return R.string.image_field_publisher;
            case ID:
            default: return R.string.work_search_field_id;
        }
    }

    @Override
    protected String idOf(Row row) {
        return row.draft != null ? "draft:" + row.draft.getId() : String.valueOf(row.statement.getId());
    }

    @Override
    protected boolean canSelect() {
        return tab == DRAFTS && super.canSelect();
    }

    @Override
    protected List<BatchAction<Row>> batchActions() {
        List<BatchAction<Row>> out = new ArrayList<>();
        if (tab == DRAFTS) out.add(new BatchAction<>(R.string.discard, null, this::discardDrafts));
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
            new StatementStore(fid).markAllRead();
            runOnUiThread(this::reload);
        }).start());
        ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
        select.setOnClickListener(v -> {
            if (tab != DRAFTS) {
                ToastUtils.makeText(this, R.string.statement_select_drafts_only);
                return;
            }
            toggleSelection();
        });
        ImageButton create = bottomButton(R.drawable.ic_plus, R.string.statement_publish);
        create.setOnClickListener(v -> composeLauncher.launch(new Intent(this, ComposeStatementActivity.class)));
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
        StatementManager.Tab chainTab = tab == MINE ? StatementManager.Tab.MINE : StatementManager.Tab.DISCOVER;
        String query = chainQuery;
        StatementManager.SearchField[] fields = StatementManager.SearchField.values();
        StatementManager.SearchField field = chainField >= 0 && chainField < fields.length ? fields[chainField] : null;
        String sortField = chainSortField();
        boolean asc = ascending;
        List<String> after = more ? cursor : null;
        int size = FreerApplication.DEFAULT_PAGE_SIZE;
        new Thread(() -> {
            ChainPage<Statement> page = StatementManager.page(chainTab, fid, query, field, sortField, asc, after, size);
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (page == null) {
                    deliverFailed(gen, getString(R.string.statements_load_failed));
                    return;
                }
                cursor = page.last;
                List<Row> out = new ArrayList<>();
                for (Statement s : page.rows) out.add(new Row(s, null, null));
                deliver(gen, out, more, page.served >= size && page.last != null);
            });
        }).start();
    }

    /** Following or Drafts, from this phone — and for Following, then from the chain. */
    private void loadLocal(int gen) {
        TabSpec requestTab = tab;
        boolean sync = requestTab == FOLLOWING && !followingSynced;
        new Thread(() -> {
            List<Row> local = localRows(requestTab);
            int unread = new StatementStore(fid).unreadCount();
            runOnUiThread(() -> {
                if (gen != generation) return;
                showLocal(requestTab, gen, local, unread, sync);
            });
            if (!sync) return;
            boolean failed = StatementFollowing.sync(this, fid) < 0;
            List<Row> synced = localRows(requestTab);
            int unreadAfter = new StatementStore(fid).unreadCount();
            runOnUiThread(() -> {
                followingSynced = true;
                if (gen != generation) return;
                if (failed) ToastUtils.makeText(this, R.string.work_following_failed);
                showLocal(requestTab, gen, synced, unreadAfter, false);
            });
        }).start();
    }

    private void showLocal(TabSpec requestTab, int gen, List<Row> local, int unread, boolean stillSyncing) {
        setFollowingLabel(unread);
        readAllButton.setVisibility(requestTab == FOLLOWING && unread > 0 ? View.VISIBLE : View.GONE);
        deliver(gen, local, false, false);
        if (stillSyncing) refresh.setRefreshing(true);
    }

    private List<Row> localRows(TabSpec requestTab) {
        StatementStore store = new StatementStore(fid);
        List<Row> out = new ArrayList<>();
        if (requestTab == FOLLOWING) {
            for (StatementStore.FollowedStatement row : store.followed()) out.add(new Row(row.getStatement(), row, null));
        } else {
            for (StatementStore.StatementDraft d : store.drafts()) out.add(new Row(d.asStatement(), null, d));
        }
        return out;
    }

    private void setFollowingLabel(int unread) {
        if (tabs.getTabCount() == 0) return;
        com.google.android.material.tabs.TabLayout.Tab following = tabs.getTabAt(0);
        if (following == null) return;
        String label = getString(R.string.work_tab_following);
        following.setText(unread > 0 ? String.format(Locale.ROOT, "%s (%d)", label, unread) : label);
    }

    @Override
    protected String emptyText() {
        if (tab == FOLLOWING) return getString(R.string.statements_empty_following);
        if (tab == MINE) return getString(R.string.statements_empty_mine);
        if (tab == DISCOVER) return getString(R.string.statements_empty_discover);
        return getString(R.string.statements_empty_drafts);
    }

    @Override
    protected boolean matches(Row row, String needle, int fieldIndex) {
        Statement s = row.statement;
        if (s == null) return false;
        StatementManager.SearchField[] fields = StatementManager.SearchField.values();
        StatementManager.SearchField field = fieldIndex >= 0 && fieldIndex < fields.length ? fields[fieldIndex] : null;
        if (field != null) {
            switch (field) {
                case TITLE: return hit(s.getTitle(), needle);
                case CONTENT: return hit(s.getContent(), needle);
                case PUBLISHER: return hit(s.getPublisher(), needle);
                case ID: return hit(s.getId(), needle);
            }
        }
        return hit(s.getTitle(), needle) || hit(s.getContent(), needle) || hit(s.getPublisher(), needle)
                || hit(s.getId(), needle);
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    // ---- rows ----

    @Override
    protected void bindRow(RowViews v, Row row) {
        Statement s = row.statement;
        v.title.setText(StatementManager.label(s));
        v.title.setTypeface(null, row.followed != null && row.followed.isUnread()
                ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        boolean titled = s.getTitle() != null && !s.getTitle().trim().isEmpty();
        String body = titled && s.getContent() != null ? s.getContent().trim() : "";
        v.summary.setText(body);
        v.summary.setVisibility(body.isEmpty() ? View.GONE : View.VISIBLE);

        StringBuilder line = new StringBuilder();
        if (row.followed != null) {
            if (row.followed.isUnread()) line.append("● ");
            line.append(getString(R.string.work_change_new)).append(" · ");
        }
        if (row.draft != null) {
            line.append(getString(R.string.work_draft_chip));
        } else {
            if (tab != MINE && s.getPublisher() != null) line.append(shortId(s.getPublisher())).append(" · ");
            if (s.getBirthTime() != null) {
                line.append(android.text.format.DateFormat.getDateFormat(this)
                        .format(new java.util.Date(s.getBirthTime() * 1000L))).append(" · ");
            }
            line.append(shortId(s.getId()));
        }
        v.meta.setText(line);

        ImageView thumb = v.thumb;
        thumb.setImageResource(R.drawable.ic_statement);
        thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);

        // The thumbnail reads the statement in full, as a Text's does; the rest of the row opens
        // its details (or, for a draft, the draft).
        if (row.draft == null && !selecting && hasText(s)) {
            v.badge.setImageResource(R.drawable.ic_article);
            v.badge.setImageTintList(android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE));
            v.badge.setContentDescription(getString(R.string.statement_read));
            v.badge.setVisibility(View.VISIBLE);
            thumb.setOnClickListener(x -> read(row));
            v.badge.setOnClickListener(x -> read(row));
        }
    }

    private static boolean hasText(Statement s) {
        return (s.getTitle() != null && !s.getTitle().trim().isEmpty())
                || (s.getContent() != null && !s.getContent().trim().isEmpty());
    }

    /** The statement's title and full text, selectable, in a scrolling dialog. */
    private void read(Row row) {
        markRead(row);
        Statement s = row.statement;
        android.widget.TextView text = new android.widget.TextView(this);
        text.setText(s.getContent() == null ? "" : s.getContent().trim());
        text.setTextIsSelectable(true);
        text.setTextSize(16);
        text.setLineSpacing(0, 1.2f);
        int pad = dp(20);
        text.setPadding(pad, dp(8), pad, pad);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(text);
        String title = s.getTitle() != null && !s.getTitle().trim().isEmpty()
                ? s.getTitle().trim() : getString(R.string.menu_statement);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener(d -> { if (tab == FOLLOWING) reload(); })
                .show();
    }

    private void markRead(Row row) {
        if (row.followed != null && row.followed.isUnread()) {
            String id = row.statement.getId();
            row.followed.setUnread(false);
            new Thread(() -> new StatementStore(fid).markRead(id)).start();
        }
    }

    @Override
    protected void openRow(Row row) {
        if (row.draft != null) {
            composeLauncher.launch(new Intent(this, ComposeStatementActivity.class)
                    .putExtra(ComposeStatementActivity.EXTRA_DRAFT_ID, row.draft.getId()));
            return;
        }
        markRead(row);
        startActivity(new Intent(this, DetailActivity.class)
                .putExtra(DetailActivity.EXTRA_ENTITY_JSON, row.statement.toJson())
                .putExtra(DetailActivity.EXTRA_ENTITY_CLASS, Statement.class.getName()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from a statement read in Following: its bold goes.
        if (tab == FOLLOWING && followingSynced) reload();
    }

    // ---- batch actions ----

    private void discardDrafts(List<Row> targets) {
        new AlertDialog.Builder(this)
                .setMessage(R.string.statement_discard_draft_confirm)
                .setPositiveButton(R.string.discard, (d, w) -> new Thread(() -> {
                    StatementStore store = new StatementStore(fid);
                    for (Row row : targets) store.removeDraft(row.draft.getId());
                    runOnUiThread(() -> {
                        endSelection();
                        reload();
                    });
                }).start())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}

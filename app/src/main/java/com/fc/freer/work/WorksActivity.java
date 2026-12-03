package com.fc.freer.work;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.FreerApplication;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteButtons;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.favorite.FavoriteReorder;
import com.fc.freer.favorite.FavoriteStore;
import com.fc.freer.favorite.FavoriteSync;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.TokenLogoManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Published Texts, Images or Videos ({@link WorkKind#EXTRA}), as on Freer Mac and iOS:
 * <ul>
 *   <li><b>Following</b> — works by the contacts this FID follows ("See writings"), new and
 *   changed ones unread first;</li>
 *   <li><b>Favorites</b> — works this FID chose to keep, in its own order (FAVORITES_SPEC.md);</li>
 *   <li><b>Mine</b>, <b>Discover</b>, <b>Deleted</b> — this FID's works, everyone's, this FID's
 *   deleted ones, read from the chain;</li>
 *   <li><b>Drafts</b> — works kept only on this phone, not yet uploaded or carved.</li>
 * </ul>
 * The search box filters the rows on screen as it is typed; its search button takes the query to
 * the chain index, within the tab's scope. With {@link #EXTRA_PICK} only Mine is listed and the
 * chosen id is returned, for a field that names a work (a token's logo, a work's cover).
 */
public class WorksActivity extends BaseCryptoActivity {
    public static final String EXTRA_PICK = "pick";
    public static final String EXTRA_WORK_ID = "work_id";

    private enum Tab {
        FOLLOWING(R.string.work_tab_following, null),
        FAVORITES(R.string.favorites_tab, null),
        MINE(R.string.images_tab_mine, WorkManager.Tab.MINE),
        DISCOVER(R.string.images_tab_discover, WorkManager.Tab.DISCOVER),
        DELETED(R.string.images_tab_deleted, WorkManager.Tab.DELETED),
        DRAFTS(R.string.work_tab_drafts, null);

        final int label;
        final WorkManager.Tab chain;

        Tab(int label, WorkManager.Tab chain) {
            this.label = label;
            this.chain = chain;
        }
    }

    /** One list row: a chain record, a followed one, a favorite, or a draft. */
    private static final class Row {
        final Work work;
        final WorkStore.FollowedWork followed;
        final WorkStore.PublishDraft draft;
        FavoriteStore.FavoriteItem favorite;

        Row(Work work, WorkStore.FollowedWork followed, WorkStore.PublishDraft draft) {
            this.work = work;
            this.followed = followed;
            this.draft = draft;
        }
    }

    private WorkKind kind;
    private boolean pick;
    private String fid;
    private Tab tab = Tab.FOLLOWING;
    private final List<Row> rows = new ArrayList<>();
    private final List<Row> shown = new ArrayList<>();
    private boolean hasMore;
    private boolean loading;
    private int generation;
    /** Where the next chain page starts: the last row the server returned. */
    private Work pageAfter;
    /** The query the chain was searched for, while its results are listed. */
    private String chainQuery;
    private WorkManager.SearchField chainField;
    /** Following is read from the chain once per visit; pulling down reads it again. */
    private boolean followingSynced;
    /** Favorites are read again from the chain once per visit too. */
    private boolean favoritesSynced;
    private FavoriteReorder reorder;

    private SwipeRefreshLayout refresh;
    private TextView empty;
    private TabLayout tabs;
    private EditText searchInput;
    private Spinner searchField;
    private TextView searchChip;
    private Adapter adapter;
    private List<WorkManager.SearchField> fields;

    private ActivityResultLauncher<Intent> publishLauncher;
    private ActivityResultLauncher<Intent> detailLauncher;

    /** Opens the list of {@code kind}. */
    public static Intent intent(Context context, WorkKind kind) {
        return new Intent(context, WorksActivity.class).putExtra(WorkKind.EXTRA, kind.name());
    }

    /** Opens {@code kind}'s Mine to choose one; the id comes back as {@link #EXTRA_WORK_ID}. */
    public static Intent pickIntent(Context context, WorkKind kind) {
        return intent(context, kind).putExtra(EXTRA_PICK, true);
    }

    @Override
    protected int getLayoutId() {
        return R.layout.activity_works;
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
        if (pick) tab = Tab.MINE;
        publishLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK) {
                if (tab == Tab.DRAFTS) reload();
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
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        fid = FidManager.getInstance().getLiveFid();
        if (fid == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            finish();
            return;
        }
        reload();
    }

    @Override
    protected void initializeViews() {
        refresh = findViewById(R.id.work_refresh);
        empty = findViewById(R.id.work_empty);
        RecyclerView list = findViewById(R.id.work_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);
        reorder = new FavoriteReorder(list, new FavoriteReorder.Host() {
            @Override public List<?> shownRows() { return shown; }
            @Override public boolean canReorder() { return tab == Tab.FAVORITES && filterText().isEmpty(); }
            @Override public void onReordered() { saveFavoriteOrder(); }
        });
        refresh.setOnRefreshListener(() -> {
            if (tab == Tab.FOLLOWING) followingSynced = false;
            if (tab == Tab.FAVORITES) favoritesSynced = false;
            reload();
        });

        tabs = findViewById(R.id.work_tabs);
        if (pick) {
            tabs.setVisibility(View.GONE);
        } else {
            for (Tab t : Tab.values()) tabs.addTab(tabs.newTab().setText(t.label));
            tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
                @Override public void onTabSelected(TabLayout.Tab t) {
                    tab = Tab.values()[t.getPosition()];
                    chainQuery = null;
                    reload();
                }
                @Override public void onTabUnselected(TabLayout.Tab t) {}
                @Override public void onTabReselected(TabLayout.Tab t) {
                    if (tab == Tab.FOLLOWING) followingSynced = false;
                    if (tab == Tab.FAVORITES) favoritesSynced = false;
                    reload();
                }
            });
        }

        searchInput = findViewById(R.id.work_search_input);
        searchField = findViewById(R.id.work_search_field);
        searchChip = findViewById(R.id.work_search_chip);
        fields = WorkManager.SearchField.of(kind);
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.work_search_all_fields));
        for (WorkManager.SearchField f : fields) labels.add(getString(fieldLabel(f)));
        ArrayAdapter<String> fieldAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        fieldAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        searchField.setAdapter(fieldAdapter);
        searchField.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                applyFilter();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return false;
            searchChain();
            return true;
        });
        searchChip.setOnClickListener(v -> {
            chainQuery = null;
            reload();
        });
    }

    @Override
    protected void setupButtons() {
        ImageButton create = findViewById(R.id.work_create_button);
        create.setContentDescription(getString(kind.publishTitle));
        create.setOnClickListener(v -> publishLauncher.launch(
                new Intent(this, PublishWorkActivity.class).putExtra(WorkKind.EXTRA, kind.name())));
        findViewById(R.id.work_search_button).setOnClickListener(v -> searchChain());
        findViewById(R.id.work_read_all_button).setOnClickListener(v -> new Thread(() -> {
            new WorkStore(fid).markAllRead(kind);
            runOnUiThread(this::reload);
        }).start());
        findViewById(R.id.back_button).setOnClickListener(v -> finish());
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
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

    /** The field the spinner names, or null for all of them. */
    private WorkManager.SearchField selectedField() {
        int position = searchField.getSelectedItemPosition();
        return position <= 0 || position > fields.size() ? null : fields.get(position - 1);
    }

    // ---- loading ----

    private void reload() {
        if (fid == null) return;
        generation++;
        rows.clear();
        hasMore = false;
        loading = false;
        pageAfter = null;
        findViewById(R.id.work_read_all_button).setVisibility(View.GONE);
        findViewById(R.id.work_search_button).setVisibility(tab.chain != null ? View.VISIBLE : View.GONE);
        if (chainQuery != null) {
            searchChip.setText(getString(R.string.work_search_chip, chainQuery));
            searchChip.setVisibility(View.VISIBLE);
        } else {
            searchChip.setVisibility(View.GONE);
        }
        if (tab.chain != null) {
            loadPage();
        } else {
            loadLocal();
        }
        // After the load has started, so an empty list reads as loading rather than as empty.
        applyFilter();
    }

    /** Following, Favorites or Drafts, from this phone — and for the first two, then from the chain. */
    private void loadLocal() {
        int requestGeneration = generation;
        Tab requestTab = tab;
        boolean sync = (requestTab == Tab.FOLLOWING && !followingSynced)
                || (requestTab == Tab.FAVORITES && !favoritesSynced);
        refresh.setRefreshing(true);
        new Thread(() -> {
            List<Row> local = localRows(requestTab);
            int unread = new WorkStore(fid).unreadCount(kind);
            runOnUiThread(() -> {
                if (isFinishing() || requestGeneration != generation) return;
                showLocal(requestTab, local, unread);
                refresh.setRefreshing(sync);
            });
            if (!sync) return;
            boolean failed;
            if (requestTab == Tab.FAVORITES) {
                failed = !FavoriteSync.refresh(fid, FavoriteKind.of(kind));
            } else {
                failed = WorkFollowing.sync(this, fid, kind) < 0;
            }
            List<Row> synced = localRows(requestTab);
            int unreadAfter = new WorkStore(fid).unreadCount(kind);
            runOnUiThread(() -> {
                if (requestTab == Tab.FAVORITES) favoritesSynced = true; else followingSynced = true;
                if (isFinishing() || requestGeneration != generation) return;
                refresh.setRefreshing(false);
                if (failed) ToastUtils.makeText(this, requestTab == Tab.FAVORITES
                        ? R.string.favorites_refresh_failed : R.string.work_following_failed);
                showLocal(requestTab, synced, unreadAfter);
            });
        }).start();
    }

    private List<Row> localRows(Tab requestTab) {
        WorkStore store = new WorkStore(fid);
        List<Row> out = new ArrayList<>();
        if (requestTab == Tab.FOLLOWING) {
            for (WorkStore.FollowedWork row : store.followed(kind)) out.add(new Row(row.getWork(), row, null));
        } else if (requestTab == Tab.FAVORITES) {
            for (FavoriteStore.FavoriteItem item : new FavoriteStore(fid).list(FavoriteKind.of(kind))) {
                Work work = item.record(Work.class);
                if (work == null) {
                    work = new Work();
                    work.setId(item.getItemId());
                }
                Row row = new Row(work, null, null);
                row.favorite = item;
                out.add(row);
            }
        } else {
            for (WorkStore.PublishDraft draft : store.drafts(kind)) out.add(new Row(draft.getWork(), null, draft));
        }
        return out;
    }

    private void showLocal(Tab requestTab, List<Row> local, int unread) {
        rows.clear();
        rows.addAll(local);
        hasMore = false;
        setFollowingLabel(unread);
        findViewById(R.id.work_read_all_button).setVisibility(
                requestTab == Tab.FOLLOWING && unread > 0 ? View.VISIBLE : View.GONE);
        applyFilter();
    }

    private void setFollowingLabel(int unread) {
        if (pick || tabs.getTabCount() == 0) return;
        TabLayout.Tab following = tabs.getTabAt(Tab.FOLLOWING.ordinal());
        if (following == null) return;
        String label = getString(Tab.FOLLOWING.label);
        following.setText(unread > 0 ? String.format(Locale.ROOT, "%s (%d)", label, unread) : label);
    }

    private void loadPage() {
        if (loading) return;
        loading = true;
        refresh.setRefreshing(true);
        int requestGeneration = generation;
        WorkManager.Tab requestTab = tab.chain;
        Work after = pageAfter;
        boolean first = rows.isEmpty();
        String query = chainQuery;
        WorkManager.SearchField field = chainField;
        int size = FreerApplication.DEFAULT_PAGE_SIZE;
        new Thread(() -> {
            List<Work> page;
            int served;
            Work last;
            if (query != null) {
                WorkManager.PageList found = WorkManager.searchChain(kind, requestTab, fid, query, field, after, size);
                page = found;
                served = found == null ? 0 : found.serverCount;
                last = found == null ? null : found.serverLast;
            } else {
                page = WorkManager.search(kind, requestTab, fid, after, size);
                served = page == null ? 0 : page.size();
                last = page == null || page.isEmpty() ? null : page.get(page.size() - 1);
            }
            runOnUiThread(() -> {
                if (isFinishing() || requestGeneration != generation) return;
                loading = false;
                refresh.setRefreshing(false);
                if (page == null) {
                    if (rows.isEmpty()) showEmpty(getString(R.string.images_load_failed));
                    return;
                }
                hasMore = served >= size && last != null;
                if (last != null) pageAfter = last;
                List<Work> listed = first && query == null && requestTab == WorkManager.Tab.MINE
                        ? WorkManager.withRecent(kind, fid, page) : page;
                for (Work work : listed) rows.add(new Row(work, null, null));
                applyFilter();
            });
        }).start();
    }

    private void searchChain() {
        if (tab.chain == null) return;
        String query = searchInput.getText() == null ? "" : searchInput.getText().toString().trim();
        if (query.isEmpty()) return;
        hideKeyboard();
        chainQuery = query;
        chainField = selectedField();
        searchInput.setText("");
        reload();
    }

    // ---- filtering ----

    private String filterText() {
        return searchInput == null || searchInput.getText() == null ? ""
                : searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
    }

    /** The loaded rows that match the search box, typed but not yet sent to the chain. */
    private void applyFilter() {
        String text = filterText();
        WorkManager.SearchField field = searchField == null ? null : selectedField();
        shown.clear();
        for (Row row : rows) {
            if (text.isEmpty() || matches(row.work, text, field)) shown.add(row);
        }
        adapter.notifyDataSetChanged();
        if (!shown.isEmpty()) {
            empty.setVisibility(View.GONE);
        } else if (!rows.isEmpty()) {
            showEmpty(getString(tab.chain != null ? R.string.work_no_loaded_match : R.string.favorites_no_match, text));
        } else if (!loading && !refresh.isRefreshing()) {
            showEmpty(emptyText());
        } else {
            empty.setVisibility(View.GONE);
        }
    }

    private String emptyText() {
        if (chainQuery != null) return getString(R.string.work_search_none);
        switch (tab) {
            case FOLLOWING: return getString(R.string.work_empty_following);
            case FAVORITES: return getString(R.string.favorites_empty_work);
            case MINE: return getString(kind.emptyMine);
            case DISCOVER: return getString(kind.emptyDiscover);
            case DELETED: return getString(kind.emptyDeleted);
            case DRAFTS:
            default: return getString(R.string.work_empty_drafts);
        }
    }

    private static boolean matches(Work work, String needle, WorkManager.SearchField field) {
        if (work == null) return false;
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

    private void showEmpty(String text) {
        empty.setText(text);
        empty.setVisibility(View.VISIBLE);
    }

    // ---- opening ----

    private void open(Row row) {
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
        if (row.followed != null && row.followed.isUnread()) {
            String id = row.work.getId();
            new Thread(() -> new WorkStore(fid).markRead(kind, id)).start();
        }
        Intent intent = new Intent(this, WorkDetailActivity.class);
        intent.putExtra(WorkKind.EXTRA, kind.name());
        intent.putExtra(WorkDetailActivity.EXTRA_WORK, JsonUtils.toJson(row.work));
        detailLauncher.launch(intent);
    }

    private void discardDraft(Row row) {
        new AlertDialog.Builder(this)
                .setMessage(R.string.work_discard_draft_confirm)
                .setPositiveButton(R.string.delete, (d, w) -> new Thread(() -> {
                    new WorkStore(fid).removeDraft(row.draft.getId());
                    runOnUiThread(this::reload);
                }).start())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** The Favorites tab was dragged into a new order: keep it. */
    private void saveFavoriteOrder() {
        rows.clear();
        rows.addAll(shown);
        List<String> ids = new ArrayList<>();
        for (Row row : rows) if (row.favorite != null) ids.add(row.favorite.getItemId());
        new Thread(() -> new FavoriteStore(fid).reorder(FavoriteKind.of(kind), ids)).start();
    }

    private void askRemoveFavorite(Row row) {
        new AlertDialog.Builder(this)
                .setTitle(row.work.getTitle() == null || row.work.getTitle().isEmpty()
                        ? getString(R.string.image_untitled) : row.work.getTitle())
                .setItems(new CharSequence[]{getString(R.string.favorites_remove)}, (d, which) -> {
                    rows.remove(row);
                    applyFilter();
                    String id = row.favorite.getItemId();
                    new Thread(() -> new FavoriteStore(fid).remove(FavoriteKind.of(kind), id)).start();
                })
                .show();
    }

    private void finishWith(String workId) {
        Intent data = new Intent();
        data.putExtra(EXTRA_WORK_ID, workId);
        setResult(RESULT_OK, data);
        finish();
    }

    static String shortId(String id) {
        if (id == null) return "";
        return id.length() > 16 ? id.substring(0, 8) + "…" + id.substring(id.length() - 6) : id;
    }

    private String changeLabel(WorkStore.FollowedWork followed) {
        switch (followed.change()) {
            case UPDATED: return getString(R.string.work_change_updated);
            case DELETED: return getString(R.string.work_change_deleted);
            case NEW:
            default: return getString(R.string.work_change_new);
        }
    }

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int ROW = 0;
        private static final int MORE = 1;

        @Override
        public int getItemCount() {
            return shown.size() + (hasMore ? 1 : 0);
        }

        @Override
        public int getItemViewType(int position) {
            return position < shown.size() ? ROW : MORE;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == MORE) {
                Button button = new Button(parent.getContext());
                button.setText(R.string.images_load_more);
                button.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                button.setOnClickListener(v -> loadPage());
                return new RecyclerView.ViewHolder(button) {};
            }
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_work_row, parent, false);
            return new RecyclerView.ViewHolder(view) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (position >= shown.size()) return;
            Row row = shown.get(position);
            Work work = row.work;
            View view = holder.itemView;
            TextView title = view.findViewById(R.id.work_title);
            TextView summary = view.findViewById(R.id.work_summary);
            TextView meta = view.findViewById(R.id.work_meta);
            ImageView thumb = view.findViewById(R.id.work_thumb);

            title.setText(work.getTitle() == null || work.getTitle().isEmpty()
                    ? getString(R.string.image_untitled) : work.getTitle());
            title.setTypeface(null, row.followed != null && row.followed.isUnread()
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            summary.setText(work.getSummary() == null ? "" : work.getSummary());
            summary.setVisibility(work.getSummary() == null || work.getSummary().isEmpty() ? View.GONE : View.VISIBLE);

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
            if (tab != Tab.MINE && tab != Tab.DELETED && tab != Tab.DRAFTS && work.getPublisher() != null) {
                line.append(shortId(work.getPublisher())).append(" · ");
            }
            if (kind.hasType() && work.getType() != null && !work.getType().isEmpty()) {
                line.append(work.getType()).append(" · ");
            }
            if (work.gettRate() != null && work.gettCdd() != null && work.gettCdd() > 0) {
                line.append(String.format(Locale.ROOT, "★%.1f · ", work.gettRate()));
            }
            if (row.draft == null) {
                if (work.getVer() != null) line.append("v").append(work.getVer()).append(" · ");
                line.append(shortId(work.getId()));
            } else if (row.draft.getFileName() != null) {
                line.append(row.draft.getFileName());
            } else if (line.length() >= 3) {
                line.setLength(line.length() - 3);
            }
            meta.setText(line);

            thumb.setImageResource(kind.icon);
            thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            String tag = String.valueOf(work.getId());
            thumb.setTag(tag);
            int sizePx = (int) (64 * getResources().getDisplayMetrics().density);
            // Other people's pictures are fetched on their detail page, not for a whole list.
            // Favorites are few and chosen, so theirs are fetched too.
            boolean download = tab == Tab.MINE || tab == Tab.DELETED || tab == Tab.DRAFTS || tab == Tab.FAVORITES;
            TokenLogoManager.Callback show = bitmap -> {
                if (bitmap != null && tag.equals(thumb.getTag())) {
                    thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    thumb.setImageBitmap(bitmap);
                }
            };
            if (kind == WorkKind.IMAGE) {
                if (row.draft == null) TokenLogoManager.getInstance(WorksActivity.this).loadImage(work, sizePx, download, show);
            } else if (work.getCover() != null) {
                TokenLogoManager.getInstance(WorksActivity.this).loadCover(work.getCover(), sizePx, download, show);
            }
            // A bookmark on every published row but the Favorites tab's own, which has the
            // drag handle there instead.
            ImageView favorite = view.findViewById(R.id.work_favorite);
            boolean bookmark = !pick && row.draft == null && row.favorite == null;
            FavoriteButtons.bind(favorite, bookmark ? FavoriteKind.of(kind) : null, work.getId(), null, work);
            ImageView drag = view.findViewById(R.id.work_drag);
            drag.setVisibility(row.favorite != null ? View.VISIBLE : View.GONE);
            if (row.favorite != null) reorder.bindHandle(drag, holder);
            view.setOnClickListener(v -> open(row));
            if (row.draft != null) {
                view.setOnLongClickListener(v -> {
                    discardDraft(row);
                    return true;
                });
            } else if (row.favorite != null) {
                view.setOnLongClickListener(v -> {
                    askRemoveFavorite(row);
                    return true;
                });
            } else {
                view.setOnLongClickListener(null);
            }
        }
    }
}

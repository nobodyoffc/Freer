package com.fc.freer.home;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.apipData.FcQuery;
import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteButtons;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.favorite.FavoriteStore;
import com.fc.freer.favorite.FavoriteSync;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.utils.ChooseMode;
import com.fc.freer.utils.EntityChooser;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Construct lists — Apps, Services, Protocols, Codes — on the same screen as Text, Image
 * and Video ({@link RecordListActivity}):
 * <ul>
 *   <li><b>Discover</b> — everyone's live records, read from the chain;</li>
 *   <li><b>Favorites</b> — the ones this FID keeps, in its own order;</li>
 *   <li><b>Mine</b> and <b>Stopped</b> — this FID's live and stopped records, from the chain;</li>
 *   <li><b>Hidden</b> — records hidden on this phone;</li>
 *   <li><b>Drafts</b> — records kept on this phone: not yet carved, or carved and not yet
 *   confirmed.</li>
 * </ul>
 * Launched with {@link EntityChooser#EXTRA_CHOOSE_MODE} it is a picker over Discover, Favorites
 * and Mine. The four screens keep their class names, which callers and pickers name.
 */
public abstract class ConstructActivity<T extends FcEntity> extends RecordListActivity<ConstructActivity.Row<T>> {
    private static final String TAG = "ConstructActivity";
    private static final int PAGE_SIZE = 20;

    protected static final TabSpec FOLLOWING = new TabSpec("following", R.string.work_tab_following, false);
    protected static final TabSpec REGISTRY = new TabSpec("discover", R.string.images_tab_discover, true);
    protected static final TabSpec FAVORITES = new TabSpec("favorites", R.string.favorites_tab, false);
    protected static final TabSpec MINE = new TabSpec("mine", R.string.images_tab_mine, true);
    protected static final TabSpec STOPPED = new TabSpec("stopped", R.string.stopped, true);
    protected static final TabSpec HIDDEN = new TabSpec("hidden", R.string.hidden, false);
    protected static final TabSpec DRAFTS = new TabSpec("drafts", R.string.work_tab_drafts, false);

    /** A row: a record, the favorite it is listed as on Favorites, and what it says on Following. */
    public static final class Row<T> {
        final T record;
        final FavoriteStore.FavoriteItem favorite;
        final ConstructFollowing.FollowedRecord followed;

        Row(T record, FavoriteStore.FavoriteItem favorite) {
            this(record, favorite, null);
        }

        Row(T record, FavoriteStore.FavoriteItem favorite, ConstructFollowing.FollowedRecord followed) {
            this.record = record;
            this.favorite = favorite;
            this.followed = followed;
        }
    }

    /** A field the chain search can look in. */
    protected static final class Field {
        final int label;
        final String name;

        protected Field(int label, String name) {
            this.label = label;
            this.name = name;
        }
    }

    // ---- what a kind says about itself ----

    protected abstract FavoriteKind favoriteKind();
    protected abstract Class<T> entityClass();
    protected abstract FcManager<T> manager(String fid);
    protected abstract int titleRes();
    protected abstract int aboutTitle();
    protected abstract int aboutMessage();
    /** The index field holding the name: {@code stdName} or {@code name}. */
    protected abstract String nameField();
    /** Whether the index can sort by the name (it cannot by a full-text field). */
    protected abstract boolean nameSortable();
    protected abstract List<Field> fields();

    protected abstract String nameOf(T r);
    protected abstract String ownerOf(T r);
    /** A short line under the name: type, language, version. */
    protected abstract String kindLineOf(T r);
    protected abstract String descOf(T r);
    protected abstract Long tCddOf(T r);
    protected abstract Float tRateOf(T r);
    protected abstract Long birthTimeOf(T r);
    protected abstract Long lastTimeOf(T r);
    protected abstract Boolean activeOf(T r);
    protected abstract Boolean closedOf(T r);
    protected abstract Boolean onChainOf(T r);

    protected abstract Class<?> createActivity();
    protected abstract Intent updateIntent(T r);
    protected abstract Intent rateIntent(T r);
    protected abstract Intent stopIntent(String[] ids);
    protected abstract Intent closeIntent(String[] ids);
    protected abstract Intent recoverIntent(String[] ids);

    /** Carves a record kept only on this phone. Service, Protocol and Code do it in Update. */
    protected void publishDraft(T r) {
        updateLauncher.launch(updateIntent(r));
    }

    // ---- state ----

    protected String fid;
    protected FcManager<T> manager;
    private ChooseMode chooseMode;
    private boolean choosing;
    private boolean favoritesSynced;
    /** Following reads the chain once when the page opens, and again only when pulled down. */
    private boolean followingSynced;
    private ImageButton readAllButton;
    /** Stopped or closed here: kept off the live tabs until the index has caught up. */
    private final Set<String> leftLive = new HashSet<>();
    private final Map<String, String> cids = new HashMap<>();

    protected ActivityResultLauncher<Intent> updateLauncher;
    private ActivityResultLauncher<Intent> reloadLauncher;
    private ActivityResultLauncher<Intent> stopLauncher;

    @Override
    protected String getActivityTitle() {
        return getString(titleRes());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        chooseMode = EntityChooser.parseChooseMode(getIntent().getStringExtra(EntityChooser.EXTRA_CHOOSE_MODE));
        choosing = chooseMode == ChooseMode.CHOOSE_ONE || chooseMode == ChooseMode.CHOOSE_MULTI;
        fid = FidManager.getInstance() == null ? null : FidManager.getInstance().getLiveFid();
        if (fid != null) {
            try {
                manager = manager(fid);
            } catch (Exception e) {
                TimberLogger.e(TAG, "manager: %s", e.getMessage());
            }
        }
        updateLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) reload();
        });
        reloadLauncher = updateLauncher;
        stopLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() != RESULT_OK) return;
            if (r.getData() != null) {
                String w = favoriteKind().wire;
                for (String key : new String[]{"stopped_" + w + "_ids", "closed_" + w + "_ids"}) {
                    String[] ids = r.getData().getStringArrayExtra(key);
                    if (ids != null) leftLive.addAll(Arrays.asList(ids));
                }
            }
            endSelection();
            reload();
        });
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (manager == null) {
            ToastUtils.makeText(this, getString(R.string.service_not_ready_try_later));
            finish();
            return;
        }
        if (choosing && chooseMode == ChooseMode.CHOOSE_MULTI) {
            selecting = true;
            updateSelectBar();
        }
        refresh.setOnRefreshListener(() -> {
            if (tab == FOLLOWING) followingSynced = false;
            if (tab == FAVORITES) favoritesSynced = false;
            reload();
        });
        reload();
        // Keep this phone's copy fresh, as the list always did: Drafts settle from it.
        new Thread(() -> {
            try {
                manager.refreshEntitiesFromAPI(this, false);
            } catch (Exception e) {
                TimberLogger.w(TAG, "refresh: %s", e.getMessage());
            }
            runOnUiThread(() -> {
                if (!isFinishing() && tab == DRAFTS) reload();
            });
        }).start();
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        // Back from a detail: bookmarks may have changed there.
        FavoriteButtons.refreshAll(list);
        // Following re-reads only this phone's copy: a row just opened is no longer bold.
        if (tab == FAVORITES || tab == FOLLOWING) reload();
    }

    // ---- what this list is ----

    @Override
    protected List<TabSpec> tabs() {
        if (choosing) return Arrays.asList(REGISTRY, FAVORITES, MINE);
        return Arrays.asList(FOLLOWING, REGISTRY, FAVORITES, MINE, STOPPED, HIDDEN, DRAFTS);
    }

    @Override
    protected TabSpec initialTab() {
        return choosing ? REGISTRY : FOLLOWING;
    }

    @Override
    protected List<SortSpec<Row<T>>> sorts(TabSpec t) {
        List<SortSpec<Row<T>>> out = new ArrayList<>();
        if (t == FAVORITES) out.add(new SortSpec<>("mine", R.string.sort_my_order, null, null, false));
        if (t == FOLLOWING || t == HIDDEN || t == DRAFTS) out.add(new SortSpec<>("default", R.string.sort_default, null, null, false));
        out.add(new SortSpec<>("updated", R.string.sort_updated, "lastHeight",
                (a, b) -> compareNumber(lastTimeOf(a.record), lastTimeOf(b.record)), false));
        out.add(new SortSpec<>("created", R.string.sort_created, "birthHeight",
                (a, b) -> compareNumber(birthTimeOf(a.record), birthTimeOf(b.record)), false));
        out.add(new SortSpec<>("name", R.string.sort_name, nameSortable() ? nameField() : null,
                (a, b) -> compareText(nameOf(a.record), nameOf(b.record)), true));
        out.add(new SortSpec<>("owner", R.string.sort_owner, "owner",
                (a, b) -> compareText(ownerLabel(a.record), ownerLabel(b.record)), true));
        out.add(new SortSpec<>("cdd", R.string.sort_cdd, "tCdd",
                (a, b) -> compareNumber(tCddOf(a.record), tCddOf(b.record)), false));
        out.add(new SortSpec<>("rating", R.string.sort_rating, "tRate",
                (a, b) -> compareNumber(tRateOf(a.record), tRateOf(b.record)), false));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        List<String> out = new ArrayList<>();
        for (Field f : fields()) out.add(getString(f.label));
        return out;
    }

    @Override
    protected String idOf(Row<T> row) {
        return row.record.getId();
    }

    @Override
    protected boolean isFavoritesTab() {
        return tab == FAVORITES && !choosing;
    }

    @Override
    protected boolean canSelect() {
        return choosing ? chooseMode == ChooseMode.CHOOSE_MULTI : super.canSelect();
    }

    @Override
    protected void endSelection() {
        super.endSelection();
        if (choosing && chooseMode == ChooseMode.CHOOSE_MULTI) {
            selecting = true;
            updateSelectBar();
        }
    }

    @Override
    protected List<BatchAction<Row<T>>> batchActions() {
        List<BatchAction<Row<T>>> out = new ArrayList<>();
        if (choosing) {
            if (chooseMode == ChooseMode.CHOOSE_MULTI) {
                out.add(new BatchAction<>(R.string.confirm, null, this::returnChosen));
            }
            return out;
        }
        if (tab == null) return out;
        if (tab == FAVORITES) {
            out.add(new BatchAction<>(R.string.favorites_remove, null, this::removeFavorites));
            return out;
        }
        if (tab == HIDDEN) {
            out.add(new BatchAction<>(R.string.reveal, null, this::unhide));
            return out;
        }
        if (tab == DRAFTS) {
            out.add(new BatchAction<>(R.string.discard, r -> Boolean.FALSE.equals(onChainOf(r.record)), this::discardDrafts));
            return out;
        }
        if (tab == STOPPED) {
            out.add(new BatchAction<>(R.string.recover, r -> isMine(r.record) && !Boolean.TRUE.equals(closedOf(r.record)),
                    rows -> launchWithIds(rows, this::recoverIntent)));
        } else {
            out.add(new BatchAction<>(R.string.favorites_add, null, this::addFavorites));
            out.add(new BatchAction<>(R.string.stop, r -> isMine(r.record) && !Boolean.FALSE.equals(activeOf(r.record)),
                    rows -> launchWithIds(rows, this::stopIntent)));
        }
        out.add(new BatchAction<>(R.string.close, r -> isMine(r.record) && !Boolean.TRUE.equals(closedOf(r.record)),
                rows -> launchWithIds(rows, this::closeIntent)));
        if (tab == REGISTRY) out.add(new BatchAction<>(R.string.hide, null, this::hide));
        return out;
    }

    @Override
    protected void onTabChanged() {
        if (readAllButton != null) readAllButton.setVisibility(View.GONE);
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        if (choosing) return;
        readAllButton = bottomButton(R.drawable.ic_check, R.string.work_mark_all_read);
        readAllButton.setVisibility(View.GONE);
        readAllButton.setOnClickListener(v -> new Thread(() -> {
            new ConstructFollowing.Store(fid).markAllRead(favoriteKind());
            runOnUiThread(this::reload);
        }).start());
        ImageButton about = bottomButton(R.drawable.ic_info, R.string.about);
        about.setOnClickListener(v -> com.fc.freer.utils.AboutDialog.show(this, aboutTitle(), aboutMessage()));
        ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
        select.setOnClickListener(v -> toggleSelection());
        ImageButton create = bottomButton(R.drawable.ic_plus, R.string.create);
        create.setOnClickListener(v -> reloadLauncher.launch(new Intent(this, createActivity())));
    }

    @Override
    protected String emptyText() {
        if (tab == FOLLOWING) return getString(R.string.construct_empty_following);
        if (tab == FAVORITES) return getString(R.string.favorites_empty_construct);
        if (tab == MINE) return getString(R.string.construct_empty_mine);
        if (tab == STOPPED) return getString(R.string.construct_empty_stopped);
        if (tab == HIDDEN) return getString(R.string.construct_empty_hidden);
        if (tab == DRAFTS) return getString(R.string.construct_empty_drafts);
        return getString(R.string.construct_empty_registry);
    }

    @Override
    protected boolean matches(Row<T> row, String needle, int field) {
        T r = row.record;
        List<Field> fs = fields();
        if (field >= 0 && field < fs.size()) {
            String name = fs.get(field).name;
            if (name.equals(nameField())) return hit(nameOf(r), needle);
            if ("owner".equals(name)) return hit(ownerOf(r), needle) || hit(cids.get(ownerOf(r)), needle);
            if ("desc".equals(name)) return hit(descOf(r), needle);
            if ("id".equals(name)) return hit(r.getId(), needle);
            return hit(kindLineOf(r), needle);
        }
        return hit(nameOf(r), needle) || hit(ownerOf(r), needle) || hit(cids.get(ownerOf(r)), needle)
                || hit(descOf(r), needle) || hit(kindLineOf(r), needle) || hit(r.getId(), needle);
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    // ---- loading ----

    @Override
    protected void reload() {
        if (manager == null) return;
        super.reload();
    }

    @Override
    protected void load(boolean more, int gen) {
        if (tab.chain) loadChain(more, gen); else loadLocal(gen);
    }

    private void loadChain(boolean more, int gen) {
        TabSpec requestTab = tab;
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(PAGE_SIZE);
        FcQuery query = fcdsl.addNewQuery();
        query.addNewTerms().addNewFields("active").addNewValues(requestTab == STOPPED ? "false" : "true");
        if (requestTab != REGISTRY) query.addNewEquals().addNewFields("owner").addNewValues(fid);
        if (chainQuery != null) {
            List<Field> fs = fields();
            List<String> names = new ArrayList<>();
            if (chainField >= 0 && chainField < fs.size()) {
                names.add(fs.get(chainField).name);
            } else {
                for (Field f : fs) names.add(f.name);
            }
            query.addNewMatch().addNewFields(names.toArray(new String[0])).addNewValue(chainQuery);
        }
        String by = chainSortField() == null ? "lastHeight" : chainSortField();
        String order = ascending ? "asc" : "desc";
        fcdsl.addSort(by, order);
        if (!"id".equals(by)) fcdsl.addSort("id", order);
        if (more && cursor != null) fcdsl.addAfter(cursor);

        new Thread(() -> {
            ChainPage<T> page = ChainPage.search(favoriteKind().index, fcdsl, entityClass());
            Set<String> hidden = new HashSet<>();
            if (page != null && requestTab == REGISTRY) {
                for (T h : manager.getLocalDeletedList()) hidden.add(h.getId());
            }
            List<Row<T>> out = new ArrayList<>();
            if (page != null) {
                for (T r : page.rows) {
                    boolean active = !Boolean.FALSE.equals(activeOf(r));
                    if (requestTab != STOPPED && (!active || leftLive.contains(r.getId()))) continue;
                    if (requestTab != REGISTRY && !isMine(r)) continue;
                    if (hidden.contains(r.getId())) continue;
                    markOnChain(r);
                    out.add(new Row<>(r, null));
                }
                lookUpCids(out);
            }
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (page == null) {
                    deliverFailed(gen, getString(R.string.images_load_failed));
                    return;
                }
                cursor = page.last;
                deliver(gen, out, more, page.served >= PAGE_SIZE && page.last != null);
            });
        }).start();
    }

    private void loadLocal(int gen) {
        TabSpec requestTab = tab;
        boolean sync = (requestTab == FAVORITES && !favoritesSynced)
                || (requestTab == FOLLOWING && !followingSynced);
        new Thread(() -> {
            List<Row<T>> local = localRows(requestTab);
            lookUpCids(local);
            int unread = new ConstructFollowing.Store(fid).unreadCount(favoriteKind());
            runOnUiThread(() -> {
                if (gen != generation) return;
                showLocal(gen, requestTab, local, unread);
                if (sync) refresh.setRefreshing(true);
            });
            if (!sync) return;
            boolean ok = requestTab == FAVORITES
                    ? FavoriteSync.refresh(fid, favoriteKind())
                    : ConstructFollowing.sync(this, fid, favoriteKind()) >= 0;
            List<Row<T>> synced = localRows(requestTab);
            lookUpCids(synced);
            int unreadAfter = new ConstructFollowing.Store(fid).unreadCount(favoriteKind());
            runOnUiThread(() -> {
                if (requestTab == FAVORITES) favoritesSynced = true; else followingSynced = true;
                if (gen != generation) return;
                if (!ok) ToastUtils.makeText(this, requestTab == FAVORITES
                        ? R.string.favorites_refresh_failed : R.string.work_following_failed);
                showLocal(gen, requestTab, synced, unreadAfter);
            });
        }).start();
    }

    private void showLocal(int gen, TabSpec requestTab, List<Row<T>> local, int unread) {
        setFollowingLabel(unread);
        if (readAllButton != null) {
            readAllButton.setVisibility(requestTab == FOLLOWING && unread > 0 ? View.VISIBLE : View.GONE);
        }
        deliver(gen, local, false, false);
    }

    /** "Following (3)" while three changes are unread. */
    private void setFollowingLabel(int unread) {
        if (choosing || tabs == null || tabs.getTabCount() == 0) return;
        com.google.android.material.tabs.TabLayout.Tab following = tabs.getTabAt(0);
        if (following == null) return;
        String label = getString(R.string.work_tab_following);
        following.setText(unread > 0 ? String.format(Locale.ROOT, "%s (%d)", label, unread) : label);
    }

    private List<Row<T>> localRows(TabSpec requestTab) {
        List<Row<T>> out = new ArrayList<>();
        if (requestTab == FOLLOWING) {
            for (ConstructFollowing.FollowedRecord f : new ConstructFollowing.Store(fid).list(favoriteKind())) {
                T r = f.record(entityClass());
                if (r == null) continue;
                markOnChain(r);
                out.add(new Row<>(r, null, f));
            }
        } else if (requestTab == FAVORITES) {
            for (FavoriteStore.FavoriteItem item : new FavoriteStore(fid).list(favoriteKind())) {
                T r = item.record(entityClass());
                if (r == null) {
                    try {
                        r = entityClass().getDeclaredConstructor().newInstance();
                        r.setId(item.getItemId());
                    } catch (Exception e) {
                        continue;
                    }
                }
                out.add(new Row<>(r, item));
            }
        } else if (requestTab == HIDDEN) {
            List<T> hidden = new ArrayList<>(manager.getLocalDeletedList());
            Collections.reverse(hidden);
            for (T r : hidden) out.add(new Row<>(r, null));
        } else if (requestTab == DRAFTS) {
            List<T> all = manager.getPaginatedEntities(1000, null, true);
            if (all != null) {
                for (T r : all) {
                    if (!Boolean.TRUE.equals(onChainOf(r)) && isMine(r)) out.add(new Row<>(r, null));
                }
            }
        }
        return out;
    }

    /** Fills {@link #cids} for the owners on {@code rows}. Background thread. */
    private void lookUpCids(List<Row<T>> rows) {
        List<String> owners = new ArrayList<>();
        for (Row<T> row : rows) {
            String owner = ownerOf(row.record);
            if (owner != null && !cids.containsKey(owner) && !owners.contains(owner)) owners.add(owner);
        }
        if (owners.isEmpty()) return;
        try {
            Map<String, String> found = CidFidManager.getInstance(this).getCidsByFids(owners);
            if (found != null) {
                synchronized (cids) {
                    for (Map.Entry<String, String> e : found.entrySet()) {
                        if (e.getValue() != null && !e.getValue().isEmpty()) cids.put(e.getKey(), e.getValue());
                    }
                }
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "cids: %s", e.getMessage());
        }
    }

    /** Records read from the chain are on it; the entity carries that for the bookmark and detail. */
    protected void markOnChain(T r) {
        try {
            r.getClass().getMethod("setOnChain", Boolean.class).invoke(r, Boolean.TRUE);
        } catch (Exception ignored) {
            // Not every record has the flag.
        }
    }

    @Override
    protected void onFavoritesReordered(List<Row<T>> order) {
        List<String> ids = new ArrayList<>();
        for (Row<T> row : order) ids.add(row.record.getId());
        new Thread(() -> new FavoriteStore(fid).reorder(favoriteKind(), ids)).start();
    }

    // ---- rows ----

    private String ownerLabel(T r) {
        String owner = ownerOf(r);
        String cid = owner == null ? null : cids.get(owner);
        return cid != null ? cid : owner;
    }

    protected boolean isMine(T r) {
        return fid != null && fid.equals(ownerOf(r));
    }

    @Override
    protected void bindRow(RowViews v, Row<T> row) {
        T r = row.record;
        String name = nameOf(r);
        v.title.setText(name == null || name.isEmpty() ? shortId(r.getId()) : name);
        boolean unread = row.followed != null && row.followed.isUnread();
        v.title.setTypeface(null, unread ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);

        String desc = descOf(r);
        String kindLine = kindLineOf(r);
        StringBuilder summary = new StringBuilder();
        if (kindLine != null && !kindLine.isEmpty()) summary.append(kindLine);
        if (desc != null && !desc.isEmpty()) {
            if (summary.length() > 0) summary.append(" · ");
            summary.append(desc);
        }
        v.summary.setText(summary);
        v.summary.setVisibility(summary.length() == 0 ? View.GONE : View.VISIBLE);

        StringBuilder meta = new StringBuilder();
        if (row.followed != null) {
            if (unread) meta.append("● ");
            meta.append(changeLabel(row.followed)).append(" · ");
        }
        if (row.favorite != null && row.favorite.isMissing()) {
            meta.append(getString(R.string.favorites_not_found)).append(" · ");
        }
        if (Boolean.TRUE.equals(closedOf(r))) {
            meta.append(getString(R.string.construct_closed)).append(" · ");
        } else if (Boolean.FALSE.equals(activeOf(r))) {
            meta.append(getString(R.string.stopped)).append(" · ");
        }
        String owner = ownerLabel(r);
        if (owner != null) meta.append(owner.equals(ownerOf(r)) ? shortId(owner) : owner).append(" · ");
        meta.append(getString(R.string.sort_cdd)).append(' ').append(formatNumber(tCddOf(r)));
        Float rate = tRateOf(r);
        meta.append(String.format(Locale.ROOT, " · ★%.1f", rate == null ? 0f : rate));
        v.meta.setText(meta);

        v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        Bitmap avatar = null;
        try {
            if (ownerOf(r) != null) avatar = AvatarManager.getInstance(this).getAvatarBitmap(ownerOf(r));
        } catch (Exception ignored) {
            // falls back to the kind's icon
        }
        if (avatar != null) {
            avatarShape(v);
            v.thumb.setImageBitmap(avatar);
        } else {
            v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
            v.thumb.setImageResource(favoriteKind().icon);
        }

        if (choosing || selecting) {
            FavoriteButtons.bind(v.favorite, null, r.getId(), null, r);
            return;
        }

        boolean mine = isMine(r);
        Boolean onChain = onChainOf(r);
        if (mine && tab == DRAFTS) {
            v.status.setVisibility(View.VISIBLE);
            v.status.setImageResource(onChain == null ? R.drawable.ic_on_chain_unknown : R.drawable.ic_off_chain);
            v.status.setOnClickListener(onChain == null
                    ? x -> ToastUtils.makeText(this, R.string.construct_pending)
                    : x -> publishDraft(r));
        }
        if (mine && tab != HIDDEN && !Boolean.TRUE.equals(closedOf(r)) && onChain != null) {
            v.edit.setVisibility(View.VISIBLE);
            v.edit.setOnClickListener(x -> updateLauncher.launch(updateIntent(r)));
        }
        if (Boolean.TRUE.equals(onChain) || tab == REGISTRY || tab == MINE) {
            v.rate.setVisibility(View.VISIBLE);
            v.rate.setOnClickListener(x -> reloadLauncher.launch(rateIntent(r)));
            // FEIP22: a remark anchors on the record's publish txid, which updates keep.
            if (r.getId() != null && !Boolean.FALSE.equals(onChain)) {
                v.remark.setVisibility(View.VISIBLE);
                String title = name == null || name.isEmpty() ? shortId(r.getId()) : name;
                v.remark.setOnClickListener(x -> com.fc.freer.work.RemarkThreadActivity.open(this, r.getId(), title, null));
            }
        }
        boolean bookmark = row.favorite == null && tab != DRAFTS && tab != HIDDEN;
        FavoriteButtons.bind(v.favorite, bookmark ? favoriteKind() : null, r.getId(), onChain, r);
        bindDownload(v, r);
    }

    /** Shows a row's download icon when the kind has files to download (Apps do). */
    protected void bindDownload(RowViews v, T r) {
    }

    private String changeLabel(ConstructFollowing.FollowedRecord followed) {
        switch (followed.change()) {
            case UPDATED: return getString(R.string.work_change_updated);
            case STOPPED: return getString(R.string.stopped);
            case NEW:
            default: return getString(R.string.work_change_new);
        }
    }


    @Override
    protected void openRow(Row<T> row) {
        if (choosing && chooseMode == ChooseMode.CHOOSE_ONE) {
            Intent result = new Intent();
            result.putExtra(EntityChooser.EXTRA_SELECTED_ID, row.record.getId());
            setResult(RESULT_OK, result);
            finish();
            return;
        }
        if (row.followed != null && row.followed.isUnread()) {
            String id = row.record.getId();
            new Thread(() -> new ConstructFollowing.Store(fid).markRead(favoriteKind(), id)).start();
        }
        Intent intent = new Intent(this, com.fc.freer.ui.DetailActivity.class);
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_JSON, row.record.toJson());
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_CLASS, entityClass().getName());
        startActivity(intent);
    }

    // ---- batch actions ----

    private void returnChosen(List<Row<T>> rows) {
        ArrayList<String> ids = new ArrayList<>();
        for (Row<T> row : rows) if (row.record.getId() != null) ids.add(row.record.getId());
        Intent result = new Intent();
        result.putStringArrayListExtra(EntityChooser.EXTRA_SELECTED_IDS, ids);
        setResult(RESULT_OK, result);
        finish();
    }

    /** Stop, Close and Recover read their records from this phone's copy: put them there first. */
    private void launchWithIds(List<Row<T>> rows, java.util.function.Function<String[], Intent> intent) {
        String[] ids = new String[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            T r = rows.get(i).record;
            ids[i] = r.getId();
            if (manager.getEntityById(r.getId()) == null) manager.addEntity(r); else manager.updateEntity(r);
        }
        manager.commit();
        stopLauncher.launch(intent.apply(ids));
    }

    private void addFavorites(List<Row<T>> rows) {
        FavoriteStore store = new FavoriteStore(fid);
        int added = 0;
        boolean full = false;
        for (int i = rows.size() - 1; i >= 0; i--) {
            T r = rows.get(i).record;
            FavoriteStore.AddResult result = store.add(favoriteKind(), r.getId(), r);
            if (result == FavoriteStore.AddResult.ADDED) added++;
            if (result == FavoriteStore.AddResult.FULL) full = true;
        }
        ToastUtils.makeText(this, full ? getString(R.string.favorites_full, FavoriteStore.MAX_PER_KIND)
                : getString(R.string.favorites_added_count, added));
        endSelection();
    }

    private void removeFavorites(List<Row<T>> rows) {
        FavoriteStore store = new FavoriteStore(fid);
        for (Row<T> row : rows) store.remove(favoriteKind(), row.record.getId());
        ToastUtils.makeText(this, R.string.favorites_removed);
        endSelection();
        reload();
    }

    private void hide(List<Row<T>> rows) {
        List<T> records = new ArrayList<>();
        for (Row<T> row : rows) records.add(row.record);
        manager.addToLocalDeletedList(records);
        manager.removeEntities(records);
        manager.commit();
        ToastUtils.makeText(this, getString(R.string.construct_hidden_count, records.size()));
        endSelection();
        reload();
    }

    private void unhide(List<Row<T>> rows) {
        for (Row<T> row : rows) {
            manager.removeFromLocalDeletedList(row.record);
            manager.addEntity(row.record);
        }
        manager.commit();
        endSelection();
        reload();
    }

    private void discardDrafts(List<Row<T>> rows) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.construct_discard_confirm, rows.size()))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    List<T> records = new ArrayList<>();
                    for (Row<T> row : rows) records.add(row.record);
                    manager.removeEntities(records);
                    manager.commit();
                    endSelection();
                    reload();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** The non-empty parts, joined by " · ". */
    protected static String join(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            if (out.length() > 0) out.append(" · ");
            out.append(part);
        }
        return out.toString();
    }

    /** A record's JSON for an Update or Rate screen. */
    protected static String json(Object r) {
        return JsonUtils.toJson(r);
    }
}

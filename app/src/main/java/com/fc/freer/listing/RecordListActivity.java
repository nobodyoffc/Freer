package com.fc.freer.listing;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteReorder;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The list screen Text, Image, Video, App, Service, Protocol and Code share: tabs, one search
 * row (typing filters the rows on screen; the search button asks the chain), a row of sort
 * chips, multi-select with batch actions, and a list that pages with the server's cursor.
 *
 * <p><b>One sort control, two behaviours.</b> On a tab read from the chain, a sort the index
 * can sort by asks the chain again in that order and Load more continues in it. A sort the
 * index cannot do (a full-text title, say) and every sort on a local tab re-orders the rows
 * on screen. Tapping the active chip flips its direction.
 *
 * @param <T> a row; {@link #idOf} names it for selection.
 */
public abstract class RecordListActivity<T> extends BaseCryptoActivity {

    /** A tab. {@code chain} tabs are read page by page from the chain index. */
    protected static final class TabSpec {
        public final String key;
        public final int label;
        public final boolean chain;

        public TabSpec(String key, int label, boolean chain) {
            this.key = key;
            this.label = label;
            this.chain = chain;
        }
    }

    /**
     * A sort chip. {@code chainField} is the index field to sort by, or null when the chain
     * cannot sort by it; {@code local} orders rows on screen (ascending), or null for the tab's
     * own order (a default chip).
     */
    protected static final class SortSpec<T> {
        public final String key;
        public final int label;
        public final String chainField;
        public final Comparator<T> local;
        public final boolean ascendingFirst;

        public SortSpec(String key, int label, String chainField, Comparator<T> local, boolean ascendingFirst) {
            this.key = key;
            this.label = label;
            this.chainField = chainField;
            this.local = local;
            this.ascendingFirst = ascendingFirst;
        }

        public boolean isDefault() {
            return local == null && chainField == null;
        }
    }

    /** A button on the selection bar, acting on the selected rows it {@code applies} to. */
    protected static final class BatchAction<T> {
        public final int label;
        public final java.util.function.Predicate<T> applies;
        public final java.util.function.Consumer<List<T>> run;

        public BatchAction(int label, java.util.function.Predicate<T> applies, java.util.function.Consumer<List<T>> run) {
            this.label = label;
            this.applies = applies;
            this.run = run;
        }
    }

    /** A card's CDD, short: 1234 → 1.2K. */
    protected static String formatNumber(Long number) {
        if (number == null) return "0";
        if (number >= 1_000_000_000) return String.format(java.util.Locale.ROOT, "%.1fB", number / 1_000_000_000.0);
        if (number >= 1_000_000) return String.format(java.util.Locale.ROOT, "%.1fM", number / 1_000_000.0);
        if (number >= 1_000) return String.format(java.util.Locale.ROOT, "%.1fK", number / 1_000.0);
        return String.valueOf(number);
    }

    /** The views of one row, for {@link #bindRow}. */
    protected static final class RowViews {
        public final View root;
        public final CheckBox check;
        public final com.google.android.material.imageview.ShapeableImageView thumb;
        /** A small mark on the thumb's corner (a sent Cmail's arrow); hidden unless a row shows it. */
        public final ImageView badge;
        /** A play mark centred on the thumb (a Video's); hidden unless a row shows it. */
        public final ImageView play;
        /** Downloads the record's file (an App's); hidden unless a row shows it. */
        public final ImageButton download;
        public final TextView title;
        public final TextView summary;
        public final TextView meta;
        public final ImageButton status;
        public final ImageButton edit;
        public final ImageButton rate;
        /** Opens a record's remarks (a published work's); hidden unless a row shows it. */
        public final ImageButton remark;
        public final ImageButton favorite;
        public final ImageView drag;

        RowViews(View root) {
            this.root = root;
            check = root.findViewById(R.id.record_check);
            thumb = root.findViewById(R.id.record_thumb);
            badge = root.findViewById(R.id.record_badge);
            play = root.findViewById(R.id.record_play);
            download = root.findViewById(R.id.record_action_download);
            title = root.findViewById(R.id.record_title);
            summary = root.findViewById(R.id.record_summary);
            meta = root.findViewById(R.id.record_meta);
            status = root.findViewById(R.id.record_action_status);
            edit = root.findViewById(R.id.record_action_edit);
            rate = root.findViewById(R.id.record_action_rate);
            remark = root.findViewById(R.id.record_action_remark);
            favorite = root.findViewById(R.id.record_favorite);
            drag = root.findViewById(R.id.record_drag);
        }
    }

    // ---- state ----

    protected List<TabSpec> tabSpecs;
    protected TabSpec tab;
    protected SortSpec<T> sort;
    protected boolean ascending;
    /** The loaded rows, in display order before the search box filters them. */
    protected final List<T> rows = new ArrayList<>();
    protected final List<T> shown = new ArrayList<>();
    protected boolean hasMore;
    protected boolean loading;
    /** Bumped by every reload; a load that comes back for an older one is dropped. */
    protected int generation;
    /** Where the next chain page starts — the server's cursor. */
    protected List<String> cursor;
    /** The text the chain was searched for, while its results are listed. */
    protected String chainQuery;
    /** The search field index (into {@link #searchFields}) of {@link #chainQuery}, or -1. */
    protected int chainField = -1;
    protected boolean selecting;
    /** Selected rows by id, in the order they were ticked. */
    protected final Map<String, T> selected = new LinkedHashMap<>();

    protected SwipeRefreshLayout refresh;
    protected TextView empty;
    protected TabLayout tabs;
    protected EditText searchInput;
    protected Spinner searchField;
    protected TextView searchChip;
    protected LinearLayout sortChips;
    protected LinearLayout selectBar;
    protected CheckBox selectAll;
    protected TextView selectCount;
    protected LinearLayout batchBar;
    protected LinearLayout bottomBar;
    protected RecyclerView list;
    protected Adapter adapter;
    protected FavoriteReorder reorder;

    // ---- what a list says about itself ----

    protected abstract List<TabSpec> tabs();
    protected abstract TabSpec initialTab();
    /** The chips for {@code tab}; the first is the default. */
    protected abstract List<SortSpec<T>> sorts(TabSpec tab);
    /** Field labels for the search spinner, after "All fields". */
    protected abstract List<String> searchFields();
    /** Whether {@code row} matches {@code needle} (lower case) in field {@code field}, or any when -1. */
    protected abstract boolean matches(T row, String needle, int field);
    protected abstract String idOf(T row);
    /**
     * Starts loading {@link #tab}: the first page, or with {@code more} the next one from
     * {@link #cursor}. Calls {@link #deliver} or {@link #deliverFailed} on the UI thread with
     * {@code gen}.
     */
    protected abstract void load(boolean more, int gen);
    protected abstract void bindRow(RowViews views, T row);
    protected abstract void openRow(T row);
    protected abstract List<BatchAction<T>> batchActions();
    protected abstract String emptyText();
    /** Adds this screen's buttons to the bottom bar, primary last; Back is added after them. */
    protected abstract void addBottomButtons(LinearLayout bar);

    /** Whether rows on {@link #tab} can be ticked. */
    protected boolean canSelect() {
        return !batchActions().isEmpty();
    }

    /** Whether {@link #tab} is a Favorites list the user orders by hand. */
    protected boolean isFavoritesTab() {
        return false;
    }

    /** A Favorites tab was dragged into a new order. */
    protected void onFavoritesReordered(List<T> order) {}

    /** A row was long-pressed outside selection; true when it handled it. */
    protected boolean onRowLongClick(T row) {
        return false;
    }

    protected void onTabChanged() {}

    /**
     * Whether the search button looks beyond the loaded rows on {@link #tab}: the chain index on
     * a chain tab, or a list's whole local store when it says so.
     */
    protected boolean canSearchDeep() {
        return tab.chain;
    }

    // ---- setup ----

    @Override
    protected int getLayoutId() {
        return R.layout.activity_record_list;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    /** The selected tab's label is bold; the others are plain. */
    private void boldSelectedTab() {
        int selected = tabs.getSelectedTabPosition();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            TabLayout.Tab t = tabs.getTabAt(i);
            if (t == null) continue;
            TabLayout.TabView view = t.view;
            for (int c = 0; c < view.getChildCount(); c++) {
                if (view.getChildAt(c) instanceof TextView) {
                    ((TextView) view.getChildAt(c)).setTypeface(null, i == selected ? Typeface.BOLD : Typeface.NORMAL);
                }
            }
        }
    }

    @Override
    protected void initializeViews() {
        refresh = findViewById(R.id.record_refresh);
        empty = findViewById(R.id.record_empty);
        tabs = findViewById(R.id.record_tabs);
        searchInput = findViewById(R.id.record_search_input);
        searchField = findViewById(R.id.record_search_field);
        searchChip = findViewById(R.id.record_search_chip);
        sortChips = findViewById(R.id.record_sort_chips);
        selectBar = findViewById(R.id.record_select_bar);
        selectAll = findViewById(R.id.record_select_all);
        selectCount = findViewById(R.id.record_select_count);
        batchBar = findViewById(R.id.record_batch_actions);
        bottomBar = findViewById(R.id.record_bottom_bar);
        list = findViewById(R.id.record_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);
        reorder = new FavoriteReorder(list, new FavoriteReorder.Host() {
            @Override public List<?> shownRows() { return shown; }
            @Override public boolean canReorder() {
                return isFavoritesTab() && sort != null && sort.isDefault() && filterText().isEmpty();
            }
            @Override public void onReordered() {
                rows.clear();
                rows.addAll(shown);
                onFavoritesReordered(new ArrayList<>(rows));
            }
        });
        refresh.setOnRefreshListener(this::reload);

        tabSpecs = tabs();
        tab = initialTab();
        for (TabSpec t : tabSpecs) tabs.addTab(tabs.newTab().setText(t.label));
        tabs.selectTab(tabs.getTabAt(tabSpecs.indexOf(tab)));
        boolean tabbed = tabSpecs.size() > 1;
        tabs.setVisibility(tabbed ? View.VISIBLE : View.GONE);
        // With a tab row the panel's flat bottom joins the selected tab; alone it is rounded all round.
        findViewById(R.id.record_panel).setBackgroundResource(tabbed ? R.drawable.record_panel : R.drawable.record_panel_alone);
        boldSelectedTab();
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab t) {
                boldSelectedTab();
                tab = tabSpecs.get(t.getPosition());
                chainQuery = null;
                endSelection();
                resetSort();
                onTabChanged();
                reload();
            }
            @Override public void onTabUnselected(TabLayout.Tab t) {}
            @Override public void onTabReselected(TabLayout.Tab t) { reload(); }
        });

        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.work_search_all_fields));
        labels.addAll(searchFields());
        ArrayAdapter<String> fieldAdapter = new ArrayAdapter<>(this, R.layout.spinner_item_compact, labels);
        fieldAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        searchField.setAdapter(fieldAdapter);
        searchField.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { applyFilter(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { applyFilter(); }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return false;
            searchChain();
            return true;
        });
        findViewById(R.id.record_search_button).setOnClickListener(v -> searchChain());
        searchChip.setOnClickListener(v -> {
            chainQuery = null;
            reload();
        });
        selectAll.setOnClickListener(v -> {
            if (selectAll.isChecked()) {
                for (T row : shown) selected.put(idOf(row), row);
            } else {
                selected.clear();
            }
            adapter.notifyDataSetChanged();
            updateSelectBar();
        });
        resetSort();
    }

    @Override
    protected void setupButtons() {
        bottomBar.removeAllViews();
        addBottomButtons(bottomBar);
        ImageButton back = bottomButton(R.drawable.ic_back, R.string.back);
        back.setOnClickListener(v -> finish());
    }

    /** Adds a round icon button to the bottom bar. */
    protected ImageButton bottomButton(int icon, int description) {
        ImageButton button = new ImageButton(this, null, 0, R.style.ImageButtonStyle);
        int size = dp(46);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMargins(dp(8), dp(8), dp(8), dp(8));
        button.setLayoutParams(lp);
        button.setImageResource(icon);
        button.setContentDescription(getString(description));
        bottomBar.addView(button);
        return button;
    }

    // ---- sorting ----

    private void resetSort() {
        List<SortSpec<T>> specs = sorts(tab);
        sort = specs.isEmpty() ? null : specs.get(0);
        ascending = sort != null && sort.ascendingFirst;
        drawSortChips();
    }

    private void drawSortChips() {
        sortChips.removeAllViews();
        List<SortSpec<T>> specs = sorts(tab);
        sortChips.setVisibility(specs.size() > 1 ? View.VISIBLE : View.GONE);
        for (SortSpec<T> spec : specs) {
            TextView chip = new TextView(this);
            boolean on = sort != null && sort.key.equals(spec.key);
            String arrow = on && !spec.isDefault() ? (ascending ? " ↑" : " ↓") : "";
            chip.setText(getString(spec.label) + arrow);
            chip.setTextSize(13);
            chip.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            chip.setTextColor(getResources().getColor(on ? R.color.accent : R.color.text_secondary, getTheme()));
            chip.setBackgroundResource(R.drawable.container_outline);
            if (on) chip.setBackgroundTintList(ColorStateList.valueOf(getResources().getColor(R.color.accent, getTheme())));
            chip.setPadding(dp(10), dp(4), dp(10), dp(4));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), dp(2), dp(3), dp(2));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> chooseSort(spec));
            sortChips.addView(chip);
        }
    }

    private void chooseSort(SortSpec<T> spec) {
        if (sort != null && sort.key.equals(spec.key)) {
            if (spec.isDefault()) return;
            ascending = !ascending;
        } else {
            sort = spec;
            ascending = spec.ascendingFirst;
        }
        drawSortChips();
        if (tab.chain && sort.chainField != null) {
            reload();
            return;
        }
        if (sort.isDefault()) {
            // The tab's own order: read it again rather than guess it back.
            reload();
            return;
        }
        if (hasMore) {
            ToastUtils.makeText(this, getString(R.string.sort_loaded_only, getString(spec.label)));
        }
        sortLocally();
        applyFilter();
    }

    /** Orders {@link #rows} by the current local sort; the default chip keeps the tab's order. */
    protected void sortLocally() {
        if (sort == null || sort.local == null || (tab.chain && sort.chainField != null)) return;
        Comparator<T> c = sort.local;
        rows.sort(ascending ? c : c.reversed());
    }

    /** The chain field and direction a chain tab's query should sort by; null field = default. */
    protected String chainSortField() {
        return sort == null ? null : sort.chainField;
    }

    // ---- loading ----

    protected void reload() {
        generation++;
        rows.clear();
        shown.clear();
        selected.clear();
        hasMore = false;
        loading = true;
        cursor = null;
        if (chainQuery != null) {
            searchChip.setText(getString(R.string.work_search_chip, chainQuery));
            searchChip.setVisibility(View.VISIBLE);
        } else {
            searchChip.setVisibility(View.GONE);
        }
        findViewById(R.id.record_search_button).setVisibility(canSearchDeep() ? View.VISIBLE : View.GONE);
        refresh.setRefreshing(true);
        adapter.notifyDataSetChanged();
        empty.setVisibility(View.GONE);
        updateSelectBar();
        load(false, generation);
    }

    protected void loadMore() {
        if (loading || !hasMore) return;
        loading = true;
        refresh.setRefreshing(true);
        load(true, generation);
    }

    /** A page arrived: appended when {@code more}, else replacing the rows. */
    protected void deliver(int gen, List<T> page, boolean more, boolean pageHasMore) {
        if (isFinishing() || gen != generation) return;
        loading = false;
        refresh.setRefreshing(false);
        if (!more) rows.clear();
        rows.addAll(page);
        hasMore = pageHasMore;
        sortLocally();
        applyFilter();
    }

    /** A load failed. */
    protected void deliverFailed(int gen, String message) {
        if (isFinishing() || gen != generation) return;
        loading = false;
        refresh.setRefreshing(false);
        if (rows.isEmpty()) {
            showEmpty(message);
        } else {
            ToastUtils.makeText(this, message);
        }
    }

    /** The current page is still loading, a later one may yet come. */
    protected boolean isLoading() {
        return loading;
    }

    private void searchChain() {
        if (!canSearchDeep()) return;
        String query = searchInput.getText() == null ? "" : searchInput.getText().toString().trim();
        if (query.isEmpty()) return;
        hideKeyboard();
        chainQuery = query;
        chainField = searchField.getSelectedItemPosition() - 1;
        searchInput.setText("");
        reload();
    }

    // ---- filtering ----

    protected String filterText() {
        return searchInput == null || searchInput.getText() == null ? ""
                : searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
    }

    protected void applyFilter() {
        String needle = filterText();
        int field = searchField == null ? -1 : searchField.getSelectedItemPosition() - 1;
        shown.clear();
        for (T row : rows) {
            if (needle.isEmpty() || matches(row, needle, field)) shown.add(row);
        }
        adapter.notifyDataSetChanged();
        if (!shown.isEmpty()) {
            empty.setVisibility(View.GONE);
        } else if (!rows.isEmpty()) {
            showEmpty(getString(canSearchDeep() ? R.string.work_no_loaded_match : R.string.favorites_no_match, needle));
        } else if (!loading) {
            showEmpty(chainQuery != null ? getString(R.string.work_search_none) : emptyText());
        } else {
            empty.setVisibility(View.GONE);
        }
        updateSelectBar();
    }

    protected void showEmpty(String text) {
        empty.setText(text);
        empty.setVisibility(View.VISIBLE);
    }

    // ---- selection ----

    /** Starts or ends ticking rows. */
    protected void toggleSelection() {
        if (selecting) {
            endSelection();
        } else if (canSelect()) {
            selecting = true;
            adapter.notifyDataSetChanged();
            updateSelectBar();
        }
    }

    protected void endSelection() {
        selecting = false;
        selected.clear();
        if (adapter != null) adapter.notifyDataSetChanged();
        updateSelectBar();
    }

    /** The ticked rows, in the order shown. */
    protected List<T> selectedRows() {
        List<T> out = new ArrayList<>();
        for (T row : rows) if (selected.containsKey(idOf(row))) out.add(row);
        return out;
    }

    protected void updateSelectBar() {
        if (selectBar == null) return;
        selectBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (!selecting) return;
        selectCount.setText(getString(R.string.record_selected_count, selected.size()));
        selectAll.setChecked(!shown.isEmpty() && selected.size() >= shown.size());
        batchBar.removeAllViews();
        List<T> chosen = selectedRows();
        for (BatchAction<T> action : batchActions()) {
            List<T> targets = new ArrayList<>();
            for (T row : chosen) if (action.applies == null || action.applies.test(row)) targets.add(row);
            Button button = (Button) LayoutInflater.from(this).inflate(R.layout.item_batch_action, batchBar, false);
            button.setText(getString(action.label) + (targets.isEmpty() ? "" : " (" + targets.size() + ")"));
            button.setAllCaps(false);
            button.setEnabled(!targets.isEmpty());
            button.setAlpha(targets.isEmpty() ? 0.5f : 1f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            button.setLayoutParams(lp);
            button.setOnClickListener(v -> action.run.accept(targets));
            batchBar.addView(button);
        }
    }

    private void toggleRow(T row) {
        String id = idOf(row);
        if (selected.containsKey(id)) selected.remove(id); else selected.put(id, row);
        int position = shown.indexOf(row);
        if (position >= 0) adapter.notifyItemChanged(position);
        updateSelectBar();
    }

    // ---- small helpers ----

    /** A picture's thumb: rounded corners, no frame. Every row starts so. */
    protected void pictureShape(RowViews v) {
        v.thumb.setShapeAppearanceModel(com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(dp(6)).build());
    }

    /** A person's avatar: a circle. */
    protected void avatarShape(RowViews v) {
        v.thumb.setShapeAppearanceModel(com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(new com.google.android.material.shape.RelativeCornerSize(0.5f)).build());
    }

    protected int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    public static String shortId(String id) {
        if (id == null) return "";
        return id.length() > 16 ? id.substring(0, 8) + "…" + id.substring(id.length() - 6) : id;
    }

    protected static int compareText(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        return a.compareToIgnoreCase(b);
    }

    protected static int compareNumber(Number a, Number b) {
        double x = a == null ? Double.NEGATIVE_INFINITY : a.doubleValue();
        double y = b == null ? Double.NEGATIVE_INFINITY : b.doubleValue();
        return Double.compare(x, y);
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
    }

    // ---- the list ----

    protected final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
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
                button.setOnClickListener(v -> loadMore());
                return new RecyclerView.ViewHolder(button) {};
            }
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_record_row, parent, false);
            return new RecyclerView.ViewHolder(view) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (position >= shown.size()) return;
            T row = shown.get(position);
            RowViews views = new RowViews(holder.itemView);
            // Reset what a recycled row may carry.
            views.status.setVisibility(View.GONE);
            views.edit.setVisibility(View.GONE);
            views.rate.setVisibility(View.GONE);
            views.remark.setVisibility(View.GONE);
            views.favorite.setVisibility(View.GONE);
            views.drag.setVisibility(View.GONE);
            views.title.setTypeface(null, Typeface.BOLD);
            views.thumb.setImageDrawable(null);
            views.thumb.setTag(null);
            views.thumb.setOnClickListener(null);
            views.thumb.setClickable(false);
            views.badge.setVisibility(View.GONE);
            views.play.setVisibility(View.GONE);
            views.play.setOnClickListener(null);
            views.play.setClickable(false);
            views.download.setVisibility(View.GONE);
            views.download.setOnClickListener(null);
            pictureShape(views);
            bindRow(views, row);

            boolean dragging = isFavoritesTab() && !selecting && sort != null && sort.isDefault();
            views.drag.setVisibility(dragging ? View.VISIBLE : View.GONE);
            if (dragging) reorder.bindHandle(views.drag, holder);

            views.check.setVisibility(selecting ? View.VISIBLE : View.GONE);
            views.check.setOnCheckedChangeListener(null);
            views.check.setChecked(selected.containsKey(idOf(row)));
            views.check.setOnClickListener(v -> toggleRow(row));
            views.root.setOnClickListener(v -> {
                if (selecting) toggleRow(row); else openRow(row);
            });
            views.root.setOnLongClickListener(v -> {
                if (selecting) return false;
                if (onRowLongClick(row)) return true;
                if (!canSelect()) return false;
                selecting = true;
                selected.put(idOf(row), row);
                notifyDataSetChanged();
                updateSelectBar();
                return true;
            });
        }
    }
}

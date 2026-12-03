package com.fc.freer.favorite;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.manager.FidManager;
import com.fc.freer.ui.DetailActivity;
import com.fc.freer.utils.ToastUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The favorites of one Construct kind (App, Service, Protocol, Code), in the user's order: drag
 * a row's handle to move it, long-press to remove it, pull down to read them again from the
 * chain. Works have this as a tab in {@link com.fc.freer.work.WorksActivity} instead.
 */
public class FavoritesActivity extends BaseCryptoActivity {

    private FavoriteKind kind;
    private String fid;
    private final List<FavoriteStore.FavoriteItem> rows = new ArrayList<>();
    private final List<FavoriteStore.FavoriteItem> shown = new ArrayList<>();
    private boolean synced;
    private int generation;

    private SwipeRefreshLayout refresh;
    private TextView empty;
    private EditText filter;
    private Adapter adapter;
    private FavoriteReorder reorder;

    public static Intent intent(Context context, FavoriteKind kind) {
        return new Intent(context, FavoritesActivity.class).putExtra(FavoriteKind.EXTRA, kind.name());
    }

    /**
     * Adds {@code records} (App, Service, Protocol or Code) to {@code kind}'s favorites and says
     * how it went. Blocking only on the local database.
     */
    public static void addAll(Context context, FavoriteKind kind, List<? extends com.fc.fc_ajdk.data.fcData.FcEntity> records) {
        if (records == null || records.isEmpty()) {
            ToastUtils.makeText(context, R.string.no_items_selected);
            return;
        }
        String liveFid = FidManager.getInstance().getLiveFid();
        if (liveFid == null) return;
        FavoriteStore store = new FavoriteStore(liveFid);
        int added = 0;
        boolean full = false;
        // Added in reverse so the first selected ends up on top.
        for (int i = records.size() - 1; i >= 0; i--) {
            com.fc.fc_ajdk.data.fcData.FcEntity record = records.get(i);
            FavoriteStore.AddResult result = store.add(kind, record.getId(), record);
            if (result == FavoriteStore.AddResult.ADDED) added++;
            if (result == FavoriteStore.AddResult.FULL) full = true;
        }
        if (full) {
            ToastUtils.makeText(context, context.getString(R.string.favorites_full, FavoriteStore.MAX_PER_KIND));
        } else {
            ToastUtils.makeText(context, context.getString(R.string.favorites_added_count, added));
        }
    }

    @Override
    protected int getLayoutId() {
        return R.layout.activity_favorites;
    }

    @Override
    protected String getActivityTitle() {
        return getString(FavoriteKind.from(getIntent().getStringExtra(FavoriteKind.EXTRA)).title);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        kind = FavoriteKind.from(getIntent().getStringExtra(FavoriteKind.EXTRA));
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
        refresh = findViewById(R.id.favorites_refresh);
        empty = findViewById(R.id.favorites_empty);
        filter = findViewById(R.id.favorites_search_input);
        RecyclerView list = findViewById(R.id.favorites_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);
        reorder = new FavoriteReorder(list, new FavoriteReorder.Host() {
            @Override public List<?> shownRows() { return shown; }
            @Override public boolean canReorder() { return filterText().isEmpty(); }
            @Override public void onReordered() { saveOrder(); }
        });
        refresh.setOnRefreshListener(() -> {
            synced = false;
            reload();
        });
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { applyFilter(); }
        });
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.back_button).setOnClickListener(v -> finish());
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        reload();
    }

    // ---- loading ----

    /** Shows what is kept, then, once per visit, reads it again from the chain. */
    private void reload() {
        if (fid == null) return;
        int requestGeneration = ++generation;
        boolean sync = !synced;
        refresh.setRefreshing(sync);
        new Thread(() -> {
            List<FavoriteStore.FavoriteItem> kept = new FavoriteStore(fid).list(kind);
            runOnUiThread(() -> {
                if (isFinishing() || requestGeneration != generation) return;
                show(kept);
            });
            if (!sync) return;
            boolean ok = FavoriteSync.refresh(fid, kind);
            List<FavoriteStore.FavoriteItem> fresh = new FavoriteStore(fid).list(kind);
            runOnUiThread(() -> {
                synced = true;
                if (isFinishing() || requestGeneration != generation) return;
                refresh.setRefreshing(false);
                if (!ok) ToastUtils.makeText(this, R.string.favorites_refresh_failed);
                show(fresh);
            });
        }).start();
    }

    private void show(List<FavoriteStore.FavoriteItem> items) {
        rows.clear();
        rows.addAll(items);
        applyFilter();
    }

    private String filterText() {
        return filter == null || filter.getText() == null ? ""
                : filter.getText().toString().trim().toLowerCase(Locale.ROOT);
    }

    private void applyFilter() {
        String needle = filterText();
        shown.clear();
        for (FavoriteStore.FavoriteItem item : rows) {
            if (needle.isEmpty() || matches(item, needle)) shown.add(item);
        }
        adapter.notifyDataSetChanged();
        if (!shown.isEmpty()) {
            empty.setVisibility(View.GONE);
        } else {
            empty.setText(rows.isEmpty() ? getString(R.string.favorites_empty_construct)
                    : getString(R.string.favorites_no_match, needle));
            empty.setVisibility(View.VISIBLE);
        }
    }

    private static boolean matches(FavoriteStore.FavoriteItem item, String needle) {
        if (item.getItemId() != null && item.getItemId().toLowerCase(Locale.ROOT).contains(needle)) return true;
        return item.getSnapshot() != null && item.getSnapshot().toLowerCase(Locale.ROOT).contains(needle);
    }

    private void saveOrder() {
        rows.clear();
        rows.addAll(shown);
        List<String> ids = new ArrayList<>();
        for (FavoriteStore.FavoriteItem item : rows) ids.add(item.getItemId());
        new Thread(() -> new FavoriteStore(fid).reorder(kind, ids)).start();
    }

    // ---- row actions ----

    private void open(FavoriteStore.FavoriteItem item) {
        if (item.getSnapshot() == null) return;
        Intent intent = new Intent(this, DetailActivity.class);
        intent.putExtra(DetailActivity.EXTRA_ENTITY_JSON, item.getSnapshot());
        intent.putExtra(DetailActivity.EXTRA_ENTITY_CLASS, kind.entityClass.getName());
        startActivity(intent);
    }

    private void askRemove(FavoriteStore.FavoriteItem item) {
        new AlertDialog.Builder(this)
                .setTitle(Snapshot.of(item).title(this))
                .setItems(new CharSequence[]{getString(R.string.favorites_remove)}, (d, which) -> {
                    String id = item.getItemId();
                    rows.remove(item);
                    applyFilter();
                    new Thread(() -> new FavoriteStore(fid).remove(kind, id)).start();
                })
                .show();
    }

    /** What a row shows, read from the kept JSON so one adapter serves all four kinds. */
    static final class Snapshot {
        final JsonObject json;
        final FavoriteStore.FavoriteItem item;

        private Snapshot(FavoriteStore.FavoriteItem item, JsonObject json) {
            this.item = item;
            this.json = json;
        }

        static Snapshot of(FavoriteStore.FavoriteItem item) {
            JsonObject json = null;
            try {
                JsonElement parsed = item.getSnapshot() == null ? null : JsonParser.parseString(item.getSnapshot());
                if (parsed != null && parsed.isJsonObject()) json = parsed.getAsJsonObject();
            } catch (Exception ignored) {
                // Shown by id alone.
            }
            return new Snapshot(item, json == null ? new JsonObject() : json);
        }

        String text(String... keys) {
            for (String key : keys) {
                JsonElement e = json.get(key);
                if (e != null && e.isJsonPrimitive()) {
                    String s = e.getAsString();
                    if (s != null && !s.isEmpty()) return s;
                }
            }
            return null;
        }

        boolean flag(String key, boolean ifAbsent) {
            JsonElement e = json.get(key);
            if (e == null || !e.isJsonPrimitive()) return ifAbsent;
            try {
                return e.getAsBoolean();
            } catch (Exception ex) {
                return ifAbsent;
            }
        }

        String title(Context context) {
            String title = text("title", "stdName", "name");
            return title != null ? title : context.getString(R.string.image_untitled);
        }
    }

    static String shortId(String id) {
        if (id == null) return "";
        return id.length() > 16 ? id.substring(0, 8) + "…" + id.substring(id.length() - 6) : id;
    }

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemCount() {
            return shown.size();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_work_row, parent, false);
            return new RecyclerView.ViewHolder(view) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            FavoriteStore.FavoriteItem item = shown.get(position);
            Snapshot s = Snapshot.of(item);
            View view = holder.itemView;
            TextView title = view.findViewById(R.id.work_title);
            TextView summary = view.findViewById(R.id.work_summary);
            TextView meta = view.findViewById(R.id.work_meta);
            ImageView thumb = view.findViewById(R.id.work_thumb);
            ImageView drag = view.findViewById(R.id.work_drag);

            title.setText(s.title(FavoritesActivity.this));
            String desc = s.text("desc", "summary");
            summary.setText(desc == null ? "" : desc);
            summary.setVisibility(desc == null ? View.GONE : View.VISIBLE);

            StringBuilder line = new StringBuilder();
            if (item.isMissing()) line.append(getString(R.string.favorites_not_found)).append(" · ");
            if (s.flag("closed", false)) {
                line.append(getString(R.string.closed)).append(" · ");
            } else if (!s.flag("active", true)) {
                line.append(getString(R.string.stopped)).append(" · ");
            }
            String owner = s.text("owner");
            if (owner != null) line.append(shortId(owner)).append(" · ");
            String ver = s.text("ver");
            if (ver != null) line.append("v").append(ver).append(" · ");
            line.append(shortId(item.getItemId()));
            meta.setText(line);

            thumb.setImageResource(kind.icon);
            thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            drag.setVisibility(View.VISIBLE);
            reorder.bindHandle(drag, holder);
            view.setOnClickListener(v -> open(item));
            view.setOnLongClickListener(v -> {
                askRemove(item);
                return true;
            });
        }
    }
}

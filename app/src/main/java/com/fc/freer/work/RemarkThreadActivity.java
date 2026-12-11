package com.fc.freer.work;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.fc.fc_ajdk.data.feipData.Remark;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.WorkManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A record's remarks, on their own page — reached from the card and the detail page of a work,
 * an App, a Service, a Protocol or a Code. The whole thread: the remarks on the record, the replies to those, and so on, read in one
 * search on the remarks' {@code rootId} and nested by their {@code onId}. Replies indent up to {@link RemarkRows#MAX_INDENT} levels; deeper ones stay at
 * that level and name the remark they answer.
 */
public class RemarkThreadActivity extends BaseCryptoActivity {
    private static final String EXTRA_TARGET_ID = "remark_thread_target_id";
    private static final String EXTRA_TARGET_TITLE = "remark_thread_target_title";
    /** A remark, as JSON, to open the composer replying to. */
    private static final String EXTRA_REPLY_TO = "remark_thread_reply_to";

    private String targetId;
    private String fid;
    private RemarkComposer composer;

    private View loadingView;
    private TextView countView;
    private TextView status;
    private LinearLayout list;
    private View moreButton;

    /** Every loaded remark of the thread, deleted ones too, in the order they were carved. */
    private final Map<String, Remark> loaded = new LinkedHashMap<>();
    private Remark cursor;
    private boolean loading;
    private boolean failed;
    private int generation;

    public static void open(Context context, String targetId, String targetTitle, Remark replyTo) {
        Intent intent = new Intent(context, RemarkThreadActivity.class);
        intent.putExtra(EXTRA_TARGET_ID, targetId);
        intent.putExtra(EXTRA_TARGET_TITLE, targetTitle);
        if (replyTo != null) intent.putExtra(EXTRA_REPLY_TO, JsonUtils.toJson(replyTo));
        context.startActivity(intent);
    }

    @Override
    protected int getLayoutId() {
        return R.layout.activity_remark_thread;
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.remarks_title);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        targetId = getIntent().getStringExtra(EXTRA_TARGET_ID);
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (targetId == null) {
            finish();
            return;
        }
        fid = FidManager.getInstance().getLiveFid();
        String title = getIntent().getStringExtra(EXTRA_TARGET_TITLE);
        ((TextView) findViewById(R.id.remark_thread_target)).setText(
                title == null || title.isEmpty() ? WorksActivity.shortId(targetId) : title);
        composer = new RemarkComposer(this, targetId, remark -> render());
        findViewById(R.id.remark_thread_add).setEnabled(composer.canSign());
        String replyJson = getIntent().getStringExtra(EXTRA_REPLY_TO);
        Remark replyTo = replyJson == null ? null : JsonUtils.fromJson(replyJson, Remark.class);
        if (replyTo != null && replyTo.getId() != null) composer.openReply(replyTo);
        load(true);
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        // Back from rating a remark: its mean moves only when the chain re-indexes, so re-read.
        if (targetId != null && !isSessionRedirected()) load(true);
    }

    @Override
    protected void initializeViews() {
        loadingView = findViewById(R.id.remark_thread_loading);
        countView = findViewById(R.id.remark_thread_count);
        status = findViewById(R.id.remark_thread_status);
        list = findViewById(R.id.remark_thread_list);
        moreButton = findViewById(R.id.remark_thread_more);
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.back_button).setOnClickListener(v -> finish());
        moreButton.setOnClickListener(v -> load(false));
        findViewById(R.id.remark_thread_add).setOnClickListener(v -> {
            composer.openOnRoot();
            showComposer();
        });
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
    }

    private void showComposer() {
        ScrollView scroll = findViewById(R.id.remark_thread_scroll);
        scroll.post(() -> scroll.smoothScrollTo(0, composer.view().getTop()));
    }

    // ---- reading ----

    private void load(boolean fresh) {
        if (loading) return;
        if (fresh) {
            generation++;
            loaded.clear();
            cursor = null;
        }
        loading = true;
        loadingView.setVisibility(View.VISIBLE);
        int requestGeneration = generation;
        Remark after = cursor;
        new Thread(() -> {
            List<Remark> page = WorkManager.remarkThread(targetId, after, WorkManager.REMARK_THREAD_PAGE);
            runOnUiThread(() -> {
                if (isFinishing() || requestGeneration != generation) return;
                loading = false;
                loadingView.setVisibility(View.GONE);
                failed = page == null;
                if (page == null) {
                    render();
                    return;
                }
                for (Remark remark : page) {
                    if (remark.getId() != null) loaded.put(remark.getId(), remark);
                }
                if (!page.isEmpty()) cursor = page.get(page.size() - 1);
                moreButton.setVisibility(page.size() >= WorkManager.REMARK_THREAD_PAGE ? View.VISIBLE : View.GONE);
                render();
            });
        }).start();
    }

    // ---- the tree ----

    private void render() {
        List<Remark> all = new ArrayList<>(loaded.values());
        all.addAll(RemarkComposer.unindexed(r -> targetId.equals(r.getRootId()), loaded.keySet()));

        Set<String> ids = new HashSet<>();
        for (Remark remark : all) ids.add(remark.getId());
        Map<String, List<Remark>> children = new HashMap<>();
        List<Remark> tops = new ArrayList<>();
        for (Remark remark : all) {
            String parent = remark.getOnId();
            // A remark whose parent is not here (the record itself, or an id the index lacks) is a top.
            if (parent == null || !ids.contains(parent) || parent.equals(remark.getId())) {
                tops.add(remark);
            } else {
                children.computeIfAbsent(parent, k -> new ArrayList<>()).add(remark);
            }
        }

        list.removeAllViews();
        int[] live = {0};
        RemarkRows.Actions actions = new RemarkRows.Actions() {
            @Override
            public void reply(Remark remark) {
                composer.openReply(remark);
                showComposer();
            }

            @Override
            public void deleted(Remark remark) {
                remark.setDeleted(true);
                render();
            }
        };
        Map<String, Remark> byId = new HashMap<>();
        for (Remark remark : all) byId.put(remark.getId(), remark);
        for (Remark top : tops) add(top, 0, children, byId, actions, live);

        countView.setText(live[0] == 0 ? "" : getString(R.string.remarks_title_count, live[0]));
        if (failed) {
            status.setText(R.string.remarks_load_failed);
            status.setVisibility(View.VISIBLE);
        } else if (list.getChildCount() == 0 && !loading) {
            status.setText(R.string.remarks_empty);
            status.setVisibility(View.VISIBLE);
        } else {
            status.setVisibility(View.GONE);
        }
    }

    /**
     * Adds {@code remark} and its replies, depth first. A deleted remark shows only as a
     * placeholder, and only when a live reply hangs under it.
     */
    private void add(Remark remark, int depth, Map<String, List<Remark>> children, Map<String, Remark> byId,
                     RemarkRows.Actions actions, int[] live) {
        boolean deleted = Boolean.TRUE.equals(remark.isDeleted());
        if (deleted && !hasLive(remark, children)) return;
        if (!deleted) live[0]++;
        String parentTitle = null;
        if (depth > RemarkRows.MAX_INDENT) {
            Remark parent = byId.get(remark.getOnId());
            if (parent != null) parentTitle = RemarkRows.title(this, parent);
        }
        list.addView(RemarkRows.row(this, remark, fid, composer.canSign(), depth, parentTitle, actions));
        List<Remark> replies = children.get(remark.getId());
        if (replies == null) return;
        for (Remark reply : replies) add(reply, depth + 1, children, byId, actions, live);
    }

    private static boolean hasLive(Remark remark, Map<String, List<Remark>> children) {
        List<Remark> replies = children.get(remark.getId());
        if (replies == null) return false;
        for (Remark reply : replies) {
            if (!Boolean.TRUE.equals(reply.isDeleted()) || hasLive(reply, children)) return true;
        }
        return false;
    }
}

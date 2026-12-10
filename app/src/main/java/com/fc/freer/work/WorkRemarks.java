package com.fc.freer.work;

import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fc.fc_ajdk.data.feipData.Remark;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.manager.WorkManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The remarks on one published work (FEIP22) — the ones made on the work itself, not the
 * replies to them — and the composer that adds another, as the strip under a work on Freer Mac
 * ({@code RemarkThreadView}). The whole thread, replies included, is on
 * {@link RemarkThreadActivity}, reached by the link under the list or by Reply on a row.
 *
 * <p>A remark's {@code onId} holds the work's record id, so the thread follows the work through
 * its editions. Each remark costs a carve, which is what keeps a thread from being free to flood.
 */
final class WorkRemarks {
    private final BaseCryptoActivity activity;
    private final String targetId;
    private final String targetTitle;
    private final String fid;

    private final View loadingView;
    private final Button addButton;
    private final RemarkComposer composer;
    private final TextView status;
    private final LinearLayout list;
    private final Button moreButton;
    private final Button threadButton;

    private final List<Remark> remarks = new ArrayList<>();
    private boolean loading;
    private int generation;

    WorkRemarks(BaseCryptoActivity activity, String targetId, String targetTitle, String fid) {
        this.activity = activity;
        this.targetId = targetId;
        this.targetTitle = targetTitle;
        this.fid = fid;

        activity.findViewById(R.id.work_remarks_section).setVisibility(View.VISIBLE);
        loadingView = activity.findViewById(R.id.work_remarks_loading);
        addButton = activity.findViewById(R.id.work_remark_add);
        status = activity.findViewById(R.id.work_remarks_status);
        list = activity.findViewById(R.id.work_remark_list);
        moreButton = activity.findViewById(R.id.work_remarks_more);
        threadButton = activity.findViewById(R.id.work_remarks_thread);
        composer = new RemarkComposer(activity, targetId, remark -> {
            addButton.setText(R.string.remark_add);
            status.setVisibility(View.GONE);
            render();
        });

        addButton.setEnabled(composer.canSign());
        addButton.setOnClickListener(v -> {
            if (composer.isOpen()) {
                composer.close();
                addButton.setText(R.string.remark_add);
            } else {
                composer.openOnRoot();
                addButton.setText(R.string.cancel);
            }
        });
        moreButton.setOnClickListener(v -> load(false));
        threadButton.setOnClickListener(v -> RemarkThreadActivity.open(activity, targetId, targetTitle, null));
    }

    // ---- reading ----

    /** Reads the remarks from their start ({@code fresh}) or their next page, and the thread's size. */
    void load(boolean fresh) {
        if (loading) return;
        if (fresh) {
            generation++;
            remarks.clear();
        }
        loading = true;
        loadingView.setVisibility(View.VISIBLE);
        int requestGeneration = generation;
        Remark after = lastIndexed();
        new Thread(() -> {
            List<Remark> page = WorkManager.remarksOn(targetId, after, WorkManager.REMARK_PAGE);
            Long threadSize = fresh ? WorkManager.remarkThreadCount(targetId) : null;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || requestGeneration != generation) return;
                loading = false;
                loadingView.setVisibility(View.GONE);
                if (fresh) showThreadLink(threadSize);
                if (page == null) {
                    status.setText(R.string.remarks_load_failed);
                    status.setVisibility(View.VISIBLE);
                    render();
                    return;
                }
                for (Remark remark : page) {
                    if (!contains(remark.getId())) remarks.add(remark);
                }
                moreButton.setVisibility(page.size() >= WorkManager.REMARK_PAGE ? View.VISIBLE : View.GONE);
                status.setVisibility(View.GONE);
                render();
            });
        }).start();
    }

    /** The link to the whole thread, once it holds anything. */
    private void showThreadLink(Long size) {
        if (size == null || size <= 0) {
            threadButton.setVisibility(View.GONE);
            return;
        }
        threadButton.setText(activity.getString(R.string.remarks_thread_all, size.intValue()));
        threadButton.setVisibility(View.VISIBLE);
    }

    private Remark lastIndexed() {
        for (int i = remarks.size() - 1; i >= 0; i--) {
            if (remarks.get(i).getLastHeight() != null) return remarks.get(i);
        }
        return null;
    }

    private boolean contains(String id) {
        for (Remark remark : remarks) if (remark.getId() != null && remark.getId().equals(id)) return true;
        return false;
    }

    /** The loaded remarks, then this phone's carves on the work the index has not returned yet. */
    private List<Remark> shown() {
        List<Remark> out = new ArrayList<>(remarks);
        Set<String> indexed = new HashSet<>();
        for (Remark remark : remarks) indexed.add(remark.getId());
        out.addAll(RemarkComposer.unindexed(r -> targetId.equals(r.getOnId()), indexed));
        return out;
    }

    private void render() {
        list.removeAllViews();
        List<Remark> rows = shown();
        TextView header = activity.findViewById(R.id.work_remarks_header);
        header.setText(rows.isEmpty() ? activity.getString(R.string.remarks_title)
                : activity.getString(R.string.remarks_title_count, rows.size()));
        if (rows.isEmpty() && status.getVisibility() != View.VISIBLE) {
            status.setText(R.string.remarks_empty);
            status.setVisibility(View.VISIBLE);
        }
        RemarkRows.Actions actions = new RemarkRows.Actions() {
            @Override
            public void reply(Remark remark) {
                RemarkThreadActivity.open(activity, targetId, targetTitle, remark);
            }

            @Override
            public void deleted(Remark remark) {
                remarks.removeIf(r -> remark.getId().equals(r.getId()));
                render();
            }
        };
        for (Remark remark : rows) {
            list.addView(RemarkRows.row(activity, remark, fid, composer.canSign(), 0, null, actions));
        }
    }
}

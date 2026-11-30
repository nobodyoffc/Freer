package com.fc.freer.work;

import android.content.Intent;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Remark;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.home.RateActivity;
import com.fc.freer.manager.ContactManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The remarks anchored to one published work (FEIP22), and the composer that adds another, as
 * the strip under a work on Freer Mac ({@code RemarkThreadView}).
 *
 * <p>A remark's {@code onDid} holds the work's record id, so the thread follows the work through
 * its editions. Its title and summary are carved; a longer text, when written, goes to DISK and
 * the remark names it by did. Each remark costs a carve, which is what keeps a thread from being
 * free to flood. A remark's publisher may delete it; anyone else may rate it.
 */
final class WorkRemarks {
    /** Remarks this phone carved, shown until the index returns them: target id → remarks. */
    private static final Map<String, List<Remark>> recent = new ConcurrentHashMap<>();

    private final BaseCryptoActivity activity;
    private final String targetId;
    private final String fid;
    private final boolean canSign;

    private final View section;
    private final View loadingView;
    private final Button addButton;
    private final View composer;
    private final TextInputEditText titleInput;
    private final TextInputEditText summaryInput;
    private final TextInputEditText bodyInput;
    private final TextView bytesView;
    private final Button publishButton;
    private final TextView status;
    private final LinearLayout list;
    private final Button moreButton;

    private final List<Remark> remarks = new ArrayList<>();
    private boolean loading;
    private boolean posting;
    private int generation;

    WorkRemarks(BaseCryptoActivity activity, String targetId, String fid) {
        this.activity = activity;
        this.targetId = targetId;
        this.fid = fid;
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        this.canSign = keyInfo != null && keyInfo.getPrikeyCipher() != null;

        section = activity.findViewById(R.id.work_remarks_section);
        loadingView = activity.findViewById(R.id.work_remarks_loading);
        addButton = activity.findViewById(R.id.work_remark_add);
        composer = activity.findViewById(R.id.work_remark_composer);
        titleInput = activity.findViewById(R.id.work_remark_title);
        summaryInput = activity.findViewById(R.id.work_remark_summary);
        bodyInput = activity.findViewById(R.id.work_remark_body);
        bytesView = activity.findViewById(R.id.work_remark_bytes);
        publishButton = activity.findViewById(R.id.work_remark_publish);
        status = activity.findViewById(R.id.work_remarks_status);
        list = activity.findViewById(R.id.work_remark_list);
        moreButton = activity.findViewById(R.id.work_remarks_more);

        section.setVisibility(View.VISIBLE);
        addButton.setEnabled(canSign);
        addButton.setOnClickListener(v -> {
            boolean open = composer.getVisibility() != View.VISIBLE;
            composer.setVisibility(open ? View.VISIBLE : View.GONE);
            addButton.setText(open ? R.string.cancel : R.string.remark_add);
            if (open) titleInput.requestFocus();
        });
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                renderBytes();
            }
        };
        titleInput.addTextChangedListener(watcher);
        summaryInput.addTextChangedListener(watcher);
        bodyInput.addTextChangedListener(watcher);
        publishButton.setOnClickListener(v -> publish());
        moreButton.setOnClickListener(v -> load(false));
        renderBytes();
    }

    // ---- reading ----

    /** Reads the thread from its start ({@code fresh}) or its next page. */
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
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || requestGeneration != generation) return;
                loading = false;
                loadingView.setVisibility(View.GONE);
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

    /** The loaded thread, then this phone's carves the index has not returned yet. */
    private List<Remark> shown() {
        List<Remark> out = new ArrayList<>(remarks);
        List<Remark> mine = recent.get(targetId);
        if (mine != null) {
            for (Remark remark : new ArrayList<>(mine)) {
                if (contains(remark.getId())) {
                    mine.remove(remark);
                } else {
                    out.add(remark);
                }
            }
        }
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
        for (Remark remark : rows) list.addView(row(remark));
    }

    private View row(Remark remark) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, dp(8));
        boolean mine = fid != null && fid.equals(remark.getPublisher());
        boolean broadcast = remark.getLastHeight() == null;

        TextView title = new TextView(activity);
        StringBuilder head = new StringBuilder(remark.getTitle() == null || remark.getTitle().isEmpty()
                ? activity.getString(R.string.remark_untitled) : remark.getTitle());
        if (mine) head.append("  · ").append(activity.getString(R.string.remark_you));
        if (broadcast) head.append("  · ").append(activity.getString(R.string.remark_broadcast));
        title.setText(head);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(title);

        if (remark.getSummary() != null && !remark.getSummary().isEmpty()) {
            TextView summary = new TextView(activity);
            summary.setText(remark.getSummary());
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            summary.setTextIsSelectable(true);
            box.addView(summary);
        }

        StringBuilder meta = new StringBuilder(publisherLabel(remark.getPublisher()));
        Long time = remark.getBirthTime() != null ? remark.getBirthTime() : remark.getLastTime();
        if (time != null) {
            meta.append(" · ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                    .format(new Date(time * 1000)));
        }
        if (remark.gettRate() != null && remark.gettCdd() != null && remark.gettCdd() > 0) {
            meta.append(String.format(Locale.ROOT, " · ★%.1f (%d cd)", remark.gettRate(), remark.gettCdd()));
        }
        TextView metaView = new TextView(activity);
        metaView.setText(meta);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        metaView.setTextColor(ContextCompat.getColor(activity, R.color.hint));
        box.addView(metaView);

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        if (remark.getDid() != null) actions.addView(action(R.string.remark_read, v -> readBody(remark)));
        if (mine && canSign && !broadcast) actions.addView(action(R.string.delete, v -> confirmDelete(remark)));
        // FEIP22 bars the publisher from rating their own remark.
        if (!mine && canSign && !broadcast) actions.addView(action(R.string.work_rate, v -> {
            Intent intent = new Intent(activity, RateActivity.class);
            intent.putExtra(RateActivity.EXTRA_REMARK_JSON, JsonUtils.toJson(remark));
            activity.startActivity(intent);
        }));
        if (actions.getChildCount() > 0) box.addView(actions);
        return box;
    }

    private TextView action(int label, View.OnClickListener listener) {
        TextView view = new TextView(activity);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setTextColor(ContextCompat.getColor(activity, R.color.accent));
        view.setPadding(0, dp(4), dp(20), dp(4));
        view.setOnClickListener(listener);
        return view;
    }

    private String publisherLabel(String publisher) {
        if (publisher == null) return "—";
        String label = null;
        try {
            ContactManager contacts = ContactManager.getInstance();
            if (contacts != null) label = contacts.getLabel(publisher);
        } catch (Exception ignored) {
            // The FID alone.
        }
        String shortFid = WorksActivity.shortId(publisher);
        return label == null || label.isEmpty() ? shortFid : label + " (" + shortFid + ")";
    }

    /** Fetches the remark's longer text from DISK, checked against its did, and shows it. */
    private void readBody(Remark remark) {
        ToastUtils.makeText(activity, R.string.text_fetching);
        Work body = new Work();
        body.setDid(remark.getDid());
        body.setLocas(remark.getLocas());
        new Thread(() -> {
            File file = WorkManager.fetch(activity, WorkKind.TEXT, body);
            String text = null;
            if (file != null && file.length() <= (1 << 20)) {
                try {
                    text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                } catch (Exception ignored) {
                    // Reported below.
                }
            }
            String shown = text;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (shown == null) {
                    ToastUtils.makeText(activity, R.string.image_not_verified);
                    return;
                }
                TextView view = new TextView(activity);
                view.setText(shown);
                view.setTextIsSelectable(true);
                view.setPadding(dp(20), dp(12), dp(20), 0);
                android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
                scroll.addView(view);
                new AlertDialog.Builder(activity)
                        .setTitle(remark.getTitle())
                        .setView(scroll)
                        .setPositiveButton(R.string.confirm, null)
                        .show();
            });
        }).start();
    }

    // ---- writing ----

    /** The carve as it would be, with placeholders where the upload decides. */
    private String probe() {
        boolean hasBody = !raw(bodyInput).trim().isEmpty();
        return WorkManager.remarkPublishJson(text(titleInput), targetId, hasBody ? "0".repeat(64) : null,
                text(summaryInput), hasBody ? List.of("(sid)" + "0".repeat(64)) : null);
    }

    private void renderBytes() {
        int left = Constants.MaxOpReturnSize - probe().getBytes(StandardCharsets.UTF_8).length;
        bytesView.setText(left >= 0 ? activity.getString(R.string.remark_bytes_left, left)
                : activity.getString(R.string.remark_bytes_over, -left));
        bytesView.setTextColor(ContextCompat.getColor(activity, left >= 0 ? R.color.hint : R.color.accent));
        publishButton.setEnabled(!posting && canSign && left >= 0 && !text(titleInput).isEmpty());
    }

    private void publish() {
        if (posting) return;
        String title = text(titleInput);
        if (title.isEmpty()) {
            ToastUtils.makeText(activity, R.string.image_title_required);
            return;
        }
        String summary = text(summaryInput);
        String body = raw(bodyInput);
        boolean hasBody = !body.trim().isEmpty();
        if (!WorkManager.fitsOpReturn(probe())) {
            ToastUtils.makeText(activity, R.string.remark_too_large);
            return;
        }
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (keyInfo == null) {
            ToastUtils.makeText(activity, R.string.no_active_fid);
            return;
        }
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(keyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(activity, R.string.failed_to_get_private_key);
            return;
        }
        String sender = keyInfo.getId();
        setPosting(true);
        new Thread(() -> {
            String did = null;
            List<String> locas = null;
            if (hasBody) {
                try {
                    WorkManager.Upload upload = WorkManager.uploadText(activity, sender, body, title + ".txt",
                            "text/plain", null);
                    did = upload.did;
                    locas = upload.locas;
                } catch (WorkManager.UploadException e) {
                    activity.runOnUiThread(() -> {
                        setPosting(false);
                        ToastUtils.makeText(activity, e.getMessage());
                    });
                    return;
                }
            }
            String json = WorkManager.remarkPublishJson(title, targetId, did, summary, locas);
            String finalDid = did;
            List<String> finalLocas = locas;
            WorkManager.carve(activity, sender, prikey, json, new WorkManager.CarveCallback() {
                @Override
                public void onCarved(String txId) {
                    Remark remark = new Remark();
                    remark.setId(txId);
                    remark.setTitle(title);
                    remark.setSummary(summary.isEmpty() ? null : summary);
                    remark.setDid(finalDid);
                    remark.setLocas(finalLocas == null || finalLocas.isEmpty() ? null : finalLocas);
                    remark.setOnDid(targetId);
                    remark.setPublisher(sender);
                    remark.setBirthTime(System.currentTimeMillis() / 1000);
                    remark.setLastTxId(txId);
                    remark.setDeleted(false);
                    recent.computeIfAbsent(targetId, k -> Collections.synchronizedList(new ArrayList<>())).add(remark);
                    titleInput.setText("");
                    summaryInput.setText("");
                    bodyInput.setText("");
                    composer.setVisibility(View.GONE);
                    addButton.setText(R.string.remark_add);
                    setPosting(false);
                    status.setVisibility(View.GONE);
                    ToastUtils.makeText(activity, R.string.remark_published);
                    render();
                }

                @Override
                public void onFailed(String message) {
                    setPosting(false);
                    ToastUtils.makeText(activity, activity.getString(R.string.image_carve_failed) + ": " + message);
                }
            });
        }).start();
    }

    private void confirmDelete(Remark remark) {
        new AlertDialog.Builder(activity)
                .setMessage(R.string.remark_delete_confirm)
                .setPositiveButton(R.string.delete, (d, w) -> delete(remark))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void delete(Remark remark) {
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (keyInfo == null) {
            ToastUtils.makeText(activity, R.string.no_active_fid);
            return;
        }
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(keyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(activity, R.string.failed_to_get_private_key);
            return;
        }
        String json = WorkManager.remarkDeleteJson(Collections.singletonList(remark.getId()));
        new Thread(() -> WorkManager.carve(activity, keyInfo.getId(), prikey, json, new WorkManager.CarveCallback() {
            @Override
            public void onCarved(String txId) {
                remarks.removeIf(r -> remark.getId().equals(r.getId()));
                ToastUtils.makeText(activity, R.string.remark_deleted);
                render();
            }

            @Override
            public void onFailed(String message) {
                ToastUtils.makeText(activity, activity.getString(R.string.image_carve_failed) + ": " + message);
            }
        })).start();
    }

    private void setPosting(boolean value) {
        posting = value;
        publishButton.setText(value ? R.string.remark_publishing : R.string.remark_publish);
        renderBytes();
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density);
    }

    private static String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    private static String raw(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }
}

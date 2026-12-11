package com.fc.freer.work;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Remark;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.textfield.TextInputEditText;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * Writes one remark (FEIP22) on {@code onId}: a work, an App, a Service, a Protocol or a Code, or another remark when it is a reply.
 * Its title and summary are carved; a longer text, when written, goes to DISK and the remark
 * names it by did. Bound to an included {@code layout/remark_composer}.
 */
final class RemarkComposer {
    interface Listener {
        void onPublished(Remark remark);
    }

    /** Remarks this phone carved, shown until the index returns them. */
    private static final List<Remark> recent = Collections.synchronizedList(new ArrayList<>());

    private final BaseCryptoActivity activity;
    private final String rootId;
    private final Listener listener;
    private final boolean canSign;

    private final View root;
    private final TextView replyTo;
    private final TextInputEditText titleInput;
    private final TextInputEditText summaryInput;
    private final TextInputEditText bodyInput;
    private final TextView bytesView;
    private final Button publishButton;

    private String onId;
    /** What the indexer will give the remark being written: 1 on the target, parent's + 1 on a reply. */
    private int depth = 1;
    private boolean posting;

    /**
     * @param rootId the thread this composer writes into: the id every remark it carves is
     *               stamped with locally, as the parser will stamp it
     */
    RemarkComposer(BaseCryptoActivity activity, String rootId, Listener listener) {
        this.activity = activity;
        this.rootId = rootId;
        this.onId = rootId;
        this.listener = listener;
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        this.canSign = keyInfo != null && keyInfo.getPrikeyCipher() != null;

        root = activity.findViewById(R.id.remark_composer);
        replyTo = activity.findViewById(R.id.remark_reply_to);
        titleInput = activity.findViewById(R.id.remark_title);
        summaryInput = activity.findViewById(R.id.remark_summary);
        bodyInput = activity.findViewById(R.id.remark_body);
        bytesView = activity.findViewById(R.id.remark_bytes);
        publishButton = activity.findViewById(R.id.remark_publish);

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
        renderBytes();
    }

    boolean canSign() {
        return canSign;
    }

    boolean isOpen() {
        return root.getVisibility() == View.VISIBLE;
    }

    /** Opens on the thread's own target. */
    void openOnRoot() {
        depth = 1;
        open(rootId, null);
    }

    /** Opens as a reply to {@code parent}. */
    void openReply(Remark parent) {
        depth = (parent.getDepth() != null ? parent.getDepth() : 1) + 1;
        open(parent.getId(), RemarkRows.title(activity, parent));
    }

    private void open(String target, String parentTitle) {
        onId = target;
        if (parentTitle == null) {
            replyTo.setVisibility(View.GONE);
        } else {
            replyTo.setText(activity.getString(R.string.remark_reply_to, parentTitle));
            replyTo.setVisibility(View.VISIBLE);
        }
        root.setVisibility(View.VISIBLE);
        renderBytes();
        titleInput.requestFocus();
    }

    void close() {
        root.setVisibility(View.GONE);
        onId = rootId;
        depth = 1;
    }

    View view() {
        return root;
    }

    // ---- this phone's carves ----

    /**
     * This phone's carves that {@code wanted} accepts and the index has not returned yet:
     * those whose id is in {@code indexed} are dropped from the list for good.
     */
    static List<Remark> unindexed(Predicate<Remark> wanted, Collection<String> indexed) {
        List<Remark> out = new ArrayList<>();
        synchronized (recent) {
            recent.removeIf(remark -> indexed.contains(remark.getId()));
            for (Remark remark : recent) if (wanted.test(remark)) out.add(remark);
        }
        return out;
    }

    // ---- writing ----

    /** The carve as it would be, with placeholders where the upload decides. */
    private String probe() {
        boolean hasBody = !raw(bodyInput).trim().isEmpty();
        return WorkManager.remarkPublishJson(text(titleInput), onId, hasBody ? "0".repeat(64) : null,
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
        String target = onId;
        int level = depth;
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
            String json = WorkManager.remarkPublishJson(title, target, did, summary, locas);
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
                    remark.setOnId(target);
                    remark.setRootId(rootId);
                    remark.setDepth(level);
                    remark.setPublisher(sender);
                    remark.setBirthTime(System.currentTimeMillis() / 1000);
                    remark.setLastTxId(txId);
                    remark.setDeleted(false);
                    recent.add(remark);
                    titleInput.setText("");
                    summaryInput.setText("");
                    bodyInput.setText("");
                    close();
                    setPosting(false);
                    ToastUtils.makeText(activity, R.string.remark_published);
                    listener.onPublished(remark);
                }

                @Override
                public void onFailed(String message) {
                    setPosting(false);
                    ToastUtils.makeText(activity, activity.getString(R.string.image_carve_failed) + ": " + message);
                }
            });
        }).start();
    }

    private void setPosting(boolean value) {
        posting = value;
        publishButton.setText(value ? R.string.remark_publishing : R.string.remark_publish);
        renderBytes();
    }

    private static String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    private static String raw(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }
}

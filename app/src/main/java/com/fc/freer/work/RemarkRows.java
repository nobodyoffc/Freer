package com.fc.freer.work;

import android.content.Intent;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

/**
 * One remark as a row — title, summary, publisher and time, rating — with what can be done to
 * it: read its longer text, reply, rate (anyone but its publisher), delete (its publisher).
 */
final class RemarkRows {
    interface Actions {
        void reply(Remark remark);

        /** After the delete was carved. */
        void deleted(Remark remark);
    }

    /** How many levels a thread indents; deeper replies sit at this level and name their parent. */
    static final int MAX_INDENT = 3;

    private RemarkRows() {
    }

    static String title(BaseCryptoActivity activity, Remark remark) {
        return remark.getTitle() == null || remark.getTitle().isEmpty()
                ? activity.getString(R.string.remark_untitled) : remark.getTitle();
    }

    /**
     * @param depth       0 for a remark on the work, 1 for a reply to one, and so on
     * @param parentTitle shown above a reply deeper than {@link #MAX_INDENT}, else null
     */
    static View row(BaseCryptoActivity activity, Remark remark, String fid, boolean canSign, int depth,
                    String parentTitle, Actions actions) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 14) * Math.min(depth, MAX_INDENT), dp(activity, 8), 0, dp(activity, 8));

        if (parentTitle != null) {
            TextView parent = new TextView(activity);
            parent.setText(activity.getString(R.string.remark_reply_marker, parentTitle));
            parent.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            parent.setTextColor(ContextCompat.getColor(activity, R.color.hint));
            parent.setMaxLines(1);
            parent.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(parent);
        }

        if (Boolean.TRUE.equals(remark.isDeleted())) {
            // Kept only to hold its replies in place.
            TextView gone = new TextView(activity);
            gone.setText(R.string.remark_deleted_placeholder);
            gone.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            gone.setTextColor(ContextCompat.getColor(activity, R.color.hint));
            box.addView(gone);
            return box;
        }

        boolean mine = fid != null && fid.equals(remark.getPublisher());
        boolean broadcast = remark.getLastHeight() == null;

        TextView title = new TextView(activity);
        StringBuilder head = new StringBuilder(title(activity, remark));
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

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        if (remark.getDid() != null) row.addView(action(activity, R.string.remark_read, v -> readBody(activity, remark)));
        // A reply needs the remark on chain: its id is what the reply names.
        if (canSign && !broadcast) {
            row.addView(action(activity, R.string.remark_reply, v -> actions.reply(remark)));
        }
        if (mine && canSign && !broadcast) {
            row.addView(action(activity, R.string.delete, v -> confirmDelete(activity, remark, actions)));
        }
        // Offered to the publisher too, as on an App or Code: the Rate page refuses
        // their own rating (FEIP22) but still opens its Records.
        if (canSign && !broadcast) row.addView(action(activity, R.string.work_rate, v -> {
            Intent intent = new Intent(activity, RateActivity.class);
            intent.putExtra(RateActivity.EXTRA_REMARK_JSON, JsonUtils.toJson(remark));
            activity.startActivity(intent);
        }));
        if (row.getChildCount() > 0) box.addView(row);
        return box;
    }

    private static TextView action(BaseCryptoActivity activity, int label, View.OnClickListener listener) {
        TextView view = new TextView(activity);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setTextColor(ContextCompat.getColor(activity, R.color.accent));
        view.setPadding(0, dp(activity, 4), dp(activity, 20), dp(activity, 4));
        view.setOnClickListener(listener);
        return view;
    }

    private static String publisherLabel(String publisher) {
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
    private static void readBody(BaseCryptoActivity activity, Remark remark) {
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
                view.setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), 0);
                ScrollView scroll = new ScrollView(activity);
                scroll.addView(view);
                new AlertDialog.Builder(activity)
                        .setTitle(remark.getTitle())
                        .setView(scroll)
                        .setPositiveButton(R.string.confirm, null)
                        .show();
            });
        }).start();
    }

    private static void confirmDelete(BaseCryptoActivity activity, Remark remark, Actions actions) {
        new AlertDialog.Builder(activity)
                .setMessage(R.string.remark_delete_confirm)
                .setPositiveButton(R.string.delete, (d, w) -> delete(activity, remark, actions))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private static void delete(BaseCryptoActivity activity, Remark remark, Actions actions) {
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
                ToastUtils.makeText(activity, R.string.remark_deleted);
                actions.deleted(remark);
            }

            @Override
            public void onFailed(String message) {
                ToastUtils.makeText(activity, activity.getString(R.string.image_carve_failed) + ": " + message);
            }
        })).start();
    }

    static int dp(BaseCryptoActivity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density);
    }
}

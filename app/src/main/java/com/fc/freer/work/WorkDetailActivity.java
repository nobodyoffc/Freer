package com.fc.freer.work;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.favorite.FavoriteStore;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.TokenLogoManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * One published Text, Image or Video: its record, and for the publisher update, delete and
 * recover. Nothing is downloaded here unasked: a picture, cover or text already on this phone
 * is shown, and the open icons beside the DID and cover fields fetch and show the rest on
 * {@link WorkViewerActivity}.
 */
public class WorkDetailActivity extends BaseCryptoActivity {
    public static final String EXTRA_WORK = "work_json";

    private WorkKind kind;
    private Work work;
    private String fid;
    private boolean changed;

    private ActivityResultLauncher<Intent> updateLauncher;
    private WorkRemarks remarks;

    @Override
    protected int getLayoutId() {
        return R.layout.activity_work_detail;
    }

    @Override
    protected String getActivityTitle() {
        return getString(WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA)).menuLabel);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        kind = WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA));
        updateLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
            String json = result.getData().getStringExtra(EXTRA_WORK);
            if (json != null) {
                work = JsonUtils.fromJson(json, Work.class);
                markChanged();
                render();
            }
        });
        String json = getIntent().getStringExtra(EXTRA_WORK);
        work = json == null ? null : JsonUtils.fromJson(json, Work.class);
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (work == null) {
            finish();
            return;
        }
        fid = FidManager.getInstance().getLiveFid();
        render();
        if (work.getId() != null) {
            remarks = new WorkRemarks(this, work.getId(), fid);
            remarks.load(true);
        }
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        // Back from rating a remark: its mean moves only when the chain re-indexes, so re-read.
        if (remarks != null) remarks.load(true);
        // Back from the viewer: what it fetched is on the phone now.
        if (work != null) showLocal();
    }

    @Override
    protected void initializeViews() {
        // Filled by render().
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.back_button).setOnClickListener(v -> finish());
        findViewById(R.id.work_copy_button).setOnClickListener(v -> copy(work.getId()));
        ImageButton edit = findViewById(R.id.work_edit_button);
        edit.setContentDescription(getString(WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA)).updateTitle));
        edit.setOnClickListener(v -> {
            Intent intent = new Intent(this, PublishWorkActivity.class);
            intent.putExtra(WorkKind.EXTRA, kind.name());
            intent.putExtra(EXTRA_WORK, JsonUtils.toJson(work));
            updateLauncher.launch(intent);
        });
        findViewById(R.id.work_delete_button).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(kind.deleteConfirm)
                .setPositiveButton(R.string.delete, (d, w) -> setDeleted(true))
                .setNegativeButton(R.string.cancel, null)
                .show());
        findViewById(R.id.work_recover_button).setOnClickListener(v -> setDeleted(false));
        findViewById(R.id.work_picture).setOnClickListener(v -> WorkViewerActivity.open(this, kind, work));
        findViewById(R.id.work_cover).setOnClickListener(v -> WorkViewerActivity.openCover(this, kind, work));
        findViewById(R.id.work_favorite_button).setOnClickListener(v -> toggleFavorite());
        findViewById(R.id.work_rate_button).setOnClickListener(v -> {
            Intent intent = new Intent(this, com.fc.freer.home.RateActivity.class);
            intent.putExtra(com.fc.freer.home.RateActivity.EXTRA_WORK_JSON, JsonUtils.toJson(work));
            intent.putExtra(WorkKind.EXTRA, kind.name());
            startActivity(intent);
        });
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
    }

    /** The bookmark: filled while this work is a favorite. Hidden for a work with no chain id. */
    private void showFavorite() {
        ImageButton button = findViewById(R.id.work_favorite_button);
        if (fid == null || work.getId() == null) {
            button.setVisibility(View.GONE);
            return;
        }
        button.setVisibility(View.VISIBLE);
        String id = work.getId();
        new Thread(() -> {
            boolean on = new FavoriteStore(fid).contains(FavoriteKind.of(kind), id);
            runOnUiThread(() -> setFavoriteIcon(button, on));
        }).start();
    }

    private void setFavoriteIcon(ImageButton button, boolean on) {
        button.setImageResource(on ? R.drawable.ic_bookmark_filled : R.drawable.ic_bookmark);
        button.setContentDescription(getString(on ? R.string.favorites_remove : R.string.favorites_add));
        button.setTag(on);
    }

    private void toggleFavorite() {
        ImageButton button = findViewById(R.id.work_favorite_button);
        boolean on = Boolean.TRUE.equals(button.getTag());
        Work record = work;
        new Thread(() -> {
            FavoriteStore store = new FavoriteStore(fid);
            FavoriteKind favoriteKind = FavoriteKind.of(kind);
            FavoriteStore.AddResult result = null;
            if (on) {
                store.remove(favoriteKind, record.getId());
            } else {
                result = store.add(favoriteKind, record.getId(), record);
            }
            FavoriteStore.AddResult added = result;
            runOnUiThread(() -> {
                if (added == FavoriteStore.AddResult.FULL) {
                    ToastUtils.makeText(this, getString(R.string.favorites_full, FavoriteStore.MAX_PER_KIND));
                    return;
                }
                setFavoriteIcon(button, !on);
                ToastUtils.makeText(this, on ? R.string.favorites_removed : R.string.favorites_added);
                markChanged();
            });
        }).start();
    }

    private void render() {
        boolean owner = WorkManager.isOwner(work, fid);
        boolean deleted = Boolean.TRUE.equals(work.getDeleted());
        findViewById(R.id.work_edit_button).setVisibility(owner && !deleted ? View.VISIBLE : View.GONE);
        findViewById(R.id.work_delete_button).setVisibility(owner && !deleted ? View.VISIBLE : View.GONE);
        findViewById(R.id.work_recover_button).setVisibility(owner && deleted ? View.VISIBLE : View.GONE);
        // Rule 13 of FEIP21/24/25: the publisher's own rating is ignored, so it is not offered.
        findViewById(R.id.work_rate_button).setVisibility(
                !owner && !deleted && fid != null && work.getId() != null ? View.VISIBLE : View.GONE);
        showFavorite();

        LinearLayout fields = findViewById(R.id.work_fields);
        fields.removeAllViews();
        field(fields, R.string.image_field_title, work.getTitle(), false);
        field(fields, kind.fieldId, work.getId(), true);
        field(fields, R.string.image_field_ver, work.getVer(), false);
        field(fields, R.string.image_field_publisher, work.getPublisher(), true);
        field(fields, R.string.image_field_summary, work.getSummary(), false);
        if (kind.hasType()) field(fields, R.string.text_field_type, work.getType(), false);
        field(fields, R.string.image_field_authors, join(work.getAuthors()), false);
        field(fields, R.string.image_field_format, work.getFormat(), false);
        field(fields, R.string.image_field_lang, work.getLang(), false);
        field(fields, R.string.image_field_did, work.getDid(), true,
                hasDid() ? (kind == WorkKind.VIDEO ? R.drawable.ic_play : R.drawable.ic_visibility) : 0,
                () -> WorkViewerActivity.open(this, kind, work));
        if (kind.hasCover()) {
            field(fields, R.string.work_field_cover, work.getCover(), true,
                    WorkViewerActivity.validDid(work.getCover()) ? R.drawable.ic_visibility : 0,
                    () -> WorkViewerActivity.openCover(this, kind, work));
        }
        locas(fields, work.getLocas());
        field(fields, R.string.image_field_height,
                work.getBirthHeight() == null ? null : String.valueOf(work.getBirthHeight()), false);
        if (work.gettCdd() != null && work.gettCdd() > 0 && work.gettRate() != null) {
            field(fields, R.string.image_field_rate,
                    String.format(java.util.Locale.ROOT, "%.2f / 5 (%d cd)", work.gettRate(), work.gettCdd()), false);
        }
        if (deleted) field(fields, R.string.image_field_deleted, getString(R.string.confirm), false);

        showLocal();
    }

    /**
     * What is already on this phone, and nothing more: the cover, an Image's picture, a Text's
     * body. Fetching the rest is the open icons' job (on {@link WorkViewerActivity}).
     */
    private void showLocal() {
        int width = getResources().getDisplayMetrics().widthPixels;
        ImageView cover = findViewById(R.id.work_cover);
        cover.setVisibility(View.GONE);
        String coverId = kind.hasCover() ? work.getCover() : null;
        cover.setTag(coverId);
        if (coverId != null) {
            TokenLogoManager.getInstance(this).loadCover(coverId, width, false, bitmap -> {
                if (isFinishing() || bitmap == null || !coverId.equals(cover.getTag())) return;
                cover.setImageBitmap(bitmap);
                cover.setVisibility(View.VISIBLE);
            });
        }

        ImageView picture = findViewById(R.id.work_picture);
        TextView body = findViewById(R.id.work_body);
        picture.setVisibility(View.GONE);
        body.setVisibility(View.GONE);
        if (!hasDid()) {
            status(getString(R.string.image_no_did));
            return;
        }
        Work shown = work;
        if (kind == WorkKind.IMAGE) {
            TokenLogoManager.getInstance(this).loadImage(work, width, false, bitmap -> {
                if (isFinishing() || shown != work) return;
                if (bitmap == null) {
                    status(getString(R.string.work_not_downloaded));
                    return;
                }
                picture.setImageBitmap(bitmap);
                picture.setVisibility(View.VISIBLE);
                status(null);
            });
            return;
        }
        File file = WorkManager.cachedFile(this, work.getDid());
        if (!file.exists() || file.length() == 0) {
            status(getString(R.string.work_not_downloaded));
            return;
        }
        status(null);
        if (kind != WorkKind.TEXT) return;
        new Thread(() -> {
            String inline = WorkViewerActivity.inlineText(file, shown.getFormat());
            runOnUiThread(() -> {
                if (isFinishing() || shown != work || inline == null) return;
                body.setText(inline);
                body.setVisibility(View.VISIBLE);
            });
        }).start();
    }

    private boolean hasDid() {
        return WorkViewerActivity.validDid(work.getDid());
    }

    private void status(String text) {
        TextView status = findViewById(R.id.work_status);
        status.setText(text);
        status.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void field(LinearLayout parent, int label, String value, boolean copyable) {
        field(parent, label, value, copyable, 0, null);
    }

    /** A field; with {@code icon} non-zero, an icon after the value runs {@code action}. */
    private void field(LinearLayout parent, int label, String value, boolean copyable,
                       int icon, Runnable action) {
        if (value == null || value.isEmpty()) return;
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(ContextCompat.getColor(this, R.color.field_name));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        name.setPadding(0, dp(8), 0, 0);
        parent.addView(name);

        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setTextIsSelectable(true);
        if (copyable) {
            text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            text.setSingleLine(true);
            text.setTextColor(ContextCompat.getColor(this, R.color.accent));
            text.setOnClickListener(v -> copy(value));
        }
        if (icon == 0 || action == null) {
            parent.addView(text);
            return;
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageButton open = new ImageButton(this);
        open.setImageResource(icon);
        open.setImageTintList(android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent)));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        open.setBackgroundResource(ripple.resourceId);
        open.setContentDescription(getString(R.string.work_open));
        open.setOnClickListener(v -> action.run());
        row.addView(open, new LinearLayout.LayoutParams(dp(40), dp(40)));
        parent.addView(row);
    }

    /** DISK entries are listed; https ones are offered as links, never fetched unasked (rule 4). */
    private void locas(LinearLayout parent, List<String> locas) {
        if (locas == null || locas.isEmpty()) return;
        TextView name = new TextView(this);
        name.setText(R.string.image_field_locas);
        name.setTextColor(ContextCompat.getColor(this, R.color.field_name));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        name.setPadding(0, dp(8), 0, 0);
        parent.addView(name);
        for (String loca : locas) {
            TextView text = new TextView(this);
            text.setText(loca);
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            text.setSingleLine(true);
            String lower = loca.toLowerCase();
            if (lower.startsWith("https://") || lower.startsWith("http://")) {
                text.setTextColor(ContextCompat.getColor(this, R.color.accent));
                text.setOnClickListener(v -> new AlertDialog.Builder(this)
                        .setMessage(getString(R.string.image_web_loca_open, loca))
                        .setPositiveButton(R.string.confirm, (d, w) -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(loca)));
                            } catch (Exception ignored) {
                                // No browser.
                            }
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .show());
            } else {
                text.setOnClickListener(v -> copy(loca));
            }
            parent.addView(text);
        }
    }

    private void setDeleted(boolean delete) {
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (keyInfo == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            return;
        }
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(keyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(this, R.string.failed_to_get_private_key);
            return;
        }
        List<String> ids = Collections.singletonList(work.getId());
        String json = delete ? WorkManager.deleteJson(kind, ids) : WorkManager.recoverJson(kind, ids);
        new Thread(() -> WorkManager.carve(this, keyInfo.getId(), prikey, json, new WorkManager.CarveCallback() {
            @Override
            public void onCarved(String txId) {
                work.setDeleted(delete);
                WorkManager.noteCarved(WorkDetailActivity.this, kind, work);
                ToastUtils.makeText(WorkDetailActivity.this, delete ? kind.deletedDone : kind.recoveredDone);
                markChanged();
                render();
            }

            @Override
            public void onFailed(String message) {
                ToastUtils.makeText(WorkDetailActivity.this, getString(R.string.image_carve_failed) + ": " + message);
            }
        })).start();
    }

    private void markChanged() {
        if (changed) return;
        changed = true;
        setResult(RESULT_OK);
    }

    private void copy(String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null || value == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText(kind.index, value));
        ToastUtils.makeText(this, R.string.copied_to_clipboard);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private static String join(List<String> list) {
        return list == null || list.isEmpty() ? null : TextUtils.join(", ", list);
    }
}

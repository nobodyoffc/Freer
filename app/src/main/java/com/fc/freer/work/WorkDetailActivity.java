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
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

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
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;

/**
 * One published Text, Image or Video: the work itself (fetched from its DISK locations and
 * shown only when it hashes to the record's did), its record, and for the publisher update,
 * delete and recover. A picture or a text loads on opening; a video only when asked, since it
 * may be large.
 */
public class WorkDetailActivity extends BaseCryptoActivity {
    public static final String EXTRA_WORK = "work_json";
    /** Set by a Video row's ▶: fetch and play at once instead of offering the button. */
    public static final String EXTRA_PLAY = "play";

    /** Larger texts are opened in another app rather than drawn in a TextView. */
    private static final long MAX_INLINE_TEXT = 1L << 20;

    private WorkKind kind;
    private Work work;
    private String fid;
    private boolean changed;
    private boolean fetching;
    private File fetched;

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
                fetched = null;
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
        findViewById(R.id.work_fetch_button).setOnClickListener(v -> fetchBody());
        findViewById(R.id.work_open_button).setOnClickListener(v -> openElsewhere());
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

    @Override
    protected void onPause() {
        super.onPause();
        VideoView video = findViewById(R.id.work_video);
        if (video != null && video.isPlaying()) video.pause();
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
        loadCover();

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
        field(fields, R.string.image_field_did, work.getDid(), true);
        if (kind.hasCover()) field(fields, R.string.work_field_cover, work.getCover(), true);
        locas(fields, work.getLocas());
        field(fields, R.string.image_field_height,
                work.getBirthHeight() == null ? null : String.valueOf(work.getBirthHeight()), false);
        if (work.gettCdd() != null && work.gettCdd() > 0 && work.gettRate() != null) {
            field(fields, R.string.image_field_rate,
                    String.format(java.util.Locale.ROOT, "%.2f / 5 (%d cd)", work.gettRate(), work.gettCdd()), false);
        }
        if (deleted) field(fields, R.string.image_field_deleted, getString(R.string.confirm), false);

        findViewById(R.id.work_picture).setVisibility(View.GONE);
        findViewById(R.id.work_body).setVisibility(View.GONE);
        findViewById(R.id.work_video).setVisibility(View.GONE);
        findViewById(R.id.work_fetch_button).setVisibility(View.GONE);
        findViewById(R.id.work_open_button).setVisibility(View.GONE);
        if (!hasDid()) {
            status(getString(R.string.image_no_did));
            return;
        }
        if (kind == WorkKind.IMAGE) {
            loadPicture();
        } else if (kind == WorkKind.TEXT || WorkManager.cachedFile(this, work.getDid()).exists()
                || (kind == WorkKind.VIDEO && getIntent().getBooleanExtra(EXTRA_PLAY, false))) {
            fetchBody();
        } else {
            status(null);
            Button fetch = findViewById(R.id.work_fetch_button);
            fetch.setText(R.string.video_fetch_play);
            fetch.setVisibility(View.VISIBLE);
        }
    }

    /** A Text's or Video's cover: the Image its record names, as that Image is now. */
    private void loadCover() {
        ImageView cover = findViewById(R.id.work_cover);
        cover.setVisibility(View.GONE);
        String coverId = kind.hasCover() ? work.getCover() : null;
        if (coverId == null) return;
        cover.setTag(coverId);
        TokenLogoManager.getInstance(this).loadCover(coverId, getResources().getDisplayMetrics().widthPixels, true,
                bitmap -> {
                    if (isFinishing() || bitmap == null || !coverId.equals(cover.getTag())) return;
                    cover.setImageBitmap(bitmap);
                    cover.setVisibility(View.VISIBLE);
                });
    }

    private boolean hasDid() {
        String did = work.getDid();
        return did != null && did.toLowerCase().matches("[0-9a-f]{64}");
    }

    private void status(String text) {
        TextView status = findViewById(R.id.work_status);
        status.setText(text);
        status.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void loadPicture() {
        ImageView picture = findViewById(R.id.work_picture);
        status(getString(kind.fetching));
        int width = getResources().getDisplayMetrics().widthPixels;
        String expected = work.getId() + "@" + work.getDid();
        picture.setTag(expected);
        TokenLogoManager.getInstance(this).loadImage(work, width, bitmap -> {
            if (isFinishing() || !expected.equals(picture.getTag())) return;
            if (bitmap == null) {
                status(getString(R.string.image_not_verified));
                return;
            }
            picture.setImageBitmap(bitmap);
            picture.setVisibility(View.VISIBLE);
            status(null);
        });
    }

    /** Fetches a Text or Video body, then shows it. */
    private void fetchBody() {
        if (fetching) return;
        fetching = true;
        findViewById(R.id.work_fetch_button).setVisibility(View.GONE);
        status(getString(kind.fetching));
        Work requested = work;
        ProgressBar bar = findViewById(R.id.work_progress);
        bar.setIndeterminate(true);
        bar.setVisibility(View.VISIBLE);
        FetchProgress progress = new FetchProgress(bar, requested);
        new Thread(() -> {
            File file = WorkManager.fetch(this, kind, requested, progress);
            String inline = kind == WorkKind.TEXT && file != null ? inlineText(file, requested.getFormat()) : null;
            runOnUiThread(() -> {
                fetching = false;
                progress.stop();
                bar.setVisibility(View.GONE);
                if (isFinishing() || requested != work) return;
                if (file == null) {
                    status(getString(R.string.image_not_verified));
                    Button retry = findViewById(R.id.work_fetch_button);
                    retry.setText(R.string.work_try_again);
                    retry.setVisibility(View.VISIBLE);
                    return;
                }
                fetched = file;
                status(null);
                findViewById(R.id.work_open_button).setVisibility(View.VISIBLE);
                if (kind == WorkKind.TEXT) {
                    if (inline != null) {
                        TextView body = findViewById(R.id.work_body);
                        body.setText(inline);
                        body.setVisibility(View.VISIBLE);
                    } else {
                        status(getString(R.string.text_open_elsewhere));
                    }
                } else {
                    play(file);
                }
            });
        }).start();
    }

    /**
     * Draws a fetch's progress on the bar and status line, at most five times a second, while
     * the page still shows the work being fetched.
     */
    private final class FetchProgress implements com.fc.freer.data.DataSyncManager.TransferProgress {
        private final ProgressBar bar;
        private final Work requested;
        private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        private final long startedAt = android.os.SystemClock.elapsedRealtime();
        private volatile long total;
        private volatile long received;
        private volatile boolean stopped;
        private boolean pending;

        FetchProgress(ProgressBar bar, Work requested) {
            this.bar = bar;
            this.requested = requested;
        }

        @Override
        public void onTotal(long totalBytes) {
            total = totalBytes;
            received = 0;
            schedule();
        }

        @Override
        public void accept(long bytes) {
            received = bytes;
            schedule();
        }

        void stop() {
            stopped = true;
            main.removeCallbacksAndMessages(null);
        }

        private void schedule() {
            main.post(() -> {
                if (pending || stopped) return;
                pending = true;
                main.postDelayed(this::draw, 200);
            });
        }

        private void draw() {
            pending = false;
            if (stopped || isFinishing() || requested != work) return;
            long t = total;
            long r = received;
            if (t > 0) {
                bar.setIndeterminate(false);
                bar.setProgress((int) Math.min(1000, r * 1000 / t));
            }
            status(getString(kind.fetching) + "\n" + com.fc.freer.ui.DownloadProgressDialog.describe(
                    WorkDetailActivity.this, r, t, android.os.SystemClock.elapsedRealtime() - startedAt));
        }
    }

    /** The body as text when it is a small plain-text file in UTF-8, else null. */
    private static String inlineText(File file, String format) {
        if (file.length() > MAX_INLINE_TEXT) return null;
        if (format != null && !format.isEmpty() && !format.startsWith("text/")) return null;
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void play(File file) {
        VideoView video = findViewById(R.id.work_video);
        MediaController controller = new MediaController(this);
        controller.setAnchorView(video);
        video.setMediaController(controller);
        video.setVideoURI(Uri.fromFile(file));
        video.setOnPreparedListener(player -> controller.show(3000));
        video.setOnErrorListener((player, what, extra) -> {
            video.setVisibility(View.GONE);
            status(getString(R.string.video_cannot_play));
            return true;
        });
        video.setVisibility(View.VISIBLE);
        video.start();
    }

    /** Hands the verified copy to another app: a PDF reader, a word processor, a player. */
    private void openElsewhere() {
        if (fetched == null || !fetched.exists()) return;
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", fetched);
            String type = work.getFormat();
            if (type == null || type.isEmpty()) type = kind == WorkKind.VIDEO ? "video/*" : "text/plain";
            Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.work_open_with)));
        } catch (Exception e) {
            ToastUtils.makeText(this, R.string.work_no_app);
        }
    }

    private void field(LinearLayout parent, int label, String value, boolean copyable) {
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
        parent.addView(text);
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

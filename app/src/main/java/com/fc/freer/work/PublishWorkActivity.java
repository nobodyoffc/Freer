package com.fc.freer.work;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.TokenLogoManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.textfield.TextInputEditText;

import java.io.InputStream;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * Publishes a Text, Image or Video ({@link WorkKind#EXTRA}), a new edition of one
 * ({@link WorkDetailActivity#EXTRA_WORK}), or a draft ({@link #EXTRA_DRAFT_ID}).
 *
 * <p>The file is uploaded to this FID's DISK; the carve names it by did, with that DISK in
 * locas. A Text can instead be written here, and goes up as a UTF-8 file. An edition that keeps
 * its file keeps its did and locas: an update replaces every field, so nothing is left out.
 *
 * <p>A Text or Video may name a cover: one of this FID's Images, or a new picture, which is
 * published as an Image first and then named. An Image carved by a publish that then failed is
 * kept on the form (and the draft), so trying again does not carve a second one.
 *
 * <p>Save draft keeps everything on this phone — nothing is uploaded, nothing carved — with a
 * persisted read grant on the chosen files so the draft can be published later.
 */
public class PublishWorkActivity extends BaseCryptoActivity {
    public static final String EXTRA_DRAFT_ID = "draft_id";

    private WorkKind kind;
    private Work editing;
    private WorkStore.PublishDraft draft;
    private Uri picked;
    private String pickedName;
    private String coverId;
    private Uri coverUri;
    private boolean busy;

    private ImageView preview;
    private TextView fileNote;
    private TextView progress;
    private TextInputEditText titleInput;
    private TextInputEditText bodyInput;
    private TextInputEditText summaryInput;
    private TextInputEditText authorsInput;
    private TextInputEditText typeInput;
    private TextInputEditText langInput;
    private TextInputEditText formatInput;
    private ImageView coverView;
    private TextView coverNote;

    private ActivityResultLauncher<String[]> pickLauncher;
    private ActivityResultLauncher<String[]> coverFileLauncher;
    private ActivityResultLauncher<Intent> coverPickLauncher;

    @Override
    protected int getLayoutId() {
        return R.layout.activity_publish_work;
    }

    @Override
    protected String getActivityTitle() {
        WorkKind k = WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA));
        return getString(getIntent().hasExtra(WorkDetailActivity.EXTRA_WORK) ? k.updateTitle : k.publishTitle);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        kind = WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA));
        pickLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onPicked);
        coverFileLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri == null) return;
            keepGrant(uri);
            coverUri = uri;
            coverId = null;
            renderCover();
        });
        coverPickLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
            String id = result.getData().getStringExtra(WorksActivity.EXTRA_WORK_ID);
            if (id == null) return;
            coverId = id;
            coverUri = null;
            renderCover();
        });
        String json = getIntent().getStringExtra(WorkDetailActivity.EXTRA_WORK);
        editing = json == null ? null : JsonUtils.fromJson(json, Work.class);
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (editing != null) {
            fill(editing);
            coverId = editing.getCover();
        } else {
            String draftId = getIntent().getStringExtra(EXTRA_DRAFT_ID);
            String fid = FidManager.getInstance().getLiveFid();
            draft = draftId == null || fid == null ? null : new WorkStore(fid).draft(draftId);
            if (draft != null) fillDraft(draft);
        }
        // An on-chain record's edition is published or nothing; only new works are drafts.
        findViewById(R.id.publish_work_draft_button).setVisibility(editing == null ? View.VISIBLE : View.GONE);
        renderCover();
    }

    @Override
    protected void initializeViews() {
        preview = findViewById(R.id.publish_work_preview);
        fileNote = findViewById(R.id.publish_work_file_note);
        progress = findViewById(R.id.publish_work_progress);
        titleInput = findViewById(R.id.publish_work_title);
        bodyInput = findViewById(R.id.publish_work_body);
        summaryInput = findViewById(R.id.publish_work_summary);
        authorsInput = findViewById(R.id.publish_work_authors);
        typeInput = findViewById(R.id.publish_work_type);
        langInput = findViewById(R.id.publish_work_lang);
        formatInput = findViewById(R.id.publish_work_format);
        coverView = findViewById(R.id.publish_work_cover);
        coverNote = findViewById(R.id.publish_work_cover_note);

        boolean text = kind == WorkKind.TEXT;
        findViewById(R.id.publish_work_body_layout).setVisibility(text ? View.VISIBLE : View.GONE);
        findViewById(R.id.publish_work_type_layout).setVisibility(kind.hasType() ? View.VISIBLE : View.GONE);
        findViewById(R.id.publish_work_cover_section).setVisibility(kind.hasCover() ? View.VISIBLE : View.GONE);
        preview.setImageResource(kind.icon);
        preview.setScaleType(kind == WorkKind.IMAGE ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_INSIDE);
        if (text) {
            // A document has nothing to preview; the icon only says what the button picks.
            preview.getLayoutParams().height = (int) (96 * getResources().getDisplayMetrics().density);
            preview.requestLayout();
        }
        preview.setContentDescription(getString(kind.pickFile));
        ((Button) findViewById(R.id.publish_work_pick)).setText(kind.pickFile);
        fileNote.setText(kind.fileNote);
        ((com.google.android.material.textfield.TextInputLayout) findViewById(R.id.publish_work_format_layout))
                .setHint(kind == WorkKind.TEXT ? R.string.text_format_hint
                        : kind == WorkKind.VIDEO ? R.string.video_format_hint
                        : kind == WorkKind.SOUND ? R.string.sound_format_hint : R.string.image_format_hint);
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.publish_work_pick).setOnClickListener(v -> {
            if (!busy) pickLauncher.launch(kind.mimeTypes);
        });
        preview.setOnClickListener(v -> {
            if (!busy) pickLauncher.launch(kind.mimeTypes);
        });
        findViewById(R.id.publish_work_cover_pick).setOnClickListener(v -> {
            if (!busy) coverPickLauncher.launch(WorksActivity.pickIntent(this, WorkKind.IMAGE));
        });
        findViewById(R.id.publish_work_cover_new).setOnClickListener(v -> {
            if (!busy) coverFileLauncher.launch(WorkKind.IMAGE.mimeTypes);
        });
        findViewById(R.id.publish_work_cover_remove).setOnClickListener(v -> {
            if (busy) return;
            coverId = null;
            coverUri = null;
            renderCover();
        });
        findViewById(R.id.publish_work_draft_button).setOnClickListener(v -> {
            hideKeyboard();
            saveDraft();
        });
        findViewById(R.id.publishButton).setOnClickListener(v -> {
            hideKeyboard();
            publish();
        });
        findViewById(R.id.back_button).setOnClickListener(v -> finish());
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
    }

    // ---- filling ----

    private void fill(Work work) {
        titleInput.setText(work.getTitle());
        summaryInput.setText(work.getSummary());
        authorsInput.setText(work.getAuthors() == null ? "" : String.join(", ", work.getAuthors()));
        typeInput.setText(work.getType());
        langInput.setText(work.getLang());
        formatInput.setText(work.getFormat());
        if (editing != null) fileNote.setText(kind.keepFile);
        if (kind == WorkKind.IMAGE && work.getDid() != null) {
            int sizePx = (int) (200 * getResources().getDisplayMetrics().density);
            TokenLogoManager.getInstance(this).loadImage(work, sizePx, bitmap -> {
                if (bitmap != null && picked == null && !isFinishing()) preview.setImageBitmap(bitmap);
            });
        }
    }

    private void fillDraft(WorkStore.PublishDraft d) {
        fill(d.getWork());
        if (d.getBody() != null) bodyInput.setText(d.getBody());
        coverId = d.getWork().getCover();
        coverUri = d.getCoverUri() == null ? null : Uri.parse(d.getCoverUri());
        if (coverUri != null && !readable(coverUri)) coverUri = null;
        if (d.getFileUri() != null) {
            Uri uri = Uri.parse(d.getFileUri());
            if (readable(uri)) {
                showPicked(uri);
            } else {
                fileNote.setText(R.string.work_draft_file_gone);
            }
        }
    }

    /** Whether this app can still read {@code uri}: a draft's file may have been moved or revoked. */
    private boolean readable(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return in != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** Asks to keep reading {@code uri} after this screen closes, so a draft can name it. */
    private void keepGrant(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // A provider that grants only for now: the draft reopens without the file.
        }
    }

    private void onPicked(Uri uri) {
        if (uri == null) return;
        keepGrant(uri);
        String type = getContentResolver().getType(uri);
        if (type != null && !type.isEmpty() && !"application/octet-stream".equals(type)) formatInput.setText(type);
        showPicked(uri);
    }

    private void showPicked(Uri uri) {
        picked = uri;
        pickedName = displayName(uri);
        fileNote.setText(getString(kind.fileNote) + "\n" + fileLabel(uri));
        if (kind == WorkKind.TEXT) {
            // A chosen file is the body; what was typed is not published.
            bodyInput.setText("");
            bodyInput.setEnabled(false);
            return;
        }
        Bitmap bitmap = kind == WorkKind.IMAGE ? decodePicture(uri, 1080)
                : kind == WorkKind.SOUND ? albumArt(uri) : videoFrame(uri);
        if (bitmap != null) {
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setImageBitmap(bitmap);
        } else {
            preview.setImageResource(kind.icon);
        }
    }

    private void renderCover() {
        if (!kind.hasCover()) return;
        findViewById(R.id.publish_work_cover_remove).setVisibility(
                coverId != null || coverUri != null ? View.VISIBLE : View.GONE);
        coverView.setImageResource(R.drawable.ic_photo);
        coverView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        if (coverUri != null) {
            coverNote.setText(R.string.work_cover_new_note);
            Bitmap bitmap = decodePicture(coverUri, 300);
            if (bitmap != null) {
                coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                coverView.setImageBitmap(bitmap);
            }
        } else if (coverId != null) {
            coverNote.setText(getString(R.string.work_cover_image, WorksActivity.shortId(coverId)));
            String expected = coverId;
            int sizePx = (int) (72 * getResources().getDisplayMetrics().density);
            TokenLogoManager.getInstance(this).loadCover(coverId, sizePx, true, bitmap -> {
                if (isFinishing() || !expected.equals(coverId)) return;
                if (bitmap == null) {
                    coverNote.setText(getString(R.string.work_cover_unavailable, WorksActivity.shortId(expected)));
                    return;
                }
                coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                coverView.setImageBitmap(bitmap);
            });
        } else {
            coverNote.setText(R.string.work_cover_none);
        }
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (nameIndex >= 0 && cursor.getString(nameIndex) != null) return cursor.getString(nameIndex);
            }
        } catch (Exception ignored) {
            // Falls back below.
        }
        return uri.getLastPathSegment();
    }

    private String fileLabel(Uri uri) {
        String name = displayName(uri);
        try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    return name + " · " + Formatter.formatShortFileSize(this, cursor.getLong(sizeIndex));
                }
            }
        } catch (Exception ignored) {
            // Name only.
        }
        return name == null ? "" : name;
    }

    private Bitmap decodePicture(Uri uri, int target) {
        try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), uri),
                    (decoder, info, source) -> {
                        int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                        if (longest > target) {
                            float scale = target / (float) longest;
                            decoder.setTargetSize(Math.max(1, Math.round(info.getSize().getWidth() * scale)),
                                    Math.max(1, Math.round(info.getSize().getHeight() * scale)));
                        }
                    });
        } catch (Exception e) {
            return null;
        }
    }

    private Bitmap videoFrame(Uri uri) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(this, uri);
            return retriever.getFrameAtTime();
        } catch (Exception e) {
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
                // Nothing to free.
            }
        }
    }

    /** The picture an audio file carries (an album cover), or null. */
    private Bitmap albumArt(Uri uri) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(this, uri);
            byte[] art = retriever.getEmbeddedPicture();
            return art == null ? null : android.graphics.BitmapFactory.decodeByteArray(art, 0, art.length);
        } catch (Exception e) {
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
                // Nothing to free.
            }
        }
    }

    // ---- the form's fields ----

    private WorkManager.Fields readFields() {
        WorkManager.Fields fields = new WorkManager.Fields();
        fields.title = text(titleInput);
        fields.summary = text(summaryInput);
        fields.authors = WorkManager.splitList(text(authorsInput));
        fields.type = kind.hasType() ? text(typeInput) : null;
        fields.lang = text(langInput);
        fields.format = text(formatInput);
        fields.cover = kind.hasCover() ? coverId : null;
        return fields;
    }

    private void saveDraft() {
        if (busy) return;
        String fid = FidManager.getInstance().getLiveFid();
        if (fid == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            return;
        }
        WorkManager.Fields fields = readFields();
        Work work = new Work();
        work.setTitle(blankToNull(fields.title));
        work.setSummary(blankToNull(fields.summary));
        work.setAuthors(fields.authors.isEmpty() ? null : fields.authors);
        work.setType(blankToNull(fields.type));
        work.setLang(blankToNull(fields.lang));
        work.setFormat(blankToNull(fields.format));
        work.setCover(blankToNull(fields.cover));
        work.setPublisher(fid);
        work.setDeleted(false);

        WorkStore.PublishDraft d = draft == null ? new WorkStore.PublishDraft() : draft;
        if (d.getId() == null) d.setId("draft_" + kind.name() + "_" + System.currentTimeMillis());
        work.setId(d.getId());
        d.setKind(kind);
        d.setWork(work);
        String body = kind == WorkKind.TEXT ? rawText(bodyInput) : null;
        d.setBody(body == null || body.trim().isEmpty() ? null : body);
        d.setFileUri(picked == null ? null : picked.toString());
        d.setFileName(picked == null ? null : pickedName);
        d.setCoverUri(coverUri == null ? null : coverUri.toString());
        new WorkStore(fid).putDraft(d);
        draft = d;
        ToastUtils.makeText(this, R.string.work_draft_saved);
        setResult(RESULT_OK);
        finish();
    }

    // ---- publishing ----

    private void publish() {
        if (busy) return;
        WorkManager.Fields fields = readFields();
        if (fields.title.isEmpty()) {
            ToastUtils.makeText(this, R.string.image_title_required);
            return;
        }
        String body = kind == WorkKind.TEXT ? rawText(bodyInput) : "";
        boolean writes = picked == null && !body.trim().isEmpty();
        if (editing == null && picked == null && !writes) {
            ToastUtils.makeText(this, kind.noFile);
            return;
        }
        boolean newFile = picked != null || writes;
        if (writes && fields.format.isEmpty()) fields.format = "text/plain";

        // Checked before anything is uploaded or paid for, with id-sized placeholders.
        fields.did = placeholderDid();
        fields.locas = !newFile && editing != null ? editing.getLocas() : placeholderLocas();
        String realCover = fields.cover;
        if (coverUri != null) fields.cover = placeholderDid();
        String probe = editing == null ? WorkManager.publishJson(kind, fields)
                : WorkManager.updateJson(kind, editing.getId(), fields);
        fields.cover = realCover;
        if (!WorkManager.fitsOpReturn(probe)) {
            ToastUtils.makeText(this, R.string.image_carve_too_large);
            return;
        }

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
        String fid = keyInfo.getId();
        setBusy(true);
        if (coverUri != null) {
            publishCover(fid, prikey, fields, () -> publishWork(fid, prikey, fields, newFile, body));
        } else {
            publishWork(fid, prikey, fields, newFile, body);
        }
    }

    /**
     * Uploads the new cover picture and carves it as an Image, then runs {@code then} with
     * {@code fields.cover} naming it. Each carve is its own transaction.
     */
    private void publishCover(String fid, byte[] prikey, WorkManager.Fields fields, Runnable then) {
        Uri uri = coverUri;
        String title = getString(R.string.work_cover_title, fields.title);
        progress.setText(R.string.work_cover_uploading);
        new Thread(() -> {
            WorkManager.Upload upload;
            try {
                upload = WorkManager.upload(this, fid, WorkKind.IMAGE, uri, null);
            } catch (WorkManager.UploadException e) {
                runOnUiThread(() -> {
                    setBusy(false);
                    ToastUtils.makeText(this, e.getMessage());
                });
                return;
            }
            WorkManager.Fields image = new WorkManager.Fields();
            image.title = title;
            image.did = upload.did;
            image.format = upload.format;
            image.lang = fields.lang;
            image.authors = fields.authors;
            image.locas = upload.locas;
            String json = WorkManager.publishJson(WorkKind.IMAGE, image);
            runOnUiThread(() -> progress.setText(R.string.work_cover_carving));
            WorkManager.carve(this, fid, prikey, json, new WorkManager.CarveCallback() {
                @Override
                public void onCarved(String imageId) {
                    Work record = new Work();
                    record.setId(imageId);
                    record.setTitle(title);
                    record.setDid(upload.did);
                    record.setFormat(upload.format);
                    record.setLocas(upload.locas.isEmpty() ? null : upload.locas);
                    record.setPublisher(fid);
                    record.setVer("1");
                    record.setDeleted(false);
                    record.setLastTxId(imageId);
                    WorkManager.noteCarved(PublishWorkActivity.this, WorkKind.IMAGE, record);
                    // A retry names this Image rather than carving another.
                    coverId = imageId;
                    coverUri = null;
                    fields.cover = imageId;
                    keepCoverOnDraft(fid, imageId);
                    renderCover();
                    then.run();
                }

                @Override
                public void onFailed(String message) {
                    setBusy(false);
                    ToastUtils.makeText(PublishWorkActivity.this,
                            getString(R.string.work_cover_failed) + ": " + message);
                }
            });
        }).start();
    }

    private void keepCoverOnDraft(String fid, String imageId) {
        if (draft == null) return;
        String draftId = draft.getId();
        new Thread(() -> {
            WorkStore store = new WorkStore(fid);
            WorkStore.PublishDraft d = store.draft(draftId);
            if (d == null || d.getWork() == null) return;
            d.getWork().setCover(imageId);
            d.setCoverUri(null);
            store.putDraft(d);
        }).start();
    }

    private void publishWork(String fid, byte[] prikey, WorkManager.Fields fields, boolean newFile, String body) {
        String uploadingText = getString(kind.uploading);
        progress.setText(uploadingText);
        new Thread(() -> {
            if (newFile) {
                LongConsumer onProgress = sent -> runOnUiThread(() -> {
                    if (busy) progress.setText(uploadingText + " " + Formatter.formatShortFileSize(this, sent));
                });
                try {
                    WorkManager.Upload upload = picked != null
                            ? WorkManager.upload(this, fid, kind, picked, onProgress)
                            : WorkManager.uploadText(this, fid, body, fields.title + extension(fields.format),
                                fields.format, onProgress);
                    fields.did = upload.did;
                    fields.locas = upload.locas;
                    if (fields.format.isEmpty() && upload.format != null) fields.format = upload.format;
                } catch (WorkManager.UploadException e) {
                    runOnUiThread(() -> {
                        setBusy(false);
                        ToastUtils.makeText(this, e.getMessage());
                    });
                    return;
                }
            } else {
                fields.did = editing.getDid();
                fields.locas = editing.getLocas();
            }
            String json = editing == null ? WorkManager.publishJson(kind, fields)
                    : WorkManager.updateJson(kind, editing.getId(), fields);
            if (!WorkManager.fitsOpReturn(json)) {
                runOnUiThread(() -> {
                    setBusy(false);
                    ToastUtils.makeText(this, R.string.image_carve_too_large);
                });
                return;
            }
            runOnUiThread(() -> progress.setText(R.string.image_carving));
            WorkManager.carve(this, fid, prikey, json, new WorkManager.CarveCallback() {
                @Override
                public void onCarved(String txId) {
                    Work record = editing == null ? new Work() : editing;
                    if (editing == null) {
                        record.setId(txId);
                        record.setPublisher(fid);
                        record.setVer("1");
                        record.setDeleted(false);
                    } else {
                        record.setVer(nextVer(editing.getVer()));
                    }
                    record.setTitle(fields.title);
                    record.setDid(fields.did);
                    record.setLang(blankToNull(fields.lang));
                    record.setAuthors(fields.authors.isEmpty() ? null : fields.authors);
                    record.setType(blankToNull(fields.type));
                    record.setFormat(blankToNull(fields.format));
                    record.setSummary(blankToNull(fields.summary));
                    record.setCover(blankToNull(fields.cover));
                    record.setLocas(fields.locas == null || fields.locas.isEmpty() ? null : fields.locas);
                    record.setLastTxId(txId);
                    WorkManager.noteCarved(PublishWorkActivity.this, kind, record);
                    if (draft != null) {
                        String draftId = draft.getId();
                        new Thread(() -> new WorkStore(fid).removeDraft(draftId)).start();
                    }
                    ToastUtils.makeText(PublishWorkActivity.this, editing == null ? kind.published : kind.updated);
                    Intent data = new Intent();
                    data.putExtra(WorksActivity.EXTRA_WORK_ID, record.getId());
                    data.putExtra(WorkDetailActivity.EXTRA_WORK, JsonUtils.toJson(record));
                    setResult(RESULT_OK, data);
                    finish();
                }

                @Override
                public void onFailed(String message) {
                    setBusy(false);
                    ToastUtils.makeText(PublishWorkActivity.this,
                            getString(R.string.image_carve_failed) + ": " + message);
                }
            });
        }).start();
    }

    private void setBusy(boolean value) {
        busy = value;
        progress.setVisibility(value ? View.VISIBLE : View.GONE);
        findViewById(R.id.publishButton).setEnabled(!value);
        findViewById(R.id.publish_work_draft_button).setEnabled(!value);
        findViewById(R.id.publish_work_pick).setEnabled(!value);
    }

    private static String extension(String format) {
        return "text/markdown".equals(format) ? ".md" : ".txt";
    }

    private static String nextVer(String ver) {
        try {
            return String.valueOf(Integer.parseInt(ver) + 1);
        } catch (Exception e) {
            return ver;
        }
    }

    private static String placeholderDid() {
        return "0".repeat(64);
    }

    /** One (sid) entry: what an upload to the default DISK names. */
    private static List<String> placeholderLocas() {
        return List.of("(sid)" + "0".repeat(64));
    }

    private static String blankToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    /** The body as typed: leading spaces and blank lines are part of the work. */
    private static String rawText(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }
}

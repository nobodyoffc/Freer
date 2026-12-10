package com.fc.freer.statement;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.textfield.TextInputEditText;

/**
 * Writes a FEIP8 statement. Its text is carved in full, so the OP_RETURN limit is a real
 * ceiling, shown as it is typed; and once carved it can never be edited or deleted, which the
 * carve confirms before paying. Save draft keeps it on this phone, the only form in which it
 * can still change.
 */
public class ComposeStatementActivity extends BaseCryptoActivity {
    public static final String EXTRA_DRAFT_ID = "draft_id";

    private TextInputEditText titleInput;
    private TextInputEditText contentInput;
    private TextView remaining;
    private StatementStore.StatementDraft draft;
    private boolean carving;

    @Override
    protected int getLayoutId() {
        return R.layout.activity_compose_statement;
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.statement_publish);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        String fid = FidManager.getInstance().getLiveFid();
        String draftId = getIntent().getStringExtra(EXTRA_DRAFT_ID);
        draft = draftId == null || fid == null ? null : new StatementStore(fid).draft(draftId);
        if (draft != null) {
            titleInput.setText(draft.getTitle());
            contentInput.setText(draft.getContent());
        }
        renderRemaining();
    }

    @Override
    protected void initializeViews() {
        titleInput = findViewById(R.id.statement_title);
        contentInput = findViewById(R.id.statement_content);
        remaining = findViewById(R.id.statement_remaining);
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderRemaining(); }
        };
        titleInput.addTextChangedListener(watcher);
        contentInput.addTextChangedListener(watcher);
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.clearButton).setOnClickListener(v -> {
            titleInput.setText("");
            contentInput.setText("");
        });
        findViewById(R.id.statement_draft_button).setOnClickListener(v -> saveDraft());
        findViewById(R.id.carveButton).setOnClickListener(v -> confirmCarve());
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {}

    private String title() {
        return titleInput.getText() == null ? "" : titleInput.getText().toString();
    }

    private String content() {
        return contentInput.getText() == null ? "" : contentInput.getText().toString();
    }

    private void renderRemaining() {
        int left = StatementManager.remainingBytes(title(), content());
        remaining.setText(left >= 0 ? getString(R.string.statement_bytes_left, left)
                : getString(R.string.statement_bytes_over, -left));
        remaining.setTextColor(getColor(left >= 0 ? R.color.hint : android.R.color.holo_red_dark));
    }

    private void saveDraft() {
        String fid = FidManager.getInstance().getLiveFid();
        if (fid == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            return;
        }
        if (title().trim().isEmpty() && content().trim().isEmpty()) {
            ToastUtils.makeText(this, R.string.statement_empty);
            return;
        }
        StatementStore.StatementDraft d = draft != null ? draft : new StatementStore.StatementDraft();
        if (d.getId() == null) d.setId(StatementManager.localId(title(), content()));
        d.setTitle(title().trim());
        d.setContent(content().trim());
        new Thread(() -> {
            new StatementStore(fid).putDraft(d);
            runOnUiThread(() -> {
                ToastUtils.makeText(this, R.string.statement_draft_saved);
                setResult(RESULT_OK);
                finish();
            });
        }).start();
    }

    private void confirmCarve() {
        if (carving) return;
        String json = StatementManager.carveJson(title(), content());
        if (json == null) {
            ToastUtils.makeText(this, R.string.statement_empty);
            return;
        }
        if (!StatementManager.fits(json)) {
            ToastUtils.makeText(this, R.string.statement_too_large);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.statement_confirm_title)
                .setMessage(R.string.statement_confirm_message)
                .setPositiveButton(R.string.carve, (d, w) -> carve(json))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void carve(String json) {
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
        carving = true;
        String fid = keyInfo.getId();
        String draftId = draft == null ? null : draft.getId();
        new Thread(() -> WorkManager.carve(this, fid, prikey, json, new WorkManager.CarveCallback() {
            @Override
            public void onCarved(String txId) {
                carving = false;
                if (draftId != null) new Thread(() -> new StatementStore(fid).removeDraft(draftId)).start();
                ToastUtils.makeText(ComposeStatementActivity.this, R.string.statement_carved);
                setResult(RESULT_OK);
                finish();
            }

            @Override
            public void onFailed(String message) {
                carving = false;
                ToastUtils.makeText(ComposeStatementActivity.this,
                        getString(R.string.image_carve_failed) + ": " + message);
            }
        })).start();
    }
}

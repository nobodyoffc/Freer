package com.fc.freer.secret;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.widget.PopupMenu;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.core.crypto.Encryptor;
import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.AlgorithmId;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Secret;
import com.fc.fc_ajdk.data.feipData.SecretOpData;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.FcDate;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.listing.SyncedListActivity;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.SecretManager;
import com.fc.freer.tx.TxSender;
import com.fc.freer.ui.SecretContentDialog;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.CarvePlan;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.fc.fc_ajdk.constants.IndicesNames.SECRET;

/**
 * This FID's secrets on the shared list screen: All (this phone's copy, synced with the chain)
 * and Deleted. Batch: Delete, Export. More: Import, Off-chain backup, About.
 */
public class SecretActivity extends SyncedListActivity<Secret> {
    private static final String TAG = "SecretActivity";

    protected SecretManager secretManager;
    private ActivityResultLauncher<Intent> changed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        changed = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) refreshList();
        });
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from creating a secret, which was opened without waiting for a result.
        if (getIntent().getBooleanExtra("fromCreateSecret", false)) {
            getIntent().removeExtra("fromCreateSecret");
            refreshList();
        }
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.my_secrets);
    }

    @Override
    protected FcManager<Secret> manager(String fid) {
        secretManager = SecretManager.getInstance(this, fid);
        return secretManager;
    }

    @Override
    protected List<Secret> localPage(String lastId, int size) {
        return secretManager.getPaginatedSecrets(size, lastId, true);
    }

    @Override
    protected List<Secret> searchLocal(String query) {
        return secretManager.searchSecrets(query);
    }

    @Override
    protected List<Secret> chainDeletedPage(List<String> after, int size) {
        Fcdsl fcdsl = secretManager.makeFcdsl(size, after, false, false);
        List<Secret> page = secretManager.fetchPageSecrets(fcdsl);
        if (page == null) return null;
        List<Secret> deleted = new ArrayList<>();
        for (Secret s : page) {
            if (Boolean.FALSE.equals(s.getActive())) {
                s.setOnChain(true);
                deleted.add(s);
            }
        }
        return secretManager.makeEntityDetails(deleted, true, this);
    }

    @Override
    protected Long lastHeightOf(Secret r) {
        return r.getLastHeight();
    }

    @Override
    protected String recoverFeip(List<String> ids) {
        Feip feip = Feip.fromName(SECRET);
        feip.setData(SecretOpData.makeRecover(ids));
        return feip.toJson();
    }

    @Override
    protected void keepRecovered(Secret r) {
        r.setActive(false);
        r.markCarvePending();
        secretManager.addSecretDetail(r);
    }

    @Override
    protected void keepRecoveredLocally(Secret r) {
        r.setActive(true);
        secretManager.addSecretDetail(r);
    }

    @Override
    protected void syncFromChain() {
        secretManager.refreshSecretsFromAPI(this);
    }

    // ---- list ----

    @Override
    protected List<SortSpec<Row<Secret>>> sorts(TabSpec t) {
        List<SortSpec<Row<Secret>>> out = new ArrayList<>();
        out.add(new SortSpec<>("updated", R.string.sort_updated, null, null, false));
        out.add(new SortSpec<>("title", R.string.sort_title, null,
                (a, b) -> compareText(a.record.getTitle(), b.record.getTitle()), true));
        out.add(new SortSpec<>("type", R.string.sort_type, null,
                (a, b) -> compareText(a.record.getType(), b.record.getType()), true));
        out.add(new SortSpec<>("saved", R.string.sort_saved, null,
                (a, b) -> compareText(a.record.getSaveTime(), b.record.getSaveTime()), false));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        List<String> out = new ArrayList<>();
        out.add(getString(R.string.sort_title));
        out.add(getString(R.string.sort_type));
        out.add(getString(R.string.record_field_memo));
        return out;
    }

    @Override
    protected boolean matches(Row<Secret> row, String needle, int field) {
        Secret s = row.record;
        switch (field) {
            case 0: return hit(s.getTitle(), needle);
            case 1: return hit(s.getType(), needle);
            case 2: return hit(s.getMemo(), needle);
            default: return hit(s.getTitle(), needle) || hit(s.getType(), needle) || hit(s.getMemo(), needle)
                    || hit(s.getId(), needle);
        }
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    @Override
    protected void bindRow(RowViews v, Row<Secret> row) {
        Secret s = row.record;
        v.title.setText(s.getTitle() == null || s.getTitle().isEmpty() ? shortId(s.getId()) : s.getTitle());
        String summary = s.getMemo() == null ? "" : s.getMemo();
        v.summary.setText(summary);
        v.summary.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        StringBuilder meta = new StringBuilder();
        if (row.localDeleted) meta.append(getString(R.string.record_deleted_local)).append(" · ");
        if (s.getType() != null && !s.getType().isEmpty()) meta.append(s.getType()).append(" · ");
        if (s.getSaveTime() != null && !s.getSaveTime().isEmpty()) {
            meta.append(s.getSaveTime());
        } else if (s.getLastHeight() != null && s.getLastHeight() > 0 && s.getLastHeight() != Constants.MaX_HEIGHT) {
            meta.append(FcDate.fromHeight(s.getLastHeight()).toString());
        } else if (meta.length() >= 3) {
            meta.setLength(meta.length() - 3);
        }
        v.meta.setText(meta);
        v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        v.thumb.setImageResource(R.drawable.ic_lock);

        if (selecting) return;
        if (s.getContentCipher() != null && !s.getContentCipher().isEmpty()) {
            v.rate.setVisibility(View.VISIBLE);
            v.rate.setImageResource(R.drawable.ic_decrypt);
            v.rate.setContentDescription(getString(R.string.decrypt));
            v.rate.setOnClickListener(x -> decryptAndShowContent(s));
        }
        if (tab != ALL) return;
        bindStatus(v, s.getOnChain(), CarvePlan.isLocalOnly(s.getOnChain(), s.getCarveTime()),
                () -> sendSecretOnChain(s));
        v.edit.setVisibility(View.VISIBLE);
        v.edit.setImageResource(R.drawable.ic_edit);
        v.edit.setOnClickListener(x -> changed.launch(new Intent(this, UpdateSecretActivity.class)
                .putExtra("secret", s.toJson())));
    }

    @Override
    protected void openRow(Row<Secret> row) {
        Intent intent = new Intent(this, com.fc.freer.ui.DetailActivity.class);
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_JSON, row.record.toJson());
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_CLASS, Secret.class.getName());
        startActivity(intent);
    }

    // ---- actions ----

    @Override
    protected List<BatchAction<Row<Secret>>> allActions() {
        List<BatchAction<Row<Secret>>> out = new ArrayList<>();
        out.add(new BatchAction<>(R.string.delete, null, rows ->
                changed.launch(new Intent(this, DeleteSecretActivity.class).putExtra("secretList", json(rows)))));
        out.add(new BatchAction<>(R.string.export_tx, null, rows ->
                startActivity(new Intent(this, ExportSecretActivity.class).putExtra("secretList", json(rows)))));
        return out;
    }

    private static String json(List<Row<Secret>> rows) {
        List<Secret> chosen = new ArrayList<>();
        for (Row<Secret> r : rows) chosen.add(r.record);
        return JsonUtils.toJson(chosen);
    }

    @Override
    protected void fillMore(PopupMenu menu) {
        menu.getMenu().add(0, 1, 0, R.string.import_tx);
        menu.getMenu().add(0, 2, 1, R.string.backup_off_chain_secrets);
        menu.getMenu().add(0, 3, 2, R.string.about_secret);
    }

    @Override
    protected boolean onMore(int itemId) {
        if (itemId == 1) {
            changed.launch(new Intent(this, ImportSecretActivity.class));
        } else if (itemId == 2) {
            startActivity(new Intent(this, BackupSecretsActivity.class));
        } else if (itemId == 3) {
            com.fc.freer.utils.AboutDialog.show(this, R.string.about_secret_title, R.string.about_secret_message);
        }
        return true;
    }

    @Override
    protected void create() {
        getIntent().putExtra("fromCreateSecret", true);
        startActivity(new Intent(this, CreateSecretActivity.class));
    }

    @Override
    protected int createLabel() {
        return R.string.create;
    }

    private void decryptAndShowContent(Secret secret) {
        try {
            FidManager fidManager = FidManager.getInstance();
            if (fidManager == null || fidManager.getLiveKeyInfo() == null) {
                ToastUtils.makeText(this, getString(R.string.toast_no_active_key_decrypt));
                return;
            }

            String prikeyCipher = fidManager.getLiveKeyInfo().getPrikeyCipher();

            // Perform decryption in background thread
            new Thread(() -> {
                try {
                    // Get private key without user confirmation dialog
                    byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(prikeyCipher);

                    if (prikey == null) {
                        if (true) {
                            this.runOnUiThread(() -> ToastUtils.makeText(this, getString(R.string.toast_failed_get_private_key)));
                        }
                        return;
                    }

                    // Decrypt the content
                    String decryptedContent = secret.decryptContent(prikey);

                    // Erase prikey immediately after use
                    com.fc.fc_ajdk.utils.BytesUtils.clearByteArray(prikey);

                    // Show result on main thread
                    if (true) {
                        this.runOnUiThread(() -> {
                            if (decryptedContent != null && !decryptedContent.isEmpty()) {
                                try {
                                    // Show content dialog
                                    SecretContentDialog dialog = new SecretContentDialog(this,
                                        secret.getTitle(), decryptedContent);
                                    dialog.show();
                                } catch (Exception e) {
                                    TimberLogger.e(TAG, "Error showing dialog: %s", e.getMessage());
                                    ToastUtils.makeText(this, getString(R.string.toast_error_showing_content, e.getMessage()));
                                }
                            } else {
                                ToastUtils.makeText(this, getString(R.string.toast_failed_decrypt_content));
                            }
                        });
                    }

                } catch (Exception e) {
                    TimberLogger.e(TAG, "Error decrypting content: %s", e.getMessage());
                    if (true) {
                        this.runOnUiThread(() -> ToastUtils.makeText(this, getString(R.string.toast_error_decrypting_content, e.getMessage())));
                    }
                }
            }).start();

        } catch (Exception e) {
            TimberLogger.e(TAG, "Error initiating content decryption: %s", e.getMessage());
            ToastUtils.makeText(this, getString(R.string.toast_error_initiating_decryption, e.getMessage()));
        }
    }

    // ---- carried over from the old list ----

    /**
     * Sends an off-chain secret to the blockchain with 'add' operation
     * This method carves the secret on-chain similar to CreateSecretActivity's carve button
     */
    private void sendSecretOnChain(Secret secret) {
        if (secret == null) {
            ToastUtils.makeText(this, getString(R.string.toast_invalid_secret));
            return;
        }

        // Check if secret is already on-chain
        Boolean onChain = secret.getOnChain();
        if (onChain != null && onChain) {
            ToastUtils.makeText(this, getString(R.string.toast_secret_already_onchain));
            return;
        }

        // Only a local-only secret, or one whose carve expired unconfirmed, is carved from here
        if (!CarvePlan.isLocalOnly(onChain, secret.getCarveTime())) {
            ToastUtils.makeText(this, getString(R.string.toast_not_offchain_secret));
            return;
        }

        KeyInfo liveKeyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (liveKeyInfo == null) {
            ToastUtils.makeText(this, getString(R.string.toast_no_live_key));
            return;
        }

        String pubkey = liveKeyInfo.getPubkey();
        if (pubkey == null) {
            ToastUtils.makeText(this, getString(R.string.toast_invalid_public_key));
            return;
        }

        // Decrypt the content to prepare for on-chain carving
        String content = null;
        if (secret.getContentCipher() != null && !secret.getContentCipher().isEmpty()) {
            // Get private key for decryption
            byte[] prikeyForDecrypt = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
            if (prikeyForDecrypt != null) {
                try {
                    content = secret.decryptContent(prikeyForDecrypt);
                } catch (Exception e) {
                    TimberLogger.e(TAG, "Error decrypting content for on-chain submission: %s", e.getMessage());
                } finally {
                    com.fc.fc_ajdk.utils.BytesUtils.clearByteArray(prikeyForDecrypt);
                }
            }
        }

        if (content == null || content.isEmpty()) {
            ToastUtils.makeText(this, getString(R.string.toast_no_content_send_onchain));
            return;
        }

        // Create a copy of the secret for on-chain submission (same as CreateSecretActivity)
        Secret secretForChain = new Secret();
        if (secret.getTitle() != null && !secret.getTitle().isEmpty()) {
            secretForChain.setTitle(secret.getTitle());
        }
        if (secret.getMemo() != null && !secret.getMemo().isEmpty()) {
            secretForChain.setMemo(secret.getMemo());
        }
        if (secret.getType() != null && !secret.getType().isEmpty()) {
            secretForChain.setType(secret.getType());
        }
        secretForChain.setContent(content);

        // Create FEIP for on-chain carving
        // Show waiting dialog before fetching private key
        showWaitingDialog(getString(R.string.carving_secret_on_chain));

        // Get private key for transaction signing
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey == null) {
            // User cancelled or failed to get private key - dismiss dialog
            dismissWaitingDialog();
            ToastUtils.makeText(this, getString(R.string.toast_failed_get_prikey_signing));
            return;
        }

        // Private key obtained, proceed with transaction
        new Thread(() -> {
            try {
                // A row that looks local-only may still have a carve (older versions cleared the
                // flag on a local save of an on-chain secret): the chain decides add or update.
                FapiClient fapiClient = (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
                CarvePlan plan = CarvePlan.decide(fapiClient, SECRET, Secret.class, secret.getId(),
                        secret.getOnChain(), secret.getCarveTime(), liveKeyInfo.getId(), Secret::getOwner, Secret::getActive);
                if (plan.op == null) {
                    runOnUiThread(() -> {
                        dismissWaitingDialog();
                        ToastUtils.makeText(SecretActivity.this, getString(plan.blockedMessage));
                    });
                    return;
                }
                String feipJson = plan.isUpdate()
                        ? makeUpdateSecretFeip(secret.getId(), secretForChain, pubkey)
                        : makeAddSecretFeip(secretForChain, pubkey);

                CashManager cashManager = CashManager.getInstance();
                TxSender txSender = new TxSender();
                txSender.carveSimpleFeip(this, liveKeyInfo.getId(), feipJson, prikey, cashManager, new TxHandler(), fapiClient, new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();

                            if (!plan.isUpdate()) {
                                // A new carve: the secret is now known by its add txid.
                                SecretManager.getInstance().removeSecretDetail(secret);
                                secret.setId(txId);
                            }
                            secret.markCarvePending(); // null indicates pending/unknown status
                            secret.setLastHeight(Constants.MaX_HEIGHT);

                            // Save the updated secret to database
                            SecretManager.getInstance().addSecretDetail(secret);

                            // Commit changes to database
                            SecretManager.getInstance().commit();

                            // Refresh the UI to show updated status
                            refreshList();

                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            ToastUtils.makeText(SecretActivity.this, getString(R.string.toast_failed_carve_secret_onchain, errorMessage));
                        });
                    }

                    @Override
                    public void onUnsignedTx(RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            ToastUtils.makeText(SecretActivity.this, getString(R.string.toast_sign_tx_failed_unsigned));
                            txSender.showUnsignedTxAsQR(SecretActivity.this, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            // Show signed transaction as QR code for manual broadcasting
                            txSender.showSignedTxAsQR(SecretActivity.this, signedTxHex);
                        });
                    }
                });
            } catch (Exception e) {
                // Handle any unexpected errors during transaction creation
                runOnUiThread(() -> {
                    dismissWaitingDialog();
                    ToastUtils.makeText(SecretActivity.this, getString(R.string.toast_error_creating_tx, e.getMessage()));
                });
            } finally {
                // Clear the private key from memory
                dismissWaitingDialog();
                com.fc.fc_ajdk.utils.BytesUtils.clearByteArray(prikey);
            }
        }).start();
    }

    /**
     * Creates a FEIP replacing the detail of the carved secret secretId.
     */
    private static String makeUpdateSecretFeip(String secretId, Secret secret, String pubkey) {
        String secretDetailCipher = new Encryptor(AlgorithmId.FC_EccK1AesGcm256_No1_NrC7).encryptStrByAsyOneWay(secret.toJson(), pubkey).toJson();
        Feip feip = Feip.fromName(SECRET);
        feip.setData(SecretOpData.makeUpdate(secretId, null, secretDetailCipher));
        return feip.toJson();
    }

    /**
     * Creates a FEIP for adding a secret on-chain (based on CreateSecretActivity logic)
     */
    private static String makeAddSecretFeip(Secret secret, String pubkey) {
        String secretDetailCipher = new Encryptor(AlgorithmId.FC_EccK1AesGcm256_No1_NrC7).encryptStrByAsyOneWay(secret.toJson(), pubkey).toJson();
        Feip feip = Feip.fromName(SECRET);
        SecretOpData secretOpData = SecretOpData.makeAdd(null, secretDetailCipher);
        feip.setData(secretOpData);
        return feip.toJson();
    }
}

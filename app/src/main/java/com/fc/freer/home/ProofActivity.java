package com.fc.freer.home;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Proof;
import com.fc.fc_ajdk.data.feipData.ProofOpData;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.im.SearchFidsOnChainActivity;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.ProofManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.tx.TxSender;
import com.fc.freer.ui.WaitingDialog;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.ChooseMode;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.fc.fc_ajdk.constants.IndicesNames.PROOF;

/**
 * Proofs this FID owns, issued or is asked to cosign, on the shared list screen:
 * <ul>
 *   <li><b>Owned</b>, <b>Issued</b>, <b>To sign</b> — this phone's copy (synced with the
 *   chain), by this FID's part in each proof; drafts not yet carved are under Issued;</li>
 *   <li><b>Hidden</b> — proofs hidden on this phone;</li>
 *   <li><b>Destroyed</b> — this FID's destroyed proofs, read from the chain.</li>
 * </ul>
 * Batch: Hide, Destroy, History (Reveal on Hidden). Rows carry carve, edit, transfer and sign.
 */
public class ProofActivity extends RecordListActivity<Proof> {
    private static final String TAG = "Proofs";
    private static final int PAGE_SIZE = 30;

    private static final TabSpec OWNED = new TabSpec("owned", R.string.proof_tab_owned, false);
    private static final TabSpec ISSUED = new TabSpec("issued", R.string.proof_tab_issued, false);
    private static final TabSpec TO_SIGN = new TabSpec("sign", R.string.proof_tab_to_sign, false);
    private static final TabSpec HIDDEN = new TabSpec("hidden", R.string.hidden, false);
    private static final TabSpec DESTROYED = new TabSpec("destroyed", R.string.destroyed, false);

    protected ProofManager proofManager;
    private String fid;
    private WaitingDialog waitingDialog;
    private List<String> destroyedCursor;
    private final Map<String, String> cids = new HashMap<>();

    private ActivityResultLauncher<Intent> changed;
    private ActivityResultLauncher<Intent> chooseContactLauncher;
    /** The proof whose new owner is being chosen. */
    private Proof proofBeingTransferred = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        changed = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) {
                endSelection();
                reload();
            }
        });
        chooseContactLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                List<String> fids = result.getData().getStringArrayListExtra(SearchFidsOnChainActivity.EXTRA_SELECTED_FIDS);
                if (fids != null && !fids.isEmpty()) {
                    Proof proof = proofBeingTransferred;
                    String newOwner = fids.get(0);
                    // The new owner is named in the op, not paid, so no tx confirmation asks about a nobody
                    com.fc.freer.nobody.NobodyGuard.confirm(this, java.util.Collections.singletonList(newOwner),
                            R.string.nobody_consequence_send, () -> transferProofToFid(proof, newOwner));
                }
            }
            proofBeingTransferred = null;
        });
        FidManager fm = FidManager.getInstance();
        fid = fm == null ? null : fm.getLiveFid();
        if (fid != null) {
            try {
                proofManager = ProofManager.getInstance(this, fid);
            } catch (Exception e) {
                TimberLogger.e(TAG, "manager: %s", e.getMessage());
            }
        }
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (proofManager == null) {
            ToastUtils.makeText(this, getString(R.string.proof_not_ready_try_later));
            finish();
            return;
        }
        reload();
        new Thread(() -> {
            try {
                proofManager.refreshProofsFromAPI(this);
            } catch (Exception e) {
                TimberLogger.w(TAG, "refresh: %s", e.getMessage());
            }
            runOnUiThread(() -> {
                if (!isFinishing() && !selecting && tab != DESTROYED) reload();
            });
        }).start();
    }

    @Override
    protected void onDestroy() {
        dismissWaitingDialog();
        super.onDestroy();
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.my_proofs);
    }

    // ---- what this list is ----

    @Override
    protected List<TabSpec> tabs() {
        return Arrays.asList(OWNED, ISSUED, TO_SIGN, HIDDEN, DESTROYED);
    }

    @Override
    protected TabSpec initialTab() {
        return OWNED;
    }

    @Override
    protected boolean canSearchDeep() {
        return tab == OWNED || tab == ISSUED || tab == TO_SIGN;
    }

    @Override
    protected String idOf(Proof row) {
        return row.getId();
    }

    @Override
    protected List<SortSpec<Proof>> sorts(TabSpec t) {
        List<SortSpec<Proof>> out = new ArrayList<>();
        out.add(new SortSpec<>("updated", R.string.sort_updated, null, null, false));
        out.add(new SortSpec<>("created", R.string.sort_created, null,
                (a, b) -> compareNumber(a.getBirthTime(), b.getBirthTime()), false));
        out.add(new SortSpec<>("title", R.string.sort_title, null, (a, b) -> compareText(a.getTitle(), b.getTitle()), true));
        out.add(new SortSpec<>("issuer", R.string.sort_issuer, null,
                (a, b) -> compareText(label(a.getIssuer()), label(b.getIssuer())), true));
        out.add(new SortSpec<>("owner", R.string.sort_owner, null,
                (a, b) -> compareText(label(a.getOwner()), label(b.getOwner())), true));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        return Arrays.asList(getString(R.string.sort_title), getString(R.string.record_field_content),
                getString(R.string.sort_issuer), getString(R.string.sort_owner));
    }

    @Override
    protected boolean matches(Proof p, String needle, int field) {
        boolean issuer = hit(p.getIssuer(), needle) || hit(cids.get(p.getIssuer()), needle);
        boolean owner = hit(p.getOwner(), needle) || hit(cids.get(p.getOwner()), needle);
        switch (field) {
            case 0: return hit(p.getTitle(), needle);
            case 1: return hit(p.getContent(), needle);
            case 2: return issuer;
            case 3: return owner;
            default: return hit(p.getTitle(), needle) || hit(p.getContent(), needle) || issuer || owner
                    || hit(p.getId(), needle);
        }
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private String label(String who) {
        if (who == null) return null;
        String cid = cids.get(who);
        return cid != null ? cid : who;
    }

    @Override
    protected List<BatchAction<Proof>> batchActions() {
        List<BatchAction<Proof>> out = new ArrayList<>();
        if (tab == null) return out;
        if (tab == HIDDEN) {
            out.add(new BatchAction<>(R.string.reveal, null, this::reveal));
            return out;
        }
        if (tab != DESTROYED) {
            out.add(new BatchAction<>(R.string.destroy, p -> fid.equals(p.getOwner()) && Boolean.TRUE.equals(p.getOnChain()),
                    rows -> changed.launch(new Intent(this, DestroyProofActivity.class)
                            .putExtra("proofList", JsonUtils.toJson(rows)))));
            out.add(new BatchAction<>(R.string.hide, null, this::hide));
        }
        out.add(new BatchAction<>(R.string.records, null, rows -> {
            if (rows.size() != 1) {
                ToastUtils.makeText(this, R.string.proof_history_one);
                return;
            }
            startActivity(new Intent(this, ProofHistoryActivity.class)
                    .putExtra(ProofHistoryActivity.EXTRA_PROOF_ID, rows.get(0).getId())
                    .putExtra(ProofHistoryActivity.EXTRA_PROOF_TITLE, rows.get(0).getTitle()));
        }));
        return out;
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        ImageButton about = bottomButton(R.drawable.ic_info, R.string.about_proof);
        about.setOnClickListener(v -> com.fc.freer.utils.AboutDialog.show(this, R.string.about_proof_title, R.string.about_proof_message));
        ImageButton history = bottomButton(R.drawable.ic_record, R.string.records);
        history.setOnClickListener(v -> startActivity(new Intent(this, ProofHistoryActivity.class)
                .putExtra(ProofHistoryActivity.EXTRA_FID, fid)));
        ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
        select.setOnClickListener(v -> toggleSelection());
        ImageButton issue = bottomButton(R.drawable.ic_plus, R.string.issue);
        issue.setOnClickListener(v -> changed.launch(new Intent(this, IssueProofActivity.class)));
    }

    @Override
    protected String emptyText() {
        if (tab == ISSUED) return getString(R.string.proof_empty_issued);
        if (tab == TO_SIGN) return getString(R.string.proof_empty_to_sign);
        if (tab == HIDDEN) return getString(R.string.construct_empty_hidden);
        if (tab == DESTROYED) return getString(R.string.proof_empty_destroyed);
        return getString(R.string.proof_empty_owned);
    }

    // ---- loading ----

    @Override
    protected void reload() {
        if (proofManager == null) return;
        destroyedCursor = null;
        super.reload();
    }

    /** Whether {@code p} belongs on {@code t}, by this FID's part in it. */
    private boolean onTab(Proof p, TabSpec t) {
        if (Boolean.TRUE.equals(p.isDestroyed())) return false;
        if (t == OWNED) return fid.equals(p.getOwner());
        if (t == ISSUED) return fid.equals(p.getIssuer());
        if (t == TO_SIGN) {
            return p.getCosignersInvited() != null && p.getCosignersInvited().contains(fid)
                    && (p.getCosignersSigned() == null || !p.getCosignersSigned().contains(fid));
        }
        return false;
    }

    @Override
    protected void load(boolean more, int gen) {
        TabSpec requestTab = tab;
        String query = chainQuery;
        List<String> after = more ? destroyedCursor : null;
        new Thread(() -> {
            List<Proof> out = new ArrayList<>();
            boolean hasNext = false;
            List<String> next = null;
            String failed = null;
            try {
                if (requestTab == HIDDEN) {
                    out.addAll(proofManager.getLocalHiddenProofs());
                } else if (requestTab == DESTROYED) {
                    Fcdsl fcdsl = proofManager.makeFcdsl(PAGE_SIZE, after, false, false);
                    List<Proof> page = proofManager.fetchPageProofs(fcdsl);
                    if (page == null) {
                        failed = getString(R.string.images_load_failed);
                    } else {
                        out.addAll(page);
                        if (!page.isEmpty()) {
                            Proof last = page.get(page.size() - 1);
                            next = Arrays.asList(String.valueOf(last.getLastHeight()), last.getId());
                        }
                        hasNext = page.size() >= PAGE_SIZE;
                    }
                } else {
                    List<Proof> all = query != null ? proofManager.searchProofs(query)
                            : proofManager.getPaginatedProofs(5000, null, true);
                    if (all != null) for (Proof p : all) if (onTab(p, requestTab)) out.add(p);
                }
                lookUpCids(out);
            } catch (Exception e) {
                TimberLogger.e(TAG, "load: %s", e.getMessage());
                failed = getString(R.string.images_load_failed);
            }
            String fail = failed;
            List<String> cur = next;
            boolean more2 = hasNext;
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (cur != null) destroyedCursor = cur;
                if (fail != null) {
                    deliverFailed(gen, fail);
                    return;
                }
                deliver(gen, out, more, more2);
            });
        }).start();
    }

    private void lookUpCids(List<Proof> rows) {
        List<String> fids = new ArrayList<>();
        for (Proof p : rows) {
            for (String f : new String[]{p.getIssuer(), p.getOwner()}) {
                if (f != null && !cids.containsKey(f) && !fids.contains(f)) fids.add(f);
            }
        }
        if (fids.isEmpty()) return;
        try {
            Map<String, String> found = CidFidManager.getInstance(this).getCidsByFids(fids);
            if (found != null) {
                synchronized (cids) {
                    for (Map.Entry<String, String> e : found.entrySet()) {
                        if (e.getValue() != null && !e.getValue().isEmpty()) cids.put(e.getKey(), e.getValue());
                    }
                }
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "cids: %s", e.getMessage());
        }
    }

    // ---- rows ----

    private String who(String f) {
        if (f == null) return "?";
        if (f.equals(fid)) return getString(R.string.proof_me);
        String cid = cids.get(f);
        return cid != null ? cid : shortId(f);
    }

    @Override
    protected void bindRow(RowViews v, Proof p) {
        v.title.setText(p.getTitle() == null || p.getTitle().isEmpty() ? shortId(p.getId()) : p.getTitle());
        String content = p.getContent() == null ? "" : p.getContent();
        v.summary.setText(content);
        v.summary.setVisibility(content.isEmpty() ? View.GONE : View.VISIBLE);
        StringBuilder meta = new StringBuilder();
        meta.append(getString(R.string.proof_issuer_owner, who(p.getIssuer()), who(p.getOwner())));
        int invited = p.getCosignersInvited() == null ? 0 : p.getCosignersInvited().size();
        if (invited > 0) {
            int signed = p.getCosignersSigned() == null ? 0 : p.getCosignersSigned().size();
            meta.append(" · ").append(getString(R.string.proof_signed_count, signed, invited));
        }
        if (Boolean.TRUE.equals(p.isTransferable())) meta.append(" · ").append(getString(R.string.proof_transferable_short));
        v.meta.setText(meta);

        Bitmap avatar = null;
        try {
            if (p.getIssuer() != null) avatar = NobodyUi.avatar(this, p.getIssuer(), AvatarManager.getInstance(this).getAvatarBitmap(p.getIssuer()));
        } catch (Exception ignored) {
            // the icon stays
        }
        v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        if (avatar != null) {
            avatarShape(v);
            v.thumb.setImageBitmap(avatar);
        } else {
            v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
            v.thumb.setImageResource(R.drawable.ic_proof);
        }

        if (selecting || tab == HIDDEN || tab == DESTROYED) return;
        Boolean onChain = p.getOnChain();
        v.status.setVisibility(View.VISIBLE);
        if (Boolean.TRUE.equals(onChain)) {
            v.status.setImageResource(R.drawable.ic_on_chain);
            v.status.setOnClickListener(null);
            v.status.setClickable(false);
        } else if (onChain == null) {
            v.status.setImageResource(R.drawable.ic_on_chain_unknown);
            v.status.setOnClickListener(null);
            v.status.setClickable(false);
        } else {
            v.status.setImageResource(R.drawable.ic_off_chain);
            v.status.setClickable(true);
            v.status.setOnClickListener(x -> handleOffChainIconClick(p));
            v.edit.setVisibility(View.VISIBLE);
            v.edit.setImageResource(R.drawable.ic_edit);
            v.edit.setOnClickListener(x -> changed.launch(new Intent(this, IssueProofActivity.class)
                    .putExtra(IssueProofActivity.EXTRA_PROOF_JSON, p.toJson())));
        }
        boolean allSigned = p.getCosignersInvited() == null
                || (p.getCosignersSigned() != null && p.getCosignersInvited().size() == p.getCosignersSigned().size());
        if (Boolean.TRUE.equals(onChain) && fid.equals(p.getOwner()) && Boolean.TRUE.equals(p.isTransferable())
                && Boolean.TRUE.equals(p.isActive()) && allSigned) {
            v.rate.setVisibility(View.VISIBLE);
            v.rate.setImageResource(R.drawable.ic_send);
            v.rate.setContentDescription(getString(R.string.proof_transfer));
            v.rate.setOnClickListener(x -> handlePayIconClick(p));
        }
        if (Boolean.TRUE.equals(onChain) && p.getCosignersInvited() != null && p.getCosignersInvited().contains(fid)
                && (p.getCosignersSigned() == null || !p.getCosignersSigned().contains(fid))) {
            v.favorite.setVisibility(View.VISIBLE);
            v.favorite.setImageResource(R.drawable.ic_sign);
            v.favorite.setContentDescription(getString(R.string.proof_sign));
            v.favorite.setOnClickListener(x -> handleSignIconClick(p));
        }
    }

    @Override
    protected void openRow(Proof p) {
        Intent intent = new Intent(this, com.fc.freer.ui.DetailActivity.class);
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_JSON, p.toJson());
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_CLASS, Proof.class.getName());
        startActivity(intent);
    }

    // ---- batch ----

    private void hide(List<Proof> rows) {
        proofManager.addToLocalDeletedList(rows);
        proofManager.removeProofs(rows);
        proofManager.commit();
        ToastUtils.makeText(this, getString(R.string.hidden_proofs_count, rows.size()));
        endSelection();
        reload();
    }

    private void reveal(List<Proof> rows) {
        for (Proof p : rows) {
            proofManager.removeFromLocalDeletedList(p);
            proofManager.addProof(p);
        }
        proofManager.commit();
        endSelection();
        reload();
    }

    // ---- small shims for the code carried over ----

    private void showErrorMessage(String message) {
        ToastUtils.makeText(this, message);
    }

    private void showWaitingDialog(String message) {
        if (isFinishing()) return;
        if (waitingDialog == null) waitingDialog = new WaitingDialog(this, message);
        else waitingDialog.setHint(message);
        if (!waitingDialog.isShowing()) waitingDialog.show();
    }

    private void dismissWaitingDialog() {
        if (waitingDialog != null && waitingDialog.isShowing()) waitingDialog.dismiss();
    }

    // ---- carried over from the old list ----

    /**
     * Handles off-chain icon click to carve proofs on-chain
     */
    private void handleOffChainIconClick(Proof proof) {
        // Check if proof.onChain is false and issuer is living FID
        if (proof.getOnChain() == null || proof.getOnChain()) {
            return; // Only handle off-chain proofs
        }

        FidManager fidManager = FidManager.getInstance();
        if (fidManager == null || fidManager.getLiveFid() == null) {
            showErrorMessage(getString(R.string.no_active_fid));
            return;
        }

        String liveFid = fidManager.getLiveFid();
        if (!liveFid.equals(proof.getIssuer())) {
            showErrorMessage(getString(R.string.only_issuer_can_carve_proof));
            return;
        }

        // Carve the proof on-chain, once a nobody first owner is confirmed
        String owner = proof.getOwner();
        if (owner != null && !owner.equals(proof.getIssuer())) {
            com.fc.freer.nobody.NobodyGuard.confirm(this, java.util.Collections.singletonList(owner),
                    R.string.nobody_consequence_send, () -> carveProofOnChain(proof));
        } else carveProofOnChain(proof);
    }

    /**
     * Handles pay icon click to transfer proofs to contacts
     */
    private void handlePayIconClick(Proof proof) {
        if (!Boolean.TRUE.equals(proof.isTransferable())) {
            ToastUtils.makeText(this, getString(R.string.proof_not_transferable));
            return;
        }
        // Launch on-chain FID search (also lets the user pick from contacts) in single-return mode
        Intent intent = new Intent(this, SearchFidsOnChainActivity.class);
        intent.putExtra(SearchFidsOnChainActivity.EXTRA_CHOOSE_MODE, ChooseMode.CHOOSE_ONE_RETURN.name());
        proofBeingTransferred = proof;
        chooseContactLauncher.launch(intent);
    }

    /**
     * Handles sign icon click to sign proofs
     */
    private void handleSignIconClick(Proof proof) {
        signProof(proof);
    }

    /**
     * Carves an off-chain proof on-chain
     */
    private void carveProofOnChain(Proof proof) {
        String title = proof.getTitle();
        String content = proof.getContent();

        // Get cosigners array
        String[] cosignersArray;
        if (proof.getCosignersInvited() != null && !proof.getCosignersInvited().isEmpty()) {
            cosignersArray = proof.getCosignersInvited().toArray(new String[0]);
        } else {
            cosignersArray = null;
        }

        Boolean transferable = proof.isTransferable();
        // A draft keeps "all signs required" as active=false, as the chain would index it
        Boolean allSignsRequired = cosignersArray != null && Boolean.FALSE.equals(proof.isActive());

        FidManager fidManager = FidManager.getInstance();
        KeyInfo liveKeyInfo = fidManager.getLiveKeyInfo();

        // A draft owned by someone other than its issuer is issued to that owner
        String issueTo = proof.getOwner() != null && !proof.getOwner().equals(liveKeyInfo.getId()) ? proof.getOwner() : null;

        String feipJson = makeIssueProofFeip(title, content, cosignersArray, transferable, allSignsRequired, issueTo);

        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey != null) {
            showWaitingDialog(getString(R.string.carving_proof_on_chain));
            new Thread(() -> {
                CashManager cashManager = CashManager.getInstance();
                TxSender txSender = new TxSender();
                txSender.carveSimpleFeip(this, liveKeyInfo.getId(), feipJson, prikey, cashManager, new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(com.fc.fc_ajdk.data.feipData.Service.ServiceType.FAPI_No1_NrC7), new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();

                            // Create new proof with onChain = null and the new txId
                            Proof newProof = new Proof();
                            newProof.setId(txId);
                            newProof.setTitle(title);
                            newProof.setContent(content);
                            if (cosignersArray != null && cosignersArray.length > 0) {
                                newProof.setCosignersInvited(java.util.Arrays.asList(cosignersArray));
                            }
                            newProof.setTransferable(transferable);
                            newProof.setActive(!allSignsRequired);
                            newProof.setDestroyed(false);
                            newProof.setIssuer(proof.getIssuer());
                            newProof.setOwner(issueTo != null ? issueTo : liveKeyInfo.getId());
                            newProof.setOnChain(null);
                            newProof.setLastHeight(com.fc.fc_ajdk.constants.Constants.MaX_HEIGHT);

                            // Remove old off-chain proof from database
                            String oldProofId = proof.getId();
                            if (oldProofId != null) {
                                proofManager.removeProof(proof);
                            }

                            // Add new proof to database
                            proofManager.addProof(newProof);
                            proofManager.commit();

                            reload();

                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            showErrorMessage(getString(R.string.failed_to_carve_proof, errorMessage));
                        });
                    }

                    @Override
                    public void onUnsignedTx(com.fc.fc_ajdk.core.fch.RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            ToastUtils.makeText(ProofActivity.this, getString(R.string.toast_sign_tx_failed_unsigned));
                            txSender.showUnsignedTxAsQR(ProofActivity.this, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            // Show signed transaction as QR code for manual broadcasting
                            txSender.showSignedTxAsQR(ProofActivity.this, signedTxHex);
                        });
                    }
                });
            }).start();
        } else {
            showErrorMessage(getString(R.string.failed_to_get_prikey));
        }
    }

    /**
     * Creates the FEIP JSON for issuing a proof
     */
    private static String makeIssueProofFeip(String title, String content, String[] cosigners, Boolean transferable, Boolean allSignsRequired, String issueTo) {
        Feip feip = Feip.fromName(PROOF);
        com.fc.fc_ajdk.data.feipData.ProofOpData proofOpData = com.fc.fc_ajdk.data.feipData.ProofOpData.makeIssue(title, content, cosigners, transferable, allSignsRequired, issueTo);
        feip.setData(proofOpData);
        return feip.toJson();
    }

    /**
     * Transfers a proof to a contact
     */
    private void transferProofToFid(Proof proof, String recipientFid) {
        if (proof == null || recipientFid == null || recipientFid.isEmpty()) {
            showErrorMessage(getString(R.string.toast_invalid_fid));
            return;
        }

        FidManager fidManager = FidManager.getInstance();
        if (fidManager == null || fidManager.getLiveKeyInfo() == null) {
            showErrorMessage(getString(R.string.toast_no_active_key));
            return;
        }

        KeyInfo liveKeyInfo = fidManager.getLiveKeyInfo();
        if (recipientFid.equals(liveKeyInfo.getId())) {
            showErrorMessage(getString(R.string.proof_transfer_to_self));
            return;
        }

        // Create transfer FEIP
        Feip feip = Feip.fromName(PROOF);
        com.fc.fc_ajdk.data.feipData.ProofOpData proofOpData = com.fc.fc_ajdk.data.feipData.ProofOpData.makeTransfer(proof.getId(), recipientFid);
        feip.setData(proofOpData);
        String feipJson = feip.toJson();

        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey != null) {
            showWaitingDialog(getString(R.string.transferring_proof));
            new Thread(() -> {
                CashManager cashManager = CashManager.getInstance();
                TxSender txSender = new TxSender();
                txSender.carveSimpleFeip(this, liveKeyInfo.getId(), feipJson, prikey, cashManager, new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(com.fc.fc_ajdk.data.feipData.Service.ServiceType.FAPI_No1_NrC7), new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            proof.setOnChain(null);
                            proofManager.removeProof(proof);
                            proofManager.commit();
                            reload();
                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            showErrorMessage(getString(R.string.failed_to_transfer_proof, errorMessage));
                        });
                    }

                    @Override
                    public void onUnsignedTx(com.fc.fc_ajdk.core.fch.RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            ToastUtils.makeText(ProofActivity.this, getString(R.string.toast_sign_tx_failed_unsigned));
                            txSender.showUnsignedTxAsQR(ProofActivity.this, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            txSender.showSignedTxAsQR(ProofActivity.this, signedTxHex);
                        });
                    }
                });
            }).start();
        } else {
            showErrorMessage(getString(R.string.failed_to_get_prikey));
        }
    }

    /**
     * Signs a proof
     */
    private void signProof(Proof proof) {
        FidManager fidManager = FidManager.getInstance();
        if (fidManager == null || fidManager.getLiveKeyInfo() == null) {
            showErrorMessage(getString(R.string.toast_no_active_key));
            return;
        }

        KeyInfo liveKeyInfo = fidManager.getLiveKeyInfo();

        // Create sign FEIP
        Feip feip = Feip.fromName(PROOF);
        com.fc.fc_ajdk.data.feipData.ProofOpData proofOpData = com.fc.fc_ajdk.data.feipData.ProofOpData.makeSign(proof.getId());
        feip.setData(proofOpData);
        String feipJson = feip.toJson();

        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey != null) {
            showWaitingDialog(getString(R.string.signing_proof));
            new Thread(() -> {
                CashManager cashManager = CashManager.getInstance();
                TxSender txSender = new TxSender();
                txSender.carveSimpleFeip(this, liveKeyInfo.getId(), feipJson, prikey, cashManager, new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(com.fc.fc_ajdk.data.feipData.Service.ServiceType.FAPI_No1_NrC7), new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();

                            // Update proof onChain status to null (indicating it's on-chain but not yet confirmed)
                            proof.setOnChain(null);
                            proof.setLastHeight(com.fc.fc_ajdk.constants.Constants.MaX_HEIGHT);

                            // Update in database
                            proofManager.updateProof(proof);
                            proofManager.commit();

                            reload();

                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            showErrorMessage(getString(R.string.failed_to_sign_proof, errorMessage));
                        });
                    }

                    @Override
                    public void onUnsignedTx(com.fc.fc_ajdk.core.fch.RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            ToastUtils.makeText(ProofActivity.this, getString(R.string.toast_sign_tx_failed_unsigned));
                            txSender.showUnsignedTxAsQR(ProofActivity.this, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> {
                            dismissWaitingDialog();
                            txSender.showSignedTxAsQR(ProofActivity.this, signedTxHex);
                        });
                    }
                });
            }).start();
        } else {
            showErrorMessage(getString(R.string.failed_to_get_prikey));
        }
    }
}

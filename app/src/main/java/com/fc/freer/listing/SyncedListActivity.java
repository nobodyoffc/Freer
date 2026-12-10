package com.fc.freer.listing;

import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;

import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.BytesUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.tx.TxSender;
import com.fc.freer.ui.WaitingDialog;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A list this phone keeps and syncs with the chain — Contacts, Cmail, Secrets — on the shared
 * list screen, with two tabs:
 * <ul>
 *   <li><b>All</b> — this phone's copy, newest first, a page at a time. Typing filters the
 *   loaded rows; the search button searches the whole copy.</li>
 *   <li><b>Deleted</b> — records deleted before they were carved (kept on this phone), then
 *   the ones deleted on chain, a page at a time. Recover puts them back: the first kind on this
 *   phone, the second in one carve for the batch. Erase removes the first kind from this phone
 *   for good; the second stays on chain.</li>
 * </ul>
 * More always ends with "Erase all deleted on this phone".
 * Each kind adds its row, its sorts, its own batch actions and its More menu.
 */
public abstract class SyncedListActivity<T extends FcEntity> extends RecordListActivity<SyncedListActivity.Row<T>> {
    private static final String TAG = "SyncedList";
    protected static final int PAGE_SIZE = 30;
    /** The More item this screen adds after the kind's own; kinds use small ids. */
    private static final int MORE_ERASE_LOCAL = 900;

    protected static final TabSpec ALL = new TabSpec("all", R.string.record_tab_all, false);
    protected static final TabSpec DELETED = new TabSpec("deleted", R.string.images_tab_deleted, false);

    /** A row: a record, and whether it was deleted on this phone only (never carved). */
    public static final class Row<T> {
        public final T record;
        public final boolean localDeleted;

        public Row(T record, boolean localDeleted) {
            this.record = record;
            this.localDeleted = localDeleted;
        }
    }

    // ---- what a kind says about itself ----

    protected abstract FcManager<T> manager(String fid);
    /** A page of this phone's copy after {@code lastId} (null for the first), newest first. */
    protected abstract List<T> localPage(String lastId, int size);
    /** Every record in this phone's copy matching {@code query}. */
    protected abstract List<T> searchLocal(String query);
    /**
     * A page of this FID's records deleted on chain, decrypted, after {@code after}
     * ({@code [lastHeight, id]}; null for the first). Null on failure. Blocking.
     */
    protected abstract List<T> chainDeletedPage(List<String> after, int size);
    protected abstract Long lastHeightOf(T r);
    /** The FEIP recovering {@code ids}. */
    protected abstract String recoverFeip(List<String> ids);
    /** A record recovered on chain, saved back to this phone while the carve confirms. */
    protected abstract void keepRecovered(T r);
    /** A record deleted only on this phone, put back. */
    protected abstract void keepRecoveredLocally(T r);
    /** Refreshes this phone's copy from the chain. Blocking. */
    protected abstract void syncFromChain();
    /** Batch actions on All, besides the ones every kind has. */
    protected abstract List<BatchAction<Row<T>>> allActions();
    /** Fills the More menu; return false when there is nothing in it. */
    protected abstract void fillMore(PopupMenu menu);
    protected abstract boolean onMore(int itemId);
    /** The primary button: create. */
    protected abstract void create();
    protected abstract int createLabel();

    // ---- state ----

    protected String fid;
    protected FcManager<T> manager;
    private String lastLocalId;
    private List<String> deletedCursor;
    private WaitingDialog waitingDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        FidManager fm = FidManager.getInstance();
        fid = fm == null ? null : fm.getLiveFid();
        if (fid != null) {
            try {
                manager = manager(fid);
            } catch (Exception e) {
                TimberLogger.e(TAG, "manager: %s", e.getMessage());
            }
        }
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (manager == null) {
            ToastUtils.makeText(this, getString(R.string.service_not_ready_try_later));
            finish();
            return;
        }
        reload();
        // As the lists always did: bring this phone's copy up to date, then show it again.
        new Thread(() -> {
            try {
                syncFromChain();
            } catch (Exception e) {
                TimberLogger.w(TAG, "sync: %s", e.getMessage());
            }
            runOnUiThread(() -> {
                if (!isFinishing() && tab == ALL && !selecting) reload();
            });
        }).start();
    }

    @Override
    protected void onDestroy() {
        dismissWaitingDialog();
        super.onDestroy();
    }

    @Override
    protected List<TabSpec> tabs() {
        return Arrays.asList(ALL, DELETED);
    }

    @Override
    protected TabSpec initialTab() {
        return ALL;
    }

    @Override
    protected boolean canSearchDeep() {
        return tab == ALL;
    }

    @Override
    protected String idOf(Row<T> row) {
        return row.record.getId();
    }

    @Override
    protected List<BatchAction<Row<T>>> batchActions() {
        if (tab == DELETED) {
            List<BatchAction<Row<T>>> out = new ArrayList<>();
            out.add(new BatchAction<>(R.string.recover, null, this::recover));
            out.add(new BatchAction<>(R.string.record_erase, r -> r.localDeleted, this::erase));
            return out;
        }
        return allActions();
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        ImageButton more = bottomButton(R.drawable.ic_more, R.string.more);
        more.setOnClickListener(this::showMore);
        ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
        select.setOnClickListener(v -> toggleSelection());
        ImageButton create = bottomButton(R.drawable.ic_plus, createLabel());
        create.setOnClickListener(v -> create());
    }

    private void showMore(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        fillMore(menu);
        menu.getMenu().add(0, MORE_ERASE_LOCAL, 100, R.string.record_erase_all_local);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MORE_ERASE_LOCAL) {
                eraseAllLocal();
                return true;
            }
            return onMore(item.getItemId());
        });
        menu.show();
    }

    // ---- loading ----

    @Override
    protected void reload() {
        if (manager == null) return;
        lastLocalId = null;
        deletedCursor = null;
        super.reload();
    }

    @Override
    protected void load(boolean more, int gen) {
        TabSpec requestTab = tab;
        String query = chainQuery;
        String after = more ? lastLocalId : null;
        List<String> cursorAfter = more ? deletedCursor : null;
        new Thread(() -> {
            List<Row<T>> out = new ArrayList<>();
            boolean pageHasMore = false;
            String failed = null;
            String nextLocal = null;
            List<String> nextCursor = null;
            try {
                if (requestTab == ALL) {
                    List<T> page = query != null ? searchLocal(query) : localPage(after, PAGE_SIZE);
                    if (page == null) page = new ArrayList<>();
                    for (T r : page) out.add(new Row<>(r, false));
                    if (query == null && !page.isEmpty()) {
                        nextLocal = page.get(page.size() - 1).getId();
                        pageHasMore = page.size() >= PAGE_SIZE;
                    }
                } else {
                    if (!more) {
                        for (T r : manager.getLocalDeletedList()) out.add(new Row<>(r, true));
                    }
                    List<T> page = chainDeletedPage(cursorAfter, PAGE_SIZE);
                    if (page == null) {
                        failed = getString(R.string.images_load_failed);
                    } else {
                        for (T r : page) out.add(new Row<>(r, false));
                        if (!page.isEmpty()) {
                            T last = page.get(page.size() - 1);
                            nextCursor = Arrays.asList(String.valueOf(lastHeightOf(last)), last.getId());
                        }
                        pageHasMore = page.size() >= PAGE_SIZE;
                    }
                }
            } catch (Exception e) {
                TimberLogger.e(TAG, "load: %s", e.getMessage());
                failed = getString(R.string.images_load_failed);
            }
            String fail = failed;
            String local = nextLocal;
            List<String> cur = nextCursor;
            boolean hasNext = pageHasMore;
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (local != null) lastLocalId = local;
                if (cur != null) deletedCursor = cur;
                if (fail != null && out.isEmpty()) {
                    deliverFailed(gen, fail);
                    return;
                }
                if (fail != null) ToastUtils.makeText(this, fail);
                deliver(gen, out, more, hasNext);
            });
        }).start();
    }

    @Override
    protected String emptyText() {
        return getString(tab == DELETED ? R.string.record_empty_deleted : R.string.record_empty_all);
    }

    // ---- erase ----

    /** Removes records deleted on this phone from its recycle bin for good, after asking. */
    private void erase(List<Row<T>> rows) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.record_erase)
                .setMessage(getString(R.string.record_erase_confirm, rows.size()))
                .setPositiveButton(R.string.record_erase, (d, w) -> {
                    List<T> records = new ArrayList<>();
                    for (Row<T> row : rows) records.add(row.record);
                    int erased = manager.removeFromLocalDeletedList(records);
                    manager.commit();
                    ToastUtils.makeText(this, getString(R.string.record_erased_count, erased));
                    endSelection();
                    reload();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Empties this phone's recycle bin for this kind, after asking. */
    private void eraseAllLocal() {
        long count = manager.getLocalDeletedListSize();
        if (count <= 0) {
            ToastUtils.makeText(this, R.string.record_erase_none);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.record_erase_all_local)
                .setMessage(getString(R.string.record_erase_confirm, (int) count))
                .setPositiveButton(R.string.record_erase, (d, w) -> {
                    manager.clearLocalDeletedList();
                    manager.commit();
                    ToastUtils.makeText(this, getString(R.string.record_erased_count, (int) count));
                    if (selecting) endSelection();
                    if (tab == DELETED) reload();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---- recover ----

    private void recover(List<Row<T>> rows) {
        List<T> local = new ArrayList<>();
        List<T> carved = new ArrayList<>();
        for (Row<T> row : rows) (row.localDeleted ? local : carved).add(row.record);
        if (!local.isEmpty()) {
            for (T r : local) {
                keepRecoveredLocally(r);
                manager.removeFromLocalDeletedList(r);
            }
            manager.commit();
            ToastUtils.makeText(this, R.string.record_recovered_local);
        }
        if (carved.isEmpty()) {
            endSelection();
            reload();
            return;
        }
        KeyInfo keyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (keyInfo == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            return;
        }
        List<String> ids = new ArrayList<>();
        for (T r : carved) if (r.getId() != null) ids.add(r.getId());
        String feipJson = recoverFeip(ids);
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(keyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(this, R.string.failed_to_get_private_key);
            return;
        }
        showWaitingDialog(getString(R.string.recover));
        new Thread(() -> {
            TxSender txSender = new TxSender();
            try {
                txSender.carveSimpleFeip(this, keyInfo.getId(), feipJson, prikey, CashManager.getInstance(),
                        new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7),
                        new TxSender.TxCallback() {
                            @Override
                            public void onSuccess(String txId) {
                                runOnUiThread(() -> {
                                    dismissWaitingDialog();
                                    for (T r : carved) keepRecovered(r);
                                    manager.commit();
                                    ToastUtils.makeText(SyncedListActivity.this,
                                            getString(R.string.record_recovered_count, carved.size()));
                                    endSelection();
                                    reload();
                                });
                            }

                            @Override
                            public void onError(String errorMessage) {
                                runOnUiThread(() -> {
                                    dismissWaitingDialog();
                                    ToastUtils.makeText(SyncedListActivity.this,
                                            getString(R.string.image_carve_failed) + ": " + errorMessage);
                                });
                            }

                            @Override
                            public void onUnsignedTx(RawTxInfo rawTxInfo) {
                                runOnUiThread(() -> {
                                    dismissWaitingDialog();
                                    ToastUtils.makeText(SyncedListActivity.this, R.string.cannot_sign_transaction);
                                    txSender.showUnsignedTxAsQR(SyncedListActivity.this, rawTxInfo);
                                });
                            }

                            @Override
                            public void onUnbroadcasted(String signedTxHex) {
                                runOnUiThread(() -> {
                                    dismissWaitingDialog();
                                    txSender.showSignedTxAsQR(SyncedListActivity.this, signedTxHex);
                                });
                            }
                        });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    dismissWaitingDialog();
                    ToastUtils.makeText(this, getString(R.string.image_carve_failed) + ": " + e.getMessage());
                });
            } finally {
                BytesUtils.clearByteArray(prikey);
            }
        }).start();
    }

    // ---- helpers the kinds share ----

    /** What the lists called after a change: show this phone's copy again. */
    protected void refreshList() {
        endSelection();
        reload();
    }

    protected void showWaitingDialog(String message) {
        if (isFinishing()) return;
        if (waitingDialog == null) waitingDialog = new WaitingDialog(this, message);
        else waitingDialog.setHint(message);
        if (!waitingDialog.isShowing()) waitingDialog.show();
    }

    protected void dismissWaitingDialog() {
        if (waitingDialog != null && waitingDialog.isShowing()) waitingDialog.dismiss();
    }

    /** The on-chain status icon of a row of this FID's: on chain, local only (tap to carve), or pending. */
    protected void bindStatus(RowViews v, Boolean onChain, boolean localOnly, Runnable carve) {
        if (selecting || tab != ALL) return;
        v.status.setVisibility(View.VISIBLE);
        if (Boolean.TRUE.equals(onChain)) {
            v.status.setImageResource(R.drawable.ic_on_chain);
            v.status.setOnClickListener(null);
            v.status.setClickable(false);
        } else if (localOnly && carve != null) {
            v.status.setImageResource(R.drawable.ic_off_chain);
            v.status.setClickable(true);
            v.status.setOnClickListener(x -> carve.run());
        } else {
            v.status.setImageResource(localOnly ? R.drawable.ic_off_chain : R.drawable.ic_on_chain_unknown);
            v.status.setOnClickListener(null);
            v.status.setClickable(false);
        }
    }
}

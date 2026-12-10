package com.fc.freer.contact;

import android.content.Intent;
import android.graphics.Bitmap;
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
import com.fc.fc_ajdk.data.fchData.Freer;
import com.fc.fc_ajdk.data.feipData.Contact;
import com.fc.fc_ajdk.data.feipData.ContactOpData;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.FreerApplication;
import com.fc.freer.R;
import com.fc.freer.listing.SyncedListActivity;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.manager.ContactManager;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.tx.TxSender;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.CarvePlan;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.fc.fc_ajdk.constants.IndicesNames.CONTACT;

/**
 * This FID's contacts on the shared list screen: All (this phone's copy, synced with the chain)
 * and Deleted. Batch: Delete, Add to list. More: Add from list, About.
 */
public class ContactActivity extends SyncedListActivity<Contact> {
    private static final String TAG = "Contacts";

    protected ContactManager contactManager;
    private ActivityResultLauncher<Intent> changed;

    // Add from list dialog state
    private List<Contact> contactListForDialog = new ArrayList<>();
    private int currentFidIndex = 0;
    private AddContactDialog currentAddContactDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        changed = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) refreshList();
        });
        super.onCreate(savedInstanceState);
        if (contactManager != null) new Thread(() -> contactManager.checkGuideAndMaster()).start();
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.my_contacts);
    }

    @Override
    protected FcManager<Contact> manager(String fid) {
        contactManager = ContactManager.getInstance(this, fid);
        return contactManager;
    }

    @Override
    protected List<Contact> localPage(String lastId, int size) {
        return contactManager.getPaginatedContacts(size, lastId, true, this);
    }

    @Override
    protected List<Contact> searchLocal(String query) {
        return contactManager.searchContacts(query);
    }

    @Override
    protected List<Contact> chainDeletedPage(List<String> after, int size) {
        Fcdsl fcdsl = contactManager.makeFcdsl(size, after, false, false);
        List<Contact> page = contactManager.fetchPageContacts(fcdsl);
        if (page == null) return null;
        List<Contact> deleted = new ArrayList<>();
        for (Contact c : page) {
            if (Boolean.FALSE.equals(c.getActive())) {
                c.setOnChain(true);
                deleted.add(c);
            }
        }
        return contactManager.makeEntityDetails(deleted, true, this);
    }

    @Override
    protected Long lastHeightOf(Contact r) {
        return r.getLastHeight();
    }

    @Override
    protected String recoverFeip(List<String> ids) {
        Feip feip = Feip.fromName(CONTACT);
        feip.setData(ContactOpData.makeRecover(ids));
        return feip.toJson();
    }

    @Override
    protected void keepRecovered(Contact r) {
        r.setActive(false);
        r.markCarvePending();
        contactManager.addContact(r);
    }

    @Override
    protected void keepRecoveredLocally(Contact r) {
        r.setActive(true);
        contactManager.addContact(r);
    }

    @Override
    protected void syncFromChain() {
        contactManager.refreshContactsFromAPI(this);
    }

    // ---- list ----

    @Override
    protected List<SortSpec<Row<Contact>>> sorts(TabSpec t) {
        List<SortSpec<Row<Contact>>> out = new ArrayList<>();
        out.add(new SortSpec<>("updated", R.string.sort_updated, null, null, false));
        out.add(new SortSpec<>("name", R.string.sort_name, null,
                (a, b) -> compareText(a.record.getName(), b.record.getName()), true));
        out.add(new SortSpec<>("fid", R.string.sort_fid, null,
                (a, b) -> compareText(a.record.getFid(), b.record.getFid()), true));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        List<String> out = new ArrayList<>();
        out.add(getString(R.string.construct_field_name));
        out.add("FID");
        out.add(getString(R.string.record_field_titles));
        out.add(getString(R.string.record_field_memo));
        return out;
    }

    @Override
    protected boolean matches(Row<Contact> row, String needle, int field) {
        Contact c = row.record;
        String titles = c.getTitles() == null ? null : String.join(" ", c.getTitles());
        switch (field) {
            case 0: return hit(c.getName(), needle);
            case 1: return hit(c.getFid(), needle) || hit(c.getCid(), needle);
            case 2: return hit(titles, needle);
            case 3: return hit(c.getMemo(), needle);
            default:
                return hit(c.getName(), needle) || hit(c.getFid(), needle) || hit(c.getCid(), needle)
                        || hit(titles, needle) || hit(c.getMemo(), needle);
        }
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    @Override
    protected void bindRow(RowViews v, Row<Contact> row) {
        Contact c = row.record;
        if (Boolean.TRUE.equals(c.getNobody())) com.fc.freer.nobody.NobodyRegistry.get().mark(c.getFid());
        String name = c.getName() != null && !c.getName().isEmpty() ? c.getName()
                : c.getCid() != null ? c.getCid() : shortId(c.getFid());
        NobodyUi.setName(v.title, c.getFid(), name);
        String titles = c.getTitles() == null ? "" : String.join(", ", c.getTitles());
        String summary = titles.isEmpty() ? (c.getMemo() == null ? "" : c.getMemo()) : titles;
        v.summary.setText(summary);
        v.summary.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        v.meta.setText(row.localDeleted ? getString(R.string.record_deleted_local) + " · " + shortId(c.getFid())
                : shortId(c.getFid()));

        Bitmap avatar = null;
        try {
            if (c.getFid() != null) avatar = AvatarManager.getInstance(this).getAvatarBitmap(c.getFid());
            avatar = NobodyUi.avatar(this, c.getFid(), avatar);
        } catch (Exception ignored) {
            // the outline stays
        }
        avatarShape(v);
        v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        if (avatar != null) v.thumb.setImageBitmap(avatar); else v.thumb.setImageResource(R.drawable.ic_contact);

        if (tab != ALL || selecting) return;
        bindStatus(v, c.getOnChain(), CarvePlan.isLocalOnly(c.getOnChain(), c.getCarveTime()),
                () -> sendContactOnChain(c));
        v.edit.setVisibility(View.VISIBLE);
        v.edit.setOnClickListener(x -> changed.launch(new Intent(this, UpdateContactActivity.class)
                .putExtra("contactDetail", c.toJson())));
    }

    @Override
    protected void openRow(Row<Contact> row) {
        Intent intent = new Intent(this, com.fc.freer.ui.DetailActivity.class);
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_JSON, row.record.toJson());
        intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_CLASS, Contact.class.getName());
        startActivity(intent);
    }

    // ---- actions ----

    @Override
    protected List<BatchAction<Row<Contact>>> allActions() {
        List<BatchAction<Row<Contact>>> out = new ArrayList<>();
        out.add(new BatchAction<>(R.string.delete, null, rows -> {
            List<Contact> chosen = new ArrayList<>();
            for (Row<Contact> r : rows) chosen.add(r.record);
            changed.launch(new Intent(this, DeleteContactActivity.class)
                    .putExtra("contactList", JsonUtils.toJson(chosen)));
        }));
        out.add(new BatchAction<>(R.string.record_add_to_list, r -> r.record.getFid() != null, rows -> {
            int added = 0;
            for (Row<Contact> r : rows) {
                FreerApplication.addFid(r.record.getFid());
                added++;
            }
            ToastUtils.makeText(this, getString(R.string.toast_added_contact_fids, added));
            endSelection();
        }));
        return out;
    }

    @Override
    protected void fillMore(PopupMenu menu) {
        menu.getMenu().add(0, 1, 0, R.string.add_from_list);
        menu.getMenu().add(0, 2, 1, R.string.about_contact);
    }

    @Override
    protected boolean onMore(int itemId) {
        if (itemId == 1) {
            showAddFromListDialogs();
        } else if (itemId == 2) {
            com.fc.freer.utils.AboutDialog.show(this, R.string.about_contact_title, R.string.about_contact_message);
        }
        return true;
    }

    @Override
    protected void create() {
        changed.launch(new Intent(this, CreateContactActivity.class));
    }

    @Override
    protected int createLabel() {
        return R.string.create;
    }

    // ---- carried over from the old list ----

    private void sendContactOnChain(Contact contact) {
        if (contact == null) {
            ToastUtils.makeText(this, getString(R.string.toast_invalid_contact));
            return;
        }

        // Check if contact is already on-chain
        if (Boolean.TRUE.equals(contact.getOnChain())) {
            ToastUtils.makeText(this, getString(R.string.toast_contact_already_onchain));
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

        // Create a copy of the contact for on-chain submission
        Contact contactForChain = new Contact();
        contactForChain.setFid(contact.getFid());
        contactForChain.setTitles(contact.getTitles());
        contactForChain.setMemo(contact.getMemo());
        Contact follow = com.fc.fc_ajdk.utils.JsonUtils.fromJson(contact.toJson(), Contact.class);
        if (follow == null) follow = contact;
        follow.normalizeFollow();
        contactForChain.setFollow(follow.getFollow());
        contactForChain.setFollowMute(follow.getFollowMute());

        // Get private key for transaction signing
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey != null) {

            new Thread(() -> {
                // A row that looks local-only may still have a carve (older versions cleared the
                // flag on a local save of an on-chain contact): the chain decides add or update.
                FapiClient fapiClient = (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
                CarvePlan plan = CarvePlan.decide(fapiClient, CONTACT, Contact.class, contact.getId(),
                        contact.getOnChain(), contact.getCarveTime(), liveKeyInfo.getId(), Contact::getOwner, Contact::getActive);
                if (plan.op == null) {
                    runOnUiThread(() -> ToastUtils.makeText(ContactActivity.this, getString(plan.blockedMessage)));
                    return;
                }
                String feipJson = plan.isUpdate()
                        ? makeUpdateContactFeip(contact.getId(), contactForChain, pubkey)
                        : makeAddContactFeip(contactForChain, pubkey);

                CashManager cashManager = CashManager.getInstance();
                TxSender txSender = new TxSender();
                txSender.carveSimpleFeip(this, liveKeyInfo.getId(), feipJson, prikey, cashManager, new TxHandler(), fapiClient, new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            if (plan.isUpdate()) {
                                // Same contact, new detail: it keeps its id until the update confirms.
                                contact.markCarvePending();
                                contact.setLastHeight(Constants.MaX_HEIGHT);
                            } else {
                                // A new carve: the contact is now known by its add txid.
                                ContactManager.getInstance().removeContact(contact);
                                makePendingContact(txId, contact);
                            }

                            // Save the new on-chain contact to database
                            ContactManager.getInstance().addContact(contact);

                            // Commit changes to database
                            ContactManager.getInstance().commit();

                            // Refresh the UI to show updated status
                            refreshList();
                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> {
                            ToastUtils.makeText(ContactActivity.this, getString(R.string.failed_to_send_contact_on_chain) + errorMessage);
                        });
                    }

                    @Override
                    public void onUnsignedTx(RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            ToastUtils.makeText(ContactActivity.this, getString(R.string.no_prikey_copy_tx_sign_it_and_broadcast_it));
                            txSender.showUnsignedTxAsQR(ContactActivity.this, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> {
                            // Show signed transaction as QR code for manual broadcasting
                            txSender.showSignedTxAsQR(ContactActivity.this, signedTxHex);
                        });
                    }
                });
            }).start();

        } else {
            ToastUtils.makeText(this, getString(R.string.toast_failed_get_prikey_signing));
        }
    }

    private void makePendingContact(String txId, Contact contact) {
        contact.setId(txId); // Use transaction ID as contact ID
        contact.markCarvePending(); // null indicates pending/unknown status
        contact.setLastHeight(Constants.MaX_HEIGHT);
    }

    /**
     * Shows sequential dialogs for each FID in the global fidList
     */
    private void showAddFromListDialogs() {
        List<String> fidList = new ArrayList<>(FreerApplication.getFidList());
        if (fidList.isEmpty()) {
            ToastUtils.makeText(this, getString(R.string.toast_no_fids_in_list));
            return;
        }
        // The chain is asked off the UI thread; the dialogs follow on it.
        new Thread(() -> {
            List<Contact> found = collectAddFromList(fidList);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                contactListForDialog = found;
                if (contactListForDialog.isEmpty()) {
                    ToastUtils.makeText(this, getString(R.string.toast_no_fids_in_list));
                    return;
                }
                currentFidIndex = 0;
                showNextAddContactDialog();
            });
        }).start();
    }

    private List<Contact> collectAddFromList(List<String> fidList) {
        List<Contact> out = new ArrayList<>();

        FapiClient fapiClient = (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        Map<String, Freer> result = null;
        if(fapiClient!=null)
            result = fapiClient.freerByIds(fidList);
        CidFidManager cidFidManager = CidFidManager.getInstance();
        for(String fid:fidList){
            Contact contact = new Contact();
            contact.setFid(fid);
            if(result!=null){
                Freer freer = result.get(fid);
                if(freer !=null) {
                    if(freer.getCid()!=null) {
                        cidFidManager.add(fid, freer.getCid());
                        contact.setCid(freer.getCid());
                    }
                    contact.setPubkey(freer.getPubkey());
                }
            }
            out.add(contact);
        }
        return out;
    }

    /**
     * Shows the next dialog in the sequence
     */
    private void showNextAddContactDialog() {
        if (currentFidIndex >= contactListForDialog.size()) {
            // All dialogs completed
            ToastUtils.makeText(this, getString(R.string.toast_completed_processing_fids, contactListForDialog.size()));
            cleanupDialogState();
            refreshList(); // Refresh the contact list to show any new contacts
            return;
        }

        Contact currentFid = contactListForDialog.get(currentFidIndex);

        currentAddContactDialog = new AddContactDialog(this, currentFid, new AddContactDialog.AddContactDialogCallback() {
            @Override
            public void onStop() {
                ToastUtils.makeText(ContactActivity.this, getString(R.string.toast_stopped_at_fid, currentFidIndex + 1, contactListForDialog.size()));
                cleanupDialogState();
            }

            @Override
            public void onNext() {
                ToastUtils.makeText(ContactActivity.this, getString(R.string.toast_skipped_fid, currentFidIndex + 1, contactListForDialog.size()));
                currentFidIndex++;
                showNextAddContactDialog();
            }

            @Override
            public void onCarveSuccess(Contact contact) {
                ToastUtils.makeText(ContactActivity.this, getString(R.string.toast_contact_carved_fid, currentFidIndex + 1, contactListForDialog.size()));
                currentFidIndex++;
                showNextAddContactDialog();
            }

            @Override
            public void onCarveError(String errorMessage) {
                ToastUtils.makeText(ContactActivity.this, getString(R.string.toast_error_carving_contact, errorMessage));
                // Continue to next FID on error
                currentFidIndex++;
                showNextAddContactDialog();
            }
        });

        currentAddContactDialog.show();
    }

    /**
     * Cleans up dialog state
     */
    private void cleanupDialogState() {
        if (currentAddContactDialog != null) {
            currentAddContactDialog.dismiss();
            currentAddContactDialog = null;
        }
        contactListForDialog = new ArrayList<>();
        currentFidIndex = 0;
    }

    /**
     * Creates a FEIP replacing the detail of the carved contact contactId.
     */
    private static String makeUpdateContactFeip(String contactId, Contact contact, String pubkey) {
        String contactDetailCipher = new Encryptor(AlgorithmId.FC_EccK1AesGcm256_No1_NrC7).encryptStrByAsyOneWay(contact.toJson(), pubkey).toJson();
        Feip feip = Feip.fromName(CONTACT);
        feip.setData(ContactOpData.makeUpdate(contactId, null, contactDetailCipher));
        return feip.toJson();
    }

    /**
     * Creates a FEIP for adding a contact on-chain (based on CreateContactActivity logic)
     */
    private static String makeAddContactFeip(Contact contact, String pubkey) {
        String contactDetailCipher = new Encryptor(AlgorithmId.FC_EccK1AesGcm256_No1_NrC7).encryptStrByAsyOneWay(contact.toJson(), pubkey).toJson();
        Feip feip = Feip.fromName(CONTACT);
        ContactOpData contactOpData = ContactOpData.makeAdd(null, contactDetailCipher);
        feip.setData(contactOpData);
        return feip.toJson();
    }
}

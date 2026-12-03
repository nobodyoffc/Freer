package com.fc.freer.mail;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.widget.PopupMenu;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Contact;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Mail;
import com.fc.fc_ajdk.data.feipData.MailOpData;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.FreerApplication;
import com.fc.freer.R;
import com.fc.freer.contact.ContactLabel;
import com.fc.freer.listing.SyncedListActivity;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.ContactManager;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.MailManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.tx.SendTxActivity;
import com.fc.freer.tx.TxSender;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.DialogUtils;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static com.fc.fc_ajdk.constants.IndicesNames.MAIL;
import static com.fc.freer.mail.CreateMailActivity.makeSendMailFeip;
import static com.fc.freer.manager.MailManager.MAX_PAYING_NOTICE_FEE;

/**
 * Cmail on the shared list screen: All (sent and received together, this phone's copy synced
 * with the chain) and Deleted. Batch: Delete, Mark read, Add to list. More: Notice fee, Mark all
 * read, About.
 */
public class MailActivity extends SyncedListActivity<Mail> {
    private static final String TAG = "MailActivity";

    protected MailManager mailManager;
    private ActivityResultLauncher<Intent> createMailLauncher;
    private ActivityResultLauncher<Intent> updateMailLauncher;
    private ActivityResultLauncher<Intent> deleteMailLauncher;

    /**
     * The quoted head of a reply: "Re: " + the first CONTENT_BRIEF_LENGTH
     * chars of the original, its send time and its id, then a rule. Freer
     * for Mac builds the same head. A line whose value is missing (an
     * undecrypted body, no time) is left out.
     */
    public static String makeReplyHead(Mail mail) {
        StringBuilder head = new StringBuilder();
        String content = mail.getContent();
        if (content != null && !content.isEmpty()) {
            String contentBrief = content.length() > ReadMailActivity.CONTENT_BRIEF_LENGTH
                ? content.substring(0, ReadMailActivity.CONTENT_BRIEF_LENGTH) + "..."
                : content;
            head.append("Re: ").append(contentBrief).append("\n");
        }
        if (mail.getBirthTime() != null) {
            head.append("Time:")
                .append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(mail.getBirthTime() * 1000)))
                .append("\n");
        }
        if (mail.getId() != null) {
            head.append("ID:").append(mail.getId()).append("\n");
        }
        if (head.length() == 0) return "";
        return head.append("----\n").toString();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        createMailLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) refreshList();
        });
        deleteMailLauncher = createMailLauncher;
        updateMailLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK || r.getResultCode() == ReadMailActivity.RESULT_REPLIED) {
                if (r.getData() != null) {
                    String readMailId = r.getData().getStringExtra(ReadMailActivity.EXTRA_READ_MAIL_ID);
                    if (readMailId != null) markMailAsRead(readMailId);
                }
                refreshList();
            }
        });
        super.onCreate(savedInstanceState);
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.my_mails);
    }

    @Override
    protected FcManager<Mail> manager(String fid) {
        mailManager = MailManager.getInstance(this, fid);
        return mailManager;
    }

    @Override
    protected List<Mail> localPage(String lastId, int size) {
        return mailManager.getPaginatedMails(size, lastId, true);
    }

    @Override
    protected List<Mail> searchLocal(String query) {
        return mailManager.searchMails(query);
    }

    @Override
    protected List<Mail> chainDeletedPage(List<String> after, int size) {
        Fcdsl fcdsl = mailManager.makeFcdsl(size, after, false, false);
        List<Mail> page = mailManager.fetchPageMails(fcdsl);
        if (page == null) return null;
        List<Mail> deleted = new ArrayList<>();
        for (Mail m : page) {
            if (Boolean.FALSE.equals(m.getActive())) {
                m.setOnChain(true);
                deleted.add(m);
            }
        }
        return mailManager.makeEntityDetails(deleted, true, this);
    }

    @Override
    protected Long lastHeightOf(Mail r) {
        return r.getLastHeight();
    }

    @Override
    protected String recoverFeip(List<String> ids) {
        Feip feip = Feip.fromName(MAIL);
        feip.setData(MailOpData.makeRecover(ids));
        return feip.toJson();
    }

    @Override
    protected void keepRecovered(Mail r) {
        r.setActive(false);
        r.setOnChain(null);
        mailManager.addMail(r);
    }

    @Override
    protected void keepRecoveredLocally(Mail r) {
        r.setActive(true);
        mailManager.addMail(r);
    }

    @Override
    protected void syncFromChain() {
        mailManager.refreshMailsFromAPI(this);
    }

    // ---- list ----

    private boolean isSender(Mail m) {
        return fid != null && fid.equals(m.getFrom());
    }

    /** The other party: the recipient of a mail this FID sent, else the sender. */
    private String peerOf(Mail m) {
        return isSender(m) ? m.getTo() : m.getFrom();
    }

    private String peerNameOf(Mail m) {
        return isSender(m) ? m.getToName() : m.getFromName();
    }

    @Override
    protected List<SortSpec<Row<Mail>>> sorts(TabSpec t) {
        List<SortSpec<Row<Mail>>> out = new ArrayList<>();
        out.add(new SortSpec<>("updated", R.string.sort_updated, null, null, false));
        out.add(new SortSpec<>("time", R.string.sort_time, null,
                (a, b) -> compareNumber(a.record.getBirthTime(), b.record.getBirthTime()), false));
        out.add(new SortSpec<>("sender", R.string.sort_sender, null,
                (a, b) -> compareText(label(a.record.getFrom(), a.record.getFromName()),
                        label(b.record.getFrom(), b.record.getFromName())), true));
        out.add(new SortSpec<>("recipient", R.string.sort_recipient, null,
                (a, b) -> compareText(label(a.record.getTo(), a.record.getToName()),
                        label(b.record.getTo(), b.record.getToName())), true));
        return out;
    }

    private static String label(String fid, String name) {
        return name != null && !name.isEmpty() ? name : fid;
    }

    @Override
    protected List<String> searchFields() {
        List<String> out = new ArrayList<>();
        out.add(getString(R.string.sort_sender));
        out.add(getString(R.string.sort_recipient));
        out.add(getString(R.string.record_field_content));
        return out;
    }

    @Override
    protected boolean matches(Row<Mail> row, String needle, int field) {
        Mail m = row.record;
        boolean from = hit(m.getFrom(), needle) || hit(m.getFromName(), needle);
        boolean to = hit(m.getTo(), needle) || hit(m.getToName(), needle);
        switch (field) {
            case 0: return from;
            case 1: return to;
            case 2: return hit(m.getContent(), needle);
            default: return from || to || hit(m.getContent(), needle) || hit(m.getId(), needle);
        }
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    @Override
    protected void bindRow(RowViews v, Row<Mail> row) {
        Mail m = row.record;
        boolean sent = isSender(m);
        boolean unread = !sent && Boolean.TRUE.equals(m.getUnread());
        String peer = peerOf(m);
        CharSequence who = ContactLabel.inline(this, peer, peerNameOf(m) == null ? "" : peerNameOf(m));
        // Sent and received sit in one list: a sent mail names its recipient ("To: …") and
        // carries an arrow on the avatar's corner; the avatar is always the other party.
        v.title.setText(sent ? android.text.TextUtils.concat(getString(R.string.record_mail_to), who) : who);
        v.title.setTypeface(null, unread ? Typeface.BOLD : Typeface.NORMAL);
        v.summary.setText(m.getContent() == null ? "" : m.getContent());
        v.summary.setVisibility(m.getContent() == null || m.getContent().isEmpty() ? View.GONE : View.VISIBLE);
        StringBuilder meta = new StringBuilder();
        if (unread) meta.append("● ");
        if (row.localDeleted) meta.append(getString(R.string.record_deleted_local)).append(" · ");
        if (m.getBirthTime() != null && m.getBirthTime() > 0) {
            meta.append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                    .format(new Date(m.getBirthTime() * 1000)));
        }
        v.meta.setText(meta);

        Bitmap avatar = null;
        try {
            if (peer != null) avatar = NobodyUi.avatar(this, peer, AvatarManager.getInstance(this).getAvatarBitmap(peer));
        } catch (Exception ignored) {
            // the icon stays
        }
        avatarShape(v);
        v.thumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        if (avatar != null) v.thumb.setImageBitmap(avatar); else v.thumb.setImageResource(R.drawable.ic_mail);
        v.badge.setVisibility(sent ? View.VISIBLE : View.GONE);

        if (tab != ALL || selecting) return;
        Boolean onChain = m.getOnChain();
        bindStatus(v, onChain, Boolean.FALSE.equals(onChain), sent ? () -> sendMailOnChain(m) : null);
        if (Boolean.TRUE.equals(onChain)) {
            v.edit.setVisibility(View.VISIBLE);
            v.edit.setImageResource(R.drawable.ic_reply);
            v.edit.setContentDescription(getString(R.string.reply));
            v.edit.setOnClickListener(x -> replyToMail(m));
        }
    }

    @Override
    protected void openRow(Row<Mail> row) {
        openReadMailActivity(row.record);
    }

    // ---- actions ----

    @Override
    protected List<BatchAction<Row<Mail>>> allActions() {
        List<BatchAction<Row<Mail>>> out = new ArrayList<>();
        out.add(new BatchAction<>(R.string.delete, null, rows -> {
            List<Mail> chosen = new ArrayList<>();
            for (Row<Mail> r : rows) chosen.add(r.record);
            deleteMailLauncher.launch(new Intent(this, DeleteMailActivity.class)
                    .putExtra("mailList", JsonUtils.toJson(chosen)));
        }));
        out.add(new BatchAction<>(R.string.record_mark_read,
                r -> !isSender(r.record) && Boolean.TRUE.equals(r.record.getUnread()), rows -> {
            List<Mail> chosen = new ArrayList<>();
            for (Row<Mail> r : rows) chosen.add(r.record);
            markSelectedMailsAsRead(chosen);
        }));
        out.add(new BatchAction<>(R.string.record_add_to_list, null, rows -> {
            int added = 0;
            for (Row<Mail> r : rows) {
                String peer = peerOf(r.record);
                if (peer != null && !peer.isEmpty() && !peer.equals(fid)) {
                    FreerApplication.addFid(peer);
                    added++;
                }
            }
            ToastUtils.makeText(this, String.format(getString(R.string.added_mail_participants_to_list), added));
            endSelection();
        }));
        return out;
    }

    @Override
    protected void fillMore(PopupMenu menu) {
        menu.getMenu().add(0, 1, 0, R.string.set_notice_fee);
        menu.getMenu().add(0, 2, 1, R.string.mark_all_read);
        menu.getMenu().add(0, 3, 2, R.string.about_mail);
    }

    @Override
    protected boolean onMore(int itemId) {
        if (itemId == 1) {
            startActivity(new Intent(this, SetNoticeFeeActivity.class));
        } else if (itemId == 2) {
            DialogUtils.show(new AlertDialog.Builder(this)
                    .setMessage(R.string.confirm_mark_all_read)
                    .setPositiveButton(R.string.confirm, (dialog, which) -> markAllMailsRead())
                    .setNegativeButton(R.string.cancel, null));
        } else if (itemId == 3) {
            com.fc.freer.utils.AboutDialog.show(this, R.string.about_mail_title, R.string.about_mail_message);
        }
        return true;
    }

    @Override
    protected void create() {
        createMailLauncher.launch(new Intent(this, CreateMailActivity.class));
    }

    @Override
    protected int createLabel() {
        return R.string.create;
    }

    // ---- small shims for the code carried over ----

    private void showSuccessMessage(String message) {
        ToastUtils.makeText(this, message);
    }

    private void showInfoMessage(String message) {
        ToastUtils.makeText(this, message);
    }

    private void showErrorMessage(String message) {
        ToastUtils.makeText(this, message);
    }

    private interface BackgroundTask<T> { T run() throws Exception; }
    private interface ResultHandler<T> { void handle(T result); }

    private <T> void executeInBackground(String loadingMessage, BackgroundTask<T> task, ResultHandler<T> handler) {
        showWaitingDialog(loadingMessage);
        new Thread(() -> {
            try {
                T result = task.run();
                runOnUiThread(() -> {
                    dismissWaitingDialog();
                    handler.handle(result);
                });
            } catch (Exception e) {
                TimberLogger.e(TAG, "background: %s", e.getMessage());
                runOnUiThread(() -> {
                    dismissWaitingDialog();
                    showErrorMessage(e.getMessage());
                });
            }
        }).start();
    }

    // ---- carried over from the old list ----

    /**
     * Replies to a mail by launching CreateMailActivity with pre-filled data
     */
    private void replyToMail(Mail mail) {
        if (mail == null) {
            ToastUtils.makeText(this, getString(R.string.invalid_mail));
            return;
        }

        // Get current live FID from FidManager
        FidManager fidManager = FidManager.getInstance();
        String liveFid = fidManager != null ? fidManager.getLiveFid() : null;

        if (liveFid == null) {
            ToastUtils.makeText(this, getString(R.string.no_live_fid_available));
            return;
        }

        // Determine recipient FID (the FID different from live FID)
        String recipientFid;
        if (liveFid.equals(mail.getFrom())) {
            // If current user is sender, reply to the original recipient
            recipientFid = mail.getTo();
        } else {
            // If current user is recipient, reply to the original sender
            recipientFid = mail.getFrom();
        }

        if (recipientFid == null || recipientFid.trim().isEmpty()) {
            ToastUtils.makeText(this, getString(R.string.cannot_determine_reply_recipient));
            return;
        }

        // Create reply content with mail ID reference
        String replyContent = makeReplyHead(mail);
        // Launch CreateMailActivity with pre-filled data
        Intent intent = new Intent(this, CreateMailActivity.class);
        intent.putExtra("recipientFid", recipientFid);
        intent.putExtra("replyContent", replyContent);
        intent.putExtra("gotNoticeFee", String.valueOf(mail.getNoticeFee()));
        createMailLauncher.launch(intent);
    }

    /**
     * Opens ReadMailActivity to display mail details
     */
    private void openReadMailActivity(Mail mail) {
        if (mail == null) {
            ToastUtils.makeText(this, getString(R.string.invalid_mail));
            return;
        }

        try {
            Intent intent = new Intent(this, ReadMailActivity.class);
            intent.putExtra(ReadMailActivity.EXTRA_MAIL_JSON, mail.toJson());

            // Use updateMailLauncher to handle potential replies
            updateMailLauncher.launch(intent);
        } catch (Exception e) {
            TimberLogger.e(TAG, "Error opening ReadMailActivity: %s", e.getMessage());
            ToastUtils.makeText(this, getString(R.string.error_opening_mail_details));
        }
    }

    /**
     * Sends an off-chain mail to the blockchain
     */
    private void sendMailOnChain(Mail mail) {
        if (mail == null) {
            ToastUtils.makeText(this, getString(R.string.invalid_mail));
            return;
        }

        // Check if mail is already on-chain
        if (Boolean.TRUE.equals(mail.getOnChain())) {
            ToastUtils.makeText(this, getString(R.string.mail_is_already_on_chain));
            return;
        }

        // Get current KeyInfo from FidManager
        FidManager fidManager = FidManager.getInstance();
        KeyInfo liveKeyInfo = fidManager != null ? fidManager.getLiveKeyInfo() : null;

        if (liveKeyInfo == null) {
            ToastUtils.makeText(this, getString(R.string.no_live_key_info));
            return;
        }

        // Get recipient contact information for notice fee calculation
        ContactManager contactManager = ContactManager.getInstance();
        Contact recipientContact = contactManager.getContactByFid(mail.getTo());

        if (recipientContact == null) {
            ToastUtils.makeText(this, getString(R.string.recipient_contact_not_found));
            return;
        }

        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        String pubkey = ContactManager.getPubkeyGlobal(mail.getTo(), this);
        if(pubkey==null)return;

        mail.encryptContent(prikey,pubkey);

        String feipJson = makeSendMailFeip(mail);

        // Execute the transaction in background thread
        executeInBackground(getString(R.string.sending_mail_on_chain), () -> {
            CashManager cashManager = CashManager.getInstance();
            TxSender txSender = new TxSender();

            // Calculate amount to send to recipient using MailManager
            double amountFch;

            amountFch = mailManager.calculateMailFee(recipientContact.getFid(), this);

            if(amountFch==-1){
                ToastUtils.makeText(this, getString(R.string.the_notice_fee_of_s_is_more_than_your_limit_d,recipientContact.getFid(),MailManager.getInstance().getSetting(MAX_PAYING_NOTICE_FEE)));
                return null;
            }

            txSender.carveFeipWithRecipient(this, liveKeyInfo.getId(), mail.getTo(), amountFch, feipJson, prikey, cashManager,
                new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7),
                new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            // Update mail status
                            mailManager.removeMail(mail);

                            mail.setId(txId);
                            mail.setOnChain(null);
                            mail.setBirthTime(System.currentTimeMillis()/1000);
                            mail.setLastHeight(Constants.MaX_HEIGHT);

                            // Save updated mail
                            if (mailManager != null) {
                                mailManager.updateMail(mail);
                                mailManager.commit();
                            }

                            // Refresh the mail list
                            refreshList();
                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> {
                            showErrorMessage("Failed to send mail on-chain: " + errorMessage);
                        });
                    }

                    @Override
                    public void onUnsignedTx(RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            // Launch SendTxActivity to handle the unsigned transaction
                            Intent intent = new Intent(MailActivity.this, SendTxActivity.class);
                            intent.putExtra(SendTxActivity.EXTRA_TX_INFO_JSON, rawTxInfo.toJsonWithSenderInfo());
                            startActivity(intent);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> {
                            // Launch SendTxActivity to handle the signed transaction for broadcasting
                            TxSender txSender = new TxSender();
                            txSender.showSignedTxAsQR(MailActivity.this, signedTxHex);
                        });
                    }
                });
            return null;
        }, result -> {
            // Operation completed in background thread
        });
    }

    /**
     * Handles the "Mark All Read" menu action.
     * If some mails are checked, marks only those as read.
     * If none are checked, shows a confirmation dialog then marks all mails as read.
     */
    private void handleMarkAllRead() {
        if (mailManager == null) return;

        List<Mail> selectedMails = new ArrayList<>();
        for (Row<Mail> row : selectedRows()) selectedMails.add(row.record);

        if (!selectedMails.isEmpty()) {
            markSelectedMailsAsRead(selectedMails);
        } else {
            DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(R.string.confirm_mark_all_read)
                .setPositiveButton(R.string.confirm, (dialog, which) -> markAllMailsRead())
                .setNegativeButton(R.string.cancel, null));
        }
    }

    private void markSelectedMailsAsRead(List<Mail> selectedMails) {
        List<String> unreadIds = new ArrayList<>();
        for (Mail mail : selectedMails) {
            if (Boolean.TRUE.equals(mail.getUnread())) {
                unreadIds.add(mail.getId());
                mail.setUnread(false);
            }
        }
        if (!unreadIds.isEmpty()) {
            int count = mailManager.markMailsAsRead(unreadIds);
            refreshList();
            showSuccessMessage(getString(R.string.marked_mails_read, count));
        } else {
            showInfoMessage(getString(R.string.no_unread_mails));
        }
    }

    private void markAllMailsRead() {
        int count = mailManager.markAllMailsAsRead();
        if (count > 0) {
            refreshList();
            showSuccessMessage(getString(R.string.marked_mails_read, count));
        } else {
            showInfoMessage(getString(R.string.no_unread_mails));
        }
    }

    private void markMailAsRead(String mailId) {
        if (mailId == null || mailManager == null) return;
        mailManager.markMailAsRead(mailId);
    }
}

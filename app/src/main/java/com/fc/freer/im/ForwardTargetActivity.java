package com.fc.freer.im;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fc.fc_ajdk.data.fcData.ContentType;
import com.fc.fc_ajdk.data.fcData.Conversation;
import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.data.fcData.MessageForward;
import com.fc.fc_ajdk.data.fcData.Room;
import com.fc.fc_ajdk.data.feipData.Square;
import com.fc.fc_ajdk.data.feipData.Team;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.im.adapter.ConversationAdapter;
import com.fc.freer.initiate.SettingManager;
import com.fc.freer.model.Setting;
import com.fc.freer.utils.DialogUtils;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pick the chats to forward messages to, then send them: each message goes as a
 * new message of its own type from the live identity (see {@link MessageForward}).
 */
public class ForwardTargetActivity extends BaseCryptoActivity
        implements ConversationAdapter.OnConversationClickListener {

    private static final String TAG = "ForwardTargetActivity";

    /** The ids of the messages to forward. */
    public static final String EXTRA_MESSAGE_IDS = "forward_message_ids";
    /** In the result: each chat forwarded to, as {@code TYPE_targetId}. */
    public static final String RESULT_TARGETS = "forward_targets";

    public static Intent intent(Context ctx, List<String> messageIds) {
        Intent intent = new Intent(ctx, ForwardTargetActivity.class);
        intent.putStringArrayListExtra(EXTRA_MESSAGE_IDS, new ArrayList<>(messageIds));
        return intent;
    }

    private ImManager imManager;
    private final List<ImMessage> sources = new ArrayList<>();
    private final List<Conversation> allTargets = new ArrayList<>();
    private final List<Conversation> shownTargets = new ArrayList<>();
    private ConversationAdapter adapter;
    private TextView emptyText;
    private EditText searchInput;
    private EditText commentInput;
    private Button sendButton;

    @Override
    protected int getLayoutId() {
        return R.layout.activity_forward_target;
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.forward_to);
    }

    @Override
    protected void initializeViews() {
        Setting setting = SettingManager.getInstance().getCurrentSetting();
        imManager = setting != null ? setting.getImManager() : null;
        if (imManager == null) {
            ToastUtils.makeText(this, getString(R.string.im_manager_init_failed));
            finish();
            return;
        }

        loadSources();
        if (sources.isEmpty()) {
            ToastUtils.makeText(this, getString(R.string.forward_nothing));
            finish();
            return;
        }

        TextView summary = findViewById(R.id.forward_summary);
        String text = summarize();
        // Squares are left out of the list below; say why.
        if (hasFile()) text += "\n" + getString(R.string.forward_no_files_to_squares);
        summary.setText(text);

        emptyText = findViewById(R.id.empty_text);
        searchInput = findViewById(R.id.search_edit_text);
        commentInput = findViewById(R.id.forward_comment);
        sendButton = findViewById(R.id.forward_send_button);

        RecyclerView list = findViewById(R.id.conversations_recycler_view);
        adapter = new ConversationAdapter(shownTargets, this);
        adapter.setSelectionMode(true);
        adapter.setShowTypeMarks(true);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { filter(s.toString()); }
        });

        loadTargets();
        filter("");
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.cancel_button).setOnClickListener(v -> finish());
        if (sendButton != null) sendButton.setOnClickListener(v -> confirmAndSend());
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {}

    // ── Sources ─────────────────────────────────────────────────────────

    private void loadSources() {
        ArrayList<String> ids = getIntent().getStringArrayListExtra(EXTRA_MESSAGE_IDS);
        if (ids == null) return;
        for (String id : ids) {
            ImMessage m = imManager.getMessageById(id);
            if (MessageForward.isForwardable(m)) sources.add(m);
            if (sources.size() >= MessageForward.MAX_MESSAGES) break;
        }
        sources.sort(Comparator.comparingLong(m -> m.getTimestamp() != null ? m.getTimestamp() : 0L));
    }

    private String summarize() {
        if (sources.size() == 1) {
            return getString(R.string.forward_summary_one, preview(sources.get(0)));
        }
        return getResources().getQuantityString(R.plurals.forward_summary_many, sources.size(), sources.size());
    }

    private String preview(ImMessage m) {
        ContentType ct = m.getContentType();
        if (ct == ContentType.HAT) return getString(R.string.forward_kind_file);
        if (ct == ContentType.VOICE) return getString(R.string.forward_kind_voice);
        if (ct == ContentType.STREAM) return getString(R.string.forward_kind_stream);
        return m.getContent();
    }

    private boolean hasFile() {
        for (ImMessage m : sources) {
            if (m.getContentType() == ContentType.HAT) return true;
        }
        return false;
    }

    // ── Targets ─────────────────────────────────────────────────────────

    /** Every chat the live identity can post in now, most recently active first. */
    private void loadTargets() {
        allTargets.clear();
        SymkeyStore symkeys = imManager.getSymkeyStore();
        for (Conversation conv : imManager.getConversations()) {
            ImType type = conv.getType();
            String id = conv.getTargetId();
            if (type == null || id == null || id.isEmpty()) continue;
            if (Boolean.TRUE.equals(conv.getLeftGroup())) continue;
            switch (type) {
                case P2P:
                    // The first-FCH board is posted to directly, never chatted with.
                    if (NobodyBoard.isDefaultNobody(id)) continue;
                    break;
                case TEAM:
                case ROOM:
                    // Without the group's key nothing can be sealed for it.
                    if (symkeys == null || !symkeys.hasSymkey(id)) continue;
                    break;
                case SQUARE:
                    // Square messages are not encrypted: a file's key would go public.
                    if (hasFile()) continue;
                    break;
                default:
                    continue;
            }
            resolveName(conv);
            allTargets.add(conv);
        }
    }

    private void resolveName(Conversation conv) {
        try {
            switch (conv.getType()) {
                case TEAM: {
                    Team t = imManager.getTeamHandler() != null
                            ? imManager.getTeamHandler().getTeam(conv.getTargetId()) : null;
                    if (t != null && t.getStdName() != null) conv.setDisplayName(t.getStdName());
                    if (t != null && t.getOwner() != null) conv.setAvatarDid(t.getOwner());
                    break;
                }
                case ROOM: {
                    Room r = imManager.getRoomHandler() != null
                            ? imManager.getRoomHandler().getRoom(conv.getTargetId()) : null;
                    if (r != null && r.getName() != null) conv.setDisplayName(r.getName());
                    if (r != null && r.getOwner() != null) conv.setAvatarDid(r.getOwner());
                    break;
                }
                case SQUARE: {
                    Square s = imManager.getSquareHandler() != null
                            ? imManager.getSquareHandler().getSquare(conv.getTargetId()) : null;
                    if (s != null && s.getName() != null) conv.setDisplayName(s.getName());
                    break;
                }
                default:
                    break;
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "Could not resolve the name of %s: %s", conv.getTargetId(), e.getMessage());
        }
    }

    private void filter(String query) {
        shownTargets.clear();
        String q = query == null ? "" : query.trim().toLowerCase();
        for (Conversation conv : allTargets) {
            if (q.isEmpty()
                    || (conv.getDisplayName() != null && conv.getDisplayName().toLowerCase().contains(q))
                    || conv.getTargetId().toLowerCase().contains(q)
                    || labelMatches(conv, q)) {
                shownTargets.add(conv);
            }
        }
        adapter.notifyDataSetChanged();
        emptyText.setVisibility(shownTargets.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** A person's Contacts label, shown under their name, finds them too. */
    private static boolean labelMatches(Conversation conv, String q) {
        if (conv.getType() != ImType.P2P) return false;
        String label = com.fc.freer.contact.ContactLabel.of(conv.getTargetId());
        return label != null && label.toLowerCase().contains(q);
    }

    @Override
    public void onConversationClick(Conversation conversation) {
        // Rows toggle themselves in selection mode.
    }

    @Override
    public void onConversationLongClick(Conversation conversation) {}

    @Override
    public void onSelectionChanged(int selectedCount) {
        sendButton.setEnabled(selectedCount > 0);
        sendButton.setText(selectedCount > 0
                ? getString(R.string.forward_send_count, selectedCount)
                : getString(R.string.forward_send));
    }

    // ── Send ────────────────────────────────────────────────────────────

    private void confirmAndSend() {
        List<Conversation> targets = adapter.getSelectedConversations();
        if (targets.isEmpty()) return;
        hideKeyboard();
        String message = getResources().getQuantityString(R.plurals.forward_confirm_chats,
                targets.size(), targets.size());
        if (hasFile()) message += "\n\n" + getString(R.string.forward_confirm_files);
        DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(message)
                .setPositiveButton(R.string.forward_send, (d, w) -> send(targets))
                .setNegativeButton(R.string.cancel, null));
    }

    private void send(List<Conversation> targets) {
        String comment = commentInput.getText().toString();
        int sent = 0;
        ArrayList<String> reached = new ArrayList<>();
        for (Conversation conv : targets) {
            try {
                if (imManager.forward(sources, conv.getType(), conv.getTargetId(), comment) > 0) {
                    sent++;
                    reached.add(conv.getType().name() + "_" + conv.getTargetId());
                }
            } catch (Exception e) {
                TimberLogger.e(TAG, "Forward to %s failed: %s", conv.getTargetId(), e.getMessage());
            }
        }
        if (sent == 0) {
            ToastUtils.makeText(this, getString(R.string.forward_failed));
            return;
        }
        ToastUtils.makeText(this, getResources().getQuantityString(R.plurals.forward_done, sent, sent));
        setResult(RESULT_OK, new Intent().putStringArrayListExtra(RESULT_TARGETS, reached));
        finish();
    }
}

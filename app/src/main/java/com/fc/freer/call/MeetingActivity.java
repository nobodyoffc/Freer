package com.fc.freer.call;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fc.fc_ajdk.utils.StringUtils;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.utils.ToolbarUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The in-meeting screen (VOICE_SPEC §10): who is here, who is speaking, raised
 * hands, and, for the host, the controls of §7.2 on a participant's long
 * press. It always says the meeting is end-to-end encrypted and which relay
 * carries it, and warns when someone's audio could not be verified (§5.1).
 * All state lives in {@link MeetingManager}; this only shows it.
 */
public class MeetingActivity extends AppCompatActivity implements MeetingManager.Listener {

    private static final long CLOSE_AFTER_END_MS = 2_000;
    private static final int MUTED_TINT = 0xFFC62828;

    private MeetingManager meetings;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::render;
    private TextView title, status, path, warning;
    private CheckBox mute, speaker, hand;
    private Button leave, endForAll, join, decline, topUp;
    private TextView muteAll, removedLink;
    private View minimize;
    private TextView invite;
    private View toggles;
    private final ParticipantAdapter adapter = new ParticipantAdapter();
    /** This screen opened for a ring: once the ring stops unanswered, there is nothing to show. */
    private boolean shownRinging;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // A ringing meeting shows over the lock screen, as a call does.
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        setContentView(R.layout.activity_meeting);
        ToolbarUtils.setupToolbar(this, getString(R.string.meeting_ongoing_title));
        meetings = MeetingManager.getInstance(this);

        title = findViewById(R.id.meetingTitle);
        status = findViewById(R.id.meetingStatus);
        path = findViewById(R.id.meetingPath);
        warning = findViewById(R.id.meetingWarning);
        mute = findViewById(R.id.meetingMute);
        speaker = findViewById(R.id.meetingSpeaker);
        hand = findViewById(R.id.meetingHand);
        leave = findViewById(R.id.meetingLeave);
        endForAll = findViewById(R.id.meetingEndForAll);
        join = findViewById(R.id.meetingJoin);
        decline = findViewById(R.id.meetingDecline);
        topUp = findViewById(R.id.meetingTopUp);
        // The FID that created the meeting pays its relay (§7.5); the amount dialog, then the Send TX page.
        topUp.setOnClickListener(v -> com.fc.freer.data.ServiceTopUp.start(this, meetings.topUpSid(),
                getString(R.string.server_setup_call_label)));
        join.setOnClickListener(v -> meetings.answerRing(error -> {
            if (error != null) Toast.makeText(this, error, Toast.LENGTH_LONG).show();
        }));
        decline.setOnClickListener(v -> {
            meetings.declineRing();
            finish();
        });
        toggles = findViewById(R.id.meetingToggles);
        invite = findViewById(R.id.meetingInvite);
        muteAll = findViewById(R.id.meetingMuteAll);
        // The host's mutes for everyone else at once (§7.2).
        muteAll.setOnClickListener(v -> showEveryone());
        removedLink = findViewById(R.id.meetingRemoved);
        removedLink.setOnClickListener(v -> showRemoved());
        minimize = findViewById(R.id.meetingMinimize);
        minimize.setOnClickListener(v -> {
            // The meeting runs on without this screen; MeetingChip brings it back.
            Toast.makeText(this, R.string.meeting_minimized_hint, Toast.LENGTH_SHORT).show();
            finish();
        });
        invite.setOnClickListener(v -> {
            MeetingBoard.Meeting m = meetings.meeting();
            if (m == null) return;
            java.util.Set<String> except = new java.util.HashSet<>(m.invitees);
            except.add(meetings.myFid());
            MemberPicker.show(this, MemberPicker.members(m.entityType, m.entityId, except), meetings::invite);
        });
        RecyclerView list = findViewById(R.id.meetingParticipants);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);

        mute.setOnClickListener(v -> meetings.setMuted(mute.isChecked()));
        speaker.setOnClickListener(v -> meetings.setSpeaker(speaker.isChecked()));
        hand.setOnClickListener(v -> meetings.setHand(hand.isChecked()));
        leave.setOnClickListener(v -> {
            if (meetings.isActive()) meetings.leave();
            else finish();
        });
        endForAll.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(R.string.meeting_end_confirm)
                .setPositiveButton(R.string.meeting_end_for_all, (d, w) -> meetings.endForAll())
                .setNegativeButton(android.R.string.cancel, null)
                .show());
    }

    @Override
    protected void onStart() {
        super.onStart();
        meetings.addListener(this);
        render();
    }

    /** What the host can do to everyone else at once; each item only when it would change someone. */
    private void showEveryone() {
        MeetingView s = meetings.session();
        if (s == null) return;
        List<MeetingSession.Participant> all = others(s);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (all.stream().anyMatch(p -> p.mutedByHost() == null)) {
            labels.add(getString(R.string.meeting_mute_all));
            actions.add(() -> { for (MeetingSession.Participant p : all) if (p.mutedByHost() == null) control("mute", p.ssrc()); });
        }
        if (all.stream().anyMatch(p -> !"locked".equals(p.mutedByHost()))) {
            labels.add(getString(R.string.meeting_lock_all));
            actions.add(() -> { for (MeetingSession.Participant p : all) if (!"locked".equals(p.mutedByHost())) control("lockMute", p.ssrc()); });
        }
        if (all.stream().anyMatch(p -> "locked".equals(p.mutedByHost()))) {
            // A plain mute over a locked one: still muted, but each may unmute themselves.
            labels.add(getString(R.string.meeting_unlock_all));
            actions.add(() -> { for (MeetingSession.Participant p : all) if ("locked".equals(p.mutedByHost())) control("mute", p.ssrc()); });
        }
        if (all.stream().anyMatch(p -> p.mutedByHost() != null)) {
            labels.add(getString(R.string.meeting_unmute_all));
            actions.add(() -> { for (MeetingSession.Participant p : all) if (p.mutedByHost() != null) control("unmute", p.ssrc()); });
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.meeting_everyone_else)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    /** Everyone but my own devices. */
    private List<MeetingSession.Participant> others(MeetingView s) {
        List<MeetingSession.Participant> out = new ArrayList<>();
        String me = meetings.myFid();
        for (MeetingSession.Participant p : s.participants()) if (!p.me() && !p.fid().equals(me)) out.add(p);
        return out;
    }

    /** The people the host removed; picking one allows them back (FAPI16 §4.6). */
    private void showRemoved() {
        MeetingView s = meetings.session();
        if (s == null || s.removed().isEmpty()) return;
        List<String> fids = s.removed();
        String[] names = new String[fids.size()];
        for (int i = 0; i < names.length; i++) names[i] = displayName(fids.get(i));
        new AlertDialog.Builder(this)
                .setTitle(R.string.meeting_removed_title)
                .setItems(names, (d, which) -> new AlertDialog.Builder(this)
                        .setMessage(getString(R.string.meeting_allow_back_confirm, names[which]))
                        .setPositiveButton(R.string.meeting_allow_back, (d2, w) -> control("unban", fids.get(which)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show())
                .show();
    }

    @Override
    protected void onStop() {
        meetings.removeListener(this);
        handler.removeCallbacks(tick);
        super.onStop();
    }

    @Override
    public void onMeetingChanged() {
        render();
    }

    /** Avatar, CID (or short FID), the FID under a CID, and the Contacts label; null hides it. */
    private void renderHost(String fid) {
        View row = findViewById(R.id.meetingHost);
        row.setVisibility(fid == null ? View.GONE : View.VISIBLE);
        if (fid == null) return;
        String cid = CallActivity.knownCid(fid);
        ((TextView) findViewById(R.id.meetingHostName)).setText(
                cid != null ? cid : com.fc.fc_ajdk.utils.StringUtils.omitMiddle(fid, 20));
        TextView fidLine = findViewById(R.id.meetingHostFid);
        fidLine.setText(cid == null ? null : com.fc.fc_ajdk.utils.StringUtils.omitMiddle(fid, 24));
        fidLine.setVisibility(cid == null ? View.GONE : View.VISIBLE);
        com.fc.freer.contact.ContactLabel.bindLine(findViewById(R.id.meetingHostLabel), fid);
        android.widget.ImageView avatar = findViewById(R.id.meetingHostAvatar);
        if (!fid.equals(avatar.getTag())) {
            avatar.setTag(fid);
            android.graphics.Bitmap bitmap = CallManager.avatar(this, fid);
            avatar.setImageBitmap(bitmap);
            avatar.setVisibility(bitmap == null ? View.GONE : View.VISIBLE);
        }
    }

    private void render() {
        handler.removeCallbacks(tick);
        MeetingBoard.Meeting ringing = meetings.isActive() ? null : meetings.ringing();
        join.setVisibility(ringing != null ? View.VISIBLE : View.GONE);
        decline.setVisibility(ringing != null ? View.VISIBLE : View.GONE);
        if (ringing != null) {
            // Ringing: who started what, and Join or Decline; nothing else yet.
            title.setText(R.string.meeting_ringing_title);
            status.setText(meetings.ringText(ringing));
            renderHost(ringing.hostFid);
            path.setText("");
            warning.setVisibility(View.GONE);
            topUp.setVisibility(View.GONE);
            toggles.setVisibility(View.GONE);
            endForAll.setVisibility(View.GONE);
            invite.setVisibility(View.GONE);
            muteAll.setVisibility(View.GONE);
            removedLink.setVisibility(View.GONE);
            minimize.setVisibility(View.GONE);
            leave.setVisibility(View.GONE);
            adapter.show(null, List.of());
            shownRinging = true;
            return;
        }
        if (shownRinging && !meetings.isActive()) {
            finish(); // declined elsewhere, timed out, or the meeting ended while ringing
            return;
        }
        shownRinging = false;
        renderHost(null);
        leave.setVisibility(View.VISIBLE);
        MeetingManager.Phase phase = meetings.phase();
        MeetingView s = meetings.session();
        String t = meetings.title();
        title.setText(t == null ? "" : t);

        List<MeetingSession.Participant> people = s == null ? List.of() : s.participants();
        switch (phase) {
            case CONNECTING -> status.setText(R.string.meeting_connecting);
            case IN_MEETING -> {
                long since = s == null ? -1 : s.joinedAtMs();
                String clock = since > 0 ? CallActivity.duration(System.currentTimeMillis() - since) : "";
                status.setText(clock + " · " + getString(R.string.meeting_participants, people.size()));
                handler.postDelayed(tick, 1_000);
            }
            case ENDED, IDLE -> status.setText(meetings.endReason() == null ? "" : meetings.endReason());
        }

        String relay = meetings.relayHost();
        long rtt = s == null ? -1 : s.rttMs();
        path.setText(relay == null ? "" : rtt >= 0 ? getString(R.string.call_relayed_via_rtt, relay, rtt)
                : getString(R.string.call_relayed_via, relay));

        boolean live = meetings.isActive();
        boolean topUpDue = meetings.topUpDue();
        boolean balanceLow = live && topUpDue;
        List<String> unverified = s == null ? List.of() : s.unverifiedFids();
        warning.setVisibility(unverified.isEmpty() && !balanceLow ? View.GONE : View.VISIBLE);
        if (balanceLow) warning.setText(getString(R.string.meeting_balance_low, s.balanceLowGrace()));
        else if (!unverified.isEmpty()) warning.setText(getString(R.string.meeting_unverified_warning, displayName(unverified.get(0))));
        topUp.setVisibility(topUpDue ? View.VISIBLE : View.GONE);

        toggles.setVisibility(live ? View.VISIBLE : View.GONE);
        mute.setChecked(s != null && s.isMuted());
        // A locked mute is the host's to lift (§7.2).
        mute.setEnabled(s == null || !"locked".equals(s.mutedByHost()));
        speaker.setChecked(meetings.isSpeaker());
        hand.setChecked(s != null && s.handRaised());
        endForAll.setVisibility(live && s != null && s.isHost() ? View.VISIBLE : View.GONE);
        MeetingBoard.Meeting meeting = meetings.meeting();
        // Only chosen people hold its key: the host brings in more by inviting them (Decision 20).
        invite.setVisibility(live && s != null && s.isHost() && meeting != null && meeting.invited ? View.VISIBLE : View.GONE);
        muteAll.setVisibility(live && s != null && s.isHost() && !others(s).isEmpty() ? View.VISIBLE : View.GONE);
        int removedCount = s == null ? 0 : s.removed().size();
        removedLink.setVisibility(live && s != null && s.isHost() && removedCount > 0 ? View.VISIBLE : View.GONE);
        if (removedCount > 0) removedLink.setText(getString(R.string.meeting_removed_link, removedCount));
        minimize.setVisibility(live ? View.VISIBLE : View.GONE);
        leave.setText(live ? R.string.meeting_leave : R.string.call_close);

        adapter.show(s, people);
        // Ended for want of my balance: stays up, so the top-up can be made.
        if (!live && phase == MeetingManager.Phase.ENDED && !topUpDue) handler.postDelayed(this::finish, CLOSE_AFTER_END_MS);
    }

    /** What can be done with one participant: copy who they are; for the host, its controls too (§7.2). */
    private void showControls(MeetingSession.Participant p) {
        MeetingView s = meetings.session();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        String cid = cid(p.fid());
        if (cid != null) {
            labels.add(getString(R.string.meeting_copy_cid));
            actions.add(() -> copy(cid));
        }
        labels.add(getString(R.string.copy_fid));
        actions.add(() -> copy(p.fid()));
        if (s == null || !s.isHost() || p.me()) {
            new AlertDialog.Builder(this)
                    .setTitle(displayName(p.fid()))
                    .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                    .show();
            return;
        }
        if (p.mutedByHost() == null) {
            labels.add(getString(R.string.meeting_action_mute));
            actions.add(() -> control("mute", p.ssrc()));
            labels.add(getString(R.string.meeting_action_lock_mute));
            actions.add(() -> control("lockMute", p.ssrc()));
        } else {
            if ("locked".equals(p.mutedByHost())) {
                // Still muted, but they may unmute themselves.
                labels.add(getString(R.string.meeting_action_unlock));
                actions.add(() -> control("mute", p.ssrc()));
            } else {
                labels.add(getString(R.string.meeting_action_lock));
                actions.add(() -> control("lockMute", p.ssrc()));
            }
            labels.add(getString(R.string.meeting_action_unmute));
            actions.add(() -> control("unmute", p.ssrc()));
        }
        labels.add(getString(R.string.meeting_action_pin));
        actions.add(() -> control("pin", p.ssrc()));
        labels.add(getString(R.string.meeting_action_unpin));
        actions.add(() -> control("unpin", p.ssrc()));
        labels.add(getString(R.string.meeting_action_make_host));
        actions.add(() -> control("handoverHost", p.fid()));
        labels.add(getString(R.string.meeting_action_kick));
        actions.add(() -> new AlertDialog.Builder(this)
                .setMessage(getString(R.string.meeting_kick_confirm, displayName(p.fid())))
                .setPositiveButton(R.string.meeting_action_kick, (d, w) -> control("kick", p.fid()))
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        new AlertDialog.Builder(this)
                .setTitle(displayName(p.fid()))
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void control(String action, Object target) {
        meetings.control(action, target, error -> {
            if (error != null) Toast.makeText(this, getString(R.string.meeting_control_failed, error), Toast.LENGTH_LONG).show();
        });
    }

    private String displayName(String fid) {
        String cid = cid(fid);
        return cid != null ? cid : StringUtils.omitMiddle(fid, 20);
    }

    private void copy(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("", text));
        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
    }

    /** The CID known for {@code fid}, or null. */
    private static String cid(String fid) {
        ImManager im = FidManager.getInstance().getImManager();
        var p = im == null ? null : im.getTalkPartner(fid);
        String cid = p == null ? null : p.getCid();
        return cid != null && !cid.isEmpty() ? cid : null;
    }

    private final class ParticipantAdapter extends RecyclerView.Adapter<ParticipantAdapter.Row> {
        private List<MeetingSession.Participant> rows = List.of();
        private Set<Integer> speaking = Set.of(), paused = Set.of();
        /**
         * Decoded avatars: the screen redraws every second, so each is decoded
         * once. Keyed with whether the FID is a nobody, so one learned to be a
         * nobody is marked on its next bind.
         */
        private final Map<String, Bitmap> avatars = new HashMap<>();

        void show(MeetingView s, List<MeetingSession.Participant> people) {
            rows = people;
            speaking = s == null ? Set.of() : s.speaking();
            paused = s == null ? Set.of() : s.pausedSsrcs();
            List<String> fids = new ArrayList<>();
            for (MeetingSession.Participant p : people) fids.add(p.fid());
            NobodyUi.resolveAsync(fids);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Row onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Row(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_meeting_participant, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Row h, int position) {
            MeetingSession.Participant p = rows.get(position);
            boolean talking = speaking.contains(p.ssrc());

            // Who: the avatar, ringed while their voice is heard; the CID where
            // one is known, and the FID under it, so two alike are told apart.
            Bitmap avatar = avatar(p.fid());
            if (avatar != null) h.avatar.setImageBitmap(avatar);
            else h.avatar.setImageResource(R.drawable.ic_person);
            h.ring.setBackgroundResource(talking ? R.drawable.meeting_speaking_ring : 0);
            h.ring.setContentDescription(talking ? getString(R.string.meeting_speaking) : null);
            String cid = cid(p.fid());
            String you = p.me() ? " " + getString(R.string.meeting_you) : "";
            NobodyUi.setName(h.name, p.fid(), com.fc.freer.contact.ContactLabel.inline(
                    h.name.getContext(), p.fid(), (cid != null ? cid : p.fid()) + you));
            h.name.setTypeface(null, talking ? Typeface.BOLD : Typeface.NORMAL);
            h.fid.setText(p.fid());
            h.fid.setVisibility(cid != null ? View.VISIBLE : View.GONE);

            // Status, as badges; each says what it means to a screen reader.
            h.badges.removeAllViews();
            if (p.hand()) h.badge("✋", getString(R.string.meeting_hand_raised));
            if (p.host()) h.badge(R.drawable.ic_star, 0, getString(R.string.meeting_host));
            if ("locked".equals(p.mutedByHost())) {
                h.badge(R.drawable.ic_mic_off, MUTED_TINT, getString(R.string.meeting_mute_locked));
                h.badge(R.drawable.ic_lock, MUTED_TINT, null);
            } else if (p.mutedByHost() != null) {
                h.badge(R.drawable.ic_mic_off, MUTED_TINT, getString(R.string.meeting_muted_by_host));
            }
            if (!p.verified()) h.badge(R.drawable.ic_error, 0, getString(R.string.meeting_not_verified));
            else if (paused.contains(p.ssrc())) h.badge(R.drawable.ic_paused, 0, getString(R.string.meeting_audio_paused));

            // A tap on the avatar, the CID or the FID opens what can be done with this person;
            // a long press too, as before.
            View.OnClickListener open = v -> showControls(p);
            View.OnLongClickListener openLong = v -> {
                showControls(p);
                return true;
            };
            for (View v : new View[]{h.itemView, h.ring, h.name, h.fid}) {
                v.setOnClickListener(open);
                v.setOnLongClickListener(openLong);
            }
        }

        private Bitmap avatar(String fid) {
            String key = (NobodyUi.isNobody(fid) ? "!" : "") + fid;
            if (!avatars.containsKey(key)) {
                avatars.put(key, AvatarManager.getInstance(MeetingActivity.this).getAvatarBitmap(fid));
            }
            return avatars.get(key);
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        final class Row extends RecyclerView.ViewHolder {
            final View ring;
            final ImageView avatar;
            final TextView name, fid;
            final LinearLayout badges;

            Row(View v) {
                super(v);
                ring = v.findViewById(R.id.participantRing);
                avatar = v.findViewById(R.id.participantAvatar);
                avatar.setClipToOutline(true);
                name = v.findViewById(R.id.participantName);
                fid = v.findViewById(R.id.participantFid);
                badges = v.findViewById(R.id.participantBadges);
            }

            /** An icon badge; {@code tint} 0 keeps the icon's own colours. */
            void badge(int icon, int tint, String description) {
                ImageView b = new ImageView(itemView.getContext());
                b.setImageResource(icon);
                if (tint != 0) b.setImageTintList(ColorStateList.valueOf(tint));
                b.setContentDescription(description);
                if (description == null) b.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                int size = dp(18);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMarginStart(dp(4));
                badges.addView(b, lp);
            }

            void badge(String text, String description) {
                TextView b = new TextView(itemView.getContext());
                b.setText(text);
                b.setContentDescription(description);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginStart(dp(4));
                badges.addView(b, lp);
            }

            private int dp(int v) {
                return Math.round(v * itemView.getResources().getDisplayMetrics().density);
            }
        }
    }
}

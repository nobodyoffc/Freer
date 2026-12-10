package com.fc.freer.contact;

import android.view.View;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.feipData.Contact;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.R;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The Follow switch of a contact form ({@code view_follow_controls}) and the kinds it covers:
 * FEIP12 {@code follow} and {@code followMute}. On by default with every kind; "Kinds" opens a
 * checklist of {@link Contact#FOLLOW_KINDS}, and what is unchecked there is muted.
 */
public final class FollowControls {
    private final CheckBox follow;
    private final TextView kinds;
    /** Muted kinds, unknown ones from a newer client included, so a save keeps them. */
    private final Set<String> mute = new LinkedHashSet<>();

    public FollowControls(View root) {
        follow = root.findViewById(R.id.followCheckBox);
        kinds = root.findViewById(R.id.followKindsButton);
        follow.setOnCheckedChangeListener((b, checked) -> refresh());
        kinds.setOnClickListener(v -> pickKinds());
        reset();
    }

    /** Back to the default: follow, every kind. */
    public void reset() {
        mute.clear();
        follow.setChecked(true);
        refresh();
    }

    /** Shows {@code contact}'s setting, reading the older seeStatement / seeWritings if that is all it has. */
    public void load(Contact contact) {
        if (contact == null) {
            reset();
            return;
        }
        Contact copy = JsonUtils.fromJson(JsonUtils.toJson(contact), Contact.class);
        if (copy == null) copy = contact;
        copy.normalizeFollow();
        mute.clear();
        boolean on = copy.getFollow() == null || copy.getFollow();
        if (on && copy.getFollowMute() != null) mute.addAll(copy.getFollowMute());
        follow.setChecked(on);
        refresh();
    }

    /** Writes the setting onto {@code contact}. */
    public void apply(Contact contact) {
        boolean on = follow.isChecked();
        contact.setFollow(on);
        contact.setFollowMute(on ? new ArrayList<>(mute) : null);
    }

    private void refresh() {
        boolean on = follow.isChecked();
        kinds.setEnabled(on);
        kinds.setAlpha(on ? 1f : 0.4f);
        int total = Contact.FOLLOW_KINDS.size();
        int followed = 0;
        for (String kind : Contact.FOLLOW_KINDS) if (!mute.contains(kind)) followed++;
        kinds.setText(followed == total
                ? kinds.getContext().getString(R.string.follow_kinds_all)
                : kinds.getContext().getString(R.string.follow_kinds_some, followed, total));
    }

    private void pickKinds() {
        List<String> all = Contact.FOLLOW_KINDS;
        String[] labels = new String[all.size()];
        boolean[] checked = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) {
            labels[i] = kinds.getContext().getString(labelOf(all.get(i)));
            checked[i] = !mute.contains(all.get(i));
        }
        new AlertDialog.Builder(kinds.getContext())
                .setTitle(R.string.follow_kinds_title)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.ok, (d, w) -> {
                    boolean any = false;
                    for (int i = 0; i < all.size(); i++) {
                        if (checked[i]) {
                            mute.remove(all.get(i));
                            any = true;
                        } else {
                            mute.add(all.get(i));
                        }
                    }
                    // Nothing checked is not following at all.
                    if (!any) {
                        mute.clear();
                        follow.setChecked(false);
                    }
                    refresh();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** The label of one of {@link Contact#FOLLOW_KINDS}. */
    public static int labelOf(String kind) {
        switch (kind) {
            case Contact.FOLLOW_STATEMENT: return R.string.follow_kind_statement;
            case Contact.FOLLOW_TEXT: return R.string.follow_kind_text;
            case Contact.FOLLOW_IMAGE: return R.string.follow_kind_image;
            case Contact.FOLLOW_VIDEO: return R.string.follow_kind_video;
            case Contact.FOLLOW_SOUND: return R.string.follow_kind_sound;
            case Contact.FOLLOW_APP: return R.string.follow_kind_app;
            case Contact.FOLLOW_SERVICE: return R.string.follow_kind_service;
            case Contact.FOLLOW_PROTOCOL: return R.string.follow_kind_protocol;
            case Contact.FOLLOW_CODE:
            default: return R.string.follow_kind_code;
        }
    }
}

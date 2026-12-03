package com.fc.freer.favorite;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import com.fc.freer.R;
import com.fc.freer.manager.FidManager;
import com.fc.freer.utils.ToastUtils;

/**
 * The bookmark on a list card or row: outline when the record is not a favorite, filled when it
 * is; a tap adds or removes it. The button carries its record in a tag, so a screen coming back
 * from its Favorites list can bring every bookmark up to date with {@link #refreshAll}.
 */
public final class FavoriteButtons {

    private FavoriteButtons() {}

    private static final class Tag {
        final FavoriteKind kind;
        final String id;

        Tag(FavoriteKind kind, String id) {
            this.kind = kind;
            this.id = id;
        }
    }

    /**
     * Shows {@code button} for {@code record}, or hides it when {@code kind} is null, the record
     * has no id, or it is a draft ({@code onChain == false}) — a draft has nothing to keep yet.
     */
    public static void bind(ImageView button, FavoriteKind kind, String id, Boolean onChain, Object record) {
        String fid = FidManager.getInstance().getLiveFid();
        if (kind == null || id == null || id.isEmpty() || Boolean.FALSE.equals(onChain) || fid == null) {
            button.setVisibility(View.GONE);
            button.setTag(R.id.favorite_button_tag, null);
            button.setOnClickListener(null);
            return;
        }
        button.setVisibility(View.VISIBLE);
        button.setTag(R.id.favorite_button_tag, new Tag(kind, id));
        show(button, new FavoriteStore(fid).contains(kind, id));
        button.setOnClickListener(v -> {
            Context context = v.getContext();
            FavoriteStore store = new FavoriteStore(fid);
            if (store.contains(kind, id)) {
                store.remove(kind, id);
                show(button, false);
                ToastUtils.makeText(context, R.string.favorites_removed);
                return;
            }
            FavoriteStore.AddResult result = store.add(kind, id, record);
            if (result == FavoriteStore.AddResult.FULL) {
                ToastUtils.makeText(context, context.getString(R.string.favorites_full, FavoriteStore.MAX_PER_KIND));
                return;
            }
            show(button, true);
            ToastUtils.makeText(context, R.string.favorites_added);
        });
    }

    /** Re-reads the state of every bookmark under {@code root}. */
    public static void refreshAll(View root) {
        String fid = FidManager.getInstance().getLiveFid();
        if (root == null || fid == null) return;
        refresh(root, new FavoriteStore(fid));
    }

    private static void refresh(View view, FavoriteStore store) {
        Object tag = view.getTag(R.id.favorite_button_tag);
        if (tag instanceof Tag && view instanceof ImageView) {
            Tag t = (Tag) tag;
            show((ImageView) view, store.contains(t.kind, t.id));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) refresh(group.getChildAt(i), store);
        }
    }

    private static void show(ImageView button, boolean on) {
        button.setImageResource(on ? R.drawable.ic_bookmark_filled : R.drawable.ic_bookmark);
        button.setContentDescription(button.getContext().getString(
                on ? R.string.favorites_remove : R.string.favorites_add));
    }
}

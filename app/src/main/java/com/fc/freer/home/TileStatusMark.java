package com.fc.freer.home;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;

import androidx.core.content.ContextCompat;

import com.fc.freer.R;
import com.fc.freer.im.ConnectionStatus;

/**
 * The mark in a home tile's bottom corner: a small spinner while the server behind the
 * tile has not answered yet this login, a struck-through cloud when it could not be
 * reached (red) or only partly (orange), nothing once it has answered. The count badge
 * keeps the top corner.
 */
final class TileStatusMark {

    private static final int SIZE_DP = 24;

    private final ProgressBar spinner;
    private final ImageView offline;
    private ConnectionStatus.State shown = ConnectionStatus.State.NONE;

    private TileStatusMark(ProgressBar spinner, ImageView offline) {
        this.spinner = spinner;
        this.offline = offline;
    }

    /**
     * Add a mark to the frame that holds {@code badge} and the tile's icon. Null when the
     * badge is missing or not in a frame.
     */
    static TileStatusMark attach(View badge) {
        if (badge == null || !(badge.getParent() instanceof FrameLayout)) return null;
        FrameLayout frame = (FrameLayout) badge.getParent();
        Context context = frame.getContext();
        int size = Math.round(SIZE_DP * context.getResources().getDisplayMetrics().density);
        int pad = Math.round(3 * context.getResources().getDisplayMetrics().density);

        ProgressBar spinner = new ProgressBar(context, null, android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminate(true);
        spinner.setBackgroundResource(R.drawable.tile_status_background);
        spinner.setPadding(pad, pad, pad, pad);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.accent)));
        spinner.setContentDescription(context.getString(R.string.tile_status_loading));
        spinner.setVisibility(View.GONE);

        ImageView offline = new ImageView(context);
        offline.setImageResource(R.drawable.ic_tile_offline);
        offline.setBackgroundResource(R.drawable.tile_status_background);
        offline.setPadding(pad, pad, pad, pad);
        offline.setVisibility(View.GONE);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.BOTTOM | Gravity.END);
        frame.addView(spinner, new FrameLayout.LayoutParams(lp));
        frame.addView(offline, new FrameLayout.LayoutParams(lp));
        return new TileStatusMark(spinner, offline);
    }

    /** What a tap and a long press on the failed mark do. */
    void setActions(View.OnClickListener retry, View.OnLongClickListener details) {
        offline.setOnClickListener(retry);
        offline.setOnLongClickListener(details);
    }

    void show(ConnectionStatus.State state) {
        if (state == shown) return;
        shown = state;
        spinner.setVisibility(state == ConnectionStatus.State.LOADING ? View.VISIBLE : View.GONE);
        boolean failed = state == ConnectionStatus.State.FAILED || state == ConnectionStatus.State.PARTIAL;
        offline.setVisibility(failed ? View.VISIBLE : View.GONE);
        if (failed) {
            Context context = offline.getContext();
            boolean partial = state == ConnectionStatus.State.PARTIAL;
            offline.setImageTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(context, partial ? R.color.warning : R.color.error)));
            offline.setContentDescription(context.getString(
                    partial ? R.string.tile_status_partial : R.string.tile_status_failed));
        }
    }
}

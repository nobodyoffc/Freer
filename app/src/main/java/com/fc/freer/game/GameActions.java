package com.fc.freer.game;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.data.feipData.Square;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.utils.ToastUtils;

import java.util.List;

/** What the user can do with games from outside a game's own screen. */
public final class GameActions {

    private GameActions() {}

    /**
     * Whether the live FID may play in this chat: a Square it is a member of.
     * A nobody may not, since anyone could move in its name (GAME_SPEC §2).
     */
    public static boolean canPlayIn(ImManager im, ImType type, String targetId) {
        return hasGames(im, type, targetId) && !NobodyUi.isNobody(im.getLiveFid());
    }

    /** Whether this chat has a Games page: a Square of ours. A nobody can still watch there. */
    public static boolean hasGames(ImManager im, ImType type, String targetId) {
        return im != null && type == ImType.SQUARE && im.getGameBoard() != null && im.getSquareHandler() != null
                && im.getSquareHandler().isMember(targetId, im.getLiveFid());
    }

    /** The Square's games: start one, or go to one being played. */
    public static void openGames(Activity activity, String squareId) {
        activity.startActivity(new Intent(activity, GamesActivity.class)
                .putExtra(GamesActivity.EXTRA_SQUARE_ID, squareId));
    }

    static boolean send(Context context, ImManager im, String squareId, String json) {
        if (im.sendGame(squareId, json)) return true;
        ToastUtils.makeText(context, R.string.game_busy);
        return false;
    }

    static void open(Context context, String squareId, String gameId) {
        Intent intent = new Intent(context, GameActivity.class);
        intent.putExtra(GameActivity.EXTRA_SQUARE_ID, squareId);
        intent.putExtra(GameActivity.EXTRA_GAME_ID, gameId);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /**
     * On the Squares page, one row for each game that waits for me, under the
     * mentions of {@link com.fc.freer.im.MentionBanner}, which clears the banner first.
     */
    public static void addMyMoves(Activity activity, ImManager im, String me) {
        LinearLayout banner = activity.findViewById(R.id.mentions_banner);
        if (banner == null || im == null || im.getGameBoard() == null || im.getSquareHandler() == null) return;
        int pad = Math.round(10 * activity.getResources().getDisplayMetrics().density);
        for (Square square : im.getSquareHandler().getAllSquares()) {
            if (square == null || square.getId() == null) continue;
            List<SquareGames.Game> mine = im.getGameBoard().awaiting(square.getId(), me, System.currentTimeMillis());
            for (SquareGames.Game game : mine) {
                TextView row = new TextView(activity);
                row.setText(activity.getString(R.string.game_your_move_in, GameText.name(activity, game.black(), me),
                        GameText.name(activity, game.white(), me), square.getName()));
                row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                row.setTextColor(activity.getColor(R.color.accent));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(pad, pad, pad, pad);
                row.setBackgroundResource(R.drawable.container_outline);
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_chevron_right, 0);
                // The icon is plain black, which is lost on a dark page.
                androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(row,
                        android.content.res.ColorStateList.valueOf(activity.getColor(R.color.hint)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = pad / 2;
                row.setLayoutParams(lp);
                row.setOnClickListener(v -> open(activity, square.getId(), game.id));
                banner.addView(row);
                banner.setVisibility(View.VISIBLE);
            }
        }
    }
}

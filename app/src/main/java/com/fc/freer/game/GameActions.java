package com.fc.freer.game;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.data.feipData.Square;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.utils.DialogUtils;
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
        return im != null && type == ImType.SQUARE && im.getGameBoard() != null && im.getSquareHandler() != null
                && im.getSquareHandler().isMember(targetId, im.getLiveFid()) && !NobodyUi.isNobody(im.getLiveFid());
    }

    /** Ask for the clock, then post the challenge. */
    public static void askAndChallenge(Activity activity, ImManager im, String squareId) {
        DialogUtils.show(new AlertDialog.Builder(activity)
                .setTitle(R.string.game_start_title)
                .setItems(new CharSequence[]{activity.getString(R.string.game_clock_live),
                        activity.getString(R.string.game_clock_slow)}, (d, which) ->
                        send(activity, im, squareId, GameContent.challenge(GameContent.newGameId(im.getLiveFid()),
                                which == 0 ? GameContent.Clock.LIVE : GameContent.Clock.SLOW, null, null)))
                .setNegativeButton(R.string.cancel, null));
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

package com.fc.freer.game;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.data.fcData.Room;
import com.fc.fc_ajdk.data.feipData.Square;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.List;

/** What the user can do with games from outside a game's own screen. */
public final class GameActions {

    static final String EXTRA_CHAT_TYPE = "chat_type";
    static final String EXTRA_CHAT_ID = "chat_id";

    private GameActions() {}

    /**
     * Whether the live FID may play in this chat: a Square or Room it is a member of.
     * A nobody may not, since anyone could move in its name (GAME_SPEC §2).
     */
    public static boolean canPlayIn(ImManager im, ImType type, String targetId) {
        return hasGames(im, type, targetId) && !NobodyUi.isNobody(im.getLiveFid());
    }

    /**
     * Whether this chat has a Games page: a Square of ours, or a Room of ours with
     * a DOCK, which gives every member the same order and clock. A nobody can still
     * watch there.
     */
    public static boolean hasGames(ImManager im, ImType type, String targetId) {
        if (im == null || im.getGameBoard() == null || !isMember(im, type, targetId)) return false;
        if (type != ImType.ROOM) return true;
        Room room = im.getRoom(targetId);
        String dock = room.getHome() == null ? null : room.getHome().get(Constants.DOCK_NO1_NRC7);
        return dock != null && !dock.isEmpty();
    }

    /** Whether the live FID is in this Square or Room now. */
    static boolean isMember(ImManager im, ImType type, String targetId) {
        if (type == ImType.SQUARE) {
            return im.getSquareHandler() != null && im.getSquareHandler().isMember(targetId, im.getLiveFid());
        }
        if (type != ImType.ROOM) return false;
        Room room = im.getRoom(targetId);
        return room != null && !Boolean.FALSE.equals(room.getActive()) && room.isMember(im.getLiveFid());
    }

    /** The Square's or Room's name, or "". */
    static String chatName(ImManager im, ImType type, String targetId) {
        String name = null;
        if (type == ImType.SQUARE) {
            Square square = im.getSquare(targetId);
            if (square != null) name = square.getName();
        } else if (type == ImType.ROOM) {
            Room room = im.getRoom(targetId);
            if (room != null) name = room.getName();
        }
        return name == null ? "" : name;
    }

    /** The chat a game screen was opened for, or null when the extra is missing. */
    static ImType typeFrom(Intent intent) {
        String name = intent.getStringExtra(EXTRA_CHAT_TYPE);
        return name == null ? null : ImType.valueOf(name);
    }

    /** The chat's games: start one, or go to one being played. */
    public static void openGames(Activity activity, ImType type, String targetId) {
        activity.startActivity(new Intent(activity, GamesActivity.class)
                .putExtra(EXTRA_CHAT_TYPE, type.name())
                .putExtra(EXTRA_CHAT_ID, targetId));
    }

    static boolean send(Context context, ImManager im, ImType type, String targetId, String json) {
        if (im.sendGame(type, targetId, json)) return true;
        ToastUtils.makeText(context, R.string.game_busy);
        return false;
    }

    static void open(Context context, ImType type, String targetId, String gameId) {
        Intent intent = new Intent(context, GameActivity.class);
        intent.putExtra(EXTRA_CHAT_TYPE, type.name());
        intent.putExtra(EXTRA_CHAT_ID, targetId);
        intent.putExtra(GameActivity.EXTRA_GAME_ID, gameId);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /**
     * On the Squares or Rooms page, one row for each game that waits for me, under the
     * mentions of {@link com.fc.freer.im.MentionBanner}, which clears the banner first.
     */
    public static void addMyMoves(Activity activity, ImManager im, String me, ImType type) {
        LinearLayout banner = activity.findViewById(R.id.mentions_banner);
        if (banner == null || im == null || im.getGameBoard() == null) return;
        int pad = Math.round(10 * activity.getResources().getDisplayMetrics().density);
        for (String id : chatIds(im, type)) {
            // Out of the chat, there is no move to make.
            if (!isMember(im, type, id)) continue;
            List<SquareGames.Game> mine = im.getGameBoard().awaiting(GameBoard.chatKey(type, id), me,
                    System.currentTimeMillis());
            for (SquareGames.Game game : mine) {
                TextView row = new TextView(activity);
                row.setText(activity.getString(R.string.game_your_move_in, GameText.name(activity, game.first(), me),
                        GameText.name(activity, game.second(), me), chatName(im, type, id)));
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
                row.setOnClickListener(v -> open(activity, type, id, game.id));
                banner.addView(row);
                banner.setVisibility(View.VISIBLE);
            }
        }
    }

    private static List<String> chatIds(ImManager im, ImType type) {
        List<String> ids = new ArrayList<>();
        if (type == ImType.SQUARE && im.getSquareHandler() != null) {
            for (Square s : im.getSquareHandler().getAllSquares()) if (s != null && s.getId() != null) ids.add(s.getId());
        } else if (type == ImType.ROOM && im.getRoomHandler() != null) {
            for (Room r : im.getRoomHandler().getAllRooms()) if (r != null && r.getId() != null) ids.add(r.getId());
        }
        return ids;
    }
}

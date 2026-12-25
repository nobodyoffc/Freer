package com.fc.freer.game;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.contact.ContactLabel;
import com.fc.freer.im.adapter.MessageAdapter;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.nobody.NobodyUi;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** The words and faces of a game, the same on its card and on its screen. */
final class GameText {

    /** Claims are offered this long after the time ran out, so none is sent too early (GAME_SPEC §5). */
    static final long CLAIM_MARGIN_MS = 10_000;

    private static final ExecutorService LOOKUPS = Executors.newFixedThreadPool(2);

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private GameText() {}

    static String title(Context context, SquareGames.Game game) {
        if (game == null) return context.getString(R.string.game_gomoku);
        // A game this version does not know, so not to be called Gomoku.
        if (game.clock == null) return context.getString(R.string.game_unknown);
        return context.getString(game.clock == GameContent.Clock.LIVE
                ? R.string.game_title_live : R.string.game_title_slow);
    }

    /** "You", or the CID or a short FID, with the contact label. */
    static String name(Context context, String fid, String me) {
        if (fid == null) return "";
        return fid.equals(me) ? context.getString(R.string.game_you) : ContactLabel.paren(fid, shortName(fid));
    }

    static String shortName(String fid) {
        CidFidManager cids = CidFidManager.getInstance();
        String cid = cids == null ? null : cids.getCidByFid(fid);
        if (cid != null && !cid.isEmpty()) return cid;
        return fid.length() > 12 ? fid.substring(0, 6) + "..." + fid.substring(fid.length() - 4) : fid;
    }

    /** What is going on, in one line. {@code now} is the DOCK's time. */
    static String status(Context context, SquareGames.Game game, String me, long now) {
        if (game == null) return context.getString(R.string.game_missing);
        switch (game.statusAt(now)) {
            case OPEN: {
                String by = name(context, game.challenger, me), left = left(context, game.deadline() - now);
                return game.to == null ? context.getString(R.string.game_open, by, left)
                        : context.getString(R.string.game_open_to, by, name(context, game.to, me), left);
            }
            case LAPSED: return context.getString(R.string.game_lapsed);
            case CANCELLED: return context.getString(R.string.game_cancelled);
            case REPLACED: return context.getString(R.string.game_replaced);
            case ABANDONED: return context.getString(R.string.game_abandoned);
            case UNSUPPORTED: return context.getString(R.string.game_unsupported);
            case ENDED: {
                String who = name(context, game.winner(), me);
                return switch (game.end()) {
                    case FIVE -> context.getString(R.string.game_won_five, who);
                    case FULL -> context.getString(R.string.game_draw);
                    case RESIGN -> context.getString(R.string.game_won_resign, who);
                    case TIMEOUT -> context.getString(R.string.game_won_timeout, who);
                };
            }
            default: {
                if (game.isCatchingUp()) return context.getString(R.string.game_catching_up);
                boolean mine = game.toMove().equals(me);
                String who = name(context, game.toMove(), me);
                long left = game.deadline() - now;
                if (left < 0) {
                    return mine ? context.getString(R.string.game_mine_late)
                            : context.getString(R.string.game_theirs_late, who);
                }
                return mine ? context.getString(R.string.game_mine_to_move, left(context, left))
                        : context.getString(R.string.game_theirs_to_move, who, left(context, left));
            }
        }
    }

    /** 1:05, 3:07:00 or "2d 4h". */
    static String left(Context context, long ms) {
        long s = Math.max(0, ms + 999) / 1000;
        if (s >= 86_400) return context.getString(R.string.game_time_days, s / 86_400, s % 86_400 / 3600);
        if (s >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** Fill in a player's face and name; a CID not known here is looked up and filled in later. */
    static void bindPlayer(ImageView avatar, TextView nameView, String fid, String me) {
        if (fid == null || fid.equals(avatar.getTag())) return;
        avatar.setTag(fid);
        avatar.setImageResource(R.drawable.ic_person);
        showName(nameView, fid, me);
        NobodyUi.resolveAsync(java.util.List.of(fid));
        loadFace(avatar, fid, face -> {
            if (face != null && fid.equals(avatar.getTag())) avatar.setImageBitmap(face);
        });
        LOOKUPS.execute(() -> {
            MessageAdapter.resolveCid(fid);
            avatar.post(() -> {
                if (fid.equals(avatar.getTag())) showName(nameView, fid, me);
            });
        });
    }

    /** Find the CIDs of {@code fids}, for {@link #name} to show from then on. */
    static void lookUp(java.util.Collection<String> fids) {
        NobodyUi.resolveAsync(java.util.List.copyOf(fids));
        for (String fid : fids) LOOKUPS.execute(() -> MessageAdapter.resolveCid(fid));
    }

    /** The FID's avatar, handed over on the main thread; null when it cannot be made. */
    static void loadFace(View view, String fid, Consumer<Bitmap> onLoaded) {
        Context context = view.getContext().getApplicationContext();
        LOOKUPS.execute(() -> {
            Bitmap face = null;
            try {
                face = AvatarManager.getInstance(context).getAvatarBitmap(fid);
            } catch (Exception ignored) {
                // The caller keeps its placeholder.
            }
            Bitmap loaded = face;
            MAIN.post(() -> onLoaded.accept(loaded));
        });
    }

    private static void showName(TextView view, String fid, String me) {
        if (fid.equals(me)) view.setText(R.string.game_you);
        else NobodyUi.setName(view, fid, ContactLabel.inline(view.getContext(), fid, shortName(fid)));
    }
}

package com.fc.freer.game;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.Go;
import com.fc.fc_ajdk.game.PieceGame;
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
public final class GameText {

    /** Claims are offered this long after the time ran out, so none is sent too early (GAME_SPEC §5). */
    static final long CLAIM_MARGIN_MS = 10_000;

    private static final ExecutorService LOOKUPS = Executors.newFixedThreadPool(2);

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private GameText() {}

    /** @param kind of a game not here yet, when it is known */
    static String title(Context context, SquareGames.Game game, GameKind kind) {
        if (game == null && kind != null) return gameName(context, kind);
        // A game this version does not know.
        if (game == null || game.kind == null) return context.getString(R.string.game_unknown);
        return context.getString(game.clock == GameContent.Clock.LIVE
                ? R.string.game_title_live : R.string.game_title_slow, gameName(context, game.kind));
    }

    static String gameName(Context context, GameKind kind) {
        return context.getString(switch (kind) {
            case GOMOKU -> R.string.game_gomoku;
            case CHESS -> R.string.game_chess;
            case XIANGQI -> R.string.game_xiangqi;
            case GO9 -> R.string.game_go9;
            case GO19 -> R.string.game_go19;
        });
    }

    /** What a CHALLENGE says to apps that do not know GAME. */
    public static String noticeForOlderApps(Context context, GameKind kind) {
        return context.getString(R.string.game_notice_for_older_apps, gameName(context, kind));
    }

    /** The colours of the two players: the first, then the second. */
    static void bindColours(ImageView first, ImageView second, GameKind kind) {
        first.setImageResource(switch (kind) {
            case GOMOKU, GO9, GO19 -> R.drawable.game_stone_black;
            case CHESS -> R.drawable.game_stone_white;
            case XIANGQI -> R.drawable.game_stone_red;
        });
        second.setImageResource(kind == GameKind.GOMOKU || kind.go() != null ? R.drawable.game_stone_white : R.drawable.game_stone_black);
    }

    private static boolean isCheck(SquareGames.Game game) {
        PieceGame pieces = game.kind.pieces();
        return pieces != null && pieces.position(game.moves()).check;
    }

    /** How an ended game went for the user. */
    enum Outcome { WON, LOST, DRAWN, WATCHED }

    static Outcome outcome(SquareGames.Game game, String me) {
        if (game.winner() == null) return Outcome.DRAWN;
        if (!game.isPlayer(me)) return Outcome.WATCHED;
        return game.winner().equals(me) ? Outcome.WON : Outcome.LOST;
    }

    static int colourOf(Outcome outcome) {
        return switch (outcome) {
            case WON, WATCHED -> R.color.game_result_won;
            case LOST -> R.color.game_result_lost;
            case DRAWN -> R.color.game_result_drawn;
        };
    }

    static String resultTitle(Context context, SquareGames.Game game, String me) {
        return switch (outcome(game, me)) {
            case WON -> context.getString(R.string.game_result_won);
            case LOST -> context.getString(game.end() == SquareGames.End.RESIGN
                    ? R.string.game_result_resigned : R.string.game_result_lost);
            case DRAWN -> context.getString(R.string.game_result_drawn);
            case WATCHED -> context.getString(R.string.game_result_other, name(context, game.winner(), me));
        };
    }

    /** Why it ended. Whoever resigned knows, and is only told who won. */
    static String resultReason(Context context, SquareGames.Game game, String me) {
        if (outcome(game, me) == Outcome.LOST && game.end() == SquareGames.End.RESIGN) {
            return context.getString(R.string.game_result_other, name(context, game.winner(), me));
        }
        return ended(context, game, me);
    }

    /** Show the status; the result of an ended game stands out. */
    static void showStatus(TextView view, SquareGames.Game game, String text, String me, int plainColour) {
        boolean ended = game != null && game.status() == SquareGames.Status.ENDED;
        view.setText(ended ? resultTitle(view.getContext(), game, me) + "\n" + text : text);
        view.setTextColor(view.getContext().getColor(ended ? colourOf(outcome(game, me)) : plainColour));
        view.setTypeface(null, ended ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    /** Whose offer of a draw stands, or that the user's was declined, in words, or null. */
    private static String drawOffer(Context context, SquareGames.Game game, String me) {
        String by = game.drawOfferedBy();
        if (by == null) return game.isDrawDeclined(me) ? context.getString(R.string.game_draw_declined) : null;
        if (by.equals(me)) return context.getString(R.string.game_draw_offered_mine);
        return context.getString(game.isPlayer(me) ? R.string.game_draw_offered : R.string.game_draw_offered_other,
                name(context, by, me));
    }

    /** Go: what the players must know beside whose turn it is, or null. */
    private static String goNote(Context context, SquareGames.Game game, String me) {
        if (game.isMarked()) return count(context, game.kind.go().position(game.moves()).score(game.dead()));
        Go.Position position = game.kind.go().position(game.moves());
        if (game.isDisputed()) return context.getString(R.string.game_go_disputed);
        if (position.isLastStage()) return context.getString(R.string.game_go_last_stage);
        if (position.isPause() || !game.moves().endsWith(Go.PASS)) return null;
        return context.getString(R.string.game_go_passed,
                name(context, game.toMove().equals(game.first()) ? game.second() : game.first(), me));
    }

    /** Go: the points of each side. */
    static String count(Context context, Go.Score score) {
        return context.getString(R.string.game_go_count, score.first(), score.second(),
                context.getString(score.leadHalves() > 0 ? R.string.game_go_black_leads : R.string.game_go_white_leads, points(score)));
    }

    /** Who leads and by how much, always a half. */
    private static String points(Go.Score score) {
        return Math.abs(score.leadHalves()) / 2 + ".5";
    }

    /** Go: the stones to show as dead in the count, or null when nothing is counted. */
    static String counted(SquareGames.Game game) {
        if (game.end() == SquareGames.End.SCORE) return game.dead() == null ? "" : game.dead();
        return game.isMarked() ? game.dead() : null;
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
            case ENDED: return resultReason(context, game, me);
            default: {
                String line = turn(context, game, me, now);
                String offer = game.kind.go() != null ? goNote(context, game, me) : drawOffer(context, game, me);
                if (isCheck(game)) line = context.getString(R.string.game_check, line);
                return offer == null ? line : line + "\n" + offer;
            }
        }
    }

    /** How a game ended. */
    private static String ended(Context context, SquareGames.Game game, String me) {
        String who = name(context, game.winner(), me);
        return switch (game.end()) {
            case FIVE -> context.getString(R.string.game_won_five, who);
            case FULL -> context.getString(R.string.game_draw);
            case CHECKMATE -> context.getString(R.string.game_won_checkmate, who);
            case STALEMATE -> game.winner() == null ? context.getString(R.string.game_draw_stalemate)
                    : context.getString(R.string.game_won_stalemate, who);
            case PERPETUAL_CHECK -> context.getString(R.string.game_won_perpetual, who);
            case MATERIAL -> context.getString(R.string.game_draw_material);
            case REPETITION -> context.getString(R.string.game_draw_repetition);
            case NO_PROGRESS -> context.getString(R.string.game_draw_no_progress);
            case TOO_LONG -> context.getString(R.string.game_draw_too_long);
            case AGREED -> context.getString(R.string.game_draw_agreed);
            case SCORE -> context.getString(R.string.game_won_score, who,
                    points(game.kind.go().position(game.moves()).score(counted(game))));
            case RESIGN -> context.getString(R.string.game_won_resign, who);
            case TIMEOUT -> context.getString(R.string.game_won_timeout, who);
        };
    }

    /** Whose move it is, and the time left. */
    private static String turn(Context context, SquareGames.Game game, String me, long now) {
        if (game.isCatchingUp()) return context.getString(R.string.game_catching_up);
        boolean mine = game.toMove().equals(me);
        String who = name(context, game.toMove(), me);
        long left = game.deadline() - now;
        if (left < 0) {
            return mine ? context.getString(R.string.game_mine_late)
                    : context.getString(R.string.game_theirs_late, who);
        }
        if (game.isMarked()) {
            return mine ? context.getString(R.string.game_mine_to_judge, left(context, left))
                    : context.getString(R.string.game_theirs_to_judge, who, left(context, left));
        }
        if (game.canMark(game.toMove(), now)) {
            return mine ? context.getString(R.string.game_mine_to_mark, left(context, left))
                    : context.getString(R.string.game_theirs_to_mark, who, left(context, left));
        }
        return mine ? context.getString(R.string.game_mine_to_move, left(context, left))
                : context.getString(R.string.game_theirs_to_move, who, left(context, left));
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

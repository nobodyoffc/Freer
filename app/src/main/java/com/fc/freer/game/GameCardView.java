package com.fc.freer.game;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.data.fcData.MessageStatus;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.manager.FidManager;

/**
 * A game's card in a Square's or Room's chat (GAME_SPEC §2), one per game. It follows
 * the game by itself for as long as it is on screen.
 */
public class GameCardView extends LinearLayout implements GameBoard.Listener {

    private TextView title, status, blackName, whiteName, blackSupport, whiteSupport;
    private ImageView blackFace, whiteFace;
    private SupportersView blackFans, whiteFans;
    private View players;
    private GomokuBoardView boardView;
    private Button open;

    private ImMessage message;
    private String me, chat, targetId, gameId;
    private ImType type;
    private final Runnable tick = this::tick;

    public GameCardView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        title = findViewById(R.id.game_card_title);
        status = findViewById(R.id.game_card_status);
        players = findViewById(R.id.game_card_players);
        blackFace = findViewById(R.id.game_card_black_face);
        blackName = findViewById(R.id.game_card_black_name);
        blackSupport = findViewById(R.id.game_card_black_support);
        whiteFace = findViewById(R.id.game_card_white_face);
        whiteName = findViewById(R.id.game_card_white_name);
        whiteSupport = findViewById(R.id.game_card_white_support);
        blackFans = findViewById(R.id.game_card_black_fans);
        whiteFans = findViewById(R.id.game_card_white_fans);
        boardView = findViewById(R.id.game_card_board);
        open = findViewById(R.id.game_card_open);
    }

    /** @param challenge the GAME message that opened the game */
    public void bind(ImMessage challenge, String liveFid) {
        message = challenge;
        me = liveFid;
        type = challenge.getType();
        targetId = challenge.getTargetId();
        chat = GameBoard.chatKey(type, targetId);
        GameContent c = GameContent.parse(challenge.getContent());
        gameId = c == null ? null : c.gameId;
        refresh();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        GameBoard board = board();
        if (board != null) board.addListener(this);
        tick();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        GameBoard board = board();
        if (board != null) board.removeListener(this);
        removeCallbacks(tick);
    }

    /** The countdown. */
    private void tick() {
        removeCallbacks(tick);
        refresh();
        postDelayed(tick, 1000);
    }

    @Override
    public void onGameChanged(String chat, String gameId) {
        if (chat.equals(this.chat) && gameId.equals(this.gameId)) refresh();
    }

    private static ImManager im() {
        FidManager fids = FidManager.getInstance();
        return fids == null ? null : fids.getImManager();
    }

    private static GameBoard board() {
        ImManager im = im();
        return im == null ? null : im.getGameBoard();
    }

    private void refresh() {
        ImManager im = im();
        GameBoard board = board();
        if (message == null || getVisibility() != VISIBLE || board == null) return;
        SquareGames.Game game = gameId == null ? null : board.game(chat, gameId);
        long now = board.dockTime(chat, System.currentTimeMillis());
        title.setText(GameText.title(getContext(), game));

        if (game == null) {
            // Ours before the DOCK has returned it, or one whose record is not here.
            boolean sending = gameId != null && board.pending(gameId) != null
                    || message.isOutgoing(me) && message.getStatus() == MessageStatus.PENDING;
            players.setVisibility(GONE);
            boardView.setVisibility(GONE);
            open.setVisibility(GONE);
            status.setText(sending ? getContext().getString(R.string.game_sending)
                    : message.getStatus() == MessageStatus.FAILED ? getContext().getString(R.string.game_not_sent)
                    : GameText.status(getContext(), null, me, now));
            setOnClickListener(null);
            setClickable(false);
            return;
        }

        status.setText(GameText.status(getContext(), game, me, now));
        boolean started = game.black() != null;
        players.setVisibility(started ? VISIBLE : GONE);
        boardView.setVisibility(started ? VISIBLE : GONE);
        if (started) {
            GameText.bindPlayer(blackFace, blackName, game.black(), me);
            GameText.bindPlayer(whiteFace, whiteName, game.white(), me);
            support(blackSupport, blackFans, game.supporters(GameContent.Side.BLACK));
            support(whiteSupport, whiteFans, game.supporters(GameContent.Side.WHITE));
            boardView.setMoves(game.moves());
        }

        SquareGames.Status s = game.statusAt(now);
        boolean canOpen = started || s == SquareGames.Status.OPEN;
        boolean canAccept = game.canAccept(me, now) && GameActions.canPlayIn(im, type, targetId);
        open.setVisibility(canOpen ? VISIBLE : GONE);
        open.setText(canAccept ? R.string.game_accept : R.string.game_watch);
        open.setOnClickListener(v -> {
            if (canAccept && board.pending(gameId) == null) {
                GameActions.send(getContext(), im, type, targetId, GameContent.accept(gameId));
            }
            GameActions.open(getContext(), type, targetId, gameId);
        });
        if (canOpen) {
            setOnClickListener(v -> GameActions.open(getContext(), type, targetId, gameId));
        } else {
            setOnClickListener(null);
            setClickable(false);
        }
    }

    private static void support(TextView view, SupportersView faces, java.util.Set<String> fids) {
        view.setText("♥ " + fids.size());
        view.setVisibility(fids.isEmpty() ? GONE : VISIBLE);
        faces.setSupporters(fids);
    }
}

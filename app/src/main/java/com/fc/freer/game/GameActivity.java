package com.fc.freer.game;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fc.fc_ajdk.data.fcData.ContentType;
import com.fc.fc_ajdk.data.fcData.Conversation;
import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.Gomoku;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.im.adapter.MessageAdapter;
import com.fc.freer.manager.FidManager;
import com.fc.freer.utils.DialogUtils;
import com.fc.freer.utils.SessionGuard;
import com.fc.freer.utils.ToastUtils;
import com.fc.freer.utils.ToolbarUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * One game with its Square's or Room's chat under it (GAME_SPEC §2): the players
 * play, everyone else watches, supports a side and talks.
 */
public class GameActivity extends AppCompatActivity implements GameBoard.Listener, ImManager.ImListener {

    public static final String EXTRA_GAME_ID = "game_id";

    private static final int CHAT_ROWS = 50;

    private ImType type;
    /** The chat, and its name on the board. */
    private String targetId, chatKey, gameId, me;
    private ImManager im;
    private GameBoard board;

    private TextView status, blackName, whiteName;
    private ImageView blackFace, whiteFace;
    private TextView blackSupport, whiteSupport;
    private SupportersView blackFans, whiteFans;
    private View players;
    private GomokuBoardView boardView;
    private SeekBar replay;
    private Button accept, cancel, place, claim, resign, rematch;
    private RecyclerView chat;
    private EditText input;

    private final List<ImMessage> messages = new ArrayList<>();
    private MessageAdapter chatAdapter;

    /** The point tapped but not yet placed: there is no undo, so a stone takes a second tap. */
    private String chosen;
    /** Once over: how many moves the slider shows. */
    private int replayTo = -1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionGuard.ensureSession(this)) return;
        setContentView(R.layout.activity_game);
        ToolbarUtils.setupToolbar(this, getString(R.string.game_gomoku));

        type = GameActions.typeFrom(getIntent());
        targetId = getIntent().getStringExtra(GameActions.EXTRA_CHAT_ID);
        gameId = getIntent().getStringExtra(EXTRA_GAME_ID);
        FidManager fids = FidManager.getInstance();
        im = fids == null ? null : fids.getImManager();
        board = im == null ? null : im.getGameBoard();
        if (type == null || targetId == null || gameId == null || board == null) {
            finish();
            return;
        }
        chatKey = GameBoard.chatKey(type, targetId);
        me = im.getLiveFid();
        bindViews();
        loadChat();
    }

    private void bindViews() {
        status = findViewById(R.id.game_status);
        players = findViewById(R.id.game_players);
        blackFace = findViewById(R.id.game_black_face);
        blackName = findViewById(R.id.game_black_name);
        blackSupport = findViewById(R.id.game_black_support);
        whiteFace = findViewById(R.id.game_white_face);
        whiteName = findViewById(R.id.game_white_name);
        whiteSupport = findViewById(R.id.game_white_support);
        blackFans = findViewById(R.id.game_black_fans);
        whiteFans = findViewById(R.id.game_white_fans);
        boardView = findViewById(R.id.game_board);
        replay = findViewById(R.id.game_replay);
        accept = findViewById(R.id.game_accept);
        cancel = findViewById(R.id.game_cancel);
        place = findViewById(R.id.game_place);
        claim = findViewById(R.id.game_claim);
        resign = findViewById(R.id.game_resign);
        rematch = findViewById(R.id.game_rematch);
        chat = findViewById(R.id.game_chat);
        input = findViewById(R.id.game_input);
        ImageButton send = findViewById(R.id.game_send);

        ((TextView) findViewById(R.id.game_square_name)).setText(GameActions.chatName(im, type, targetId));

        accept.setOnClickListener(v -> act(GameContent.accept(gameId)));
        cancel.setOnClickListener(v -> act(GameContent.cancel(gameId)));
        place.setOnClickListener(v -> placeChosen());
        claim.setOnClickListener(v -> {
            SquareGames.Game game = board.game(chatKey, gameId);
            if (game != null) act(GameContent.claim(gameId, Gomoku.count(game.moves())));
        });
        resign.setOnClickListener(v -> DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(R.string.game_resign_confirm)
                .setPositiveButton(R.string.game_resign, (d, w) -> act(GameContent.resign(gameId)))
                .setNegativeButton(R.string.cancel, null)));
        rematch.setOnClickListener(v -> offerRematch());
        blackSupport.setOnClickListener(v -> act(GameContent.support(gameId, GameContent.Side.BLACK)));
        whiteSupport.setOnClickListener(v -> act(GameContent.support(gameId, GameContent.Side.WHITE)));
        boardView.setOnPointListener(this::onPoint);
        replay.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                replayTo = progress;
                refresh();
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });

        LinearLayoutManager layout = new LinearLayoutManager(this);
        layout.setStackFromEnd(true);
        chat.setLayoutManager(layout);
        chatAdapter = new MessageAdapter(messages, me, type, new QuietChat());
        chat.setAdapter(chatAdapter);
        send.setOnClickListener(v -> say());
        boolean member = GameActions.isMember(im, type, targetId);
        // The row itself stays: it also holds Back.
        input.setVisibility(member ? View.VISIBLE : View.GONE);
        send.setVisibility(member ? View.VISIBLE : View.GONE);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());

        GameScreenFit.attach(findViewById(R.id.game_root));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (board == null || boardView == null) return;
        board.addListener(this);
        im.addListener(this);
        im.setActiveChatDock(type, targetId);
        loadChat();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
        if (board == null || boardView == null) return;
        board.removeListener(this);
        im.removeListener(this);
        im.clearActiveChatDock();
    }

    // ---- the game ----

    @Override
    public void onGameChanged(String chat, String gameId) {
        if (chat.equals(chatKey) && gameId.equals(this.gameId)) refresh();
    }

    private long dockNow() {
        return board.dockTime(chatKey, System.currentTimeMillis());
    }

    private boolean act(String json) {
        boolean sent = GameActions.send(this, im, type, targetId, json);
        refresh();
        return sent;
    }

    private void onPoint(String point) {
        SquareGames.Game game = board.game(chatKey, gameId);
        if (game == null || board.pending(gameId) != null || !mayPlay()
                || game.movesWith(me, point, dockNow()) == null) {
            return;
        }
        if (point.equals(chosen)) {
            placeChosen();
            return;
        }
        chosen = point;
        refresh();
    }

    private void placeChosen() {
        SquareGames.Game game = board.game(chatKey, gameId);
        String moves = game == null || chosen == null ? null : game.movesWith(me, chosen, dockNow());
        if (moves == null) return;
        chosen = null;
        act(GameContent.move(gameId, moves));
    }

    private void offerRematch() {
        SquareGames.Game game = board.game(chatKey, gameId);
        if (game == null || !game.isPlayer(me) || game.blackInRematch() == null) return;
        String other = me.equals(game.black()) ? game.white() : game.black();
        String next = GameContent.newGameId(me);
        if (GameActions.send(this, im, type, targetId, GameContent.challenge(next, game.clock, other,
                me.equals(game.blackInRematch()) ? GameContent.BlackIs.CHALLENGER : GameContent.BlackIs.ACCEPTER))) {
            GameActions.open(this, type, targetId, next);
            finish();
        }
    }

    private boolean mayPlay() {
        return GameActions.canPlayIn(im, type, targetId);
    }

    private void refresh() {
        if (isFinishing() || boardView == null) return;
        SquareGames.Game game = board.game(chatKey, gameId);
        GameBoard.Pending sending = board.pending(gameId);
        long now = dockNow();
        boolean idle = sending == null;
        boolean may = mayPlay();
        SquareGames.Status s = game == null ? null : game.statusAt(now);
        boolean playing = s == SquareGames.Status.PLAYING;
        boolean over = s == SquareGames.Status.ENDED || s == SquareGames.Status.ABANDONED;

        if (getSupportActionBar() != null) getSupportActionBar().setTitle(GameText.title(this, game));
        String line = sending != null && sending.content().op != GameContent.Op.SUPPORT
                ? getString(R.string.game_sending) : GameText.status(this, game, me, now);
        status.setText(board.isUnsent(gameId) ? getString(R.string.game_unsent) + "\n" + line : line);

        boolean started = game != null && game.black() != null;
        players.setVisibility(started ? View.VISIBLE : View.GONE);
        if (started) {
            GameText.bindPlayer(blackFace, blackName, game.black(), me);
            GameText.bindPlayer(whiteFace, whiteName, game.white(), me);
            boolean canSupport = may && idle && game.canSupport(me, now);
            support(blackSupport, blackFans, game, GameContent.Side.BLACK, canSupport);
            support(whiteSupport, whiteFans, game, GameContent.Side.WHITE, canSupport);
        }

        String moves = game == null ? "" : game.moves();
        int count = Gomoku.count(moves);
        replay.setVisibility(over && count > 0 ? View.VISIBLE : View.GONE);
        if (over) {
            if (replayTo < 0 || replayTo > count) replayTo = count;
            replay.setMax(count);
            replay.setProgress(replayTo);
            boardView.setMoves(moves.substring(0, 2 * replayTo));
        } else {
            boardView.setMoves(moves);
        }

        boolean myTurn = playing && idle && may && me.equals(game.toMove());
        if (chosen != null && (!myTurn || game.movesWith(me, chosen, now) == null)) chosen = null;
        String onItsWay = sending != null && sending.content().op == GameContent.Op.MOVE ? sending.content().moves : null;
        if (onItsWay != null && onItsWay.length() == moves.length() + 2) {
            boardView.setGhost(onItsWay.substring(moves.length()), false);
        } else {
            boardView.setGhost(chosen, true);
        }

        show(accept, may && idle && game != null && game.canAccept(me, now));
        show(cancel, may && idle && s == SquareGames.Status.OPEN && me.equals(game.challenger));
        show(place, myTurn);
        place.setEnabled(chosen != null);
        place.setText(chosen != null ? R.string.game_place : R.string.game_tap_to_place);
        show(claim, playing && idle && may && game.canClaim(me, now - GameText.CLAIM_MARGIN_MS));
        show(resign, playing && idle && may && game.isPlayer(me));
        show(rematch, may && s == SquareGames.Status.ENDED && game.isPlayer(me));
    }

    private void support(TextView view, SupportersView faces, SquareGames.Game game, GameContent.Side side, boolean enabled) {
        java.util.Set<String> fids = game.supporters(side);
        boolean mine = fids.contains(me);
        faces.setSupporters(fids);
        view.setText(getString(mine ? R.string.game_supporting : R.string.game_support, fids.size()));
        view.setEnabled(enabled && !mine);
        view.setTextColor(getColor(mine ? R.color.game_mark : enabled ? R.color.accent : R.color.hint));
    }

    private static void show(View view, boolean shown) {
        view.setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    // ---- the chat ----

    private static boolean isTalk(ImMessage m) {
        return m.getContentType() != ContentType.GAME;
    }

    private void loadChat() {
        if (chatAdapter == null) return;
        messages.clear();
        for (ImMessage m : im.getMessages(type, targetId, CHAT_ROWS, null, null)) {
            if (isTalk(m)) messages.add(0, m);
        }
        chatAdapter.notifyDataSetChanged();
        chat.scrollToPosition(Math.max(0, messages.size() - 1));
        im.markConversationAsRead(type, targetId);
    }

    private void say() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        ImMessage message = ImMessage.createText(type, me, targetId, text);
        input.setText("");
        im.send(message);
        append(message);
    }

    private void append(ImMessage message) {
        if (message.getId() != null && chatAdapter.positionOf(message.getId()) >= 0) return;
        messages.add(message);
        chatAdapter.notifyItemInserted(messages.size() - 1);
        chat.scrollToPosition(messages.size() - 1);
    }

    @Override
    public void onMessageReceived(ImMessage message) {
        if (message.getType() != type || !targetId.equals(message.getTargetId())
                || me.equals(message.getSenderId())) {
            return;
        }
        runOnUiThread(() -> {
            if (isTalk(message)) append(message);
            im.markConversationAsRead(type, targetId);
        });
    }

    @Override
    public void onMessageSent(ImMessage message) {
        runOnUiThread(() -> {
            int at = chatAdapter.positionOf(message.getId());
            if (at < 0) return;
            messages.set(at, message);
            chatAdapter.notifyItemChanged(at);
        });
    }

    @Override
    public void onMessageAmended(ImMessage original) {
        onMessageSent(original);
    }

    /** A Room's key came: what it opens can be read here too. */
    @Override
    public void onMessagesRedecrypted(String entityId, List<ImMessage> opened) {
        if (targetId.equals(entityId)) runOnUiThread(this::loadChat);
    }

    @Override public void onConversationUpdated(Conversation conversation) {}

    @Override public void onPresenceChanged(String fid, boolean online) {}

    @Override
    public void onError(String error) {
        runOnUiThread(() -> ToastUtils.makeText(this, error));
    }

    /** The chat here is for reading and talking; files, menus and the rest are on the chat's own page. */
    private static final class QuietChat implements MessageAdapter.MessageInteractionListener {
        @Override public void onSpeakerAvatarClick(String fid) {}
        @Override public void onSpeakerNameClick(String fid) {}
        @Override public void onSpeakerNameLongClick(String fid) {}
        @Override public void onOpenHat(Hat hat) {}
        @Override public void onDownloadHat(Hat hat) {}
        @Override public void onMessageLongPress(ImMessage message, View anchorView) {}
        @Override public void onAskForSymkey(ImMessage message, long version) {}
    }
}

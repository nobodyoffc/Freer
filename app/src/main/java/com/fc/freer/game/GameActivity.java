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
import com.fc.fc_ajdk.game.Chess;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.Go;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * One game with its Square's or Room's chat under it (GAME_SPEC §2): the players
 * play, everyone else watches, supports a side and talks.
 */
public class GameActivity extends AppCompatActivity implements GameBoard.Listener, ImManager.ImListener {

    public static final String EXTRA_GAME_ID = "game_id";

    private static final int CHAT_ROWS = 50;
    private static final long RESULT_FRESH_MS = 24 * 3_600_000L;
    /** The ends shown since the app started, by user and game. */
    private static final Set<String> RESULTS_SHOWN = new HashSet<>();

    private ImType type;
    /** The chat, and its name on the board. */
    private String targetId, chatKey, gameId, me;
    private ImManager im;
    private GameBoard board;

    private TextView status, firstName, secondName;
    private ImageView firstFace, secondFace;
    private TextView firstSupport, secondSupport;
    private SupportersView firstFans, secondFans;
    private View players;
    private GameBoardView boardView;
    private SeekBar replay;
    private Button accept, cancel, place, claim, draw, decline, pass, goOn, dispute, resign, rematch;
    private RecyclerView chat;
    private EditText input;

    private final List<ImMessage> messages = new ArrayList<>();
    private MessageAdapter chatAdapter;

    /** Whether the game was still going on while this screen was open. */
    private boolean sawPlaying;
    private final MovePicker picker = new MovePicker();
    /** Go: the stones marked dead so far, and the moves they were marked after. */
    private String dead = "", deadAt = "";
    /** Go: the moves after which the user would rather play on than mark, or null. */
    private String playOnAt;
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
        ToolbarUtils.setupToolbar(this, getString(R.string.game_unknown));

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
        firstFace = findViewById(R.id.game_first_face);
        firstName = findViewById(R.id.game_first_name);
        firstSupport = findViewById(R.id.game_first_support);
        secondFace = findViewById(R.id.game_second_face);
        secondName = findViewById(R.id.game_second_name);
        secondSupport = findViewById(R.id.game_second_support);
        firstFans = findViewById(R.id.game_first_fans);
        secondFans = findViewById(R.id.game_second_fans);
        boardView = findViewById(R.id.game_board);
        replay = findViewById(R.id.game_replay);
        accept = findViewById(R.id.game_accept);
        cancel = findViewById(R.id.game_cancel);
        place = findViewById(R.id.game_place);
        claim = findViewById(R.id.game_claim);
        draw = findViewById(R.id.game_draw);
        decline = findViewById(R.id.game_decline);
        pass = findViewById(R.id.game_pass);
        goOn = findViewById(R.id.game_go_on);
        dispute = findViewById(R.id.game_dispute);
        resign = findViewById(R.id.game_resign);
        rematch = findViewById(R.id.game_rematch);
        chat = findViewById(R.id.game_chat);
        input = findViewById(R.id.game_input);
        ImageButton send = findViewById(R.id.game_send);

        ((TextView) findViewById(R.id.game_square_name)).setText(GameActions.chatName(im, type, targetId));

        accept.setOnClickListener(v -> act(k -> GameContent.accept(k, gameId)));
        cancel.setOnClickListener(v -> act(k -> GameContent.cancel(k, gameId)));
        place.setOnClickListener(v -> onPlace());
        claim.setOnClickListener(v -> {
            SquareGames.Game game = board.game(chatKey, gameId);
            if (game != null) act(GameContent.claim(game.kind, gameId, game.moveCount()));
        });
        draw.setOnClickListener(v -> draw());
        pass.setOnClickListener(v -> pass());
        goOn.setOnClickListener(v -> {
            SquareGames.Game game = board.game(chatKey, gameId);
            if (game == null) return;
            playOnAt = game.moves().equals(playOnAt) ? null : game.moves();
            picker.clear();
            refresh();
        });
        dispute.setOnClickListener(v -> {
            SquareGames.Game game = board.game(chatKey, gameId);
            if (game != null) act(GameContent.judge(game.kind, gameId, game.moveCount(), false));
        });
        decline.setOnClickListener(v -> {
            SquareGames.Game game = board.game(chatKey, gameId);
            if (game != null) act(GameContent.decline(game.kind, gameId, game.moveCount()));
        });
        resign.setOnClickListener(v -> DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(R.string.game_resign_confirm)
                .setPositiveButton(R.string.game_resign, (d, w) -> act(k -> GameContent.resign(k, gameId)))
                .setNegativeButton(R.string.cancel, null)));
        rematch.setOnClickListener(v -> offerRematch());
        firstSupport.setOnClickListener(v -> act(k -> GameContent.support(k, gameId, GameContent.Side.FIRST)));
        secondSupport.setOnClickListener(v -> act(k -> GameContent.support(k, gameId, GameContent.Side.SECOND)));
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
        if (game == null || board.pending(gameId) != null || !mayPlay() || !me.equals(game.toMove())) return;
        if (game.isMarked()) return;
        if (isMarking(game)) {
            dead = game.kind.go().toggle(game.moves(), dead, point);
            refresh();
            return;
        }
        if (game.kind.go() != null && game.kind.go().position(game.moves()).stoneAt(point) == null
                && game.movesWith(me, point, dockNow()) == null) {
            ToastUtils.makeText(this, R.string.game_go_not_there);
        }
        switch (picker.tap(game, me, point, dockNow())) {
            case MAKE -> placeChosen();
            case PROMOTE -> askPromotion();
            case MARKED -> refresh();
        }
    }

    /** Until a move is chosen, the button says what to do next, and a tap on it shows where. */
    private void onPlace() {
        SquareGames.Game game = board.game(chatKey, gameId);
        if (game != null && isMarking(game)) {
            act(GameContent.mark(game.kind, gameId, game.moveCount(), dead));
            return;
        }
        if (game != null && game.canJudge(me, dockNow())) {
            agree(game);
            return;
        }
        if (picker.chosen() != null) {
            placeChosen();
            return;
        }
        picker.hint();
        ToastUtils.makeText(this, picker.picked() == null ? R.string.game_hint_piece : R.string.game_hint_square);
        refresh();
    }

    private void askPromotion() {
        CharSequence[] names = {getString(R.string.game_queen), getString(R.string.game_rook),
                getString(R.string.game_bishop), getString(R.string.game_knight)};
        DialogUtils.show(new AlertDialog.Builder(this)
                .setTitle(R.string.game_promote)
                .setItems(names, (d, which) -> {
                    picker.promote(Chess.PROMOTIONS.charAt(which));
                    refresh();
                }));
    }

    private void placeChosen() {
        SquareGames.Game game = board.game(chatKey, gameId);
        String moves = game == null || picker.chosen() == null ? null : game.movesWith(me, picker.chosen(), dockNow());
        if (moves == null) return;
        picker.clear();
        act(GameContent.move(game.kind, gameId, moves));
    }

    /** Go: whether taps on the board mark dead stones now. */
    private boolean isMarking(SquareGames.Game game) {
        if (!game.canMark(me, dockNow()) || game.moves().equals(playOnAt)) return false;
        if (!deadAt.equals(game.moves())) {
            dead = "";
            deadAt = game.moves();
        }
        return true;
    }

    private void agree(SquareGames.Game game) {
        String json = GameContent.judge(game.kind, gameId, game.moveCount(), true);
        DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(getString(R.string.game_go_agree_confirm,
                        GameText.count(this, game.kind.go().position(game.moves()).score(game.dead()))))
                .setPositiveButton(R.string.game_go_agree, (d, w) -> act(json))
                .setNegativeButton(R.string.cancel, null));
    }

    private void pass() {
        SquareGames.Game game = board.game(chatKey, gameId);
        String moves = game == null ? null : game.movesWith(me, Go.PASS, dockNow());
        if (moves == null) return;
        Go.Position after = game.kind.go().position(moves);
        // A result now means that this pass ends the game.
        int words = game.kind.rules.result(moves) != null ? R.string.game_go_pass_ends
                : after.isPause() ? R.string.game_go_pass_pauses : R.string.game_go_pass_confirm;
        DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(words)
                .setPositiveButton(R.string.game_go_pass, (d, w) -> {
                    picker.clear();
                    act(GameContent.move(game.kind, gameId, moves));
                })
                .setNegativeButton(R.string.cancel, null));
    }

    /** Offer a draw, or agree to the one offered. */
    private void draw() {
        SquareGames.Game game = board.game(chatKey, gameId);
        if (game == null) return;
        boolean agree = game.drawOfferedBy() != null;
        String json = GameContent.draw(game.kind, gameId, game.moveCount());
        DialogUtils.show(new AlertDialog.Builder(this)
                .setMessage(agree ? R.string.game_agree_draw_confirm : R.string.game_offer_draw_confirm)
                .setPositiveButton(agree ? R.string.game_agree_draw : R.string.game_offer_draw, (d, w) -> act(json))
                .setNegativeButton(R.string.cancel, null));
    }

    /** Send something of this game's; nothing while the game is not here. */
    private void act(Function<GameKind, String> content) {
        SquareGames.Game game = board.game(chatKey, gameId);
        if (game != null && game.kind != null) act(content.apply(game.kind));
    }

    private void offerRematch() {
        SquareGames.Game game = board.game(chatKey, gameId);
        if (game == null || !game.isPlayer(me) || game.firstInRematch() == null) return;
        String other = me.equals(game.first()) ? game.second() : game.first();
        String next = GameContent.newGameId(me);
        if (GameActions.send(this, im, type, targetId, GameContent.challenge(game.kind, next, game.clock, other,
                me.equals(game.firstInRematch()) ? GameContent.FirstIs.CHALLENGER : GameContent.FirstIs.ACCEPTER))) {
            GameActions.open(this, type, targetId, next);
            finish();
        }
    }

    /** The end, once: as it happens, or to a player who was away when it did. */
    private void showResult(SquareGames.Game game, boolean playing, boolean ended, long now) {
        sawPlaying |= playing;
        if (!ended || !(sawPlaying || game.isPlayer(me) && now - game.lastTime() < RESULT_FRESH_MS)
                || !RESULTS_SHOWN.add(me + "|" + gameId)) {
            return;
        }
        new GameResultView(this, game, me).showOver(findViewById(android.R.id.content));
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

        if (getSupportActionBar() != null) getSupportActionBar().setTitle(GameText.title(this, game, sending == null ? null : sending.content().kind));
        String line = sending != null && sending.content().op != GameContent.Op.SUPPORT
                ? getString(R.string.game_sending) : GameText.status(this, game, me, now);
        GameText.showStatus(status, game, board.isUnsent(gameId) ? getString(R.string.game_unsent) + "\n" + line : line,
                me, R.color.text);
        boolean marking = playing && idle && may && isMarking(game);
        boolean judging = playing && idle && may && game.canJudge(me, now);
        if (marking) status.append("\n" + GameText.count(this, game.kind.go().position(game.moves()).score(dead)));
        showResult(game, playing, s == SquareGames.Status.ENDED, now);

        boolean started = game != null && game.first() != null;
        players.setVisibility(started ? View.VISIBLE : View.GONE);
        if (started) {
            GameText.bindColours(findViewById(R.id.game_first_dot), findViewById(R.id.game_second_dot), game.kind);
            GameText.bindPlayer(firstFace, firstName, game.first(), me);
            GameText.bindPlayer(secondFace, secondName, game.second(), me);
            boolean canSupport = may && idle && game.canSupport(me, now);
            support(firstSupport, firstFans, game, GameContent.Side.FIRST, canSupport);
            support(secondSupport, secondFans, game, GameContent.Side.SECOND, canSupport);
        }

        String moves = game == null ? "" : game.moves();
        GameKind kind = game != null && game.kind != null ? game.kind
                : sending != null && sending.content().kind != null ? sending.content().kind : GameKind.GOMOKU;
        boolean flipped = started && me.equals(game.second());
        int count = kind.rules.count(moves);
        replay.setVisibility(over && count > 0 ? View.VISIBLE : View.GONE);
        if (over) {
            if (replayTo < 0 || replayTo > count) replayTo = count;
            replay.setMax(count);
            replay.setProgress(replayTo);
            boardView.show(kind, kind.rules.first(moves, replayTo), flipped);
        } else {
            boardView.show(kind, moves, flipped);
        }

        boardView.setCount(game == null || over && replayTo < count ? null : marking ? dead : GameText.counted(game));

        boolean myTurn = playing && idle && may && me.equals(game.toMove()) && !marking && !judging;
        picker.keepValid(game, me, myTurn, now);
        String onItsWay = sending != null && sending.content().op == GameContent.Op.MOVE ? sending.content().moves : null;
        boardView.setSelected(picker.picked(), picker.targets(game));
        if (onItsWay != null && onItsWay.startsWith(moves) && kind.rules.count(onItsWay) == count + 1) {
            boardView.setGhost(onItsWay.substring(moves.length()), false);
        } else {
            boardView.setGhost(picker.chosen(), true);
        }

        show(accept, may && idle && game != null && game.canAccept(me, now));
        show(cancel, may && idle && s == SquareGames.Status.OPEN && me.equals(game.challenger));
        show(place, myTurn || marking || judging);
        show(pass, myTurn && kind.go() != null);
        show(goOn, playing && idle && may && game.canMark(me, now));
        goOn.setText(marking ? R.string.game_go_play_on : R.string.game_go_mark);
        show(dispute, judging);
        boolean pieces = kind.pieces() != null;
        place.setEnabled(picker.chosen() != null || pieces);
        // Buttons look the same when disabled, so a mere prompt is faded.
        place.setAlpha(picker.chosen() != null ? 1f : 0.5f);
        place.setText(picker.chosen() != null ? pieces ? R.string.game_move_it : R.string.game_place
                : !pieces ? R.string.game_tap_to_place
                : picker.picked() != null ? R.string.game_tap_square : R.string.game_tap_to_move);
        if (marking || judging) {
            place.setEnabled(true);
            place.setAlpha(1f);
            place.setText(marking ? R.string.game_go_marked : R.string.game_go_agree);
        }
        show(claim, playing && idle && may && game.canClaim(me, now - GameText.CLAIM_MARGIN_MS));
        show(draw, playing && idle && may && game.canDraw(me, now));
        draw.setText(playing && game.drawOfferedBy() != null ? R.string.game_agree_draw : R.string.game_offer_draw);
        show(decline, idle && may && game != null && game.canDecline(me, now));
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

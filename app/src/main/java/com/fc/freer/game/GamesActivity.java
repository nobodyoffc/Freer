package com.fc.freer.game;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.utils.SessionGuard;
import com.fc.freer.utils.ToolbarUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** A Square's or Room's games: start one, or go to one being played there (GAME_SPEC §2). */
public class GamesActivity extends AppCompatActivity implements GameBoard.Listener {

    private ImType type;
    /** The chat, and its name on the board. */
    private String targetId, chat, me;
    private ImManager im;
    private GameBoard board;
    private LinearLayout running;
    /** The games listed now, so that a tick only rewrites their words. */
    private List<String> listed = List.of();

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
        setContentView(R.layout.activity_games);
        ToolbarUtils.setupToolbar(this, getString(R.string.game_games));

        type = GameActions.typeFrom(getIntent());
        targetId = getIntent().getStringExtra(GameActions.EXTRA_CHAT_ID);
        FidManager fids = FidManager.getInstance();
        im = fids == null ? null : fids.getImManager();
        board = im == null ? null : im.getGameBoard();
        if (type == null || targetId == null || board == null) {
            finish();
            return;
        }
        chat = GameBoard.chatKey(type, targetId);
        me = im.getLiveFid();
        running = findViewById(R.id.games_running);
        ((TextView) findViewById(R.id.games_running_title)).setText(
                getString(R.string.game_running_in, GameActions.chatName(im, type, targetId)));
        LinearLayout games = findViewById(R.id.games_start);
        for (GameKind kind : GameKind.values()) {
            View entry = getLayoutInflater().inflate(R.layout.item_game_start, games, false);
            ((TextView) entry.findViewById(R.id.game_start_name)).setText(GameText.gameName(this, kind));
            ((TextView) entry.findViewById(R.id.game_start_about)).setText(switch (kind) {
                case GOMOKU -> R.string.game_gomoku_about;
                case CHESS -> R.string.game_chess_about;
                case XIANGQI -> R.string.game_xiangqi_about;
                case GO9 -> R.string.game_go9_about;
                case GO19 -> R.string.game_go19_about;
            });
            entry.findViewById(R.id.game_start_live).setOnClickListener(v -> start(kind, GameContent.Clock.LIVE));
            entry.findViewById(R.id.game_start_slow).setOnClickListener(v -> start(kind, GameContent.Clock.SLOW));
            games.addView(entry);
        }
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (running == null) return;
        board.addListener(this);
        im.setActiveChatDock(type, targetId);
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
        if (running == null) return;
        board.removeListener(this);
        im.clearActiveChatDock();
    }

    @Override
    public void onGameChanged(String chat, String gameId) {
        if (chat.equals(this.chat)) refresh();
    }

    /** Post the challenge and go back to the chat, where its card is. */
    private void start(GameKind kind, GameContent.Clock clock) {
        if (GameActions.send(this, im, type, targetId,
                GameContent.challenge(kind, GameContent.newGameId(me), clock, null, null))) {
            finish();
        }
    }

    private void refresh() {
        if (isFinishing()) return;
        findViewById(R.id.games_start).setVisibility(
                GameActions.canPlayIn(im, type, targetId) ? View.VISIBLE : View.GONE);
        long device = System.currentTimeMillis();
        long now = board.dockTime(chat, device);
        List<SquareGames.Game> games = board.running(chat, device);
        findViewById(R.id.games_none).setVisibility(games.isEmpty() ? View.VISIBLE : View.GONE);

        List<String> ids = new ArrayList<>();
        for (SquareGames.Game game : games) ids.add(game.id);
        if (!ids.equals(listed)) {
            running.removeAllViews();
            for (String id : ids) running.addView(row(id));
            listed = ids;
            lookUpNames(games);
        }
        for (int i = 0; i < games.size(); i++) {
            ((TextView) running.getChildAt(i)).setText(words(games.get(i), now));
        }
    }

    private String words(SquareGames.Game game, long now) {
        String title = GameText.title(this, game, null);
        if (game.first() != null) {
            title += "\n" + GameText.name(this, game.first(), me) + " " + getString(R.string.game_vs) + " "
                    + GameText.name(this, game.second(), me);
        }
        return title + "\n" + GameText.status(this, game, me, now);
    }

    private TextView row(String gameId) {
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        TextView row = new TextView(this);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        row.setTextColor(getColor(R.color.text));
        row.setLineSpacing(0, 1.15f);
        row.setPadding(pad, pad, pad, pad);
        row.setBackgroundResource(R.drawable.container_outline);
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_chevron_right, 0);
        // The icon is plain black, which is lost on a dark page.
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(row,
                android.content.res.ColorStateList.valueOf(getColor(R.color.hint)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad / 2;
        row.setLayoutParams(lp);
        row.setOnClickListener(v -> GameActions.open(this, type, targetId, gameId));
        return row;
    }

    /** The next tick shows what is found. */
    private static void lookUpNames(List<SquareGames.Game> games) {
        Set<String> fids = new LinkedHashSet<>();
        for (SquareGames.Game game : games) {
            fids.add(game.challenger);
            if (game.first() != null) {
                fids.add(game.first());
                fids.add(game.second());
            }
            if (game.to != null) fids.add(game.to);
        }
        GameText.lookUp(fids);
    }
}

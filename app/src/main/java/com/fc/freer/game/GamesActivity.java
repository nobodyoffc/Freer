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
import com.fc.fc_ajdk.data.feipData.Square;
import com.fc.fc_ajdk.game.GameContent;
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

/** A Square's games: start one, or go to one being played there (GAME_SPEC §2). */
public class GamesActivity extends AppCompatActivity implements GameBoard.Listener {

    public static final String EXTRA_SQUARE_ID = "square_id";

    private String squareId, me;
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

        squareId = getIntent().getStringExtra(EXTRA_SQUARE_ID);
        FidManager fids = FidManager.getInstance();
        im = fids == null ? null : fids.getImManager();
        board = im == null ? null : im.getGameBoard();
        if (squareId == null || board == null) {
            finish();
            return;
        }
        me = im.getLiveFid();
        running = findViewById(R.id.games_running);
        Square square = im.getSquare(squareId);
        String name = square == null ? null : square.getName();
        ((TextView) findViewById(R.id.games_running_title)).setText(
                getString(R.string.game_running_in, name == null ? "" : name));
        findViewById(R.id.games_gomoku_live).setOnClickListener(v -> start(GameContent.Clock.LIVE));
        findViewById(R.id.games_gomoku_slow).setOnClickListener(v -> start(GameContent.Clock.SLOW));
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (running == null) return;
        board.addListener(this);
        im.setActiveChatDock(ImType.SQUARE, squareId);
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
    public void onGameChanged(String squareId, String gameId) {
        if (squareId.equals(this.squareId)) refresh();
    }

    /** Post the challenge and go back to the chat, where its card is. */
    private void start(GameContent.Clock clock) {
        if (GameActions.send(this, im, squareId,
                GameContent.challenge(GameContent.newGameId(me), clock, null, null))) {
            finish();
        }
    }

    private void refresh() {
        if (isFinishing()) return;
        findViewById(R.id.games_start).setVisibility(
                GameActions.canPlayIn(im, ImType.SQUARE, squareId) ? View.VISIBLE : View.GONE);
        long device = System.currentTimeMillis();
        long now = board.dockTime(squareId, device);
        List<SquareGames.Game> games = board.running(squareId, device);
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
        String title = GameText.title(this, game);
        if (game.black() != null) {
            title += "\n" + GameText.name(this, game.black(), me) + " " + getString(R.string.game_vs) + " "
                    + GameText.name(this, game.white(), me);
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
        row.setOnClickListener(v -> GameActions.open(this, squareId, gameId));
        return row;
    }

    /** The next tick shows what is found. */
    private static void lookUpNames(List<SquareGames.Game> games) {
        Set<String> fids = new LinkedHashSet<>();
        for (SquareGames.Game game : games) {
            fids.add(game.challenger);
            if (game.black() != null) {
                fids.add(game.black());
                fids.add(game.white());
            }
            if (game.to != null) fids.add(game.to);
        }
        GameText.lookUp(fids);
    }
}

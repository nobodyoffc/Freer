package com.fc.freer.game;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import androidx.test.platform.app.InstrumentationRegistry;

import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.GameKind;
import com.fc.fc_ajdk.game.SquareGames;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Boards as drawn: taps land on the squares named, and pictures to look at are left in the app's files. */
public class GameBoardPicturesTest {

    private static final int W = 900;
    private static final String CHESS = "e2e4e7e5g1f3b8c6f1c4g8f6f3g5d7d5e4d5c6a5";
    private static final String XIANGQI = "h2e2h9g7h0g2i9h9i0h0b9c7c3c4";

    private static GameBoardView board(boolean night, GameKind kind, String moves, boolean flipped) {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Configuration c = new Configuration(app.getResources().getConfiguration());
        c.uiMode = night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        Context themed = app.createConfigurationContext(c);
        GameBoardView v = new GameBoardView(themed);
        v.show(kind, moves, flipped);
        layOut(v);
        return v;
    }

    private static void layOut(View v) {
        v.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
    }

    private static void save(View v, String name) throws Exception {
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        File dir = InstrumentationRegistry.getInstrumentation().getTargetContext().getExternalFilesDir("boards");
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    @Test
    public void pictures() throws Exception {
        for (boolean night : new boolean[]{false, true}) {
            String end = night ? "_night" : "";
            GameBoardView v = board(night, GameKind.CHESS, CHESS, false);
            v.setSelected("c4", GameKind.CHESS.pieces().position(CHESS).targets("c4"));
            save(v, "chess_picked" + end);
            v = board(night, GameKind.CHESS, "f2f3e7e5g2g4d8h4", true);
            save(v, "chess_mate_flipped" + end);
            v = board(night, GameKind.CHESS, CHESS, false);
            v.setSelected("d5", List.of());
            v.setGhost("d5d6", true);
            save(v, "chess_chosen" + end);
            v = board(night, GameKind.XIANGQI, XIANGQI, true);
            v.setSelected("b7", GameKind.XIANGQI.pieces().position(XIANGQI).targets("b7"));
            save(v, "xiangqi_picked_flipped" + end);
            v = board(night, GameKind.XIANGQI, "h2e2h9g7e2e6", false);
            save(v, "xiangqi_check" + end);
            save(board(night, GameKind.GOMOKU, "hhihhiiihjijhkikhl", false), "gomoku" + end);
        }
    }

    @Test
    public void results() throws Exception {
        String a = "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK", b = "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW", id = a + ".00000000000000a1";
        GameKind k = GameKind.CHESS;
        String[][] ends = {{b, GameContent.resign(k, id)}, {a, GameContent.draw(k, id, 0), b, GameContent.draw(k, id, 0)}};
        String[] viewers = {a, b, "FTqiqAyXHnK7uDTXzMap3acvqADK4ZGzts"};
        GameText.Outcome[] outcomes = {GameText.Outcome.WON, GameText.Outcome.LOST, GameText.Outcome.WATCHED};
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        for (int e = 0; e < 2; e++) {
            List<SquareGames.Item> items = new ArrayList<>();
            items.add(new SquareGames.Item("1", 1, a, "1", GameContent.challenge(k, id, GameContent.Clock.SLOW, null, null)));
            items.add(new SquareGames.Item("2", 2, b, "2", GameContent.accept(k, id)));
            for (int i = 0; i < ends[e].length; i += 2) items.add(new SquareGames.Item("3" + i, 3 + i, ends[e][i], "3" + i, ends[e][i + 1]));
            SquareGames.Game game = SquareGames.replay(items).get(id);
            for (int v = 0; v < 3; v++) {
                assertEquals(e == 1 ? GameText.Outcome.DRAWN : outcomes[v], GameText.outcome(game, viewers[v]));
                Configuration c = new Configuration(app.getResources().getConfiguration());
                c.setLocale(v == 1 ? java.util.Locale.CHINESE : java.util.Locale.ENGLISH);
                GameResultView view = new GameResultView(app.createConfigurationContext(c), game, viewers[v]);
                view.setTime(1.8f);
                view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY));
                view.layout(0, 0, 1080, 2000);
                save(view, "result_" + e + "_" + v);
            }
        }
    }

    @Test
    public void tapsNameTheSquareUnderThem() {
        String[] heard = new String[1];
        check(GameKind.CHESS, false, 0, 7, "a1", heard);
        check(GameKind.CHESS, true, 0, 7, "h8", heard);
        check(GameKind.CHESS, false, 4, 4, "e4", heard);
        check(GameKind.XIANGQI, false, 4, 9, "e0", heard);
        check(GameKind.XIANGQI, true, 4, 9, "e9", heard);
        check(GameKind.GOMOKU, true, 2, 3, "cd", heard);
    }

    private static void check(GameKind kind, boolean flipped, int column, int row, String expected, String[] heard) {
        GameBoardView v = board(false, kind, "", flipped);
        v.setOnPointListener(p -> heard[0] = p);
        float cell = v.getWidth() / (float) (kind == GameKind.CHESS ? 8 : kind == GameKind.XIANGQI ? 9 : 15);
        long now = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, (column + .5f) * cell, (row + .5f) * cell, 0);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> v.onTouchEvent(up));
        up.recycle();
        assertEquals(kind + (flipped ? " flipped" : ""), expected, heard[0]);
    }
}

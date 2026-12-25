package com.fc.freer.game;

import android.view.View;
import android.view.ViewGroup;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.fc.freer.R;

/**
 * Shares the game screen's height. The message row must never leave the screen, so the
 * board gets what the fixed rows and a little chat leave over, and while the keyboard is
 * open the rows nobody needs for typing step aside.
 */
final class GameScreenFit {

    /** The board's largest share of the height. */
    private static final float BOARD_SHARE = 0.48f;
    private static final int CHAT_MIN_DP = 72;
    /** Smaller than this a board can't be read: hide it instead. */
    private static final int BOARD_MIN_DP = 96;

    private GameScreenFit() {}

    static void attach(ViewGroup root) {
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.post(() -> fit(root)));
    }

    /** Settles: nothing it sets depends on the board's present size. */
    private static void fit(ViewGroup root) {
        if (root.getHeight() == 0) return;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
        boolean typing = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
        int rows = typing ? View.GONE : View.VISIBLE;
        root.findViewById(R.id.game_buttons).setVisibility(rows);
        root.findViewById(R.id.game_square_name).setVisibility(rows);

        GomokuBoardView board = root.findViewById(R.id.game_board);
        View chat = root.findViewById(R.id.game_chat);
        int fixed = margins(board) + margins(chat);
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child == board || child == chat || child.getVisibility() == View.GONE) continue;
            fixed += child.getMeasuredHeight() + margins(child);
        }
        float dp = root.getResources().getDisplayMetrics().density;
        int size = boardSize(root.getHeight(), fixed, Math.round(CHAT_MIN_DP * dp), Math.round(BOARD_MIN_DP * dp));
        board.setVisibility(size == 0 ? View.GONE : View.VISIBLE);
        if (size > 0) board.setMaxSize(size);
    }

    /** The board's side, or 0 where there is no room for a readable one. */
    static int boardSize(int height, int fixed, int chatMin, int boardMin) {
        int size = Math.min(Math.round(height * BOARD_SHARE), height - fixed - chatMin);
        return size < boardMin ? 0 : size;
    }

    private static int margins(View v) {
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        return lp.topMargin + lp.bottomMargin;
    }
}

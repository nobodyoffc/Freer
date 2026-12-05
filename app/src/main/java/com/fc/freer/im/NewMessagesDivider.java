package com.fc.freer.im;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.freer.R;

import java.util.List;

/**
 * The "── New messages ──" line drawn above the oldest message that was unread when the
 * chat was opened. A decoration rather than a row, so the message list and its adapter stay
 * as they are. It stays put until the screen is closed: it marks where the new part began,
 * not what is still unread.
 */
class NewMessagesDivider extends RecyclerView.ItemDecoration {

    private final List<ImMessage> messages;
    private final String label;
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int height;
    private final int gap;
    private final int margin;

    /** The message the line is drawn above; null draws nothing. */
    private String anchorId;

    NewMessagesDivider(Context context, List<ImMessage> messages) {
        this.messages = messages;
        this.label = context.getString(R.string.chat_new_messages_divider);
        height = dp(context, 28);
        gap = dp(context, 8);
        margin = dp(context, 12);
        int accent = ContextCompat.getColor(context, R.color.accent);
        textPaint.setColor(accent);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12,
                context.getResources().getDisplayMetrics()));
        linePaint.setColor(accent);
        linePaint.setStrokeWidth(Math.max(1, dp(context, 1)));
    }

    String getAnchorId() {
        return anchorId;
    }

    void setAnchorId(String id) {
        anchorId = id;
    }

    /** The row the line is drawn above, or -1 when it is not in the list. */
    int anchorPosition() {
        if (anchorId == null) return -1;
        for (int i = 0; i < messages.size(); i++) {
            if (anchorId.equals(messages.get(i).getId())) return i;
        }
        return -1;
    }

    private boolean isAnchor(RecyclerView parent, View child) {
        if (anchorId == null) return false;
        int at = parent.getChildAdapterPosition(child);
        return at != RecyclerView.NO_POSITION && at < messages.size()
                && anchorId.equals(messages.get(at).getId());
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                               @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        outRect.setEmpty();
        if (isAnchor(parent, view)) outRect.top = height;
    }

    @Override
    public void onDraw(@NonNull Canvas c, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        if (anchorId == null) return;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (!isAnchor(parent, child)) continue;
            float centerY = child.getTop() + child.getTranslationY() - height / 2f;
            float centerX = parent.getWidth() / 2f;
            float half = textPaint.measureText(label) / 2f;
            float left = parent.getPaddingLeft() + margin;
            float right = parent.getWidth() - parent.getPaddingRight() - margin;
            c.drawLine(left, centerY, centerX - half - gap, centerY, linePaint);
            c.drawLine(centerX + half + gap, centerY, right, centerY, linePaint);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            c.drawText(label, centerX, centerY - (fm.ascent + fm.descent) / 2f, textPaint);
            return;
        }
    }

    private static int dp(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }
}

package com.fc.freer.favorite;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import java.util.Collections;
import java.util.List;

/**
 * Drag-to-reorder for a Favorites list: rows move only by their handle, and the order is handed
 * back once, when the row is dropped.
 */
public final class FavoriteReorder {

    public interface Host {
        /** The list the adapter shows, which the drag rearranges in place. */
        List<?> shownRows();
        /** False while a filter hides rows, or on a tab that is not Favorites. */
        boolean canReorder();
        /** A drag ended with the rows in a new order. */
        void onReordered();
    }

    private final ItemTouchHelper helper;

    public FavoriteReorder(RecyclerView list, Host host) {
        helper = new ItemTouchHelper(new ItemTouchHelper.Callback() {
            private boolean moved;

            @Override
            public int getMovementFlags(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder holder) {
                int position = holder.getBindingAdapterPosition();
                boolean row = position >= 0 && position < host.shownRows().size();
                return row && host.canReorder()
                        ? makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) : 0;
            }

            @Override
            public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder from,
                                  @NonNull RecyclerView.ViewHolder to) {
                int a = from.getBindingAdapterPosition();
                int b = to.getBindingAdapterPosition();
                List<?> rows = host.shownRows();
                if (a < 0 || b < 0 || a >= rows.size() || b >= rows.size()) return false;
                if (a < b) {
                    for (int i = a; i < b; i++) Collections.swap(rows, i, i + 1);
                } else {
                    for (int i = a; i > b; i--) Collections.swap(rows, i, i - 1);
                }
                RecyclerView.Adapter<?> adapter = rv.getAdapter();
                if (adapter != null) adapter.notifyItemMoved(a, b);
                moved = true;
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) {}

            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder holder) {
                super.clearView(rv, holder);
                if (moved) {
                    moved = false;
                    host.onReordered();
                }
            }
        });
        helper.attachToRecyclerView(list);
    }

    /** Makes {@code handle} start a drag of {@code holder}'s row when touched. */
    @SuppressLint("ClickableViewAccessibility")
    public void bindHandle(View handle, RecyclerView.ViewHolder holder) {
        handle.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) helper.startDrag(holder);
            return false;
        });
    }
}

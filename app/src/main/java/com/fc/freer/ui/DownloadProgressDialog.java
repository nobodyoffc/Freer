package com.fc.freer.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fc.freer.R;
import com.fc.freer.data.DataSyncManager;

/**
 * A download's progress: a bar (a percentage when the size is known, moving otherwise) and
 * "12.3 MB / 55.2 MB · 22% · 180 kB/s". Fed from any thread; drawn at most five times a
 * second. Hide closes it while the download goes on; its result still arrives as a toast.
 */
public class DownloadProgressDialog implements DataSyncManager.TransferProgress {

    private static final long UI_INTERVAL_MS = 200;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AlertDialog dialog;
    private final ProgressBar bar;
    private final TextView detail;
    private final long startedAt = SystemClock.elapsedRealtime();
    private volatile long total;
    private volatile long received;
    private long drawnAt;
    private boolean drawPending;

    public DownloadProgressDialog(Activity activity, String title) {
        this.context = activity;
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_download_progress, null);
        ((TextView) view.findViewById(R.id.download_progress_title)).setText(title);
        bar = view.findViewById(R.id.download_progress_bar);
        detail = view.findViewById(R.id.download_progress_detail);
        detail.setText(R.string.downloading_data);
        dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(R.string.hide, null)
                .create();
    }

    public void show() {
        dialog.show();
    }

    public void dismiss() {
        main.removeCallbacksAndMessages(null);
        if (dialog.isShowing()) dialog.dismiss();
    }

    @Override
    public void onTotal(long totalBytes) {
        total = totalBytes;
        // A new server tried from the start: its count begins again.
        received = 0;
        schedule();
    }

    @Override
    public void accept(long bytes) {
        received = bytes;
        schedule();
    }

    private void schedule() {
        main.post(() -> {
            if (drawPending) return;
            long wait = drawnAt + UI_INTERVAL_MS - SystemClock.elapsedRealtime();
            drawPending = true;
            main.postDelayed(this::draw, Math.max(0, wait));
        });
    }

    private void draw() {
        drawPending = false;
        drawnAt = SystemClock.elapsedRealtime();
        if (!dialog.isShowing()) return;
        long t = total;
        long r = received;
        if (t > 0) {
            bar.setIndeterminate(false);
            bar.setProgress((int) Math.min(1000, r * 1000 / t));
        } else {
            bar.setIndeterminate(true);
        }
        detail.setText(describe(context, r, t, drawnAt - startedAt));
    }

    /**
     * "12.3 MB / 55.2 MB · 22% · 180 kB/s", or "12.3 MB · 180 kB/s" while the size is unknown.
     */
    public static String describe(Context context, long received, long total, long elapsedMs) {
        String got = Formatter.formatShortFileSize(context, received);
        String speed = Formatter.formatShortFileSize(context,
                elapsedMs > 0 ? received * 1000 / elapsedMs : 0);
        if (total > 0) {
            int percent = (int) Math.min(100, received * 100 / total);
            return context.getString(R.string.download_progress_known, got,
                    Formatter.formatShortFileSize(context, total), percent, speed);
        }
        return context.getString(R.string.download_progress_unknown, got, speed);
    }
}

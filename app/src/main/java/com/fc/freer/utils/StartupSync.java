package com.fc.freer.utils;

import com.fc.fc_ajdk.utils.TimberLogger;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Keeps the login's chain syncs (cash, contacts, Cmail) out of the way of the first
 * check for new messages. While {@link #begin() held}, those syncs queue here and run
 * one after another once the first check of my own DOCK has finished, or after
 * {@link #WAIT_MS} at the latest. When not held, callers run their sync as they always
 * did.
 */
public final class StartupSync {
    private static final String TAG = "StartupSync";
    /** The longest a sync waits for the first message check. */
    private static final long WAIT_MS = 8_000;

    /** Null or counted down: open. */
    private static volatile CountDownLatch gate;

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "StartupSync");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    private StartupSync() {}

    /** Hold the syncs: a login has begun. Opens any earlier login's gate. */
    public static synchronized void begin() {
        CountDownLatch old = gate;
        if (old != null) old.countDown();
        gate = new CountDownLatch(1);
    }

    /** Let the held syncs run. Safe to call any number of times. */
    public static void release(String why) {
        CountDownLatch g = gate;
        if (g != null && g.getCount() > 0) {
            g.countDown();
            StartupTrace.mark("background syncs released: %s", why);
        }
    }

    /**
     * Queue {@code task} behind the first message check if the syncs are held.
     *
     * @return false if they are not held, and the caller should run it as before
     */
    public static boolean deferIfHolding(String name, Runnable task) {
        CountDownLatch g = gate;
        if (g == null || g.getCount() == 0) return false;
        EXEC.execute(() -> {
            try {
                if (!g.await(WAIT_MS, TimeUnit.MILLISECONDS)) {
                    release("timed out after " + WAIT_MS + " ms");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            StartupTrace.mark("%s sync started", name);
            try {
                task.run();
            } catch (Exception e) {
                TimberLogger.w(TAG, "%s sync failed: %s", name, e.getMessage());
            }
            StartupTrace.mark("%s sync done", name);
        });
        return true;
    }
}

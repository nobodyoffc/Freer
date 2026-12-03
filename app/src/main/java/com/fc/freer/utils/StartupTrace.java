package com.fc.freer.utils;

import android.os.SystemClock;

import com.fc.fc_ajdk.utils.TimberLogger;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A timeline of one login, in the log under the tag {@value #TAG}: each step with the
 * milliseconds since {@link #begin()}. Read it with {@code adb logcat -s Startup}.
 * <p>
 * Steps reported more than {@link #WINDOW_MS} after the login are dropped, so later
 * work that reuses the same code paths does not pollute the log.
 */
public final class StartupTrace {
    public static final String TAG = "Startup";
    private static final long WINDOW_MS = 120_000;

    private static volatile long t0;
    private static final Set<String> once = ConcurrentHashMap.newKeySet();

    private StartupTrace() {}

    /** Start a new timeline: the user has just entered Home. */
    public static void begin() {
        once.clear();
        t0 = SystemClock.elapsedRealtime();
        TimberLogger.i(TAG, "+0 ms login: loading modules");
    }

    public static void mark(String format, Object... args) {
        long start = t0;
        if (start == 0) return;
        long elapsed = SystemClock.elapsedRealtime() - start;
        if (elapsed > WINDOW_MS) return;
        String step = args.length == 0 ? format : String.format(format, args);
        TimberLogger.i(TAG, "+%d ms %s", elapsed, step);
    }

    /** {@link #mark} only the first time {@code key} is seen in this timeline. */
    public static void markOnce(String key, String format, Object... args) {
        if (t0 != 0 && once.add(key)) mark(format, args);
    }
}

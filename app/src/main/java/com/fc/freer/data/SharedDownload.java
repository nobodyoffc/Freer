package com.fc.freer.data;

import com.fc.freer.utils.KeyedLock;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.LongConsumer;

/**
 * One download per key at a time, with its progress shown to everyone asking for it.
 *
 * <p>A second request for a file being downloaded (the viewer opened again, a second tap) waits
 * for the running download and then finds its result. Meanwhile it is shown that download's
 * progress: the total and bytes so far at once, then every update. Without this the waiting
 * screen showed nothing, because the running download reported only to whoever started it.
 */
public final class SharedDownload {

    private static final ConcurrentHashMap<String, Fan> FANS = new ConcurrentHashMap<>();

    private SharedDownload() {
    }

    /**
     * Run {@code work} under {@code key}'s lock, giving it a progress callback that reaches
     * {@code progress} and the progress of every other request for {@code key} meanwhile.
     *
     * @param withTotal whether the callback passed to {@code work} asks for the file's total
     *                  ({@link DataSyncManager.TransferProgress}); asking costs a request
     */
    public static <T> T run(String key, LongConsumer progress, boolean withTotal,
                            Function<LongConsumer, T> work) {
        Fan fan = FANS.compute(key, (k, f) -> {
            if (f == null) f = withTotal ? new TotalFan() : new Fan();
            f.users++;
            return f;
        });
        if (progress != null) fan.add(progress);
        try {
            return KeyedLock.with(key, () -> work.apply(fan));
        } finally {
            if (progress != null) fan.remove(progress);
            FANS.compute(key, (k, f) -> f == null || --f.users <= 0 ? null : f);
        }
    }

    /** Requests for {@code key} running or waiting (for tests). */
    static int users(String key) {
        Fan f = FANS.get(key);
        return f == null ? 0 : f.users;
    }

    /** Passes progress on to every listener; a new listener first gets the latest values. */
    private static class Fan implements LongConsumer {
        int users; // guarded by FANS.compute on its key
        final CopyOnWriteArrayList<LongConsumer> listeners = new CopyOnWriteArrayList<>();
        volatile long total = -1;
        volatile long received = -1;

        void add(LongConsumer listener) {
            listeners.add(listener);
            long t = total;
            long r = received;
            if (t > 0 && listener instanceof DataSyncManager.TransferProgress) {
                ((DataSyncManager.TransferProgress) listener).onTotal(t);
            }
            if (r >= 0) listener.accept(r);
        }

        void remove(LongConsumer listener) {
            listeners.remove(listener);
        }

        @Override
        public void accept(long bytes) {
            received = bytes;
            for (LongConsumer l : listeners) l.accept(bytes);
        }
    }

    /** A fan that also asks for, and passes on, the file's total. */
    private static final class TotalFan extends Fan implements DataSyncManager.TransferProgress {
        @Override
        public void onTotal(long totalBytes) {
            total = totalBytes;
            received = 0; // a new total starts a new attempt (possibly from another server)
            for (LongConsumer l : listeners) {
                if (l instanceof DataSyncManager.TransferProgress) {
                    ((DataSyncManager.TransferProgress) l).onTotal(totalBytes);
                }
            }
        }
    }
}

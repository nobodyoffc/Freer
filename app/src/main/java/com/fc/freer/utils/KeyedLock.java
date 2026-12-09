package com.fc.freer.utils;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Runs work one at a time per key, e.g. per file: a second download of the same file waits for
 * the first and can then find its result instead of downloading again. Different keys run in
 * parallel. An entry lives only while some work under its key runs or waits.
 */
public final class KeyedLock {

    private static final ConcurrentHashMap<String, Entry> LOCKS = new ConcurrentHashMap<>();

    private static final class Entry {
        int users; // guarded by LOCKS.compute on its key
    }

    private KeyedLock() {
    }

    public static <T> T with(String key, Supplier<T> work) {
        Entry entry = LOCKS.compute(key, (k, e) -> {
            if (e == null) e = new Entry();
            e.users++;
            return e;
        });
        try {
            synchronized (entry) {
                return work.get();
            }
        } finally {
            LOCKS.compute(key, (k, e) -> e == null || --e.users <= 0 ? null : e);
        }
    }

    /** Keys with work running or waiting (for tests). */
    static int active() {
        return LOCKS.size();
    }
}

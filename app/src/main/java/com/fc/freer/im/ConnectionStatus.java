package com.fc.freer.im;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What the home tiles show about the servers behind them: whether this login's first
 * answer is still awaited, and whether the last attempt failed.
 * <p>
 * A DOCK is "loading" from the login until its first check ends, then holds the result
 * of its latest check, so the periodic checks never set it back to loading. Cash and
 * Cmail follow their chain syncs, and BASE whether the login could connect to it.
 */
public final class ConnectionStatus {

    public enum State {
        /** Nothing to show: no server behind the tile, or none known yet. */
        NONE,
        /** Waiting for this login's first answer. */
        LOADING,
        OK,
        /** Some of the tile's servers failed, the others answered. */
        PARTIAL,
        FAILED
    }

    public enum Sync { CASH, MAIL }

    /** Per DOCK URL: the last check's result. Absent until the first check of this login ends. */
    private static final Map<String, Boolean> dockOk = new ConcurrentHashMap<>();
    /** Per DOCK URL: why the last check failed. */
    private static final Map<String, String> dockError = new ConcurrentHashMap<>();
    private static final Map<Sync, Boolean> syncOk = new ConcurrentHashMap<>();
    private static volatile Boolean baseOk;
    private static volatile String baseUrl;
    /** False until a login begins: before that there is nothing to wait for. */
    private static volatile boolean active;

    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private ConnectionStatus() {}

    /** A login has begun: everything is awaited again. */
    public static void beginSession() {
        dockOk.clear();
        dockError.clear();
        syncOk.clear();
        baseOk = null;
        baseUrl = null;
        active = true;
        changed();
    }

    // ---- reporting ----

    public static void dockResult(String dockUrl, boolean ok, String error) {
        if (dockUrl == null) return;
        Boolean before = dockOk.put(dockUrl, ok);
        String errorBefore = ok ? dockError.remove(dockUrl) : dockError.put(dockUrl, error != null ? error : "");
        if (!Objects.equals(before, ok) || (!ok && !Objects.equals(errorBefore, error))) changed();
    }

    /** A retry the user asked for: show the DOCK as loading until it answers. */
    public static void dockRetrying(String dockUrl) {
        if (dockUrl != null && dockOk.remove(dockUrl) != null) changed();
    }

    public static void syncResult(Sync sync, boolean ok) {
        Boolean before = syncOk.put(sync, ok);
        if (!Objects.equals(before, ok)) changed();
    }

    public static void syncRetrying(Sync sync) {
        if (syncOk.remove(sync) != null) changed();
    }

    public static void baseResult(boolean ok, String url) {
        baseOk = ok;
        baseUrl = url;
        changed();
    }

    // ---- reading ----

    /** The state of a tile served by these DOCKs. */
    public static State forDocks(Collection<String> dockUrls) {
        if (!active || dockUrls == null || dockUrls.isEmpty()) return State.NONE;
        int failed = 0, known = 0;
        for (String url : dockUrls) {
            Boolean ok = dockOk.get(url);
            if (ok == null) return State.LOADING;
            known++;
            if (!ok) failed++;
        }
        if (failed == 0) return State.OK;
        return failed == known ? State.FAILED : State.PARTIAL;
    }

    public static State forSync(Sync sync) {
        if (!active) return State.NONE;
        Boolean ok = syncOk.get(sync);
        if (ok == null) return Boolean.FALSE.equals(baseOk) ? State.FAILED : State.LOADING;
        return ok ? State.OK : State.FAILED;
    }

    /** Null while unknown. */
    public static Boolean isBaseOk() {
        return baseOk;
    }

    public static String getBaseUrl() {
        return baseUrl;
    }

    /** "host: reason" for each of these DOCKs whose last check failed. */
    public static List<String> failures(Collection<String> dockUrls) {
        List<String> out = new ArrayList<>();
        if (dockUrls == null) return out;
        for (String url : dockUrls) {
            if (Boolean.FALSE.equals(dockOk.get(url))) {
                String why = dockError.get(url);
                out.add(url + (why == null || why.isEmpty() ? "" : ": " + why));
            }
        }
        return out;
    }

    /** These DOCKs' URLs whose last check failed. */
    public static List<String> failedDocks(Collection<String> dockUrls) {
        List<String> out = new ArrayList<>();
        if (dockUrls == null) return out;
        for (String url : dockUrls) {
            if (Boolean.FALSE.equals(dockOk.get(url))) out.add(url);
        }
        return out;
    }

    // ---- listening ----

    public static void addListener(Runnable listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private static void changed() {
        for (Runnable l : listeners) l.run();
    }
}

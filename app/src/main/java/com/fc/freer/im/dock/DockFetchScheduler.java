package com.fc.freer.im.dock;

import com.fc.fc_ajdk.constants.FieldNames;
import com.fc.fc_ajdk.constants.Values;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.DockItem;
import com.fc.fc_ajdk.fapi.FapiCode;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.message.FapiResponse;
import com.fc.fc_ajdk.utils.ObjectUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.utils.StartupSync;
import com.fc.freer.utils.StartupTrace;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.tencent.mmkv.MMKV;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Periodically fetches DockItems from all registered DOCK servers.
 * <p>
 * Each DOCK is due by its own interval, checked once a second: an open
 * chat's every 3 s; my own DOCK, where calls and invitations land, and every
 * other DOCK at the intervals {@link #setIntervals} gives, which follow the
 * user's {@link DockCheckLevel} and whether the app is in front (VOICE_SPEC
 * §6.3). A DOCK is never fetched twice at once: its cursor would race.
 * <p>
 * For each DOCK URL, fetches all recipient IDs in a single dock.fetch call,
 * tracks pagination cursors per DOCK URL, and delegates items to a DockItemRouter.
 */
public class DockFetchScheduler {
    private static final String TAG = "DockFetchScheduler";

    public static final long ACTIVE_INTERVAL_MS = 10_000;
    public static final long NORMAL_INTERVAL_MS = 60_000;
    public static final long BACKGROUND_INTERVAL_MS = 3 * 60_000;
    public static final long PRIORITY_INTERVAL_MS = 3_000;
    private static final int FETCH_PAGE_SIZE = 50;

    public enum FetchLayer {
        ACTIVE, NORMAL, BACKGROUND
    }

    private static final long TICK_MS = 1_000;

    /**
     * Callback for fetched dock items.
     */
    public interface FetchCallback {
        /** @return whether all were taken in; if not, they are fetched again later */
        boolean onItemsFetched(List<DockItem> items, String dockUrl);
        void onFetchError(String dockUrl, String error);
        /** A fetch pass reached the DOCK and finished, whether or not it found anything. */
        default void onFetchSucceeded(String dockUrl) {}
    }

    private final DockServiceRegistry registry;
    private FetchCallback callback;

    private final ScheduledExecutorService scheduler;
    private final ExecutorService fetchExecutor;
    private ScheduledFuture<?> scheduledTask;

    private volatile FetchLayer currentLayer = FetchLayer.NORMAL;
    volatile boolean running = false;
    private final String liveFid;
    /** My own DOCK's interval, and every other's; set by the owner from the check level. */
    private volatile long ownIntervalMs = NORMAL_INTERVAL_MS, othersIntervalMs = NORMAL_INTERVAL_MS;
    /** When each DOCK was last asked; 0 until it is. */
    private final Map<String, Long> lastFetchMs = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    /** Per DOCK in flight: whether the app was in front when that fetch began. */
    private final Map<String, Boolean> startedInFront = new ConcurrentHashMap<>();

    private final Set<String> priorityDockUrls = ConcurrentHashMap.newKeySet();

    private static final long SELF_DOCK_RETRY_MS = 10_000;

    /**
     * A DOCK that refused for want of balance (402) is reachable: the connection is kept and
     * it is asked again only after this long, not every few seconds. The user was asked to
     * top up ({@code RechargeNotifier}); a retry tap on the tile asks at once.
     */
    private static final long PAYMENT_BACKOFF_MS = 60_000;
    /** Per DOCK URL: when a DOCK that refused for want of balance may be asked again. */
    private final Map<String, Long> paymentBlockedUntil = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean registeringSelfDock =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile long lastSelfDockAttemptMs;

    /** See {@link #setRegistryComplete()}. */
    private volatile boolean registryComplete = false;

    private static final String MMKV_PREFIX = "dock_cursors_";
    private static final String CURSORS_KEY = "cursors";
    private static final String RECIPIENTS_KEY = "recipients";

    /**
     * Cursors per dock URL: [createTime, id] of the last fetched item.
     * Persisted to MMKV so they survive app restarts.
     */
    private final Map<String, List<String>> dockCursors = new ConcurrentHashMap<>();
    /** Recipient IDs each DOCK's cursor already covers; any other is caught up first. */
    private final Map<String, Set<String>> dockRecipients = new ConcurrentHashMap<>();
    /** By DOCK: the recipients whose items are to be fetched from the start once more, see {@link #fetchAgain}. */
    private final Map<String, Set<String>> askAgain = new ConcurrentHashMap<>();
    private final MMKV cursorStore;
    private final Gson gson = new Gson();

    public DockFetchScheduler(DockServiceRegistry registry, String liveFid) {
        this.registry = registry;
        this.liveFid = liveFid;
        this.cursorStore = MMKV.mmkvWithID(MMKV_PREFIX + liveFid, MMKV.SINGLE_PROCESS_MODE);
        loadCursors();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "DockFetchScheduler");
            t.setDaemon(true);
            return t;
        });
        this.fetchExecutor = Executors.newFixedThreadPool(3, r -> {
            Thread t = new Thread(r, "DockFetch-Worker");
            t.setDaemon(true);
            return t;
        });
    }

    public void setCallback(FetchCallback callback) {
        this.callback = callback;
    }

    /**
     * Start the scheduler with the current layer interval.
     * Also activates any priority docks that were added before the scheduler was started.
     */
    public void start() {
        if (running) return;
        running = true;
        scheduledTask = scheduler.scheduleWithFixedDelay(this::tick, 0, TICK_MS, TimeUnit.MILLISECONDS);
        TimberLogger.i(TAG, "Started with layer: %s, pending priority docks: %d",
                currentLayer, priorityDockUrls.size());
    }

    /**
     * Stop the scheduler.
     */
    public void stop() {
        running = false;
        if (scheduledTask != null) {
            scheduledTask.cancel(false);
            scheduledTask = null;
        }
        priorityDockUrls.clear();
        // A stopped scheduler is never started again: let its threads end.
        scheduler.shutdown();
        fetchExecutor.shutdown();
        TimberLogger.i(TAG, "Stopped");
    }

    /**
     * How often to check my own DOCK and every other DOCK (not an open chat's,
     * which is always 3 s). A shorter interval than before takes effect at the
     * next tick.
     */
    public void setIntervals(long ownMs, long othersMs) {
        if (ownMs == ownIntervalMs && othersMs == othersIntervalMs) return;
        ownIntervalMs = ownMs;
        othersIntervalMs = othersMs;
        TimberLogger.i(TAG, "Intervals: own DOCK %d s, others %d s", ownMs / 1000, othersMs / 1000);
    }

    /**
     * Change the fetch layer (adjusts polling interval).
     * @deprecated the intervals come from {@link #setIntervals}; kept for callers that still set it
     */
    public void setLayer(FetchLayer layer) {
        if (layer == currentLayer) return;
        currentLayer = layer;
        TimberLogger.d(TAG, "Layer changed to: %s", layer);
    }

    /**
     * Set a dock URL as priority so it gets fetched every {@link #PRIORITY_INTERVAL_MS} (3s).
     * The same dock URL is excluded from the normal fetch cycle to avoid duplicate requests.
     */
    public void setPriorityDock(String dockUrl) {
        if (dockUrl == null) return;
        boolean added = priorityDockUrls.add(dockUrl);
        if (running && added) lastFetchMs.remove(dockUrl); // due at the next tick
        TimberLogger.d(TAG, "Priority dock added: %s (total: %d)", dockUrl, priorityDockUrls.size());
    }

    /**
     * Remove all priority docks. They return to the normal fetch cycle.
     */
    public void clearPriorityDock() {
        priorityDockUrls.clear();
        TimberLogger.d(TAG, "Priority docks cleared");
    }

    /** Ask a DOCK that refused for want of balance again at once, e.g. after a top-up. */
    public void clearPaymentBlock(String dockUrl) {
        if (dockUrl != null) paymentBlockedUntil.remove(dockUrl);
    }

    /**
     * Trigger an immediate fetch (e.g. when entering a chat).
     */
    public void fetchNow() {
        if (!running) return;
        try {
            fetchExecutor.execute(this::doFetchAll);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // stopped meanwhile
        }
    }

    public FetchLayer getCurrentLayer() {
        return currentLayer;
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * The registry has been rebuilt from the chain this session: from now on fetch
     * exactly what it holds. Until then the DOCKs remembered from the last session are
     * fetched too, so messages arrive without waiting for every home on the chain to be
     * looked up again.
     */
    public void setRegistryComplete() {
        if (!registryComplete) {
            registryComplete = true;
            TimberLogger.i(TAG, "Registry complete: fetching registered DOCKs only");
        }
    }

    /**
     * My own DOCK: the registered one, or before that, the remembered DOCK whose
     * recipients include my FID. Null if neither is known.
     */
    public String getOwnDockUrl() {
        String own = registry.getDockUrl("p2p_self", liveFid);
        if (own != null || registryComplete) return own;
        for (Map.Entry<String, Set<String>> e : dockRecipients.entrySet()) {
            if (e.getValue() != null && e.getValue().contains(liveFid)) return e.getKey();
        }
        return null;
    }

    /**
     * What to fetch: each DOCK with the recipient IDs to ask it for, my own DOCK first.
     * P2P entries are left out: P2P messages always rest in the recipient's own DOCK
     * (direct put or dock-to-dock forward), so partners' DOCKs are never polled, and a
     * DOCK that only partners use is not fetched at all.
     */
    private Map<String, List<String>> fetchPlan() {
        Map<String, Set<String>> plan = new HashMap<>();
        for (Map.Entry<String, List<DockServiceRegistry.DockEntry>> entry
                : registry.getEntriesByDockUrl().entrySet()) {
            for (DockServiceRegistry.DockEntry e : entry.getValue()) {
                if ("p2p".equals(e.entityType)) continue;
                plan.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>()).add(e.recipientId);
            }
        }
        if (!registryComplete) {
            for (Map.Entry<String, Set<String>> e : dockRecipients.entrySet()) {
                if (e.getValue() == null || e.getValue().isEmpty()) continue;
                plan.computeIfAbsent(e.getKey(), k -> new LinkedHashSet<>()).addAll(e.getValue());
            }
        }
        Map<String, List<String>> ordered = new LinkedHashMap<>();
        String own = getOwnDockUrl();
        if (own != null && plan.containsKey(own)) ordered.put(own, new ArrayList<>(plan.remove(own)));
        for (Map.Entry<String, Set<String>> e : plan.entrySet()) {
            ordered.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        return ordered;
    }

    /**
     * Register my own DOCK if it is not yet, without holding up any fetch: a ready
     * client is taken at once, and otherwise one registration, which may look up my
     * home on the chain, runs on a worker, at most every {@link #SELF_DOCK_RETRY_MS}.
     */
    private void ensureSelfDock() {
        registry.ensureSelfDockRegistered(false);
        if (registry.getDockUrl("p2p_self", liveFid) != null) return;
        long now = System.currentTimeMillis();
        if (now - lastSelfDockAttemptMs < SELF_DOCK_RETRY_MS) return;
        if (!registeringSelfDock.compareAndSet(false, true)) return;
        lastSelfDockAttemptMs = now;
        try {
            fetchExecutor.execute(() -> {
                try {
                    registry.ensureSelfDockRegistered(true);
                } finally {
                    registeringSelfDock.set(false);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            registeringSelfDock.set(false);
        }
    }

    /** Once a second: fetch every DOCK that is due and not already being fetched. */
    private void tick() {
        if (!running) return;
        try {
            ensureSelfDock();
            Map<String, List<String>> plan = fetchPlan();
            String own = getOwnDockUrl();
            long now = System.currentTimeMillis();
            for (Map.Entry<String, List<String>> entry : plan.entrySet()) {
                String dockUrl = entry.getKey();
                long every = priorityDockUrls.contains(dockUrl) ? PRIORITY_INTERVAL_MS
                        : dockUrl.equals(own) ? ownIntervalMs : othersIntervalMs;
                Long last = lastFetchMs.get(dockUrl);
                if (last != null && now - last < every) continue;
                fetch(dockUrl, entry.getValue());
            }
        } catch (RuntimeException e) {
            TimberLogger.w(TAG, "tick: %s", e.getMessage());
        }
    }

    private void doFetchAll() {
        if (!running) return;
        ensureSelfDock();
        Map<String, List<String>> plan = fetchPlan();
        if (plan.isEmpty()) {
            TimberLogger.d(TAG, "No DOCK servers registered, skipping fetch");
            return;
        }
        // Failed docks are not skipped here: fetchFromDock attempts a
        // cooldown-guarded reconnect so a dock that died during sleep recovers.
        for (Map.Entry<String, List<String>> entry : plan.entrySet()) {
            fetch(entry.getKey(), entry.getValue());
        }
    }

    /** One fetch of one DOCK, unless one is already running: two would race on its cursor. */
    private void fetch(String dockUrl, List<String> recipientIds) {
        if (!inFlight.add(dockUrl)) return;
        lastFetchMs.put(dockUrl, System.currentTimeMillis());
        startedInFront.put(dockUrl, com.fc.freer.im.ImManager.isAppInFront());
        try {
            fetchExecutor.execute(() -> {
                try {
                    fetchFromDock(dockUrl, recipientIds);
                } finally {
                    inFlight.remove(dockUrl);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            inFlight.remove(dockUrl);
        }
    }

    void fetchFromDock(String dockUrl, List<String> recipientIds) {
        if (recipientIds.isEmpty()) return;
        Long blockedUntil = paymentBlockedUntil.get(dockUrl);
        if (blockedUntil != null && System.currentTimeMillis() < blockedUntil) return;
        FapiClient client = registry.getClientForDock(dockUrl);
        if (client == null || registry.isFailed(dockUrl)) {
            // No client yet, or the connection died (e.g. during a long sleep).
            // Attempt a cooldown-guarded reconnect instead of skipping forever.
            client = registry.recoverDock(dockUrl);
            if (client == null) {
                fetchEnded(dockUrl, false, "unreachable");
                return; // still cooling down or reconnect failed; retry next cycle
            }
            TimberLogger.i(TAG, "Re-established DOCK connection for %s", dockUrl);
        }

        Set<String> again = askAgain.remove(dockUrl);
        try {
            List<DockItem> allItems = new ArrayList<>();
            List<String> cursor = dockCursors.get(dockUrl);
            boolean hasMore = true;
            boolean reached = true;

            // The cursor is one per DOCK, shared by every recipient ID fetched from it,
            // so a recipient added after the cursor moved (a square just joined on the
            // DOCK that also holds my P2P items) would never see what was put before.
            // Catch such recipients up from the start, up to the shared cursor.
            if (cursor != null) {
                List<String> newIds = new ArrayList<>(recipientIds);
                Set<String> known = dockRecipients.get(dockUrl);
                if (known != null) newIds.removeAll(known);
                else newIds.remove(liveFid); // first run with this tracking: my own FID owned the cursor
                if (again != null) {
                    for (String id : again) if (recipientIds.contains(id) && !newIds.contains(id)) newIds.add(id);
                }
                if (!newIds.isEmpty()) {
                    List<DockItem> caughtUp = catchUp(client, newIds, cursor);
                    if (caughtUp == null) {
                        registry.invalidateClient(dockUrl);
                        registry.markFailed(dockUrl);
                        if (again != null) for (String id : again) fetchAgain(dockUrl, id);
                        if (callback != null) callback.onFetchError(dockUrl, "catch-up failed");
                        return;
                    }
                    TimberLogger.i(TAG, "Caught up %d items for %d new recipients on DOCK %s",
                            caughtUp.size(), newIds.size(), dockUrl);
                    allItems.addAll(caughtUp);
                }
            }

            while (hasMore && running) {
                Fcdsl fcdsl = new Fcdsl();
                fcdsl.addSort(FieldNames.CREATE_TIME, Values.ASC);
                fcdsl.addSort(FieldNames.ID,Values.ASC);
                fcdsl.setSize(String.valueOf(FETCH_PAGE_SIZE));
                if (cursor != null) {
                    fcdsl.setAfter(cursor);
                }

                FapiResponse response = client.dockFetch(recipientIds, fcdsl);
                if (response == null || !response.isSuccess()) {
                    String errorMsg = response != null ? response.getMessage() : "null response";
                    TimberLogger.w(TAG, "dockFetch failed for %s: %s", dockUrl, errorMsg);
                    if (response != null && response.getCode() != null
                            && response.getCode() == FapiCode.PAYMENT_REQUIRED) {
                        // Reachable, only unpaid: keep the connection, wait for the top-up.
                        paymentBlockedUntil.put(dockUrl, System.currentTimeMillis() + PAYMENT_BACKOFF_MS);
                        if (callback != null) callback.onFetchError(dockUrl, errorMsg);
                        reached = false;
                        fetchEnded(dockUrl, false, errorMsg);
                        break;
                    }
                    // Do NOT clear the cursor on transient errors — keep it so the
                    // next successful fetch resumes from where we left off rather
                    // than re-delivering up to 7 days of already-seen messages.
                    registry.invalidateClient(dockUrl);
                    registry.markFailed(dockUrl);
                    if (callback != null) {
                        callback.onFetchError(dockUrl, errorMsg);
                    }
                    reached = false;
                    fetchEnded(dockUrl, false, errorMsg);
                    break;
                }

                List<DockItem> items = ObjectUtils.objectToList(response.getData(), DockItem.class);
                if (items == null || items.isEmpty()) {
                    hasMore = false;
                } else {
                    allItems.addAll(items);

                    if (response.getLast() != null && !response.getLast().isEmpty()) {
                        cursor = response.getLast();
                    }

                    if (items.size() < FETCH_PAGE_SIZE) {
                        hasMore = false;
                    }
                }
            }

            // The cursor moves only past items that were taken in. Moved before, a logout in
            // between would lose them for good.
            if (!allItems.isEmpty() && (callback == null || !callback.onItemsFetched(allItems, dockUrl))) {
                TimberLogger.i(TAG, "Stopped while taking in %d items from %s: to be fetched again", allItems.size(), dockUrl);
                return;
            }
            if (cursor != null && !cursor.equals(dockCursors.get(dockUrl))) {
                dockCursors.put(dockUrl, cursor);
                saveCursors();
            }
            if (reached) {
                // Recipients dropped here (a square left) get caught up again if they return.
                dockRecipients.put(dockUrl, new HashSet<>(recipientIds));
                saveRecipients();
            }
            if (reached) {
                paymentBlockedUntil.remove(dockUrl);
                fetchEnded(dockUrl, true, allItems.size() + " items for " + recipientIds.size() + " recipients");
            }
            if (reached && running && callback != null) {
                callback.onFetchSucceeded(dockUrl);
            }

            if (!allItems.isEmpty()) {
                TimberLogger.d(TAG, "Fetched %d new items from DOCK %s", allItems.size(), dockUrl);
            }

        } catch (Exception e) {
            TimberLogger.e(TAG, "Error fetching from DOCK %s: %s", dockUrl, e.getMessage());
            // Do NOT clear the cursor on exceptions — same reason as the error-response
            // path above: preserve progress so re-delivery doesn't occur after recovery.
            registry.invalidateClient(dockUrl);
            registry.markFailed(dockUrl);
            fetchEnded(dockUrl, false, e.getMessage());
            if (callback != null) {
                callback.onFetchError(dockUrl, e.getMessage());
            }
        }
    }

    /**
     * A fetch of one DOCK has ended. Its result goes to the home tiles; the first one of
     * this login also goes in the startup timeline, and my own DOCK's, however it ended,
     * lets the login's chain syncs start.
     */
    private void fetchEnded(String dockUrl, boolean ok, String outcome) {
        // A stopped scheduler's late answer is not this session's news. And behind, the
        // system may cut the app off the network ("Operation not permitted"): that says
        // nothing about the DOCK, so a failure then does not mark the tile; the check
        // made on coming back to the front does. A fetch begun behind may only end in
        // front, when a frozen process wakes and its timeouts fire at once.
        // The system also keeps the app off the network for a moment after it comes
        // back; a send it refuses (EPERM) is never the DOCK's doing.
        boolean inFront = com.fc.freer.im.ImManager.isAppInFront()
                && !Boolean.FALSE.equals(startedInFront.get(dockUrl))
                && (outcome == null || !outcome.contains("Operation not permitted"));
        if (running && (ok || inFront)) {
            com.fc.freer.im.ConnectionStatus.dockResult(dockUrl, ok, ok ? null : outcome);
        }
        boolean own = dockUrl.equals(getOwnDockUrl());
        StartupTrace.markOnce("dock:" + dockUrl, "first fetch of %s DOCK %s: %s%s",
                own ? "my own" : "group", dockUrl, ok ? "" : "failed: ", outcome);
        if (own) StartupSync.release("my own DOCK checked");
    }

    /**
     * Fetch, from the start, the items for recipients new to a DOCK, up to and
     * including {@code until}, the DOCK's shared cursor; the regular pass gets
     * the rest.
     *
     * @return the items, or null if the DOCK failed
     */
    private List<DockItem> catchUp(FapiClient client, List<String> recipientIds, List<String> until) {
        List<DockItem> items = new ArrayList<>();
        List<String> after = null;
        while (running) {
            Fcdsl fcdsl = new Fcdsl();
            fcdsl.addSort(FieldNames.CREATE_TIME, Values.ASC);
            fcdsl.addSort(FieldNames.ID, Values.ASC);
            fcdsl.setSize(String.valueOf(FETCH_PAGE_SIZE));
            if (after != null) fcdsl.setAfter(after);

            FapiResponse response = client.dockFetch(recipientIds, fcdsl);
            if (response == null || !response.isSuccess()) {
                TimberLogger.w(TAG, "catch-up dockFetch failed: %s",
                        response != null ? response.getMessage() : "null response");
                return null;
            }
            List<DockItem> page = ObjectUtils.objectToList(response.getData(), DockItem.class);
            if (page == null || page.isEmpty()) break;
            for (DockItem item : page) {
                if (isAfter(item, until)) return items;
                items.add(item);
            }
            after = response.getLast();
            if (page.size() < FETCH_PAGE_SIZE || after == null || after.isEmpty()) break;
        }
        return items;
    }

    /** Fetch everything a DOCK still has for one recipient again, at the next fetch. */
    public void fetchAgain(String dockUrl, String recipientId) {
        askAgain.computeIfAbsent(dockUrl, url -> ConcurrentHashMap.newKeySet()).add(recipientId);
        lastFetchMs.remove(dockUrl);
    }

    /** Whether an item sorts after a [createTime, id] cursor. An unreadable cursor counts as never. */
    private static boolean isAfter(DockItem item, List<String> cursor) {
        if (cursor == null || cursor.size() < 2 || item.getCreateTime() == null) return false;
        try {
            long time = Long.parseLong(cursor.get(0));
            int c = Long.compare(item.getCreateTime(), time);
            if (c != 0) return c > 0;
            return item.getId() != null && item.getId().compareTo(cursor.get(1)) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Reset cursor for a specific DOCK, forcing a full re-fetch on the next cycle.
     */
    public void resetCursor(String dockUrl) {
        dockCursors.remove(dockUrl);
        saveCursors();
    }

    /**
     * Reset all cursors, forcing a full re-fetch for every DOCK.
     */
    public void resetAllCursors() {
        dockCursors.clear();
        saveCursors();
    }

    private void loadCursors() {
        try {
            String json = cursorStore.decodeString(CURSORS_KEY);
            if (json != null) {
                Map<String, List<String>> saved = gson.fromJson(json,
                        new TypeToken<Map<String, List<String>>>(){}.getType());
                if (saved != null) {
                    dockCursors.putAll(saved);
                    TimberLogger.d(TAG, "Loaded %d persisted dock cursors", saved.size());
                }
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to load dock cursors: %s", e.getMessage());
        }
        try {
            String json = cursorStore.decodeString(RECIPIENTS_KEY);
            if (json != null) {
                Map<String, Set<String>> saved = gson.fromJson(json,
                        new TypeToken<Map<String, Set<String>>>(){}.getType());
                if (saved != null) dockRecipients.putAll(saved);
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to load dock recipients: %s", e.getMessage());
        }
    }

    private void saveRecipients() {
        try {
            cursorStore.encode(RECIPIENTS_KEY, gson.toJson(dockRecipients));
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to save dock recipients: %s", e.getMessage());
        }
    }

    private void saveCursors() {
        try {
            String json = gson.toJson(dockCursors);
            cursorStore.encode(CURSORS_KEY, json);
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to save dock cursors: %s", e.getMessage());
        }
    }
}

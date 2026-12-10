package com.fc.freer.manager;

import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.constants.FieldNames;
import com.fc.fc_ajdk.constants.Values;
import com.fc.fc_ajdk.core.crypto.Hash;
import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.DiskItem;
import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.Hex;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.data.DataSyncManager;
import com.fc.freer.tx.TxSender;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.work.WorkKind;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongConsumer;

/**
 * Published works — FEIP21 Text, FEIP24 Image and FEIP25 Video: the lists (mine, everyone's,
 * my deleted ones), the upload of a file to DISK, the fetch of one back, and the carves. The
 * chain holds only the record; the bytes go to DISK and the record names them by {@code did}
 * (sha256x2), so any reader can check what it fetched.
 */
public final class WorkManager {
    private static final String TAG = "WorkManager";

    /** FEIP24 Locations rule 6 (and its twins in FEIP21/25): a publisher SHOULD list no more than 3. */
    public static final int MAX_LOCAS = 3;

    public enum Tab { MINE, DISCOVER, DELETED }

    private WorkManager() {}

    // ---- lists ----

    /** The fields a chain search may look in; {@code null} in {@link #searchChain} means all of them. */
    public enum SearchField {
        TITLE(FieldNames.TITLE), SUMMARY("summary"), PUBLISHER(FieldNames.PUBLISHER), AUTHORS("authors"),
        TYPE("type"), LANG("lang"), ID(FieldNames.ID);

        public final String name;

        SearchField(String name) {
            this.name = name;
        }

        /** Text alone has {@code type}; the media indices have no such field to look in. */
        public static List<SearchField> of(WorkKind kind) {
            List<SearchField> out = new ArrayList<>(Arrays.asList(values()));
            if (!kind.hasType()) out.remove(TYPE);
            return out;
        }
    }

    /**
     * One page of {@code tab}: Mine is this FID's live works, Deleted its deleted ones, Discover
     * everyone's live ones. With {@code text} it is a chain search in {@code field} (all fields
     * when null). Sorted by {@code sortField} (the index field; null for the last update) in the
     * given direction, then by id. {@code after} is the previous page's {@link ChainPage#last}.
     * Null on failure. Blocking.
     */
    public static ChainPage<Work> page(WorkKind kind, Tab tab, String fid, String text, SearchField field,
                                       String sortField, boolean ascending, List<String> after, int size) {
        Fcdsl fcdsl = listFcdsl(kind, tab, fid, text, field, sortField, ascending, after, size);
        ChainPage<Work> page = ChainPage.search(kind.index, fcdsl, Work.class);
        if (page == null) return null;
        // A server whose filters are lax must not put another FID's row under Mine.
        List<Work> kept = new ArrayList<>();
        for (Work row : page.rows) {
            boolean deleted = Boolean.TRUE.equals(row.getDeleted());
            if (tab != Tab.DISCOVER && (fid == null || !fid.equals(row.getPublisher()))) continue;
            if (deleted != (tab == Tab.DELETED)) continue;
            kept.add(row);
        }
        return page.keeping(kept);
    }

    /** The query {@link #page} sends. */
    static Fcdsl listFcdsl(WorkKind kind, Tab tab, String fid, String text, SearchField field,
                           String sortField, boolean ascending, List<String> after, int size) {
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(size);
        com.fc.fc_ajdk.data.apipData.FcQuery query = null;
        if (text != null && !text.isEmpty()) {
            List<String> names = new ArrayList<>();
            if (field != null) {
                names.add(field.name);
            } else {
                for (SearchField f : SearchField.of(kind)) names.add(f.name);
            }
            query = fcdsl.addNewQuery();
            query.addNewMatch().addNewFields(names.toArray(new String[0])).addNewValue(text);
        }
        // In the query beside the match: a second addNewFilter would replace the first.
        if (tab != Tab.DISCOVER) {
            if (query == null) query = fcdsl.addNewQuery();
            query.addNewTerms().addNewFields(FieldNames.PUBLISHER).addNewValues(fid);
        }
        if (tab == Tab.DELETED) {
            fcdsl.addNewFilter().addNewTerms().addNewFields(FieldNames.DELETED).addNewValues(Values.TRUE);
        } else {
            fcdsl.addNewExcept().addNewTerms().addNewFields(FieldNames.DELETED).addNewValues(Values.TRUE);
        }
        String order = ascending ? Values.ASC : Values.DESC;
        String by = sortField == null ? FieldNames.LAST_HEIGHT : sortField;
        fcdsl.addSort(by, order);
        if (!FieldNames.ID.equals(by)) fcdsl.addSort(FieldNames.ID, order);
        if (after != null && !after.isEmpty()) fcdsl.addAfter(after);
        return fcdsl;
    }

    // ---- following ----

    /** A page of a Following feed, and the chain height the server answered at. */
    public static final class FeedPage {
        public final List<Work> rows;
        public final Long bestHeight;

        FeedPage(List<Work> rows, Long bestHeight) {
            this.rows = rows;
            this.bestHeight = bestHeight;
        }
    }

    /**
     * Rows of {@code publishers} changed at or after {@code fromHeight}, oldest first, after
     * {@code after} ({@code [lastHeight, id]} of the previous page's last row). Deleted rows are
     * included: a deletion is news too. Null on failure. Blocking.
     */
    public static FeedPage followedPage(WorkKind kind, List<String> publishers, long fromHeight,
                                        List<String> after, int size) {
        FapiClient client = fapiClient();
        if (client == null || publishers.isEmpty()) return null;
        Fcdsl fcdsl = followedFcdsl(publishers, fromHeight, after, size);
        try {
            List<Work> rows = client.entitySearch(kind.index, fcdsl, Work.class);
            if (rows == null) {
                // No hits is an answer, not a failure; a dead client is a failure.
                return client.getCachedBestHeight() == null ? null
                        : new FeedPage(new ArrayList<>(), client.getCachedBestHeight());
            }
            return new FeedPage(rows, client.getCachedBestHeight());
        } catch (Exception e) {
            TimberLogger.w(TAG, "followedPage %s: %s", kind, e.getMessage());
            return null;
        }
    }

    /** The query {@link #followedPage} sends. */
    static Fcdsl followedFcdsl(List<String> publishers, long fromHeight, List<String> after, int size) {
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(size);
        com.fc.fc_ajdk.data.apipData.FcQuery query = fcdsl.addNewQuery();
        query.addNewTerms().addNewFields(FieldNames.PUBLISHER).addNewValues(publishers.toArray(new String[0]));
        if (fromHeight > 0) query.addNewRange().addNewFields(FieldNames.LAST_HEIGHT).addGte(String.valueOf(fromHeight));
        fcdsl.addSort(FieldNames.LAST_HEIGHT, Values.ASC).addSort(FieldNames.ID, Values.ASC);
        if (after != null) fcdsl.addAfter(after);
        return fcdsl;
    }

    /** {@code fid}'s latest live works, newest first: a newly followed FID's backlog. Blocking. */
    public static FeedPage latest(WorkKind kind, String fid, int size) {
        ChainPage<Work> page = page(kind, Tab.MINE, fid, null, null, null, false, null, size);
        if (page == null) return null;
        List<Work> rows = page.rows;
        FapiClient client = fapiClient();
        return new FeedPage(rows, client == null ? null : client.getCachedBestHeight());
    }

    /** One row of a {@code <index>_history} index: all a feed needs is which op it was. */
    public static class HistoryOp {
        public String op;
    }

    /** The op each of {@code txids} carved, from the kind's history index. Blocking; empty on failure. */
    public static Map<String, String> historyOps(WorkKind kind, List<String> txids) {
        Map<String, String> out = new LinkedHashMap<>();
        FapiClient client = fapiClient();
        if (client == null || txids.isEmpty()) return out;
        for (int start = 0; start < txids.size(); start += 100) {
            List<String> chunk = txids.subList(start, Math.min(start + 100, txids.size()));
            try {
                Map<String, HistoryOp> rows = client.entityByIds(kind.index + "_history", HistoryOp.class,
                        new ArrayList<>(chunk));
                if (rows == null) continue;
                for (Map.Entry<String, HistoryOp> e : rows.entrySet()) {
                    if (e.getValue() != null && e.getValue().op != null) out.put(e.getKey(), e.getValue().op);
                }
            } catch (Exception e) {
                TimberLogger.w(TAG, "historyOps %s: %s", kind, e.getMessage());
            }
        }
        return out;
    }

    // ---- remarks (FEIP22) ----

    /** Java's index for FEIP22 records. */
    public static final String REMARK_INDEX = "remark";
    /** How many remarks a thread reads at once. */
    public static final int REMARK_PAGE = 50;

    /**
     * The query for the live remarks anchored to {@code targetId}, oldest first, as a thread
     * reads. A remark's {@code onId} holds the target's <i>record id</i> (its publish txid) —
     * Mac and iOS fill it the same way — so a remark follows the work through its editions.
     */
    static Fcdsl remarksFcdsl(String targetId, com.fc.fc_ajdk.data.feipData.Remark after, int size) {
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(size);
        fcdsl.addNewQuery().addNewTerms().addNewFields(FieldNames.ON_ID).addNewValues(targetId);
        fcdsl.addNewExcept().addNewTerms().addNewFields(FieldNames.DELETED).addNewValues(Values.TRUE);
        fcdsl.addSort(FieldNames.LAST_HEIGHT, Values.ASC).addSort(FieldNames.ID, Values.ASC);
        if (after != null && after.getLastHeight() != null && after.getId() != null) {
            fcdsl.addAfter(Arrays.asList(String.valueOf(after.getLastHeight()), after.getId()));
        }
        return fcdsl;
    }

    /** One page of the remarks on {@code targetId}; null when the chain could not be read. Blocking. */
    public static List<com.fc.fc_ajdk.data.feipData.Remark> remarksOn(
            String targetId, com.fc.fc_ajdk.data.feipData.Remark after, int size) {
        FapiClient client = fapiClient();
        if (client == null || targetId == null) return null;
        try {
            List<com.fc.fc_ajdk.data.feipData.Remark> rows = client.entitySearch(REMARK_INDEX,
                    remarksFcdsl(targetId, after, size), com.fc.fc_ajdk.data.feipData.Remark.class);
            if (rows == null) {
                // No hits is an answer; a client that has never answered is a failure.
                return client.getCachedBestHeight() == null ? null : new ArrayList<>();
            }
            // A lax server must not put another record's remark, or a deleted one, here.
            List<com.fc.fc_ajdk.data.feipData.Remark> kept = new ArrayList<>();
            for (com.fc.fc_ajdk.data.feipData.Remark row : rows) {
                if (targetId.equals(row.getOnId()) && !Boolean.TRUE.equals(row.isDeleted())) kept.add(row);
            }
            return kept;
        } catch (Exception e) {
            TimberLogger.w(TAG, "remarksOn %s: %s", targetId, e.getMessage());
            return null;
        }
    }

    /** How many remarks a whole thread reads at once. */
    public static final int REMARK_THREAD_PAGE = 100;

    /**
     * The query for every remark in the thread under {@code rootId} — the remarks on it, the
     * remarks on those, and so on — in the order they were carved, so a parent always comes
     * before its replies. Deleted ones are included: a deleted remark still holds its replies.
     */
    static Fcdsl remarkThreadFcdsl(String rootId, com.fc.fc_ajdk.data.feipData.Remark after, int size) {
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(size);
        fcdsl.addNewQuery().addNewTerms().addNewFields(FieldNames.ROOT_ID).addNewValues(rootId);
        fcdsl.addSort(FieldNames.BIRTH_HEIGHT, Values.ASC).addSort(FieldNames.ID, Values.ASC);
        if (after != null && after.getBirthHeight() != null && after.getId() != null) {
            fcdsl.addAfter(Arrays.asList(String.valueOf(after.getBirthHeight()), after.getId()));
        }
        return fcdsl;
    }

    /** One page of the thread under {@code rootId}; null when the chain could not be read. Blocking. */
    public static List<com.fc.fc_ajdk.data.feipData.Remark> remarkThread(
            String rootId, com.fc.fc_ajdk.data.feipData.Remark after, int size) {
        FapiClient client = fapiClient();
        if (client == null || rootId == null) return null;
        try {
            List<com.fc.fc_ajdk.data.feipData.Remark> rows = client.entitySearch(REMARK_INDEX,
                    remarkThreadFcdsl(rootId, after, size), com.fc.fc_ajdk.data.feipData.Remark.class);
            if (rows == null) return client.getCachedBestHeight() == null ? null : new ArrayList<>();
            List<com.fc.fc_ajdk.data.feipData.Remark> kept = new ArrayList<>();
            for (com.fc.fc_ajdk.data.feipData.Remark row : rows) {
                if (rootId.equals(row.getRootId())) kept.add(row);
            }
            return kept;
        } catch (Exception e) {
            TimberLogger.w(TAG, "remarkThread %s: %s", rootId, e.getMessage());
            return null;
        }
    }

    /** How many live remarks the thread under {@code rootId} holds; null when unknown. Blocking. */
    public static Long remarkThreadCount(String rootId) {
        FapiClient client = fapiClient();
        if (client == null || rootId == null) return null;
        try {
            Fcdsl fcdsl = new Fcdsl();
            fcdsl.setEntity(REMARK_INDEX);
            fcdsl.addSize(1);
            fcdsl.addNewQuery().addNewTerms().addNewFields(FieldNames.ROOT_ID).addNewValues(rootId);
            fcdsl.addNewExcept().addNewTerms().addNewFields(FieldNames.DELETED).addNewValues(Values.TRUE);
            com.fc.fc_ajdk.fapi.message.FapiResponse response = client.search(fcdsl);
            if (response == null) return null;
            // No hits comes back as an error code, not as a total of 0.
            if (!Integer.valueOf(0).equals(response.getCode())) return 0L;
            return response.getTotal();
        } catch (Exception e) {
            TimberLogger.w(TAG, "remarkThreadCount %s: %s", rootId, e.getMessage());
            return null;
        }
    }

    /**
     * A remark on {@code onId}: a title (required), an optional summary — both carved — and
     * optionally {@code did}, the DISK file holding a longer text.
     */
    public static String remarkPublishJson(String title, String onId, String did, String summary, List<String> locas) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "publish");
        put(data, "title", title);
        put(data, "did", did);
        put(data, "onId", onId);
        if (did != null) put(data, "format", "text/plain");
        put(data, "summary", summary);
        if (locas != null && !locas.isEmpty()) data.put("locas", locas);
        return remarkEnvelope(data);
    }

    public static String remarkDeleteJson(List<String> remarkIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "delete");
        data.put("remarkIds", remarkIds);
        return remarkEnvelope(data);
    }

    private static String remarkEnvelope(Map<String, Object> data) {
        Feip feip = Feip.fromProtocolName(Feip.FeipProtocol.REMARK);
        feip.setData(data);
        return feip.toJson();
    }

    // ---- carves ----

    /**
     * A rating of 0 to 5, weighted by the coin-days the carve spends. The publisher's own
     * rating is ignored by the parser, so the caller does not offer it.
     */
    public static String rateJson(WorkKind kind, String workId, int rate, String cause) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "rate");
        data.put(kind.subjectKey(), workId);
        data.put("rate", rate);
        if (cause != null && !cause.trim().isEmpty()) data.put("cause", cause.trim());
        return envelope(kind, data);
    }

    /** The fields a publish or update carries. Blank strings and empty lists are left out. */
    public static final class Fields {
        public String title;
        public String did;
        public String lang;
        public List<String> authors;
        public String type;
        public String format;
        public String summary;
        public List<String> locas;
        public String cover;
    }

    public static String publishJson(WorkKind kind, Fields fields) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "publish");
        fill(kind, data, fields);
        return envelope(kind, data);
    }

    /** Every field is sent: an update replaces the record, nulls included. */
    public static String updateJson(WorkKind kind, String workId, Fields fields) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "update");
        data.put(kind.subjectKey(), workId);
        fill(kind, data, fields);
        return envelope(kind, data);
    }

    public static String deleteJson(WorkKind kind, List<String> workIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "delete");
        data.put(kind.subjectsKey(), workIds);
        return envelope(kind, data);
    }

    public static String recoverJson(WorkKind kind, List<String> workIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("op", "recover");
        data.put(kind.subjectsKey(), workIds);
        return envelope(kind, data);
    }

    public static boolean fitsOpReturn(String feipJson) {
        return feipJson.getBytes(StandardCharsets.UTF_8).length <= Constants.MaxOpReturnSize;
    }

    private static void fill(WorkKind kind, Map<String, Object> data, Fields f) {
        put(data, "title", f.title);
        put(data, "did", f.did);
        put(data, "lang", f.lang);
        if (f.authors != null && !f.authors.isEmpty()) data.put("authors", f.authors);
        if (kind.hasType()) put(data, "type", f.type);
        put(data, "format", f.format);
        put(data, "summary", f.summary);
        if (f.locas != null && !f.locas.isEmpty()) data.put("locas", f.locas);
        if (kind.hasCover()) put(data, "cover", f.cover);
    }

    private static void put(Map<String, Object> data, String key, String value) {
        if (value != null && !value.trim().isEmpty()) data.put(key, value);
    }

    private static String envelope(WorkKind kind, Map<String, Object> data) {
        Feip feip = Feip.fromName(kind.protocolName);
        feip.setData(data);
        return feip.toJson();
    }

    public interface CarveCallback {
        /** On the main thread. */
        void onCarved(String txId);
        /** On the main thread; the message is ready to show. */
        void onFailed(String message);
    }

    /**
     * Signs and broadcasts {@code feipJson} from {@code fid}. Blocking (call off the main
     * thread); the callback runs on the main thread. A watch-only FID gets the unsigned TX as QR.
     */
    public static void carve(Activity activity, String fid, byte[] prikey, String feipJson, CarveCallback callback) {
        TxSender txSender = new TxSender();
        txSender.carveSimpleFeip(activity, fid, feipJson, prikey, CashManager.getInstance(), new TxHandler(),
                fapiClient(), new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        activity.runOnUiThread(() -> callback.onCarved(txId));
                    }

                    @Override
                    public void onError(String errorMessage) {
                        activity.runOnUiThread(() -> callback.onFailed(errorMessage));
                    }

                    @Override
                    public void onUnsignedTx(RawTxInfo rawTxInfo) {
                        activity.runOnUiThread(() -> {
                            callback.onFailed(activity.getString(R.string.cannot_sign_transaction));
                            txSender.showUnsignedTxAsQR(activity, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        activity.runOnUiThread(() -> txSender.showSignedTxAsQR(activity, signedTxHex));
                    }
                });
    }

    // ---- upload ----

    /** A file on DISK: what a publish or update record names. */
    public static final class Upload {
        public final String did;
        public final String format;
        public final List<String> locas;
        public final File file;

        Upload(String did, String format, List<String> locas, File file) {
            this.did = did;
            this.format = format;
            this.locas = locas;
            this.file = file;
        }
    }

    /** Thrown with a message ready to show. */
    public static final class UploadException extends Exception {
        public UploadException(String message) {
            super(message);
        }
    }

    /**
     * Copies the file at {@code uri} into the app, uploads it to the default DISK for good
     * (unencrypted: a published work is public), and returns what the record names. Blocking.
     * {@code progress} gets the bytes sent so far, off the main thread; it may be null.
     */
    public static Upload upload(Context context, String fid, WorkKind kind, Uri uri, LongConsumer progress)
            throws UploadException {
        String name = displayName(context, uri, kind);
        File file = new File(uploadDir(context), System.currentTimeMillis() + "_" + safeName(name));
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(file)) {
            if (in == null) throw new UploadException(context.getString(kind.readFailed));
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > kind.maxBytes) {
                    throw new UploadException(context.getString(kind.tooLarge, kind.maxBytes >> 20));
                }
                out.write(buffer, 0, n);
            }
        } catch (UploadException e) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw e;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw new UploadException(context.getString(kind.readFailed));
        }
        return uploadFile(context, fid, kind, file, name, context.getContentResolver().getType(uri), progress);
    }

    /** Text typed on this phone, uploaded as a UTF-8 file. */
    public static Upload uploadText(Context context, String fid, String body, String name, String format,
                                    LongConsumer progress) throws UploadException {
        File file = new File(uploadDir(context), System.currentTimeMillis() + "_" + safeName(name));
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw new UploadException(context.getString(WorkKind.TEXT.readFailed));
        }
        return uploadFile(context, fid, WorkKind.TEXT, file, name, format, progress);
    }

    private static Upload uploadFile(Context context, String fid, WorkKind kind, File file, String name,
                                     String format, LongConsumer progress) throws UploadException {
        if (format != null && !accepts(kind, format)) format = null;

        String did;
        try {
            byte[] hash = Hash.sha256x2Bytes(file);
            if (hash == null) throw new UploadException(context.getString(kind.readFailed));
            did = Hex.toHex(hash);
        } catch (UploadException e) {
            throw e;
        } catch (Exception e) {
            throw new UploadException(context.getString(kind.readFailed));
        }

        HatManager hatManager = HatManager.getInstance(context, fid);
        Hat hat = hatManager.getHatById(did);
        if (hat == null) {
            hat = new Hat();
            hat.setId(did);
            hat.setName(name);
            hat.setSize(file.length());
            hat.setBorn(System.currentTimeMillis());
            hat.setLast(System.currentTimeMillis());
            hat.setState(Hat.DataState.ACTIVE);
            if (format != null) hat.setTypes(Collections.singletonList(format));
            hatManager.addHat(hat);
        }
        DataSyncManager sync = new DataSyncManager(context, hatManager);
        DiskItem item = sync.uploadRawData(file, hat, true, null, progress);
        if (item == null) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            String why = sync.getLastError();
            throw new UploadException(context.getString(R.string.image_upload_failed)
                    + (why == null || why.isEmpty() ? "" : ": " + why));
        }

        List<String> locas = new ArrayList<>();
        for (String loca : hat.getLocas() == null ? Collections.<String>emptyList() : hat.getLocas()) {
            boolean disk = loca.startsWith(DataSyncManager.SID_LOCATION_PREFIX)
                    || (loca.startsWith(DataSyncManager.FUDP_LOCATION_PREFIX)
                        && !loca.equals(DataSyncManager.FUDP_LOCATION_PREFIX + "unknown"));
            if (disk && !locas.contains(loca)) locas.add(loca);
            if (locas.size() == MAX_LOCAS) break;
        }
        File kept = file;
        if (kind == WorkKind.IMAGE) {
            TokenLogoManager.getInstance(context).seed(did, file);
        } else {
            // Opening the work right after publishing it should not download it again.
            File cached = cachedFile(context, did);
            if (cached.exists() || file.renameTo(cached)) {
                kept = cached;
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
        return new Upload(did, format, locas, kept);
    }

    private static boolean accepts(WorkKind kind, String format) {
        for (String pattern : kind.mimeTypes) {
            if (pattern.endsWith("/*") ? format.startsWith(pattern.substring(0, pattern.length() - 1))
                    : format.equals(pattern)) {
                return true;
            }
        }
        return false;
    }

    private static File uploadDir(Context context) {
        File dir = new File(context.getCacheDir(), "work_upload");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static String safeName(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String displayName(Context context, Uri uri, WorkKind kind) {
        try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {
            // Falls back below.
        }
        return kind.index;
    }

    // ---- fetch ----

    /** Where a fetched (or just uploaded) Text or Video body is kept, named by its did. */
    public static File cachedFile(Context context, String did) {
        File dir = new File(context.getCacheDir(), "works");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, did.toLowerCase());
    }

    /**
     * The work's bytes, from this phone or else from its DISK locations and this FID's DISK,
     * kept only when they hash to the record's did. Null when no copy matches. Blocking.
     */
    public static File fetch(Context context, WorkKind kind, Work work) {
        return fetch(context, kind, work, null);
    }

    /** {@link #fetch(Context, WorkKind, Work)}, reporting the download's progress. */
    public static File fetch(Context context, WorkKind kind, Work work, java.util.function.LongConsumer progress) {
        String did = work.getDid();
        if (did == null || !did.toLowerCase().matches("[0-9a-f]{64}")) return null;
        File cached = cachedFile(context, did);
        if (cached.exists() && cached.length() > 0) return cached;
        // One fetch per work at a time: a second request (the viewer opened twice) waits here,
        // shown the running download's progress, then finds its file in the cache instead of
        // downloading it again, and never deletes the temp file the first one is writing.
        return com.fc.freer.data.SharedDownload.run("work-fetch:" + did.toLowerCase(), progress,
                progress instanceof DataSyncManager.TransferProgress, shared -> {
            if (cached.exists() && cached.length() > 0) return cached;
            File tmp = new File(cached.getPath() + ".part");
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            boolean ok = new DataSyncManager(context, null).downloadVerified(did, work.getLocas(), work.getPublisher(), tmp, kind.maxBytes, shared);
            if (!ok || !tmp.renameTo(cached)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            return cached;
        });
    }

    // ---- carved here, not yet indexed ----

    private static final Map<String, Work> recent = new ConcurrentHashMap<>();

    /** A record this phone just carved: listed under Mine until the index returns it. */
    public static void noteCarved(Context context, WorkKind kind, Work work) {
        if (work == null || work.getId() == null) return;
        recent.put(kind.name() + ":" + work.getId(), work);
        if (kind == WorkKind.IMAGE) TokenLogoManager.getInstance(context).remember(work);
    }

    /** {@code page} (the first page of Mine) with this FID's not-yet-indexed carves ahead of it. */
    public static List<Work> withRecent(WorkKind kind, String fid, List<Work> page) {
        List<Work> out = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        for (Work work : page) listed.add(work.getId());
        String prefix = kind.name() + ":";
        for (Map.Entry<String, Work> entry : recent.entrySet()) {
            if (!entry.getKey().startsWith(prefix)) continue;
            Work work = entry.getValue();
            if (listed.contains(work.getId())) {
                recent.remove(entry.getKey());
            } else if (fid != null && fid.equals(work.getPublisher()) && !Boolean.TRUE.equals(work.getDeleted())) {
                out.add(work);
            }
        }
        out.addAll(page);
        return out;
    }

    // ---- helpers ----

    public static List<String> splitList(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String part : text.split("[,，\\n]")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !out.contains(trimmed)) out.add(trimmed);
        }
        return out;
    }

    public static boolean isOwner(Work work, String fid) {
        return work != null && fid != null && fid.equals(work.getPublisher());
    }

    private static FapiClient fapiClient() {
        Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        return client instanceof FapiClient fapi ? fapi : null;
    }
}

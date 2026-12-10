package com.fc.freer.statement;

import com.fc.fc_ajdk.constants.FieldNames;
import com.fc.fc_ajdk.constants.IndicesNames;
import com.fc.fc_ajdk.constants.Values;
import com.fc.fc_ajdk.core.crypto.Hash;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.data.feipData.Statement;
import com.fc.fc_ajdk.data.feipData.StatementOpData;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.Hex;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.utils.ApiCenter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FEIP8 Statements: formal, irrevocable declarations whose text is carved on the chain itself
 * (no DISK, no update, no delete), as on Freer Mac's {@code PublishService} statements. The
 * index is {@code statement}; its rows carry {@code publisher}, {@code birthHeight} and
 * {@code birthTime} and never change.
 */
public final class StatementManager {
    private static final String TAG = "StatementManager";
    public static final String INDEX = IndicesNames.STATEMENT;

    public enum Tab { MINE, DISCOVER }

    /** The fields a chain search may look in; {@code null} means all of them. */
    public enum SearchField {
        TITLE(FieldNames.TITLE), CONTENT("content"), PUBLISHER(FieldNames.PUBLISHER), ID(FieldNames.ID);

        public final String name;

        SearchField(String name) {
            this.name = name;
        }
    }

    private StatementManager() {}

    // ---- lists ----

    /**
     * One page of {@code tab}: Mine is this FID's statements, Discover everyone's. With
     * {@code text} it is a chain search in {@code field} (all fields when null). Sorted by
     * {@code sortField} (null for the newest) then by id. Null on failure. Blocking.
     */
    public static ChainPage<Statement> page(Tab tab, String fid, String text, SearchField field,
                                            String sortField, boolean ascending, List<String> after, int size) {
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(size);
        com.fc.fc_ajdk.data.apipData.FcQuery query = null;
        if (text != null && !text.isEmpty()) {
            List<String> names = new ArrayList<>();
            if (field != null) {
                names.add(field.name);
            } else {
                for (SearchField f : SearchField.values()) names.add(f.name);
            }
            query = fcdsl.addNewQuery();
            query.addNewMatch().addNewFields(names.toArray(new String[0])).addNewValue(text);
        }
        if (tab == Tab.MINE) {
            if (query == null) query = fcdsl.addNewQuery();
            query.addNewTerms().addNewFields(FieldNames.PUBLISHER).addNewValues(fid);
        }
        String order = ascending ? Values.ASC : Values.DESC;
        String by = sortField == null ? FieldNames.BIRTH_HEIGHT : sortField;
        fcdsl.addSort(by, order);
        if (!FieldNames.ID.equals(by)) fcdsl.addSort(FieldNames.ID, order);
        if (after != null && !after.isEmpty()) fcdsl.addAfter(after);
        ChainPage<Statement> page = ChainPage.search(INDEX, fcdsl, Statement.class);
        if (page == null || tab != Tab.MINE) return page;
        // A server whose filters are lax must not put another FID's row under Mine.
        List<Statement> kept = new ArrayList<>();
        for (Statement row : page.rows) if (fid != null && fid.equals(row.getPublisher())) kept.add(row);
        return page.keeping(kept);
    }

    // ---- following ----

    /** A page of the Following feed, and the chain height the server answered at. */
    public static final class FeedPage {
        public final List<Statement> rows;
        public final Long bestHeight;

        FeedPage(List<Statement> rows, Long bestHeight) {
            this.rows = rows;
            this.bestHeight = bestHeight;
        }
    }

    /**
     * Statements of {@code publishers} carved at or after {@code fromHeight}, oldest first,
     * after {@code after} ({@code [birthHeight, id]} of the previous page's last row). Null on
     * failure. Blocking.
     */
    public static FeedPage followedPage(List<String> publishers, long fromHeight, List<String> after, int size) {
        FapiClient client = fapiClient();
        if (client == null || publishers.isEmpty()) return null;
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(size);
        com.fc.fc_ajdk.data.apipData.FcQuery query = fcdsl.addNewQuery();
        query.addNewTerms().addNewFields(FieldNames.PUBLISHER).addNewValues(publishers.toArray(new String[0]));
        if (fromHeight > 0) query.addNewRange().addNewFields(FieldNames.BIRTH_HEIGHT).addGte(String.valueOf(fromHeight));
        fcdsl.addSort(FieldNames.BIRTH_HEIGHT, Values.ASC).addSort(FieldNames.ID, Values.ASC);
        if (after != null) fcdsl.addAfter(after);
        try {
            List<Statement> rows = client.entitySearch(INDEX, fcdsl, Statement.class);
            if (rows == null) {
                // No hits is an answer, not a failure; a dead client is a failure.
                return client.getCachedBestHeight() == null ? null
                        : new FeedPage(new ArrayList<>(), client.getCachedBestHeight());
            }
            return new FeedPage(rows, client.getCachedBestHeight());
        } catch (Exception e) {
            TimberLogger.w(TAG, "followedPage: %s", e.getMessage());
            return null;
        }
    }

    /** {@code fid}'s latest statements, newest first: a newly followed FID's backlog. Blocking. */
    public static FeedPage latest(String fid, int size) {
        ChainPage<Statement> page = page(Tab.MINE, fid, null, null, null, false, null, size);
        if (page == null) return null;
        FapiClient client = fapiClient();
        return new FeedPage(page.rows, client == null ? null : client.getCachedBestHeight());
    }

    // ---- carving ----

    /**
     * The FEIP8 carve: {@code {"title":…,"content":…,"confirm":…}}, empty fields left out and
     * {@code confirm} always the exact phrase the parser compares with equals. Null when both
     * title and content are empty.
     */
    public static String carveJson(String title, String content) {
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        if (t.isEmpty() && c.isEmpty()) return null;
        Map<String, Object> data = new LinkedHashMap<>();
        if (!t.isEmpty()) data.put(FieldNames.TITLE, t);
        if (!c.isEmpty()) data.put("content", c);
        data.put("confirm", StatementOpData.CONFIRM);
        Feip feip = Feip.fromProtocolName(Feip.FeipProtocol.STATEMENT);
        feip.setData(data);
        return feip.toJson();
    }

    /**
     * How many more UTF-8 bytes of content fit before the carve passes the OP_RETURN limit:
     * measured on the encoded envelope, since JSON escaping makes a character count wrong.
     * Negative once over.
     */
    public static int remainingBytes(String title, String content) {
        String probe = content == null || content.trim().isEmpty() ? "x" : content;
        String json = carveJson(title, probe);
        int used = json == null ? 0 : json.getBytes(StandardCharsets.UTF_8).length;
        if (content == null || content.trim().isEmpty()) used -= 1;
        return com.fc.fc_ajdk.constants.Constants.MaxOpReturnSize - used;
    }

    public static boolean fits(String json) {
        return json != null && WorkManager.fitsOpReturn(json);
    }

    /** The id a draft carries before it has a txid: sha256x2 of the carve it would make. */
    public static String localId(String title, String content) {
        String json = carveJson(title, content);
        String basis = json != null ? json : (title + "\u001F" + content + "\u001F" + System.nanoTime());
        return Hex.toHex(Hash.sha256x2(basis.getBytes(StandardCharsets.UTF_8)));
    }

    /** The list label: the title, else the content's first line, else the id. */
    public static String label(Statement s) {
        if (s.getTitle() != null && !s.getTitle().trim().isEmpty()) return s.getTitle().trim();
        if (s.getContent() != null && !s.getContent().trim().isEmpty()) {
            String first = s.getContent().trim().split("\n", 2)[0];
            return first.length() > 60 ? first.substring(0, 60) + "…" : first;
        }
        return s.getId() == null ? "" : s.getId();
    }

    private static FapiClient fapiClient() {
        Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        return client instanceof FapiClient fapi ? fapi : null;
    }
}

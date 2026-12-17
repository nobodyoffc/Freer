package com.fc.freer.manager;

import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fchData.Cash;
import com.fc.fc_ajdk.fapi.FapiCode;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.message.FapiResponse;
import com.fc.fc_ajdk.utils.ObjectUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.fc.fc_ajdk.constants.FieldNames.BIRTH_INDEX;
import static com.fc.fc_ajdk.constants.FieldNames.BIRTH_TX_INDEX;
import static com.fc.fc_ajdk.constants.FieldNames.CASH;
import static com.fc.fc_ajdk.constants.FieldNames.ID;
import static com.fc.fc_ajdk.constants.FieldNames.LAST_HEIGHT;
import static com.fc.fc_ajdk.constants.FieldNames.OWNER;
import static com.fc.fc_ajdk.constants.FieldNames.VALID;
import static com.fc.fc_ajdk.constants.Values.ASC;
import static com.fc.fc_ajdk.constants.Values.DESC;
import static com.fc.fc_ajdk.constants.Values.TRUE;

/** Stage a whole requested batch before publishing any rows, flags or cursors. */
final class CashPages {
    private CashPages() {}

    record Batch(List<Cash> rows, FapiResponse last, boolean more) {}

    static Batch read(FapiClient client, String fid, List<String> after, boolean valid, boolean ascending,
                      int size, int pageLimit) {
        return collect(client, fid, after, valid, ascending, size, pageLimit, null);
    }

    static Batch rollback(FapiClient client, String fid, long fromHeight, int size) {
        return collect(client, fid, null, false, true, size, Integer.MAX_VALUE, fromHeight);
    }

    static Batch snapshot(FapiClient client, String fid, int size, int pageLimit) {
        Batch batch = read(client, fid, null, true, false, size, pageLimit);
        return batch == null || batch.more() ? null : batch;
    }

    // Null means the entire fetch failed. A successful bounded batch may explicitly have more pages.
    private static Batch collect(FapiClient client, String fid, List<String> after, boolean valid,
                                 boolean ascending, int size, int pageLimit, Long rollback) {
        if (client == null || fid == null || fid.isEmpty() || size < 1 || pageLimit < 1) return null;
        boolean fromStart = after == null || after.isEmpty();
        Set<List<String>> cursors = new HashSet<>();
        if (!fromStart) cursors.add(List.copyOf(after));
        Set<String> ids = new HashSet<>();
        List<Cash> rows = new ArrayList<>();
        Long expected = null;
        for (int page = 0; page < pageLimit; page++) {
            Fcdsl q = new Fcdsl();
            q.setEntity(CASH);
            q.addNewQuery();
            if (rollback != null) {
                q.getQuery().addNewTerms().addNewFields(OWNER).addNewValues(fid);
                q.getQuery().addNewRange().addNewFields(LAST_HEIGHT).addGt(Long.toString(rollback));
                q.addSort(LAST_HEIGHT, ASC).addSort(ID, ASC);
            } else {
                if (valid) q.getQuery().addNewTerms().addNewFields(VALID).addNewValues(TRUE);
                q.getQuery().addNewEquals().addNewFields(OWNER).addNewValues(fid);
                String order = ascending ? ASC : DESC;
                q.addSort(LAST_HEIGHT, order).addSort(BIRTH_TX_INDEX, order)
                        .addSort(BIRTH_INDEX, order).addSort(ID, order);
            }
            q.addSize(size);
            if (after != null && !after.isEmpty()) q.addAfter(after);

            // Never consult shared lastResponse. Another request may have replaced it.
            FapiResponse r = valid ? client.query("base.cashValid",q) : client.search(q);
            if (r == null || r.getCode() == null) return null;
            Long total = r.getTotal();
            if (total != null && (total < 0 || expected != null && !expected.equals(total))) return null;
            if (total != null) expected = total;
            if (r.getCode() == FapiCode.NOT_FOUND || r.getCode() == 1011) {
                if (r.getData() != null || r.getGot() != null && r.getGot() != 0
                        || r.getLast() != null && !r.getLast().isEmpty()) return null;
                // Bare 404 is still used by older servers. It cannot cancel an advertised remainder.
                // For a destructive rollback require positive evidence of an empty page.
                if (rollback != null && (r.getGot() == null || total == null)) return null;
                if (fromStart && expected != null && rows.size() != expected) return null;
                if (!rows.isEmpty() && (r.getGot() == null || total == null)) return null;
                return new Batch(rows,r,false);
            }
            if (r.getCode() != FapiCode.SUCCESS || r.getData() == null) return null;
            List<Cash> data = ObjectUtils.objectToList(r.getData(),Cash.class);
            if (data == null || data.size() > size || r.getGot() != null && r.getGot() != data.size()) return null;
            for (Cash cash : data) {
                if (cash == null || cash.getId() == null || cash.getId().isEmpty() || !ids.add(cash.getId())
                        || !fid.equals(cash.getOwner()) || cash.isValid() == null || valid && !cash.isValid()) return null;
                cash.setOnChain(true);
                rows.add(cash);
            }
            // ES totals cover the entire query, including rows before an initial search_after.
            if (expected != null && rows.size() > expected) return null;
            if (fromStart && expected != null && rows.size() == expected) return new Batch(rows,r,false);
            if (data.size() < size) {
                if (fromStart && expected != null) return null;
                return new Batch(rows,r,false);
            }
            after = r.getLast();
            if (after == null || after.isEmpty() || !cursors.add(List.copyOf(after))) return null;
            // Avoid an open-ended chain of billed requests without a declared result count.
            if (pageLimit == Integer.MAX_VALUE && expected == null) return null;
            if (page == pageLimit-1) return new Batch(rows,r,true);
        }
        return null;
    }
}

package com.fc.freer.listing;

import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.message.FapiResponse;
import com.fc.fc_ajdk.utils.ObjectUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.utils.ApiCenter;

import java.util.ArrayList;
import java.util.List;

/**
 * One page of a {@code base.search}, with the server's own cursor for the next page.
 *
 * <p><b>Why the server's cursor.</b> {@code after} must hold the values of the page's sort keys
 * for its last row, in sort order. Building it from a row ({@code [lastHeight, id]}) is right
 * only for the default sort; for any other sort it skips or repeats rows. The server already
 * sends those values back as {@code last}, so a list that sorts by anything pages from that.
 */
public final class ChainPage<T> {
    private static final String TAG = "ChainPage";

    public final List<T> rows;
    /** What to send as {@code after} for the next page; null when the server sent none. */
    public final List<String> last;
    /** How many rows the server returned, before any were dropped here. */
    public final int served;
    public final Long total;

    public ChainPage(List<T> rows, List<String> last, int served, Long total) {
        this.rows = rows;
        this.last = last;
        this.served = served;
        this.total = total;
    }

    /** The same page with only {@code kept} of its rows; the cursor and count are the server's. */
    public ChainPage<T> keeping(List<T> kept) {
        return new ChainPage<>(kept, last, served, total);
    }

    /** One page of {@code index}. Null when the server could not be asked or refused. Blocking. */
    public static <T> ChainPage<T> search(String index, Fcdsl fcdsl, Class<T> type) {
        Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        if (!(client instanceof FapiClient)) return null;
        try {
            fcdsl.setEntity(index.toLowerCase());
            FapiResponse response = ((FapiClient) client).search(fcdsl);
            // A search that matches nothing is answered NOT_FOUND: an empty page, not a failure.
            if (response != null && response.getCode() != null
                    && response.getCode() == com.fc.fc_ajdk.fapi.FapiCode.NOT_FOUND) {
                return new ChainPage<>(new ArrayList<>(), null, 0, 0L);
            }
            if (response == null || response.getCode() == null || response.getCode() != 0) {
                TimberLogger.w(TAG, "search %s: %s", index, response == null ? "no answer" : response.getMessage());
                return null;
            }
            List<T> rows = response.getData() == null ? new ArrayList<>()
                    : ObjectUtils.objectToList(response.getData(), type);
            if (rows == null) rows = new ArrayList<>();
            return new ChainPage<>(rows, response.getLast(), rows.size(), response.getTotal());
        } catch (Exception e) {
            TimberLogger.w(TAG, "search %s: %s", index, e.getMessage());
            return null;
        }
    }
}

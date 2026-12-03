package com.fc.freer.favorite;

import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.utils.ApiCenter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reads a kind's favorites back from the chain, all in one {@code base.getByIds}. */
public final class FavoriteSync {
    private static final String TAG = "FavoriteSync";

    private FavoriteSync() {}

    /**
     * Refreshes {@code kind}'s snapshots in {@code fid}'s store. Blocking. False when the server
     * could not be asked or did not answer; the store is then left as it was.
     */
    public static boolean refresh(String fid, FavoriteKind kind) {
        FavoriteStore store = new FavoriteStore(fid);
        List<String> ids = new ArrayList<>();
        for (FavoriteStore.FavoriteItem item : store.list(kind)) ids.add(item.getItemId());
        if (ids.isEmpty()) return true;
        Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        if (!(client instanceof FapiClient)) return false;
        try {
            Map<String, ?> found = ((FapiClient) client).entityByIds(kind.index, kind.entityClass, ids);
            if (found == null) return false;
            store.refreshed(kind, found);
            return true;
        } catch (Exception e) {
            TimberLogger.w(TAG, "refresh %s: %s", kind, e.getMessage());
            return false;
        }
    }
}

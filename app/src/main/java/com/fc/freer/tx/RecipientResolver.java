package com.fc.freer.tx;

import android.app.Activity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fc.fc_ajdk.constants.FieldNames;
import com.fc.fc_ajdk.constants.IndicesNames;
import com.fc.fc_ajdk.core.crypto.KeyTools;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fchData.Freer;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.utils.ApiCenter;

import java.util.List;

/**
 * Turns what the user typed as a payee — a FID or a CID — into the FID to pay.
 *
 * A CID is {@code name_suffix}, the suffix being the end of its owner's FID. It is
 * looked up on chain among every FID's used CIDs, so an old CID still finds its
 * owner; {@link Result#isOldCid()} tells the caller to warn. The found FID must end
 * with the suffix, or it is refused.
 */
public final class RecipientResolver {
    private static final String TAG = "RecipientResolver";
    private static final String BASE58_CHARS =
            "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    private RecipientResolver() {}

    public static final class Result {
        /** The FID to pay. */
        @NonNull public final String fid;
        /** The CID the user typed, or null when they typed a FID. */
        @Nullable public final String cid;
        /** The owner's current CID, or null when unknown. */
        @Nullable public final String currentCid;

        Result(@NonNull String fid, @Nullable String cid, @Nullable String currentCid) {
            this.fid = fid;
            this.cid = cid;
            this.currentCid = currentCid;
        }

        /** True when a CID was typed and its owner has since changed to another one. */
        public boolean isOldCid() {
            return cid != null && currentCid != null && !cid.equals(currentCid);
        }
    }

    public interface Callback {
        void onResolved(@NonNull Result result);

        void onFailed(@NonNull String message);
    }

    /** Whether {@code text} has the shape of a CID: a name, '_', and a Base58 suffix. */
    public static boolean looksLikeCid(@Nullable String text) {
        if (text == null) return false;
        int underscore = text.lastIndexOf('_');
        if (underscore <= 0 || underscore == text.length() - 1) return false;
        String suffix = text.substring(underscore + 1);
        for (int i = 0; i < suffix.length(); i++) {
            if (BASE58_CHARS.indexOf(suffix.charAt(i)) < 0) return false;
        }
        return true;
    }

    /**
     * Resolves {@code input}. A FID answers at once on the calling thread; a CID is
     * looked up off it and answered on the UI thread, unless the activity has gone.
     */
    public static void resolve(@NonNull Activity activity, @Nullable String input, @NonNull Callback callback) {
        String text = input == null ? "" : input.trim();
        if (KeyTools.isGoodFid(text)) {
            callback.onResolved(new Result(text, null, null));
            return;
        }
        if (!looksLikeCid(text)) {
            callback.onFailed(activity.getString(R.string.invalid_fid_or_cid));
            return;
        }

        new Thread(() -> {
            Result result = null;
            String error = null;
            try {
                result = lookUp(text);
                if (result == null) error = activity.getString(R.string.cid_not_found, text);
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error resolving CID %s: %s", text, e.getMessage());
                error = activity.getString(R.string.failed_error_msg, e.getMessage());
            }
            Result finalResult = result;
            String finalError = error;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (finalResult != null) callback.onResolved(finalResult);
                else callback.onFailed(finalError);
            });
        }).start();
    }

    /** Runs off the UI thread. Null when no FID owns {@code cid}. */
    @Nullable
    private static Result lookUp(@NonNull String cid) {
        String suffix = cid.substring(cid.lastIndexOf('_') + 1);
        CidFidManager cache = CidFidManager.getInstance();

        // A cached mapping that is still the FID's current CID needs no network
        String cachedFid = cache == null ? null : cache.getFidByCid(cid);
        if (cachedFid != null && cachedFid.endsWith(suffix) && KeyTools.isGoodFid(cachedFid)
                && cid.equals(cache.getCidByFid(cachedFid))) {
            return new Result(cachedFid, cid, cid);
        }

        FapiClient fapiClient = (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        List<Freer> freers = null;
        if (fapiClient != null) {
            Fcdsl fcdsl = new Fcdsl();
            fcdsl.setEntity(IndicesNames.FREER);
            fcdsl.addNewFilter().addNewTerms().addNewFields(FieldNames.USED_CIDS).addNewValues(cid);
            freers = fapiClient.freerSearch(fcdsl);
        }

        if (freers != null) {
            for (Freer freer : freers) {
                if (freer == null || freer.getId() == null) continue;
                String fid = freer.getId();
                boolean used = freer.getUsedCids() != null && freer.getUsedCids().contains(cid);
                if (!used && !cid.equals(freer.getCid())) continue;
                if (!fid.endsWith(suffix) || !KeyTools.isGoodFid(fid)) {
                    TimberLogger.w(TAG, "CID %s found on %s, whose FID does not end with its suffix", cid, fid);
                    continue;
                }
                String currentCid = freer.getCid();
                if (cache != null && currentCid != null && !currentCid.isEmpty()) {
                    cache.add(fid, currentCid);
                }
                return new Result(fid, cid, currentCid);
            }
            return null;
        }

        // Chain not reachable: a cached owner is still the owner, as a CID is never reused
        if (cachedFid != null && cachedFid.endsWith(suffix) && KeyTools.isGoodFid(cachedFid)) {
            return new Result(cachedFid, cid, cache.getCidByFid(cachedFid));
        }
        throw new IllegalStateException("FAPI unavailable");
    }
}

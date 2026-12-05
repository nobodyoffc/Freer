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
import com.fc.freer.manager.ContactManager;
import com.fc.fc_ajdk.data.feipData.Contact;
import com.fc.freer.utils.ApiCenter;

import java.util.List;

/**
 * Turns what the user typed as a payee — a FID or a CID — into the FID to pay.
 *
 * A CID is {@code name_suffix}, the suffix being the end of its owner's FID. It is
 * looked up on chain among every FID's used CIDs, so an old CID still finds its
 * owner; {@link Result#isOldCid()} tells the caller to warn. The found FID must end
 * with the suffix, or it is refused. Contacts and {@link CidFidManager} are asked
 * before the chain.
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

    /**
     * Runs off the UI thread. Null when no FID owns {@code cid}. Contacts and the
     * CID cache answer when they know the CID is still its owner's current one;
     * otherwise the chain does, and when the chain can't be reached a known owner
     * still answers, as a CID never changes hands.
     */
    @Nullable
    private static Result lookUp(@NonNull String cid) {
        String suffix = cid.substring(cid.lastIndexOf('_') + 1);
        CidFidManager cache = CidFidManager.getInstance();

        String knownFid = null;
        String knownCurrent = null;
        ContactManager contacts = ContactManager.getInstance();
        Contact contact = contacts == null ? null : contacts.getContactByCid(cid);
        if (contact != null && owns(contact.getFid(), suffix)) {
            knownFid = contact.getFid();
            knownCurrent = contact.getCid();
        } else if (cache != null) {
            String cachedFid = cache.getFidByCid(cid);
            if (owns(cachedFid, suffix)) {
                knownFid = cachedFid;
                knownCurrent = cache.getCidByFid(cachedFid);
            }
        }
        if (knownFid != null && cid.equals(knownCurrent)) {
            return new Result(knownFid, cid, cid);
        }

        FapiClient fapiClient = (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        List<Freer> freers = null;
        if (fapiClient != null) {
            try {
                Fcdsl fcdsl = new Fcdsl();
                fcdsl.setEntity(IndicesNames.FREER);
                fcdsl.addNewFilter().addNewTerms().addNewFields(FieldNames.USED_CIDS).addNewValues(cid);
                freers = fapiClient.freerSearch(fcdsl);
            } catch (Exception e) {
                TimberLogger.w(TAG, "CID lookup on chain failed: %s", e.getMessage());
            }
        }

        if (freers != null) {
            for (Freer freer : freers) {
                if (freer == null || freer.getId() == null) continue;
                String fid = freer.getId();
                boolean used = freer.getUsedCids() != null && freer.getUsedCids().contains(cid);
                if (!used && !cid.equals(freer.getCid())) continue;
                if (!owns(fid, suffix)) {
                    TimberLogger.w(TAG, "CID %s found on %s, whose FID does not end with its suffix", cid, fid);
                    continue;
                }
                String currentCid = freer.getCid();
                if (cache != null) {
                    if (currentCid != null && !currentCid.isEmpty()) cache.add(fid, currentCid);
                    cache.addUsedCids(fid, freer.getUsedCids());
                }
                return new Result(fid, cid, currentCid);
            }
            return null;
        }

        if (knownFid != null) return new Result(knownFid, cid, knownCurrent);
        throw new IllegalStateException("FAPI unavailable");
    }

    /** A good FID ending with the CID's suffix. */
    private static boolean owns(@Nullable String fid, @NonNull String suffix) {
        return fid != null && fid.endsWith(suffix) && KeyTools.isGoodFid(fid);
    }
}

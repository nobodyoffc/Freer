package com.fc.freer.utils;

import android.app.Activity;
import android.content.Intent;

import com.fc.fc_ajdk.data.fchData.Freer;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.ui.DetailActivity;
import com.fc.freer.ui.WaitingDialog;

/**
 * Fetches an FID's current Freer record from chain and opens it in {@link DetailActivity}.
 * Used by the info icon on FID cards in on-chain search results.
 */
public final class FreerDetailLauncher {
    private static final String TAG = "FreerDetailLauncher";

    private FreerDetailLauncher() {}

    public static void show(Activity activity, FapiClient fapiClient, String fid) {
        if (activity == null || fid == null) return;
        if (fapiClient == null) {
            ToastUtils.makeText(activity, activity.getString(R.string.apip_client_not_available));
            return;
        }
        WaitingDialog waitingDialog = new WaitingDialog(activity, activity.getString(R.string.loading));
        waitingDialog.show();

        new Thread(() -> {
            Freer freer = null;
            try {
                freer = fapiClient.getFreer(fid);
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error fetching Freer %s: %s", fid, e.getMessage());
            }
            final Freer found = freer;
            activity.runOnUiThread(() -> {
                if (waitingDialog.isShowing()) waitingDialog.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (found == null) {
                    ToastUtils.makeText(activity, activity.getString(R.string.failed_to_load_fid_info));
                    return;
                }
                Intent intent = new Intent(activity, DetailActivity.class);
                intent.putExtra(DetailActivity.EXTRA_ENTITY_JSON, found.toJson());
                intent.putExtra(DetailActivity.EXTRA_ENTITY_CLASS, Freer.class.getName());
                activity.startActivity(intent);
            });
        }).start();
    }
}

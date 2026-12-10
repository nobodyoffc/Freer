package com.fc.freer.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import androidx.appcompat.app.AlertDialog;

import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.data.feipData.App;
import com.fc.freer.R;
import com.fc.freer.data.DataSyncManager;
import com.fc.freer.data.HatDetailActivity;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.HatManager;
import com.fc.freer.ui.DetailFragment;
import com.fc.freer.ui.DownloadProgressDialog;
import com.fc.freer.utils.ToastUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The download icon of an App row. An App lists its files in {@code downloads} (one per
 * platform or version); with one, it is fetched at once, with more, a dialog asks which.
 * A file is fetched from this FID's DISK by its did first, then from its link: kept only
 * when the bytes hash back to the did. An entry with a link but no did opens the link in
 * the browser, since there is nothing to check it against.
 */
final class AppDownloads {

    private AppDownloads() {
    }

    /** The App's downloadable entries: those with a did or an http(s) link. */
    static List<App.Download> sources(App app) {
        List<App.Download> out = new ArrayList<>();
        if (app == null || app.getDownloads() == null) return out;
        for (App.Download d : app.getDownloads()) {
            if (d != null && (validDid(d.getDid()) || webLink(d.getLink()))) out.add(d);
        }
        return out;
    }

    static void start(Activity activity, App app) {
        List<App.Download> sources = sources(app);
        if (sources.isEmpty()) {
            ToastUtils.makeText(activity, R.string.app_download_none);
            return;
        }
        if (sources.size() == 1) {
            download(activity, app, sources.get(0));
            return;
        }
        String[] labels = new String[sources.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = label(sources.get(i));
        new AlertDialog.Builder(activity)
                .setTitle(R.string.app_download_choose)
                .setItems(labels, (dialog, which) -> download(activity, app, sources.get(which)))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** "android · Freer-3.6.1.apk": the platform, then the file name, the link, or the did. */
    private static String label(App.Download d) {
        String file = DetailFragment.fileNameFromLink(d.getLink());
        if (file == null) file = webLink(d.getLink()) ? d.getLink() : d.getDid();
        String os = d.getOs();
        return os == null || os.isEmpty() ? file : os + " · " + file;
    }

    private static void download(Activity activity, App app, App.Download d) {
        String did = validDid(d.getDid()) ? d.getDid().toLowerCase(Locale.ROOT) : null;
        String link = webLink(d.getLink()) ? d.getLink().trim() : null;
        if (did == null) {
            openLink(activity, link);
            return;
        }
        fetch(activity, app, did, link, file -> {
            ToastUtils.makeText(activity, activity.getString(R.string.download_successful));
            openHat(activity, did);
        }, kept -> openHat(activity, did));
    }

    /**
     * Fetches the file named by {@code did}, from this FID's DISK first, then from {@code link},
     * keeping it only when its bytes hash back to the did. {@code onDownloaded} gets the local
     * file after a fresh download; {@code onKept} gets it when the phone already had it, with
     * no DISK charge. Both run on the UI thread; a failure is toasted.
     */
    static void fetch(Activity activity, App app, String did, String link,
                      Consumer<File> onDownloaded, Consumer<File> onKept) {
        FidManager fidManager = FidManager.getInstance();
        String liveFid = fidManager != null ? fidManager.getLiveFid() : null;
        if (liveFid == null) {
            ToastUtils.makeText(activity, activity.getString(R.string.error_no_live_fid));
            return;
        }
        HatManager hatManager = HatManager.getInstance(activity, liveFid);
        Hat kept = hatManager.getHatById(did);
        File keptFile = kept != null ? localCopy(kept) : null;
        if (keptFile != null) {
            onKept.accept(keptFile);
            return;
        }

        String fileName = DetailFragment.fileNameFromLink(link);
        String name = fileName != null ? fileName : app.getStdName();
        String desc = "App" + (app.getId() != null ? " " + app.getId() : "");
        DataSyncManager dsm = new DataSyncManager(activity, hatManager);
        DownloadProgressDialog progress = new DownloadProgressDialog(activity, name);
        progress.show();
        new Thread(() -> {
            Hat hat = dsm.downloadByDid(did, name, desc, progress);
            if (hat == null && link != null) hat = dsm.downloadByLink(did, link, name, desc, progress);
            // addHatLocation writes the stored HAT, not always the object handed back.
            Hat stored = hat != null ? hatManager.getHatById(did) : null;
            File file = stored != null ? localCopy(stored) : null;
            String error = dsm.getLastError();
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                progress.dismiss();
                if (file != null) {
                    onDownloaded.accept(file);
                } else {
                    ToastUtils.makeText(activity, activity.getString(R.string.download_failed, error));
                }
            });
        }).start();
    }

    private static File localCopy(Hat hat) {
        if (hat.getLocas() == null) return null;
        for (String loca : hat.getLocas()) {
            if (!DataSyncManager.isLocalLoca(loca)) continue;
            File file = new File(loca.substring("local://".length()));
            if (file.isFile() && file.length() > 0) return file;
        }
        return null;
    }

    private static void openHat(Activity activity, String hatId) {
        Intent intent = new Intent(activity, HatDetailActivity.class);
        intent.putExtra(HatDetailActivity.EXTRA_HAT_ID, hatId);
        activity.startActivity(intent);
    }

    static void openLink(Activity activity, String link) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
        } catch (Exception e) {
            ToastUtils.makeText(activity, activity.getString(R.string.download_failed, e.getMessage()));
        }
    }

    static boolean validDid(String did) {
        return did != null && did.matches("[0-9a-fA-F]{64}");
    }

    static boolean webLink(String link) {
        if (link == null) return false;
        String lower = link.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("https://") || lower.startsWith("http://");
    }
}

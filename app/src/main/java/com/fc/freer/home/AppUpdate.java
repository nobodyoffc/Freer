package com.fc.freer.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.provider.Settings;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import com.fc.fc_ajdk.constants.IndicesNames;
import com.fc.fc_ajdk.data.feipData.App;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.BuildConfig;
import com.fc.freer.R;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.ToastUtils;

import java.io.File;
import java.util.Locale;

/**
 * Settings → Check for updates. Freer's own App record on the chain is found by its AID, which
 * only its owner can update, so no publisher check is needed. Its {@code ver} is compared with
 * this build; a newer android entry in {@code downloads} is fetched by its did (hash-checked)
 * and handed to the system installer, which asks the user to confirm. When the phone will not
 * let Freer install, or the APK cannot be fetched, the user is sent to download it by hand.
 * <p>
 * Only on a tap: an automatic check would tell the server, again and again, that this phone
 * runs Freer.
 */
public final class AppUpdate {

    private static final String TAG = "AppUpdate";

    /** Freer's App record on the chain. */
    public static final String FREER_AID =
            "792cc6e174621f16389c2a0bd18808516a9cc85c93ecebd7015a7d59c5824067";

    /** Where to send the user when no link on the record will do. */
    private static final String RELEASES_PAGE = "https://github.com/nobodyoffc/Freer/releases/latest";

    private static final String APK_MIME = "application/vnd.android.package-archive";

    private AppUpdate() {
    }

    public static void check(Activity activity) {
        FapiClient fapi = (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        if (fapi == null) {
            ToastUtils.makeText(activity, R.string.update_check_failed);
            return;
        }
        ToastUtils.makeText(activity, R.string.update_checking);
        new Thread(() -> {
            App app = null;
            try {
                app = fapi.entityById(IndicesNames.APP, App.class, FREER_AID);
            } catch (Exception e) {
                TimberLogger.e(TAG, "Reading Freer's App record failed: " + e.getMessage());
            }
            App found = app;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                onRecord(activity, found);
            });
        }).start();
    }

    private static void onRecord(Activity activity, App app) {
        if (app == null || app.getVer() == null) {
            ToastUtils.makeText(activity, R.string.update_check_failed);
            return;
        }
        String current = BuildConfig.VERSION_NAME;
        String latest = app.getVer().trim();
        if (compareVersions(latest, current) <= 0) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.update_title)
                    .setMessage(activity.getString(R.string.update_up_to_date, current))
                    .setPositiveButton(R.string.ok, null)
                    .show();
            return;
        }
        App.Download download = androidDownload(app);
        String message = activity.getString(R.string.update_available, latest, current);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(R.string.update_title)
                .setMessage(message)
                .setNegativeButton(R.string.cancel, null);
        if (download != null && AppDownloads.validDid(download.getDid())) {
            builder.setPositiveButton(R.string.update_now, (d, w) -> fetchAndInstall(activity, app, download));
            builder.setNeutralButton(R.string.update_manual, (d, w) -> openManual(activity, download));
        } else {
            // Nothing this app can verify: the browser is the only way.
            builder.setPositiveButton(R.string.update_manual, (d, w) -> openManual(activity, download));
        }
        builder.show();
    }

    /** The record's Android entry: os "android", else the first link ending in .apk. */
    private static App.Download androidDownload(App app) {
        if (app.getDownloads() == null) return null;
        App.Download byLink = null;
        for (App.Download d : app.getDownloads()) {
            if (d == null) continue;
            if (d.getOs() != null && d.getOs().trim().equalsIgnoreCase("android")) return d;
            if (byLink == null && d.getLink() != null
                    && d.getLink().trim().toLowerCase(Locale.ROOT).endsWith(".apk")) {
                byLink = d;
            }
        }
        return byLink;
    }

    private static void fetchAndInstall(Activity activity, App app, App.Download download) {
        String did = download.getDid().toLowerCase(Locale.ROOT);
        String link = AppDownloads.webLink(download.getLink()) ? download.getLink().trim() : null;
        AppDownloads.fetch(activity, app, did, link,
                file -> install(activity, file, download),
                file -> install(activity, file, download));
    }

    private static void install(Activity activity, File apk, App.Download download) {
        String problem = checkApk(activity, apk);
        if (problem != null) {
            TimberLogger.w(TAG, "Refusing the downloaded APK: " + problem);
            showManual(activity, activity.getString(R.string.update_apk_rejected), download);
            return;
        }
        PackageManager pm = activity.getPackageManager();
        if (!pm.canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.update_title)
                    .setMessage(R.string.update_need_permission)
                    .setPositiveButton(R.string.update_allow, (d, w) -> openInstallPermission(activity, download))
                    .setNeutralButton(R.string.update_manual, (d, w) -> openManual(activity, download))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, APK_MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            TimberLogger.e(TAG, "Opening the installer failed: " + e.getMessage());
            showManual(activity, activity.getString(R.string.update_install_failed), download);
        }
    }

    /**
     * Why this APK cannot update this app, or null if it can: it must be Freer, newer, and
     * signed by a key this install trusts. Android refuses a wrong signer anyway, but only
     * with a vague "App not installed".
     */
    private static String checkApk(Activity activity, File apk) {
        PackageManager pm = activity.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (archive == null) return "not an APK";
        if (!activity.getPackageName().equals(archive.packageName)) {
            return "package " + archive.packageName;
        }
        if (archive.getLongVersionCode() <= BuildConfig.VERSION_CODE) {
            return "versionCode " + archive.getLongVersionCode() + " is not newer";
        }
        if (archive.signingInfo == null) return null; // nothing to compare; the installer decides
        Signature[] signers = archive.signingInfo.hasMultipleSigners()
                ? archive.signingInfo.getApkContentsSigners()
                : archive.signingInfo.getSigningCertificateHistory();
        if (signers == null || signers.length == 0) return null;
        boolean multiple = archive.signingInfo.hasMultipleSigners();
        for (Signature s : signers) {
            boolean known = pm.hasSigningCertificate(activity.getPackageName(), s.toByteArray(),
                    PackageManager.CERT_INPUT_RAW_X509);
            // Multiple signers: each must be known. One signer: its lineage must share a key
            // with this install (the 3.2.2 rotation is carried as lineage).
            if (multiple && !known) return "unknown signer";
            if (!multiple && known) return null;
        }
        return multiple ? null : "unknown signer";
    }

    private static void openInstallPermission(Activity activity, App.Download download) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
            ToastUtils.makeText(activity, R.string.update_retry_after_permission);
        } catch (ActivityNotFoundException e) {
            showManual(activity, activity.getString(R.string.update_install_failed), download);
        }
    }

    private static void showManual(Activity activity, String reason, App.Download download) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity)
                .setTitle(R.string.update_title)
                .setMessage(reason + "\n\n" + activity.getString(R.string.update_manual_hint))
                .setPositiveButton(R.string.update_manual, (d, w) -> openManual(activity, download))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** The record's own link when it is a web link, else Freer's latest release page. */
    private static void openManual(Activity activity, App.Download download) {
        String link = download != null && AppDownloads.webLink(download.getLink())
                ? download.getLink().trim() : RELEASES_PAGE;
        AppDownloads.openLink(activity, link);
    }

    /** Compares dotted versions numerically ("3.10.0" > "3.9.2"); a leading "v" is ignored. */
    static int compareVersions(String a, String b) {
        String[] x = strip(a).split("[.\\-]");
        String[] y = strip(b).split("[.\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? leadingNumber(x[i]) : 0;
            int q = i < y.length ? leadingNumber(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static String strip(String v) {
        v = v == null ? "" : v.trim();
        return v.startsWith("v") || v.startsWith("V") ? v.substring(1) : v;
    }

    private static int leadingNumber(String part) {
        int n = 0;
        for (int i = 0; i < part.length() && Character.isDigit(part.charAt(i)) && i < 9; i++) {
            n = n * 10 + (part.charAt(i) - '0');
        }
        return n;
    }
}

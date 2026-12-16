package com.fc.freer.data;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.core.app.NotificationCompat;

import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.FreerApplication;
import com.fc.freer.MainActivity;
import com.fc.freer.R;
import com.fc.freer.im.ConnectionStatus;
import com.fc.freer.manager.CashManager;
import com.fc.freer.model.Setting;
import com.fc.freer.initiate.SettingManager;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.ServiceDetailHelper;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * No server is paid automatically: every payment goes through the Send TX page, where the
 * user sees the inputs and the coin-days they destroy. When a server's balance runs low or
 * it refuses a request for want of balance (402), the user is asked to top up: with a
 * dialog over the app when it is in front, else with a "balance low · tap to top up"
 * notification, which opens the app to show that dialog. Its Top up opens the payment
 * ({@link ServiceTopUp}) over the page the user is on. Until then the server's paid
 * requests fail with 402.
 * <p>
 * Only a main FID that holds FCH is asked: a newcomer with none can't pay (the getting
 * started card tells them how to get their first FCH), and its server balance starts at 0,
 * at the threshold, so every new user would be asked at once. While the wallet is unknown
 * (its cash sync not done this login, or another FID live) the ask waits.
 */
public final class RechargeNotifier {
    private static final String CHANNEL = "server_balance";

    /** An ask not yet seen in the app: what the dialog needs, by service SID. */
    private record Ask(String sid, String role, String who) {}

    private static final Map<String, Ask> pending = new ConcurrentHashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    /** The dialog on screen, so a second ask waits for it instead of stacking. */
    private static AlertDialog showing;

    private RechargeNotifier() {}

    /** Replace automatic recharge with asking, for every FAPI client. Call once at app start. */
    public static void install(Application app) {
        FapiClient.setRechargeNeededListener((client, balance) -> ask(app, client));
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                // Posted: let the activity finish coming up first.
                main.post(() -> showPending(activity));
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
        // An ask waiting on the cash sync shows when it ends.
        ConnectionStatus.addListener(() -> main.post(() -> showPending(FreerApplication.getCurrentActivity())));
    }

    private static void ask(Context context, FapiClient client) {
        String sid = client.getApiAccount() != null && client.getApiAccount().getProviderId() != null
                ? client.getApiAccount().getProviderId() : client.getServiceSid();
        if (sid == null) return;
        String role = roleLabel(context, ApiCenter.getInstance().roleOf(client));
        Service service = ServiceDetailHelper.knownService(sid);
        String name = service != null && service.getStdName() != null && !service.getStdName().isEmpty()
                ? service.getStdName() : sid.substring(0, Math.min(12, sid.length())) + "…";
        String who = role != null ? role + " · " + name : name;
        Boolean hasFch = mainFidHasFch();
        if (Boolean.FALSE.equals(hasFch)) {
            TimberLogger.i("RechargeNotifier", "Not asking to top up %s: the main FID holds no FCH", who);
            return;
        }
        TimberLogger.i("RechargeNotifier", "Asking to top up %s", who);

        pending.put(sid, new Ask(sid, role, who));
        // Unknown wallet: no notification; the dialog shows once it is known to hold FCH.
        if (hasFch != null) postNotification(context, sid, who);
        main.post(() -> showPending(FreerApplication.getCurrentActivity()));
    }

    /** Show the next waiting ask over this activity, if it is one to show it over. */
    private static void showPending(Activity activity) {
        if (pending.isEmpty() || showing != null) return;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (activity != FreerApplication.getCurrentActivity()) return;
        // Not over the login, nor over the Servers screen the dialog would open.
        if (activity instanceof MainActivity || activity instanceof ServerSetupActivity) return;
        if (SettingManager.getInstance().getCurrentSetting() == null) return;
        Boolean hasFch = mainFidHasFch();
        if (hasFch == null) return;
        if (!hasFch) {
            NotificationManager nm = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
            for (String sid : pending.keySet()) {
                pending.remove(sid);
                if (nm != null) nm.cancel(CHANNEL, sid.hashCode());
            }
            return;
        }

        Ask ask = pending.values().iterator().next();
        pending.remove(ask.sid());
        NotificationManager nm = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(CHANNEL, ask.sid().hashCode());

        showing = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.recharge_needed_title, ask.who()))
                .setMessage(R.string.recharge_needed_dialog)
                .setPositiveButton(R.string.recharge_needed_top_up,
                        // The amount dialog opens over the page the user is on.
                        (d, w) -> ServiceTopUp.start(activity, ask.sid(), ask.role()))
                .setNegativeButton(R.string.recharge_needed_later, null)
                .setOnDismissListener(d -> {
                    showing = null;
                    // Another server may have asked meanwhile.
                    main.post(() -> showPending(FreerApplication.getCurrentActivity()));
                })
                .show();
    }

    /**
     * Whether the main FID, the one that pays servers, holds any FCH. Null while unknown:
     * another FID is live, or the main FID's cash sync has not ended well this login.
     */
    private static Boolean mainFidHasFch() {
        Setting setting = SettingManager.getInstance().getCurrentSetting();
        String mainFid = setting != null ? setting.getMainFid() : null;
        CashManager cashManager = CashManager.getInstance();
        if (mainFid == null || cashManager == null || !mainFid.equals(cashManager.getLiveFid())) return null;
        if (cashManager.hasValidCashes()) return true;
        return ConnectionStatus.forSync(ConnectionStatus.Sync.CASH) == ConnectionStatus.State.OK ? false : null;
    }

    /**
     * The notification's tap: bring the app to the front as it was (or start it); the ask
     * is still pending, so the dialog shows there, after the login if one is needed.
     */
    private static Intent openAppIntent(Context context) {
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (open == null) open = new Intent(context, MainActivity.class);
        return open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    private static void postNotification(Context context, String sid, String who) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.recharge_channel), NotificationManager.IMPORTANCE_DEFAULT));
        }
        PendingIntent pi = PendingIntent.getActivity(context, sid.hashCode(), openAppIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(CHANNEL, sid.hashCode(), new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_pay)
                .setContentTitle(context.getString(R.string.recharge_needed_title, who))
                .setContentText(context.getString(R.string.recharge_needed_text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build());
    }

    private static String roleLabel(Context context, ApiCenter.ConnectionRole role) {
        if (role == null) return null;
        return switch (role) {
            case BASE -> context.getString(R.string.server_setup_base_label);
            case DOCK -> context.getString(R.string.server_setup_dock_label);
            case DISK -> context.getString(R.string.server_setup_disk_label);
            case ROAD -> context.getString(R.string.server_setup_road_label);
            default -> role.displayName();
        };
    }
}

package com.fc.freer.data;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.freer.R;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.ServiceDetailHelper;

/**
 * No server is paid automatically: every payment goes through the Send TX page, where the
 * user sees the inputs and the coin-days they destroy. When a server's balance runs low,
 * this posts "DOCK balance low · tap to top up"; the tap opens the Servers screen's top-up
 * ({@link ServiceTopUp}). Until then the server's paid requests fail with 402.
 */
public final class RechargeNotifier {
    private static final String CHANNEL = "server_balance";

    private RechargeNotifier() {}

    /** Replace automatic recharge with asking, for every FAPI client. Call once at app start. */
    public static void install(Context context) {
        Context app = context.getApplicationContext();
        FapiClient.setRechargeNeededListener((client, balance) -> notify(app, client));
    }

    private static void notify(Context context, FapiClient client) {
        String sid = client.getApiAccount() != null && client.getApiAccount().getProviderId() != null
                ? client.getApiAccount().getProviderId() : client.getServiceSid();
        if (sid == null) return;
        String role = roleLabel(context, ApiCenter.getInstance().roleOf(client));
        Service service = ServiceDetailHelper.knownService(sid);
        String name = service != null && service.getStdName() != null && !service.getStdName().isEmpty()
                ? service.getStdName() : sid.substring(0, Math.min(12, sid.length())) + "…";
        String who = role != null ? role + " · " + name : name;

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.recharge_channel), NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = new Intent(context, ServerSetupActivity.class)
                .putExtra(ServerSetupActivity.EXTRA_TOP_UP_SID, sid)
                .putExtra(ServerSetupActivity.EXTRA_TOP_UP_ROLE, role)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, sid.hashCode(), open,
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

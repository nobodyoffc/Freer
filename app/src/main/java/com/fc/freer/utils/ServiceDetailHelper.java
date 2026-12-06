package com.fc.freer.utils;

import android.app.Activity;
import android.content.Intent;

import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.ApiProvider;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.client.HomeServiceResolver;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.initiate.ConfigureManager;
import com.fc.freer.model.Configure;
import com.fc.freer.ui.DetailActivity;

import java.util.Collections;
import java.util.Map;

/** Opens the on-chain service record behind a server field (the ⓘ on the Servers screen). */
public final class ServiceDetailHelper {
    private static final String TAG = "ServiceDetailHelper";

    private ServiceDetailHelper() {}

    /** The provider this device already knows for {@code sid}, or null. No network. */
    public static ApiProvider knownProvider(String sid) {
        if (sid == null) return null;
        ConfigureManager cm = ConfigureManager.getInstance();
        Configure configure = cm != null ? cm.getConfigure() : null;
        if (configure == null || configure.getApiProviderMap() == null) return null;
        return configure.getApiProviderMap().get(sid);
    }

    /**
     * Pin the card of the server in use ({@code sid}) above a picker's choices, in the
     * {@code current_service_block} of activity_change_api_service. Shows what this device
     * knows at once, then refreshes from the chain. Nothing to show: the block stays hidden.
     */
    public static void showCurrentCard(Activity activity, String sid) {
        android.view.View block = activity.findViewById(R.id.current_service_block);
        android.widget.LinearLayout container = activity.findViewById(R.id.current_service_container);
        if (block == null || container == null || sid == null) return;
        ApiCardContainer cards = new ApiCardContainer(activity, container, false);
        ApiProvider known = knownProvider(sid);
        if (known != null) {
            cards.addAllApiCard(Collections.singletonList(known));
            block.setVisibility(android.view.View.VISIBLE);
        }
        new Thread(() -> {
            Service service = null;
            try {
                Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
                if (client instanceof FapiClient fapiClient) service = fapiClient.serviceById(sid);
            } catch (Exception e) {
                TimberLogger.w(TAG, "Current service %s: %s", sid, e.getMessage());
            }
            if (service == null) return;
            fetched.put(sid, service);
            ApiProvider fresh = known != null ? known : new ApiProvider();
            fresh.updateWithService(service);
            if (fresh.getId() == null) fresh.setId(sid);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                cards.clearAll();
                cards.addAllApiCard(Collections.singletonList(fresh));
                block.setVisibility(android.view.View.VISIBLE);
            });
        }).start();
    }

    /**
     * Make {@code selected} this device's BASE, then restart so everything starts from it.
     * Following the on-chain BASE stays on only if the pick is that BASE, or the restart would
     * move straight back to it; the Servers screen's switch turns it back on. Blocking network:
     * runs on its own thread.
     */
    public static void switchDeviceBase(Activity activity, ApiProvider selected, String oldProviderId) {
        new Thread(() -> {
            boolean ok = false;
            try {
                ok = ApiCenter.getInstance().replaceClient(activity, Service.ServiceType.FAPI_No1_NrC7,
                        selected, oldProviderId);
            } catch (Exception e) {
                TimberLogger.e(TAG, "Switching BASE: %s", e.getMessage());
            }
            if (!ok) return; // replaceClient has already said why
            com.fc.freer.model.Setting setting =
                    com.fc.freer.initiate.SettingManager.getInstance().getCurrentSetting();
            if (setting != null) {
                String picked = FapiClient.normalizeUrl(selected.getApiUrl());
                String home = setting.getHomeBaseUrl() != null
                        ? FapiClient.normalizeUrl(setting.getHomeBaseUrl()) : null;
                boolean follow = picked != null && picked.equals(home);
                if (setting.isFollowHomeBase() != follow) {
                    setting.setFollowHomeBase(follow);
                    com.fc.freer.initiate.SettingManager.getInstance().saveSettings(activity, setting);
                }
            }
            activity.runOnUiThread(() -> {
                ToastUtils.makeText(activity, R.string.api_service_changed_restarting);
                Intent restart = new Intent(activity, com.fc.freer.MainActivity.class);
                restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                activity.startActivity(restart);
                activity.finish();
            });
        }).start();
    }

    /** Service records read from the chain this session, by SID. */
    private static final Map<String, Service> fetched = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether the record says what a KB costs. */
    public static boolean hasPrice(Service s) {
        return s != null && (notEmpty(s.getPricePerKB()) || notEmpty(s.getPricePerKBIn())
                || notEmpty(s.getPricePerKBOut()));
    }

    private static boolean notEmpty(String v) {
        return v != null && !v.trim().isEmpty();
    }

    /**
     * The best record this device holds for {@code sid}, preferring one with a price: read
     * this session, a saved provider, or the account of a live client on it. No network.
     */
    public static Service knownService(String sid) {
        if (sid == null) return null;
        Service f = fetched.get(sid);
        if (f != null) return f;
        ApiProvider p = knownProvider(sid);
        if (hasPrice(p)) return p;
        FapiClient c = ApiCenter.getInstance().cachedClientForSid(sid);
        Service a = c != null && c.getApiAccount() != null ? c.getApiAccount().getService() : null;
        if (hasPrice(a)) return a;
        return p != null ? p : a;
    }

    /** Read the records of {@code sids} from the chain in one request through BASE. Blocking. */
    public static void fetchServices(java.util.Collection<String> sids) {
        if (sids == null || sids.isEmpty()) return;
        Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        if (!(client instanceof FapiClient fapiClient)) return;
        try {
            Map<String, Service> map = fapiClient.serviceByIds(new java.util.ArrayList<>(sids));
            if (map != null) {
                for (Map.Entry<String, Service> e : map.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) fetched.put(e.getKey(), e.getValue());
                }
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "Reading services %s: %s", sids, e.getMessage());
        }
    }

    /**
     * Show the service named by {@code value} (a SID, "(sid)…", or anything else). A value with
     * no SID, such as a URL, has no record to show, and says so.
     */
    public static void show(Activity activity, String value) {
        String sid = HomeServiceResolver.extractSid(value != null ? value.trim() : null);
        if (sid == null) {
            ToastUtils.makeText(activity, R.string.server_setup_no_service_id);
            return;
        }
        new Thread(() -> {
            try {
                Service service = null;
                Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
                if (client instanceof FapiClient fapiClient) {
                    Map<String, Service> map = fapiClient.serviceByIds(Collections.singletonList(sid));
                    if (map != null) service = map.get(sid);
                }
                if (service != null) fetched.put(sid, service);
                // Offline or not found: what this device already knows is still worth showing.
                if (service == null) service = knownProvider(sid);
                if (service == null) {
                    activity.runOnUiThread(() -> ToastUtils.makeText(activity,
                            activity.getString(R.string.server_setup_service_not_found, sid)));
                    return;
                }
                String json = service.toJson();
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing()) return;
                    Intent intent = new Intent(activity, DetailActivity.class);
                    intent.putExtra(DetailActivity.EXTRA_ENTITY_JSON, json);
                    intent.putExtra(DetailActivity.EXTRA_ENTITY_CLASS, Service.class.getName());
                    activity.startActivity(intent);
                });
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error showing service %s: %s", sid, e.getMessage());
                activity.runOnUiThread(() -> ToastUtils.makeText(activity,
                        activity.getString(R.string.toast_error_detail, e.getMessage())));
            }
        }).start();
    }
}

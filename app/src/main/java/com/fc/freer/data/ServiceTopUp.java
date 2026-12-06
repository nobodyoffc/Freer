package com.fc.freer.data;

import android.app.Activity;
import android.content.Context;

import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.fchData.Cash;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.FchUtils;
import com.fc.freer.R;
import com.fc.freer.initiate.SettingManager;
import com.fc.freer.manager.CashManager;
import com.fc.freer.model.Setting;
import com.fc.freer.tx.TxSender;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.ServiceDetailHelper;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Topping up the main FID's balance at a service: an amount dialog (who is paid, at what
 * price, how much), then the Send TX page, where the user sees the inputs, fee and coin-days
 * before signing. Nothing here pays without that page: the Servers screen, the low-balance
 * notification and the call screen all come through {@link #start}.
 * <p>
 * The service credits the payer when it sees the TX on chain, through any server; its
 * accounts are the main FID's, so the main FID pays.
 */
public final class ServiceTopUp {

    /** The payment limit auto-recharge also keeps: 1 FCH. */
    private static final long MAX_SAT = 100_000_000L;

    private ServiceTopUp() {}

    /** Ask how much to pay service {@code sid}; {@code role} (e.g. "DOCK") names it in the note, or null. */
    public static void start(Activity activity, String sid, String role) {
        if (sid == null) {
            ToastUtils.makeText(activity, R.string.server_setup_no_service_id);
            return;
        }
        Service known = ServiceDetailHelper.knownService(sid);
        if (known != null && dealerOf(known) != null) {
            showDialog(activity, sid, role, known);
            return;
        }
        // Who to pay is in the service record: read it first.
        new Thread(() -> {
            ServiceDetailHelper.fetchServices(Collections.singleton(sid));
            Service service = ServiceDetailHelper.knownService(sid);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (dealerOf(service) == null) {
                    ToastUtils.makeText(activity, activity.getString(R.string.server_setup_top_up_failed,
                            activity.getString(R.string.server_setup_service_not_found, sid)));
                    return;
                }
                showDialog(activity, sid, role, service);
            });
        }).start();
    }

    private static void showDialog(Activity activity, String sid, String role, Service service) {
        String name = service.getStdName() != null && !service.getStdName().isEmpty()
                ? service.getStdName() : shortSid(sid);
        String price = priceText(activity, service);

        android.widget.EditText amount = new android.widget.EditText(activity);
        amount.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amount.setText(defaultAmount(service));
        android.widget.FrameLayout box = new android.widget.FrameLayout(activity);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, 0, pad, 0);
        box.addView(amount);

        new androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.server_setup_top_up_title, name))
                .setMessage(activity.getString(R.string.server_setup_top_up_message, dealerOf(service),
                        price != null ? price : activity.getString(R.string.server_setup_price_unknown)))
                .setView(box)
                .setPositiveButton(R.string.server_setup_top_up, (d, w) -> {
                    double fch;
                    try {
                        fch = Double.parseDouble(amount.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        fch = 0;
                    }
                    if (!(fch > 0 && fch <= 1)) {
                        ToastUtils.makeText(activity, R.string.server_setup_top_up_bad_amount);
                        return;
                    }
                    send(activity, dealerOf(service), fch, note(activity, sid, role, service));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void send(Activity activity, String dealer, double fch, String note) {
        Setting setting = SettingManager.getInstance().getCurrentSetting();
        String mainFid = setting != null ? setting.getMainFid() : null;
        CashManager cashManager = CashManager.getInstance();
        String liveFid = cashManager != null ? cashManager.getLiveFid() : null;
        if (mainFid == null || !mainFid.equals(liveFid)) {
            ToastUtils.makeText(activity, R.string.server_setup_top_up_main_only);
            return;
        }
        Cash payTo = new Cash();
        payTo.setOwner(dealer);
        payTo.setAmount(fch);
        List<Cash> outputs = new ArrayList<>();
        outputs.add(payTo);
        Object base = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
        final TxSender txSender = new TxSender().withConfirmNote(note);
        txSender.sendTx(activity, mainFid, outputs, null, null, 0L, TxHandler.DEFAULT_FEE_RATE, null,
                RawTxInfo.VERSION_2, null, cashManager, new TxHandler(),
                base instanceof FapiClient fc ? fc : null,
                new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        activity.runOnUiThread(() -> ToastUtils.makeText(activity,
                                activity.getString(R.string.server_setup_top_up_sent,
                                        FchUtils.formatSatoshiToCoin(FchUtils.coinToSatoshi(fch)), txId)));
                    }

                    @Override
                    public void onError(String errorMessage) {
                        activity.runOnUiThread(() -> ToastUtils.makeText(activity,
                                activity.getString(R.string.server_setup_top_up_failed, errorMessage)));
                    }

                    @Override
                    public void onUnsignedTx(RawTxInfo rawTxInfo) {
                        activity.runOnUiThread(() -> txSender.showUnsignedTxAsQR(activity, rawTxInfo));
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        activity.runOnUiThread(() -> txSender.showSignedTxAsQR(activity, signedTxHex));
                    }
                }, true);
    }

    /** "Top up DOCK: name (sid…)" and the price: the Send TX page's note. */
    private static String note(Context context, String sid, String role, Service service) {
        String name = service.getStdName() != null && !service.getStdName().isEmpty() ? service.getStdName() : null;
        String what = name != null ? name + " (" + shortSid(sid) + ")" : shortSid(sid);
        String price = priceText(context, service);
        return context.getString(R.string.server_setup_top_up_note, role != null ? role : "", what)
                + (price != null ? "\n" + context.getString(R.string.server_setup_top_up_note_price, price) : "");
    }

    private static String shortSid(String sid) {
        return sid.substring(0, Math.min(12, sid.length())) + "…";
    }

    static String dealerOf(Service service) {
        if (service == null) return null;
        String dealer = service.getDealer();
        if (dealer != null && !dealer.isEmpty()) return dealer;
        String pubkey = service.getDealerPubkey();
        return pubkey != null && !pubkey.isEmpty()
                ? com.fc.fc_ajdk.core.crypto.KeyTools.pubkeyToFchAddr(pubkey) : null;
    }

    /** What auto-recharge used to pay: 1000 KB at the price, or the minimum payment if more; at most 1 FCH. */
    private static String defaultAmount(Service service) {
        Long perKb = perKbSatoshi(service);
        long sat = perKb != null ? perKb * 1000L : 0;
        Long min = service != null ? toSat(service.getMinPayment()) : null;
        if (min != null) sat = Math.max(sat, min);
        if (sat <= 0) return "";
        return FchUtils.formatSatoshiToCoin(Math.min(sat, MAX_SAT));
    }

    /** "X FCH/KB" (or in/out) for the service's price, or null when it is not known. */
    public static String priceText(Context context, Service service) {
        if (service == null) return null;
        String one = service.getPricePerKB();
        if (one != null && !one.trim().isEmpty()) return context.getString(R.string.server_setup_price, one.trim());
        String in = service.getPricePerKBIn(), out = service.getPricePerKBOut();
        boolean hasIn = in != null && !in.trim().isEmpty(), hasOut = out != null && !out.trim().isEmpty();
        if (!hasIn && !hasOut) return null;
        return context.getString(R.string.server_setup_price_in_out, hasIn ? in.trim() : "0", hasOut ? out.trim() : "0");
    }

    /**
     * Satoshi per KB for estimates: the single price, else the dearer of in/out (an estimate
     * that does not overstate what a balance buys). Null when unknown.
     */
    public static Long perKbSatoshi(Service service) {
        if (service == null) return null;
        Long one = toSat(service.getPricePerKB());
        if (one != null) return one;
        Long in = toSat(service.getPricePerKBIn()), out = toSat(service.getPricePerKBOut());
        if (in == null) return out;
        if (out == null) return in;
        return Math.max(in, out);
    }

    private static Long toSat(String fch) {
        if (fch == null || fch.trim().isEmpty()) return null;
        try {
            return FchUtils.coinStrToSatoshi(fch.trim());
        } catch (Exception e) {
            return null;
        }
    }
}

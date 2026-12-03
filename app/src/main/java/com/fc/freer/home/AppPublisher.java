package com.fc.freer.home;

import android.app.Activity;

import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.App;
import com.fc.fc_ajdk.data.feipData.AppOpData;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.BytesUtils;
import com.fc.freer.R;
import com.fc.freer.manager.AppManager;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.tx.TxSender;
import com.fc.freer.ui.WaitingDialog;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import static com.fc.fc_ajdk.constants.IndicesNames.APP;

/**
 * Carves an App kept only on this phone: {@code publish} for one made here (its id starts with
 * {@code local_}), {@code update} for an edited copy of one already on chain. Only an App whose
 * {@code onChain} is false can be carved; null means a carve is already waiting to confirm.
 * Service, Protocol and Code do this in their Update screens; App always did it from its list.
 */
final class AppPublisher {
    private AppPublisher() {}

    static void publish(Activity activity, AppManager appManager, App app, Runnable onDone) {
        if (app == null) {
            ToastUtils.makeText(activity, R.string.app_data_not_found);
            return;
        }
        Boolean onChain = app.getOnChain();
        if (Boolean.TRUE.equals(onChain)) {
            ToastUtils.makeText(activity, R.string.app_is_already_on_chain);
            return;
        }
        if (onChain == null) {
            ToastUtils.makeText(activity, R.string.app_pending_confirmation);
            return;
        }
        KeyInfo liveKeyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (liveKeyInfo == null) {
            ToastUtils.makeText(activity, R.string.no_active_fid);
            return;
        }

        boolean isNewApp = app.getId() != null && app.getId().startsWith("local_");
        AppOpData appOpData = isNewApp
                ? AppOpData.makePublish(app.getStdName(), app.getLocalNames(), app.getDesc(), app.getTypes(),
                        app.getHome(), app.getDownloads(), app.getWaiters(), app.getProtocols(), app.getCodes(),
                        app.getServices())
                : AppOpData.makeUpdate(app.getId(), app.getStdName(), app.getLocalNames(), app.getDesc(),
                        app.getTypes(), app.getHome(), app.getDownloads(), app.getWaiters(), app.getProtocols(),
                        app.getCodes(), app.getServices());
        if (app.getVer() != null && !app.getVer().isEmpty()) appOpData.setVer(app.getVer());
        Feip feip = Feip.fromName(APP);
        feip.setData(appOpData);
        String feipJson = feip.toJson();

        WaitingDialog waiting = new WaitingDialog(activity, activity.getString(R.string.carving_app_on_chain));
        waiting.show();
        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey == null) {
            waiting.dismiss();
            ToastUtils.makeText(activity, R.string.failed_to_get_private_key);
            return;
        }
        Runnable dismiss = () -> activity.runOnUiThread(() -> {
            if (waiting.isShowing()) waiting.dismiss();
        });

        new Thread(() -> {
            try {
                TxSender txSender = new TxSender();
                txSender.carveSimpleFeip(activity, liveKeyInfo.getId(), feipJson, prikey, CashManager.getInstance(),
                        new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7),
                        new TxSender.TxCallback() {
                            @Override
                            public void onSuccess(String txId) {
                                activity.runOnUiThread(() -> {
                                    dismiss.run();
                                    if (isNewApp) {
                                        appManager.removeApp(app);
                                        app.setId(txId);
                                    }
                                    app.setOnChain(null); // waiting for the chain to confirm
                                    app.setLastTime(System.currentTimeMillis());
                                    if (isNewApp) appManager.addApp(app); else appManager.updateApp(app);
                                    appManager.commit();
                                    if (onDone != null) onDone.run();
                                });
                            }

                            @Override
                            public void onError(String errorMessage) {
                                activity.runOnUiThread(() -> {
                                    dismiss.run();
                                    ToastUtils.makeText(activity,
                                            activity.getString(R.string.failed_to_carve_app) + ": " + errorMessage);
                                });
                            }

                            @Override
                            public void onUnsignedTx(RawTxInfo rawTxInfo) {
                                activity.runOnUiThread(() -> {
                                    dismiss.run();
                                    ToastUtils.makeText(activity, R.string.cannot_sign_transaction);
                                    txSender.showUnsignedTxAsQR(activity, rawTxInfo);
                                });
                            }

                            @Override
                            public void onUnbroadcasted(String signedTxHex) {
                                activity.runOnUiThread(() -> {
                                    dismiss.run();
                                    txSender.showSignedTxAsQR(activity, signedTxHex);
                                });
                            }
                        });
            } catch (Exception e) {
                activity.runOnUiThread(() -> ToastUtils.makeText(activity,
                        activity.getString(R.string.failed_to_carve_app) + ": " + e.getMessage()));
            } finally {
                dismiss.run();
                BytesUtils.clearByteArray(prikey);
            }
        }).start();
    }
}

package com.fc.freer.home;

import static com.fc.fc_ajdk.data.fcData.AlgorithmId.FC_AesGcm256_No1_NrC7;

import android.app.Activity;

import com.fc.fc_ajdk.constants.FieldNames;
import com.fc.fc_ajdk.constants.Values;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fchData.OpReturn;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.MasterOpData;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.core.crypto.CryptoDataByte;
import com.fc.fc_ajdk.core.crypto.Decryptor;
import com.fc.fc_ajdk.core.crypto.Encryptor;
import com.fc.fc_ajdk.core.crypto.KeyTools;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.FreerHist;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.message.FapiResponse;
import com.fc.fc_ajdk.utils.ObjectUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.initiate.ConfigureManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.model.Configure;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.QRCodeGenerator;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import com.google.gson.Gson;

import java.util.List;

/**
 * Recovers a servant's prikey from the cipherPrikey in its on-chain master declaration.
 * <p>
 * The declaration encrypts the servant prikey to the master's pubkey. When the master's prikey
 * is held here, the cipher is decrypted, checked against the servant FID, re-encrypted with the
 * local symkey and handed back on the servant KeyInfo; the caller decides where to save it.
 * Otherwise the cipher is shown as a QR code (with copy) for decrypting wherever the master
 * prikey lives.
 */
public final class ServantPrikeyRecovery {
    private static final String TAG = "ServantPrikeyRecovery";
    /** OP_RETURNs read back, newest first, when looking for a declaration outside the history. */
    private static final int OP_RETURN_SCAN = 500;

    public interface OnRecovered {
        /** Called on the UI thread with the servant KeyInfo, its prikeyCipher now set. */
        void onRecovered(KeyInfo servantKeyInfo);
    }

    private ServantPrikeyRecovery() {}

    public static void recover(Activity activity, KeyInfo servantKeyInfo, OnRecovered onRecovered) {
        String master = servantKeyInfo.getMaster();
        if (master == null || master.trim().isEmpty()) {
            ToastUtils.makeText(activity, activity.getString(R.string.toast_no_master_yet));
            return;
        }

        ApiCenter apiCenter = ApiCenter.getInstance();
        FapiClient fapiClient = apiCenter == null ? null
                : (FapiClient) apiCenter.getClient(Service.ServiceType.FAPI_No1_NrC7);
        if (fapiClient == null) {
            ToastUtils.makeText(activity, activity.getString(R.string.toast_fapi_client_unavailable));
            return;
        }

        new Thread(() -> {
            try {
                String[] otherMaster = new String[1];
                String cipherPrikey = cipherFromHistory(fapiClient, servantKeyInfo.getId(), master, otherMaster);
                if (cipherPrikey == null) {
                    // The history index can miss a declaration the parser did apply (a reparse
                    // over a freer index that already had the master drops it), so read the
                    // servant's own OP_RETURNs, which are the chain itself.
                    cipherPrikey = cipherFromOpReturns(fapiClient, servantKeyInfo.getId(), master, otherMaster);
                }
                if (cipherPrikey == null) {
                    toast(activity, otherMaster[0] == null
                            ? activity.getString(R.string.toast_no_master_announcement)
                            : activity.getString(R.string.toast_master_declared_to_other, otherMaster[0], master));
                    return;
                }

                FidManager fidManager = FidManager.getInstance();
                KeyInfo masterKeyInfo = fidManager == null ? null : fidManager.getKeyInfoByFid(master);
                if (masterKeyInfo == null || masterKeyInfo.getPrikeyCipher() == null
                        || masterKeyInfo.getPrikeyCipher().trim().isEmpty()) {
                    showCipher(activity, cipherPrikey);
                    return;
                }

                byte[] masterPrikey = SecurePrikeyManager.requestPrikeySync(activity,
                        activity.getString(R.string.decrypt_servant_prikey), masterKeyInfo.getPrikeyCipher());
                if (masterPrikey == null) {
                    showCipher(activity, cipherPrikey);
                    return;
                }

                byte[] servantPrikey;
                try {
                    CryptoDataByte result = new Decryptor().decryptJsonByAsyOneWay(cipherPrikey, masterPrikey);
                    servantPrikey = (result.getCode() == null || result.getCode() == 0) ? result.getData() : null;
                } finally {
                    SecurePrikeyManager.erasePrikey(masterPrikey);
                }
                if (servantPrikey == null) {
                    showCipher(activity, cipherPrikey);
                    return;
                }

                try {
                    if (!servantKeyInfo.getId().equals(KeyTools.prikeyToFid(servantPrikey))) {
                        toast(activity, activity.getString(R.string.toast_recovered_prikey_mismatch));
                        return;
                    }
                    String prikeyCipher = encryptWithSymkey(servantPrikey);
                    if (prikeyCipher == null) {
                        toast(activity, activity.getString(R.string.toast_encryption_key_unavailable));
                        return;
                    }
                    servantKeyInfo.setPrikeyCipher(prikeyCipher);
                    servantKeyInfo.setWatchOnly(false);
                } finally {
                    SecurePrikeyManager.erasePrikey(servantPrikey);
                }

                activity.runOnUiThread(() -> onRecovered.onRecovered(servantKeyInfo));
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error recovering servant prikey: %s", e.getMessage());
                toast(activity, activity.getString(R.string.toast_error_loading_master_announcement, e.getMessage()));
            }
        }).start();
    }

    /** The cipher from the servant's newest declaration naming master in freer_history, or null. */
    private static String cipherFromHistory(FapiClient fapiClient, String servant, String master, String[] otherMaster) {
        FapiResponse response = fapiClient.masterDeclarations(servant);
        if (response == null || response.getCode() == null || response.getCode() != 0
                || response.getData() == null) return null;
        List<FreerHist> declarations = ObjectUtils.objectToList(response.getData(), FreerHist.class);
        if (declarations == null) return null;
        for (FreerHist d : declarations) {
            if (master.equals(d.getMaster()) && notBlank(d.getCipherPrikey())) return d.getCipherPrikey();
            if (otherMaster[0] == null && d.getMaster() != null && !master.equals(d.getMaster())) otherMaster[0] = d.getMaster();
        }
        return null;
    }

    /**
     * The cipher from the servant's newest FEIP6 Master op naming master, read from the raw
     * OP_RETURNs it signed, or null. Only the servant can sign these, and the decrypted key is
     * checked against the servant FID afterwards.
     */
    private static String cipherFromOpReturns(FapiClient fapiClient, String servant, String master, String[] otherMaster) {
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addNewFilter().addNewTerms().addNewFields(FieldNames.SIGNER).addNewValues(servant);
        fcdsl.addSort(FieldNames.HEIGHT, Values.DESC);
        fcdsl.addSize(OP_RETURN_SCAN);
        List<OpReturn> opReturns = fapiClient.opReturnSearch(fcdsl);
        if (opReturns == null) return null;
        Gson gson = new Gson();
        for (OpReturn opReturn : opReturns) {
            MasterOpData data = masterOpData(gson, opReturn.getOpReturn());
            if (data == null) continue;
            if (master.equals(data.getMaster()) && notBlank(data.getCipherPriKey())) return data.getCipherPriKey();
            if (otherMaster[0] == null && data.getMaster() != null && !master.equals(data.getMaster())) otherMaster[0] = data.getMaster();
        }
        return null;
    }

    private static MasterOpData masterOpData(Gson gson, String text) {
        if (text == null || !text.contains("Master")) return null;
        try {
            Feip feip = gson.fromJson(JsonUtils.strToJson(text), Feip.class);
            if (feip == null || !"FEIP".equalsIgnoreCase(feip.getType()) || !"6".equals(feip.getSn())
                    || feip.getData() == null) return null;
            MasterOpData data = gson.fromJson(gson.toJsonTree(feip.getData()), MasterOpData.class);
            return data != null && MasterOpData.PROMISE.equals(data.getPromise()) ? data : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static String encryptWithSymkey(byte[] prikey32) {
        Configure configure = ConfigureManager.getInstance().getConfigure();
        byte[] symkey = configure == null ? null : configure.getSymkey();
        if (symkey == null) return null;
        CryptoDataByte cryptoDataByte = new Encryptor(FC_AesGcm256_No1_NrC7).encryptBySymkey(prikey32, symkey);
        if (cryptoDataByte.getCode() != null && cryptoDataByte.getCode() != 0) return null;
        return cryptoDataByte.toJson();
    }

    private static void showCipher(Activity activity, String cipherPrikey) {
        activity.runOnUiThread(() -> QRCodeGenerator.generateAndShowQRCode(
                activity, cipherPrikey, activity.getString(R.string.prikey_cipher)));
    }

    private static void toast(Activity activity, String message) {
        activity.runOnUiThread(() -> ToastUtils.makeText(activity, message));
    }
}

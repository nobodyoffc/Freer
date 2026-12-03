package com.fc.freer.ui;

import android.app.Activity;

import com.fc.fc_ajdk.core.crypto.VaultKey;
import com.fc.freer.R;
import com.fc.freer.initiate.BiometricUnlock;
import com.fc.freer.initiate.ConfigureManager;
import com.fc.freer.initiate.VaultUnlocker;
import com.fc.freer.model.Configure;
import com.fc.freer.utils.ToastUtils;

/**
 * The Settings item that turns biometric unlock on or off for the open vault
 * (BIOMETRIC_UNLOCK_SPEC.md, "Turning it on and off").
 */
public final class BiometricSettings {
    private BiometricSettings() {
    }

    /** The menu label: "(on)" only when the open vault is the enrolled one. */
    public static String label(Activity activity) {
        Configure open = ConfigureManager.getInstance().getConfigure();
        boolean on = open != null && BiometricUnlock.isEnrolledFor(activity, open.getPasswordName());
        return activity.getString(on ? R.string.biometric_unlock_menu_on : R.string.biometric_unlock_menu);
    }

    public static void open(Activity activity) {
        Configure open = ConfigureManager.getInstance().getConfigure();
        if (open == null || open.getSymkey() == null) return;
        String vaultId = open.getPasswordName();

        if (BiometricUnlock.isEnrolledFor(activity, vaultId)) {
            new UserConfirmDialog(activity, activity.getString(R.string.biometric_unlock_menu),
                    activity.getString(R.string.biometric_turn_off_prompt), choice -> {
                if (choice == UserConfirmDialog.Choice.YES) {
                    BiometricUnlock.disable(activity);
                    ToastUtils.makeText(activity, activity.getString(R.string.biometric_turned_off));
                }
            }).show();
            return;
        }

        if (!BiometricUnlock.deviceSupports(activity)) {
            ToastUtils.makeText(activity, activity.getString(R.string.biometric_not_available));
            return;
        }
        if (open.getDekCipher() == null || VaultKey.isLegacyName(vaultId)) {
            // A legacy vault moves to a data key at its next password login.
            ToastUtils.makeText(activity, activity.getString(R.string.biometric_vault_not_ready));
            return;
        }

        new UserConfirmDialog(activity, activity.getString(R.string.biometric_unlock_menu),
                activity.getString(R.string.biometric_warning), choice -> {
            if (choice == UserConfirmDialog.Choice.YES) askPasswordThenEnroll(activity, open);
        }, true).show();
    }

    private static void askPasswordThenEnroll(Activity activity, Configure open) {
        new PasswordInputDialog(activity, activity.getString(R.string.biometric_enter_password),
                activity.getString(R.string.password_hint), new PasswordInputDialog.OnPasswordInputListener() {
            @Override
            public void onConfirm(String password) {
                if (password == null || password.isEmpty()) return;
                WaitingDialog waiting = new WaitingDialog(activity, activity.getString(R.string.verifying_password));
                waiting.show();
                VaultUnlocker.verifyPasswordAsync(activity, password.getBytes(), verified -> {
                    waiting.dismiss();
                    if (!verified) {
                        ToastUtils.makeText(activity, activity.getString(R.string.incorrect_password));
                        return;
                    }
                    // The vault the password was checked against must still be the open one.
                    Configure now = ConfigureManager.getInstance().getConfigure();
                    if (now != open || now.getSymkey() == null) return;
                    BiometricUnlock.enroll(activity, now.getPasswordName(), now.getSymkey(),
                            new BiometricUnlock.EnrollCallback() {
                                @Override
                                public void onEnrolled() {
                                    ToastUtils.makeText(activity, activity.getString(R.string.biometric_turned_on));
                                }

                                @Override
                                public void onCancelled() {
                                }

                                @Override
                                public void onError(String message) {
                                    ToastUtils.makeText(activity, message);
                                }
                            });
                });
            }

            @Override
            public void onCancel() {
            }
        }).show();
    }
}

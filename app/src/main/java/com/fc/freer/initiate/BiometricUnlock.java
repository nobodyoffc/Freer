package com.fc.freer.initiate;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.security.keystore.StrongBoxUnavailableException;
import android.util.Base64;

import com.fc.fc_ajdk.core.crypto.VaultKey;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.model.Configure;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.util.concurrent.Executor;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Opens one vault with a fingerprint or face, as BIOMETRIC_UNLOCK_SPEC.md describes.
 * <p>
 * The vault's data key is sealed with an AndroidKeyStore key that the hardware uses only after a
 * strong biometric match, once per use. The prompt is always given a {@link BiometricPrompt.CryptoObject},
 * so the data key comes out of the cipher, never out of a "passed" flag the app trusts.
 * <p>
 * The record sits in its own SharedPreferences file, which the backup rules leave out: the hardware
 * key never leaves this device, so a restored record could never be opened anyway.
 */
public final class BiometricUnlock {
    private static final String TAG = "BiometricUnlock";

    private static final String PREFS = "biometric_unlock";
    private static final String K_VAULT_ID = "vaultId";
    private static final String K_IV = "iv";
    private static final String K_CIPHER = "cipher";
    private static final String K_PASSWORD_AT = "passwordAt";
    private static final String K_BOOT_ID = "bootId";
    private static final String K_FAILURES = "failures";

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "freer.biometric.v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    /** The password is needed again this long after it was last typed for the enrolled vault. */
    static final long PASSWORD_EVERY_MS = 72L * 60 * 60 * 1000;
    /** Mismatches in a row, in our prompt, after which the record is deleted. */
    static final int MAX_FAILURES = 5;

    private BiometricUnlock() {
    }

    public interface Callback {
        /** The vault's data key, from the hardware. The caller owns the array. */
        void onUnlocked(String vaultId, byte[] dek);

        /** The user closed the prompt or chose the password. */
        void onCancelled();

        /** Shown to the user as is. */
        void onError(String message);
    }

    public interface EnrollCallback {
        void onEnrolled();

        void onCancelled();

        void onError(String message);
    }

    // ---------------------------------------------------------------- state

    /** @return true if the open vault {@code vaultId} is the enrolled one. */
    public static boolean isEnrolledFor(Context context, String vaultId) {
        return vaultId != null && vaultId.equals(prefs(context).getString(K_VAULT_ID, null));
    }

    /**
     * The vault the login screen may offer biometric for, or null. Deletes a record that can never
     * be used again (vault gone, key gone or invalidated, no biometric left); keeps one that only
     * waits for the password after a restart or after {@link #PASSWORD_EVERY_MS}.
     */
    public static String offerableVaultId(Context context) {
        SharedPreferences p = prefs(context);
        String vaultId = p.getString(K_VAULT_ID, null);
        if (vaultId == null) return null;

        Configure vault = ConfigureManager.loadConfigMap(context).get(vaultId);
        if (vault == null || vault.getDekCipher() == null || VaultKey.isLegacyName(vaultId)) {
            TimberLogger.d(TAG, "The enrolled vault is gone; removing biometric unlock");
            disable(context);
            return null;
        }
        if (!hasHardwareKey() || !hasStrongBiometric(context)) {
            TimberLogger.d(TAG, "The biometric key or enrollment is gone; removing biometric unlock");
            disable(context);
            return null;
        }
        if (!currentBootId(context).equals(p.getString(K_BOOT_ID, null))) return null;
        long sincePassword = System.currentTimeMillis() - p.getLong(K_PASSWORD_AT, 0);
        // A clock set back must not stretch the window.
        if (sincePassword < 0 || sincePassword >= PASSWORD_EVERY_MS) return null;
        return vaultId;
    }

    /** Whether this device can enroll at all: a secure lock screen and a strong biometric. */
    public static boolean deviceSupports(Context context) {
        return hasStrongBiometric(context);
    }

    /** Called after the password opened {@code vaultId}: restarts the 72-hour and per-boot windows. */
    public static void onPasswordUnlock(Context context, String vaultId) {
        if (!isEnrolledFor(context, vaultId)) return;
        prefs(context).edit()
                .putLong(K_PASSWORD_AT, System.currentTimeMillis())
                .putString(K_BOOT_ID, currentBootId(context))
                .putInt(K_FAILURES, 0)
                .apply();
    }

    /** Called when a vault is removed. */
    public static void onVaultRemoved(Context context, String vaultId) {
        if (isEnrolledFor(context, vaultId)) disable(context);
    }

    /** Deletes the record and the hardware key. */
    public static void disable(Context context) {
        prefs(context).edit().clear().commit();
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS);
        } catch (Exception e) {
            TimberLogger.e(TAG, "Failed to delete the biometric key: " + e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- enroll

    /**
     * Seals {@code dek} for {@code vaultId} behind a fresh biometric key. Replaces any earlier record,
     * whatever vault it was for, without saying so (the spec explains why). The caller must have
     * checked the password of the open vault first.
     */
    public static void enroll(Activity activity, String vaultId, byte[] dek, EnrollCallback callback) {
        Context app = activity.getApplicationContext();
        byte[] dekCopy = dek.clone();
        Cipher cipher;
        try {
            disable(app);
            Key key = generateKey();
            cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
        } catch (Exception e) {
            TimberLogger.e(TAG, "Failed to prepare the biometric key: " + e.getMessage(), e);
            disable(app);
            java.util.Arrays.fill(dekCopy, (byte) 0);
            callback.onError(activity.getString(R.string.biometric_unavailable));
            return;
        }

        prompt(activity, cipher, activity.getString(R.string.biometric_enroll_title), new PromptResult() {
            @Override
            public void onCipher(Cipher ready) {
                try {
                    // The Keystore takes the AAD only once the biometric has matched.
                    ready.updateAAD(vaultId.getBytes(StandardCharsets.UTF_8));
                    byte[] sealed = ready.doFinal(dekCopy);
                    byte[] iv = ready.getIV();
                    boolean saved = prefs(app).edit()
                            .putString(K_VAULT_ID, vaultId)
                            .putString(K_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                            .putString(K_CIPHER, Base64.encodeToString(sealed, Base64.NO_WRAP))
                            .putLong(K_PASSWORD_AT, System.currentTimeMillis())
                            .putString(K_BOOT_ID, currentBootId(app))
                            .putInt(K_FAILURES, 0)
                            .commit();
                    if (!saved) throw new IllegalStateException("Failed to save the record");
                    callback.onEnrolled();
                } catch (Exception e) {
                    TimberLogger.e(TAG, "Failed to seal the data key: " + e.getMessage(), e);
                    disable(app);
                    callback.onError(activity.getString(R.string.biometric_unavailable));
                } finally {
                    java.util.Arrays.fill(dekCopy, (byte) 0);
                }
            }

            @Override
            public void onCancelled() {
                java.util.Arrays.fill(dekCopy, (byte) 0);
                disable(app);
                callback.onCancelled();
            }

            @Override
            public void onError(String message) {
                java.util.Arrays.fill(dekCopy, (byte) 0);
                disable(app);
                callback.onError(message);
            }

            @Override
            public boolean onMismatch() {
                return false;
            }
        });
    }

    // ---------------------------------------------------------------- unlock

    /** Shows the prompt and hands back the enrolled vault's data key. Call only after {@link #offerableVaultId}. */
    public static void unlock(Activity activity, Callback callback) {
        Context app = activity.getApplicationContext();
        SharedPreferences p = prefs(app);
        String vaultId = p.getString(K_VAULT_ID, null);
        String ivText = p.getString(K_IV, null);
        String sealedText = p.getString(K_CIPHER, null);
        if (vaultId == null || ivText == null || sealedText == null) {
            disable(app);
            callback.onError(activity.getString(R.string.biometric_unavailable));
            return;
        }

        Cipher cipher;
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            Key key = ks.getKey(KEY_ALIAS, null);
            if (key == null) throw new IllegalStateException("No biometric key");
            cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(GCM_TAG_BITS, Base64.decode(ivText, Base64.NO_WRAP)));
        } catch (KeyPermanentlyInvalidatedException e) {
            TimberLogger.d(TAG, "Biometric key invalidated by an enrollment change");
            disable(app);
            callback.onError(activity.getString(R.string.biometric_invalidated));
            return;
        } catch (Exception e) {
            TimberLogger.e(TAG, "Failed to open the biometric key: " + e.getMessage(), e);
            disable(app);
            callback.onError(activity.getString(R.string.biometric_unavailable));
            return;
        }

        prompt(activity, cipher, activity.getString(R.string.biometric_unlock_title), new PromptResult() {
            @Override
            public void onCipher(Cipher ready) {
                try {
                    // The Keystore takes the AAD only once the biometric has matched.
                    ready.updateAAD(vaultId.getBytes(StandardCharsets.UTF_8));
                    byte[] dek = ready.doFinal(Base64.decode(sealedText, Base64.NO_WRAP));
                    p.edit().putInt(K_FAILURES, 0).apply();
                    callback.onUnlocked(vaultId, dek);
                } catch (Exception e) {
                    TimberLogger.e(TAG, "Failed to open the data key: " + e.getMessage(), e);
                    disable(app);
                    callback.onError(activity.getString(R.string.biometric_unavailable));
                }
            }

            @Override
            public void onCancelled() {
                callback.onCancelled();
            }

            @Override
            public void onError(String message) {
                callback.onError(message);
            }

            @Override
            public boolean onMismatch() {
                int failures = p.getInt(K_FAILURES, 0) + 1;
                if (failures >= MAX_FAILURES) {
                    TimberLogger.d(TAG, "Too many biometric mismatches; removing biometric unlock");
                    disable(app);
                    callback.onError(activity.getString(R.string.biometric_too_many_failures));
                    return true;
                }
                p.edit().putInt(K_FAILURES, failures).commit();
                return false;
            }
        });
    }

    // ---------------------------------------------------------------- prompt

    private interface PromptResult {
        void onCipher(Cipher ready);

        void onCancelled();

        void onError(String message);

        /** @return true to stop the prompt (the callback has already been told). */
        boolean onMismatch();
    }

    private static void prompt(Activity activity, Cipher cipher, String title, PromptResult result) {
        Executor main = activity.getMainExecutor();
        CancellationSignal cancel = new CancellationSignal();
        boolean[] done = {false};

        BiometricPrompt.Builder builder = new BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setNegativeButton(activity.getString(R.string.biometric_use_password), main, (d, w) -> {
                    if (done[0]) return;
                    done[0] = true;
                    result.onCancelled();
                });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setConfirmationRequired(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        }

        builder.build().authenticate(new BiometricPrompt.CryptoObject(cipher), cancel, main,
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                        if (done[0]) return;
                        done[0] = true;
                        BiometricPrompt.CryptoObject crypto = r.getCryptoObject();
                        if (crypto == null || crypto.getCipher() == null) {
                            result.onError(activity.getString(R.string.biometric_unavailable));
                            return;
                        }
                        result.onCipher(crypto.getCipher());
                    }

                    @Override
                    public void onAuthenticationFailed() {
                        if (done[0]) return;
                        if (result.onMismatch()) {
                            done[0] = true;
                            cancel.cancel();
                        }
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence message) {
                        if (done[0]) return;
                        done[0] = true;
                        if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                                || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                            result.onCancelled();
                        } else {
                            // Lockout included: the password still works, and the record stays.
                            result.onError(message != null ? message.toString()
                                    : activity.getString(R.string.biometric_unavailable));
                        }
                    }
                });
    }

    // ---------------------------------------------------------------- key

    private static Key generateKey() throws Exception {
        try {
            return generateKey(true);
        } catch (StrongBoxUnavailableException e) {
            return generateKey(false);
        } catch (java.security.ProviderException e) {
            // Some devices report a missing StrongBox this way.
            if (e.getCause() instanceof StrongBoxUnavailableException) return generateKey(false);
            throw e;
        }
    }

    private static Key generateKey(boolean strongBox) throws Exception {
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .setUnlockedDeviceRequired(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        }
        if (strongBox) spec.setIsStrongBoxBacked(true);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(spec.build());
        return generator.generateKey();
    }

    private static boolean hasHardwareKey() {
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            return ks.containsAlias(KEY_ALIAS);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasStrongBiometric(Context context) {
        android.app.KeyguardManager keyguard = context.getSystemService(android.app.KeyguardManager.class);
        if (keyguard == null || !keyguard.isDeviceSecure()) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager bm = context.getSystemService(BiometricManager.class);
            return bm != null && bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    == BiometricManager.BIOMETRIC_SUCCESS;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BiometricManager bm = context.getSystemService(BiometricManager.class);
            return bm != null && bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
        }
        // Android 9: no BiometricManager. Key generation fails if nothing is enrolled.
        PackageManager pm = context.getPackageManager();
        return pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
                || pm.hasSystemFeature(PackageManager.FEATURE_FACE)
                || pm.hasSystemFeature(PackageManager.FEATURE_IRIS);
    }

    // ---------------------------------------------------------------- misc

    /** Changes on every restart. */
    private static String currentBootId(Context context) {
        int count = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (count >= 0) return "c:" + count;
        long bootMinute = (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000L;
        return "t:" + bootMinute;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}

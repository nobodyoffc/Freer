package com.fc.freer.im;

import android.content.Context;
import android.net.Uri;
import android.webkit.MimeTypeMap;

import com.fc.fc_ajdk.core.crypto.Hash;
import com.fc.fc_ajdk.data.fcData.DiskItem;
import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.utils.Hex;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.data.DataSyncManager;
import com.fc.freer.manager.HatManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * Orchestrates file sharing in IM chats via the HAT model.
 * All file shares -- regardless of size or channel (P2P, GROUP, ROOM, TEAM) --
 * go through the same DISK+HAT flow:
 * <ol>
 *   <li>Compute raw DID from file content</li>
 *   <li>Create raw HAT with file metadata</li>
 *   <li>Encrypt and upload to DISK via DataSyncManager (creates cipher HAT)</li>
 *   <li>Build an ImMessage with ContentType.HAT containing the raw HAT JSON</li>
 * </ol>
 */
public class FileShareHelper {
    private static final String TAG = "FileShareHelper";

    private final Context context;
    private final HatManager hatManager;
    private final DataSyncManager dataSyncManager;
    private String lastError;

    public FileShareHelper(Context context, HatManager hatManager) {
        this.context = context;
        this.hatManager = hatManager;
        this.dataSyncManager = new DataSyncManager(context, hatManager);
    }

    public String getLastError() {
        return lastError;
    }

    /**
     * Fired once the file has been hashed and a preliminary {@link ImMessage} exists,
     * before the (potentially slow) DISK upload begins. Lets the UI show the message
     * bubble immediately and track upload progress on it, keyed by {@code hatId}.
     */
    public interface PrepareCallback {
        void onPrepared(ImMessage message, String hatId, long fileSize);
    }

    /**
     * Share a file in a chat via the DISK+HAT flow.
     * Must be called on a background thread.
     *
     * @param file        The file to share
     * @param fileName    Display name for the file
     * @param imType      Chat mode (P2P, GROUP, ROOM, TEAM)
     * @param senderId    Sender FID
     * @param targetId    Target FID / group / room / team ID
     * @param desc        Optional description
     * @param progress    Optional progress callback (bytes uploaded)
     * @return The ImMessage (ContentType.HAT) to send, or null on failure
     */
    public ImMessage shareFile(File file, String fileName, ImType imType,
                               String senderId, String targetId,
                               String desc, PrepareCallback onPrepared, LongConsumer progress) {
        if (file == null || !file.exists()) {
            lastError = "File does not exist";
            return null;
        }

        return shareViaHat(file, fileName, file.length(), imType, senderId, targetId, desc,
                onPrepared, progress);
    }

    /**
     * Share a file picked from a content URI.
     */
    public ImMessage shareUri(Uri uri, ImType imType, String senderId,
                              String targetId, String desc,
                              PrepareCallback onPrepared, LongConsumer progress) {
        File tempFile = null;
        try {
            String fileName = resolveFileName(uri);
            InputStream is = context.getContentResolver().openInputStream(uri);
            if (is == null) {
                lastError = "Cannot open content URI";
                return null;
            }

            tempFile = File.createTempFile("share_", "_" + sanitize(fileName), context.getCacheDir());
            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                byte[] buf = new byte[8192];
                int len;
                while ((len = is.read(buf)) != -1) {
                    fos.write(buf, 0, len);
                }
            }
            is.close();

            return shareFile(tempFile, fileName, imType, senderId, targetId, desc, onPrepared, progress);
        } catch (Exception e) {
            lastError = "Failed to copy content: " + e.getMessage();
            TimberLogger.e(TAG, lastError);
            return null;
        } finally {
            if (tempFile != null && tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    // ── DISK+HAT flow ────────────────────────────────────────────────────

    private ImMessage shareViaHat(File file, String fileName, long fileSize,
                                  ImType imType, String senderId, String targetId,
                                  String desc, PrepareCallback onPrepared, LongConsumer progress) {
        try {
            byte[] rawHash = Hash.sha256x2Bytes(file);
            if (rawHash == null) {
                lastError = "Failed to compute file hash";
                return null;
            }
            String rawDid = Hex.toHex(rawHash);

            // The DID is content-addressed, so a stored HAT with this ID describes these very
            // bytes: reuse it instead of overwriting, or the share would discard what the DB
            // already knows -- where the local copy lives (locas) and which cipher HATs were
            // uploaded (cipherIds). Only the descriptive fields are refreshed from this file.
            Hat rawHat = hatManager.getHatById(rawDid);
            if (rawHat == null) {
                rawHat = new Hat();
                rawHat.setId(rawDid);
                rawHat.setBorn(System.currentTimeMillis());
            }
            rawHat.setName(fileName);
            rawHat.setSize(fileSize);
            rawHat.setLast(System.currentTimeMillis());
            rawHat.setState(Hat.DataState.ACTIVE);

            String mimeType = guessMimeType(fileName);
            if (mimeType != null) {
                rawHat.setTypes(Collections.singletonList(mimeType));
            }

            // A description the user typed wins; otherwise keep any the stored HAT carries
            // rather than replacing it with the generic one.
            if (desc != null && !desc.isEmpty()) {
                rawHat.setDesc(desc);
            } else if (rawHat.getDesc() == null || rawHat.getDesc().isEmpty()) {
                rawHat.setDesc("Shared in " + imType.name().toLowerCase() + " chat");
            }

            hatManager.addHat(rawHat);

            // Build the message now, before the (slow) upload, so the UI can show the
            // bubble immediately and render upload progress on it (keyed by rawDid).
            // Content is refreshed with the finalized HAT (symkey + locas) after upload.
            // A reused HAT can already carry local:// locations, so this preliminary
            // content is wire-safe from the start.
            Hat previewHat = DataSyncManager.toWireHat(rawHat);
            if (previewHat == null) {
                lastError = "Failed to prepare HAT for sending";
                TimberLogger.e(TAG, lastError);
                return null;
            }
            ImMessage msg = ImMessage.createHat(imType, senderId, targetId, previewHat);
            if (onPrepared != null) {
                onPrepared.onPrepared(msg, rawDid, fileSize);
            }

            // Already uploaded by us and still on DISK: hand on that copy's key rather
            // than upload the same file again. The key rides inside this message, which
            // is sealed for the new chat like any other.
            DataSyncManager.ReusableCipher reuse = findReusableCipher(rawHat);
            if (reuse != null) {
                try {
                    Hat wireHat = wireHatFor(rawHat, reuse.cipherHat.getId(), reuse.locas, reuse.symkey);
                    if (wireHat == null) {
                        lastError = "Failed to prepare HAT for sending";
                        return null;
                    }
                    // Keep the refreshed name/last-used on the stored HAT, as an upload would.
                    hatManager.commit();
                    if (progress != null) progress.accept(fileSize);
                    msg.setContent(wireHat.toJson());
                    return msg;
                } finally {
                    java.util.Arrays.fill(reuse.symkey, (byte) 0);
                }
            }

            DiskItem diskItem = dataSyncManager.uploadData(file, rawHat, false, null, progress);

            if (diskItem == null) {
                // DataSyncManager already returns a descriptive, localized error
                // (e.g. "上传到磁盘失败：…"), so don't wrap it with another prefix.
                lastError = dataSyncManager.getLastError();
                TimberLogger.e(TAG, lastError);
                return null;
            }

            Hat updatedRawHat = hatManager.getHatById(rawDid);
            if (updatedRawHat != null) {
                rawHat = updatedRawHat;
            }

            // The copy just uploaded is the last cipher id the raw HAT gained.
            List<String> cipherIds = rawHat.getCipherIds();
            String cipherId = cipherIds != null && !cipherIds.isEmpty()
                    ? cipherIds.get(cipherIds.size() - 1) : null;
            Hat cipherHat = cipherId != null ? hatManager.getHatById(cipherId) : null;
            byte[] symkey = dataSyncManager.getLastSymkey();
            if (cipherHat == null || symkey == null) {
                lastError = "Failed to prepare HAT for sending";
                TimberLogger.e(TAG, lastError);
                return null;
            }
            Hat wireHat = wireHatFor(rawHat, cipherId, cipherHat.getLocas(), symkey);
            if (wireHat == null) {
                lastError = "Failed to prepare HAT for sending";
                TimberLogger.e(TAG, lastError);
                return null;
            }

            // Refresh the message content with the finalized HAT (symkey + locas).
            msg.setContent(wireHat.toJson());
            return msg;

        } catch (Exception e) {
            lastError = "HAT share failed: " + e.getMessage();
            TimberLogger.e(TAG, lastError);
            return null;
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    /** A copy of this file we uploaded before and DISK still holds, or null. */
    private DataSyncManager.ReusableCipher findReusableCipher(Hat rawHat) {
        if (rawHat.getCipherIds() == null || rawHat.getCipherIds().isEmpty()) return null;
        com.fc.freer.model.Setting setting =
                com.fc.freer.initiate.SettingManager.getInstance().getCurrentSetting();
        // The Setting's cached prikey itself, not a copy: never wipe it.
        byte[] prikey = setting != null ? setting.decryptPrikey() : null;
        if (prikey == null) return null;
        try {
            return dataSyncManager.findReusableCipher(rawHat, prikey);
        } catch (Exception e) {
            TimberLogger.w(TAG, "Could not look for a reusable copy: %s", e.getMessage());
            return null;
        }
    }

    /**
     * What goes on the wire: a detached copy of the stored HAT naming exactly ONE
     * encrypted copy -- the one {@code symkey} opens -- with that copy's DISK locations.
     * Listing every copy ever uploaded alongside one key would send recipients to copies
     * the key cannot open. No local:// locations: they are absolute paths on this device,
     * useless to recipients and a needless disclosure of its filesystem layout. Working on
     * the copy keeps the plaintext symkey out of the local HAT DB.
     */
    private static Hat wireHatFor(Hat rawHat, String cipherId, List<String> cipherLocas, byte[] symkey) {
        Hat wireHat = DataSyncManager.toWireHat(rawHat);
        if (wireHat == null) return null;
        wireHat.setKey(Hex.toHex(symkey));
        wireHat.setCipherIds(new java.util.ArrayList<>(Collections.singletonList(cipherId)));
        List<String> locas = wireHat.getLocas() != null
                ? new java.util.ArrayList<>(wireHat.getLocas()) : new java.util.ArrayList<>();
        if (cipherLocas != null) {
            for (String loca : cipherLocas) {
                if (loca != null && !DataSyncManager.isLocalLoca(loca) && !locas.contains(loca)) {
                    locas.add(loca);
                }
            }
        }
        wireHat.setLocas(locas);
        return wireHat;
    }

    private String resolveFileName(Uri uri) {
        String name = null;
        try (android.database.Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        if (name == null) {
            name = uri.getLastPathSegment();
        }
        return name != null ? name : "file";
    }

    private static String guessMimeType(String fileName) {
        if (fileName == null) return null;
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) return null;
        String ext = fileName.substring(dot + 1).toLowerCase();
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
    }

    private static String sanitize(String name) {
        if (name == null) return "file";
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    /**
     * Returns a type icon resource ID based on MIME type or file extension.
     */
    public static int getTypeIconRes(Hat hat) {
        List<String> types = hat.getTypes();
        String mimeType = (types != null && !types.isEmpty()) ? types.get(0) : null;

        if (mimeType == null && hat.getName() != null) {
            mimeType = guessMimeType(hat.getName());
        }
        if (mimeType == null) return android.R.drawable.ic_menu_save;

        if (mimeType.startsWith("image/")) return android.R.drawable.ic_menu_gallery;
        if (mimeType.startsWith("audio/")) return android.R.drawable.ic_lock_silent_mode_off;
        if (mimeType.startsWith("video/")) return R.drawable.ic_video_file;
        if (mimeType.equals("application/json") || mimeType.equals("text/json")) return R.drawable.ic_json;
        if (mimeType.startsWith("text/")) return android.R.drawable.ic_menu_edit;
        return android.R.drawable.ic_menu_save;
    }

    /**
     * Formats byte size to human-readable string.
     */
    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.getDefault(), "%.1f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(java.util.Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }
}

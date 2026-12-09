package com.fc.freer.data;

import android.content.Context;

import com.fc.fc_ajdk.core.crypto.CryptoDataByte;
import com.fc.fc_ajdk.core.crypto.Decryptor;
import com.fc.fc_ajdk.core.crypto.Encryptor;
import com.fc.fc_ajdk.core.crypto.Hash;
import com.fc.fc_ajdk.data.fcData.AlgorithmId;
import com.fc.fc_ajdk.data.fcData.DiskItem;
import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.Hex;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.initiate.SettingManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.HatManager;
import com.fc.freer.utils.ApiCenter;
import com.fc.fc_ajdk.data.feipData.Service;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/**
 * Manages data synchronization between local storage and FAPI.DISK server.
 * Implements the two-HAT cipher model:
 * <ul>
 *   <li>Raw HAT: References the original data. Its {@code cipherIds} list points to cipher HATs.</li>
 *   <li>Cipher HAT: References the encrypted data on DISK. Its {@code rawDid} points back to the raw data,
 *       {@code kCipher} contains the encrypted symmetric key, and {@code locas} contains the DISK location.</li>
 * </ul>
 * 
 * Upload flow:
 * <ol>
 *   <li>Generate random symmetric key</li>
 *   <li>Stream-encrypt raw file to temp cipher file</li>
 *   <li>Stream-hash cipher file to get cipher DID</li>
 *   <li>Encrypt symkey with user's public key (asymmetric one-way)</li>
 *   <li>Upload cipher file to DISK</li>
 *   <li>Create cipher HAT (id=cipherDID, rawDid=rawHAT.id, kCipher, locas=[fudp://host:port])</li>
 *   <li>Add cipherDID to raw HAT's cipherIds</li>
 * </ol>
 * 
 * Download flow:
 * <ol>
 *   <li>Try raw HAT's locas first (direct/unencrypted locations)</li>
 *   <li>If no direct locations, iterate cipherIds</li>
 *   <li>For each cipher HAT: download cipher file, verify rawDid, decrypt kCipher, stream-decrypt</li>
 * </ol>
 */
public class DataSyncManager {
    private static final String TAG = "DataSyncManager";
    
    // Default encryption algorithm for symmetric key encryption (used to encrypt the symkey itself)
    private static final AlgorithmId DEFAULT_ASY_ALG = AlgorithmId.FC_EccK1AesGcm256_No1_NrC7;
    
    // Default symmetric encryption algorithm (used to encrypt the file data)
    private static final AlgorithmId DEFAULT_SYM_ALG = AlgorithmId.FC_AesGcm256_No1_NrC7;
    
    // Symmetric key size in bytes
    private static final int SYM_KEY_SIZE = 32;
    
    // Location prefixes: fudp://host:port, (sid)serviceId, local:///absolute/path
    public static final String FUDP_LOCATION_PREFIX = "fudp://";
    public static final String SID_LOCATION_PREFIX = "(sid)";
    public static final String LOCAL_LOCATION_PREFIX = "local://";
    
    // LRU cache for DISK clients resolved from SID locations, avoids re-bootstrapping
    private static final int DISK_CLIENT_CACHE_SIZE = 16;
    private final Map<String, FapiClient> diskClientCache = new LinkedHashMap<>(DISK_CLIENT_CACHE_SIZE, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, FapiClient> eldest) {
            return size() > DISK_CLIENT_CACHE_SIZE;
        }
    };

    private final Context context;
    private final HatManager hatManager;
    private final SecureRandom secureRandom = new SecureRandom();
    private String lastError;
    private long lastCharged;
    private byte[] lastSymkey;
    // Per-attempt failure reason, set at each early return in the download helpers so
    // downloadData() can surface exactly why every cipher source was exhausted.
    private String lastFailDetail;
    
    public DataSyncManager(Context context, HatManager hatManager) {
        this.context = context;
        this.hatManager = hatManager;
    }

    /** Partial downloads kept for resuming, named by DID (see {@link #partFile}). */
    private static final String PARTS_DIR = "disk-parts";
    /** A partial download untouched for this long is deleted. */
    private static final long PART_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    private static volatile boolean partsSwept;

    /**
     * Where the partial download of {@code did} is kept, so a broken-off download
     * resumes where it stopped (FapiClient.diskGet with a part file). In the files
     * folder, not the cache, which Android may clear. Parts untouched for 7 days are
     * deleted, checked once per process.
     */
    private File partFile(String did) {
        File dir = new File(context.getFilesDir(), PARTS_DIR);
        if (!partsSwept) {
            partsSwept = true;
            File[] old = dir.listFiles();
            long now = System.currentTimeMillis();
            if (old != null) {
                for (File f : old) {
                    if (now - f.lastModified() > PART_MAX_AGE_MS) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        }
        return new File(dir, did.toLowerCase() + ".part");
    }
    
    /**
     * Gets the DISK FapiClient from ApiCenter.
     * Uses the home-appointed DISK client (from freer.home.DISK) when available,
     * otherwise falls back to the default FapiClient.
     */
    private FapiClient getFapiClient() {
        try {
            ApiCenter apiCenter = ApiCenter.getInstance();
            FapiClient client = apiCenter.getClient(ApiCenter.ConnectionRole.DISK);
            if (client != null) {
                return client;
            }
            TimberLogger.w(TAG, "getFapiClient: no DISK or default FAPI client available");
        } catch (Exception e) {
            TimberLogger.e(TAG, "Error getting FapiClient: %s", e.getMessage());
        }
        return null;
    }

    /**
     * Checks if the FapiClient (DISK service) is available.
     * Use this for pre-flight checks before starting uploads.
     *
     * @return true if the FAPI/DISK client is available
     */
    public boolean isFapiClientAvailable() {
        return getFapiClient() != null;
    }

    /**
     * Gets the default DISK endpoint URL (fudp://host:port) for the current FapiClient.
     * Uses getServerUrl() (the actual connection URL) rather than apiAccount.getApiUrl()
     * because the server may advertise localhost in its Service home map.
     */
    private String getDefaultDiskEndpointUrl() {
        FapiClient client = getFapiClient();
        if (client == null) return null;
        String url = client.getServerUrl();
        if (url == null || url.isEmpty()) return null;
        return url.toLowerCase().startsWith("fudp://") ? url : (FUDP_LOCATION_PREFIX + url);
    }

    /**
     * Gets the default DISK service SID.
     */
    private String getDefaultDiskServiceSid() {
        FapiClient client = getFapiClient();
        if (client == null) return null;
        // Prefer apiAccount's providerId; fall back to client's serviceSid
        if (client.getApiAccount() != null && client.getApiAccount().getProviderId() != null) {
            return client.getApiAccount().getProviderId();
        }
        return client.getServiceSid();
    }

    /**
     * Gets FapiClient for the given loca (fudp://host:port or (sid)serviceId).
     * Returns default client if loca matches default; otherwise creates via bootstrapFromUrl/Sid.
     */
    private FapiClient getFapiClientForLoca(String loca) {
        if (loca == null || loca.isEmpty()) return null;
        FapiClient defaultClient = getFapiClient();
        if (defaultClient == null) return null;
        String defaultUrl = getDefaultDiskEndpointUrl();
        String defaultSid = getDefaultDiskServiceSid();
        if (loca.startsWith(FUDP_LOCATION_PREFIX)) {
            String locaUrl = loca.toLowerCase().startsWith("fudp://") ? loca : (FUDP_LOCATION_PREFIX + loca);
            if (normalizeFudpUrl(locaUrl).equals(normalizeFudpUrl(defaultUrl))) {
                return defaultClient;
            }
            // Check cache by URL
            FapiClient cached = diskClientCache.get(locaUrl);
            if (cached != null) return cached;

            com.fc.freer.model.Setting setting = SettingManager.getInstance().getCurrentSetting();
            FapiClient client = FapiClient.bootstrapFromUrl(getFudpNode(), locaUrl,
                    setting != null ? setting.getSettingMap() : null);
            if (client != null) {
                diskClientCache.put(locaUrl, client);
            }
            return client;
        }
        if (loca.startsWith(SID_LOCATION_PREFIX)) {
            String sid = loca.substring(SID_LOCATION_PREFIX.length()).trim();
            if (sid.equals(defaultSid)) return defaultClient;

            // Check cache by SID
            FapiClient cached = diskClientCache.get(sid);
            if (cached != null) return cached;

            com.fc.freer.model.Setting setting = SettingManager.getInstance().getCurrentSetting();
            FapiClient client = FapiClient.bootstrapFromSid(getFudpNode(), sid, defaultClient,
                    setting != null ? setting.getSettingMap() : null);
            if (client != null) {
                diskClientCache.put(sid, client);
                // Also cache by URL for cross-reference
                if (client.getServerUrl() != null) {
                    diskClientCache.put(normalizeFudpUrl(client.getServerUrl()), client);
                }
            }
            return client;
        }
        return null;
    }

    private String normalizeFudpUrl(String url) {
        if (url == null) return "";
        String u = url.trim().toLowerCase();
        if (!u.startsWith("fudp://")) u = FUDP_LOCATION_PREFIX + u;
        return u;
    }

    private com.fc.fc_ajdk.fudp.node.FudpNode getFudpNode() {
        com.fc.freer.model.Setting setting = SettingManager.getInstance().getCurrentSetting();
        if (setting == null) return null;
        com.fc.fc_ajdk.fudp.node.FudpNode node = setting.getFudpNode();
        if (node == null || !node.isRunning()) {
            String dataDir = context.getFilesDir().getAbsolutePath() + "/fudp";
            node = setting.initFudpNode(dataDir);
        }
        return node;
    }
    
    /**
     * Gets the live FID's public key for encryption.
     *
     * @return The public key in hex format, or null if not available
     */
    private String getLiveFidPubkey() {
        FidManager fidManager = FidManager.getInstance();
        if (fidManager != null) {
            KeyInfo keyInfo = fidManager.getLiveKeyInfo();
            if (keyInfo != null) {
                return keyInfo.getPubkey();
            }
        }
        return null;
    }
    
    /**
     * Uploads data to DISK with encryption using the two-HAT model.
     */
    public DiskItem uploadData(File rawFile, Hat hat, boolean permanent) {
        return uploadData(rawFile, hat, permanent, null, null);
    }

    /**
     * Uploads data with progress callback.
     */
    public DiskItem uploadData(File rawFile, Hat hat, boolean permanent, LongConsumer progressCallback) {
        return uploadData(rawFile, hat, permanent, null, progressCallback);
    }
    
    /**
     * Uploads data to DISK with encryption using the two-HAT model.
     * <p>
     * Steps:
     * 1. Generate 32-byte random symmetric key
     * 2. Stream-encrypt raw file to temp cipher file
     * 3. Stream-hash cipher file to get cipher DID
     * 4. Encrypt symkey with pubkey (asymmetric one-way) -> kCipher JSON
     * 5. Upload cipher file to DISK
     * 6. Create cipher HAT (id=cipherDID, rawDid=rawHAT.id, kCipher, locas=[fudp://host:port])
     * 7. Add cipherDID to raw HAT's cipherIds
     *
     * @param rawFile      The raw file to encrypt and upload
     * @param hat          The raw HAT associated with this data
     * @param permanent    Whether to carve (permanent) or put (temporary)
     * @param dataLifeDays Days to keep data (only for non-permanent, null for default)
     * @return DiskItem with upload metadata, or null on failure
     */
    public DiskItem uploadData(File rawFile, Hat hat, boolean permanent, Long dataLifeDays) {
        return uploadData(rawFile, hat, permanent, dataLifeDays, null);
    }

    public DiskItem uploadData(File rawFile, Hat hat, boolean permanent, Long dataLifeDays, LongConsumer progressCallback) {
        if (rawFile == null || !rawFile.exists()) {
            lastError = context.getString(R.string.dsm_raw_file_not_exist);
            TimberLogger.w(TAG, "Upload step 0 failed: %s", lastError);
            return null;
        }
        
        FapiClient fapiClient = getFapiClient();
        if (fapiClient == null) {
            lastError = context.getString(R.string.dsm_fapi_client_unavailable);
            TimberLogger.w(TAG, "Upload step 0 failed: %s", lastError);
            return null;
        }
        TimberLogger.i(TAG, "Upload: FapiClient ready, apiUrl=%s",
                fapiClient.getApiAccount() != null ? fapiClient.getApiAccount().getApiUrl() : "null");
        
        String pubkey = getLiveFidPubkey();
        if (pubkey == null) {
            lastError = context.getString(R.string.dsm_pubkey_unavailable);
            TimberLogger.w(TAG, "Upload step 0 failed: %s", lastError);
            return null;
        }
        TimberLogger.i(TAG, "Upload: pubkey available (length=%d)", pubkey.length());
        
        File cipherTempFile = null;
        try {
            // Step 1: Generate random symmetric key
            byte[] symkey = new byte[SYM_KEY_SIZE];
            secureRandom.nextBytes(symkey);
            lastSymkey = symkey.clone();
            TimberLogger.i(TAG, "Upload step 1: symkey generated");
            
            // Step 2: Stream-encrypt raw file to temp cipher file
            cipherTempFile = File.createTempFile("cipher_", ".tmp", context.getCacheDir());
            Encryptor encryptor = new Encryptor(DEFAULT_SYM_ALG);
            CryptoDataByte encResult = encryptor.encryptFileBySymkey(
                    rawFile.getAbsolutePath(), cipherTempFile.getAbsolutePath(), symkey);
            
            if (encResult.getCode() != null && encResult.getCode() != 0) {
                lastError = context.getString(R.string.dsm_file_encryption_failed, encResult.getMessage());
                TimberLogger.w(TAG, "Upload step 2 failed: %s (code=%d)", lastError, encResult.getCode());
                return null;
            }
            TimberLogger.i(TAG, "Upload step 2: file encrypted, cipher size=%d bytes", cipherTempFile.length());
            
            // Step 3: Stream-hash cipher file to get cipher DID
            byte[] cipherHash = Hash.sha256x2Bytes(cipherTempFile);
            String cipherDid = Hex.toHex(cipherHash);
            TimberLogger.i(TAG, "Upload step 3: cipher DID=%s", cipherDid);
            
            // Step 4: Encrypt symkey with pubkey (asymmetric one-way)
            Encryptor asyEncryptor = new Encryptor(DEFAULT_ASY_ALG);
            CryptoDataByte kCipherResult = asyEncryptor.encryptByAsyOneWay(symkey, Hex.fromHex(pubkey));
            
            if (kCipherResult.getCode() != null && kCipherResult.getCode() != 0) {
                lastError = context.getString(R.string.dsm_symkey_encryption_failed, kCipherResult.getMessage());
                TimberLogger.w(TAG, "Upload step 4 failed: %s (code=%d)", lastError, kCipherResult.getCode());
                return null;
            }
            String kCipherJson = kCipherResult.toJson();
            TimberLogger.i(TAG, "Upload step 4: symkey encrypted, alg=%s, type=%s, ivLen=%d, cipherLen=%d, pubkeyALen=%d",
                    kCipherResult.getAlg(),
                    kCipherResult.getType(),
                    kCipherResult.getIv() != null ? kCipherResult.getIv().length : -1,
                    kCipherResult.getCipher() != null ? kCipherResult.getCipher().length : -1,
                    kCipherResult.getPubkeyA() != null ? kCipherResult.getPubkeyA().length : -1);
            
            // Step 5: Upload cipher file to DISK
            TimberLogger.i(TAG, "Upload step 5: uploading cipher file to DISK (permanent=%b, size=%d bytes)",
                    permanent, cipherTempFile.length());
            DiskItem diskItem;
            if (permanent) {
                diskItem = fapiClient.diskCarve(cipherTempFile, progressCallback);
            } else {
                diskItem = fapiClient.diskPut(cipherTempFile, dataLifeDays, progressCallback);
            }
            if (diskItem != null && fapiClient.getLastCharged() != null) {
                lastCharged = fapiClient.getLastCharged();
            }
            if (diskItem == null) {
                lastError = context.getString(R.string.dsm_upload_to_disk_failed,
                        fapiClient.getLastError() != null ? fapiClient.getLastError() : context.getString(R.string.dsm_unknown_error));
                TimberLogger.w(TAG, "Upload step 5 failed: %s", lastError);
                return null;
            }
            TimberLogger.i(TAG, "Upload step 5: uploaded to DISK successfully, charged=%d", lastCharged);
            
            // Step 6: Create cipher HAT. Prefer a stable (sid) location so downloads can
            // resolve the DISK service via serviceById regardless of the live server URL.
            // Fall back to the fudp:// endpoint only when the SID is unavailable.
            String diskLocation;
            String diskSid = getDefaultDiskServiceSid();
            if (diskSid != null && !diskSid.isEmpty()) {
                diskLocation = SID_LOCATION_PREFIX + diskSid;
            } else {
                diskLocation = getDefaultDiskEndpointUrl();
            }
            if (diskLocation == null) diskLocation = FUDP_LOCATION_PREFIX + "unknown";
            Hat cipherHat = hatManager.createCipherHat(
                    cipherDid, hat.getId(), kCipherJson, cipherTempFile.length());
            
            // Add DISK location to cipher HAT
            List<String> cipherLocas = new ArrayList<>();
            cipherLocas.add(diskLocation);
            cipherHat.setLocas(cipherLocas);
            hatManager.updateHat(cipherHat);
            TimberLogger.i(TAG, "Upload step 6: cipher HAT created, location=%s", diskLocation);
            
            // Step 7: Add cipherDID to raw HAT's cipherIds
            hatManager.addCipherId(hat.getId(), cipherDid);
            
            // Commit all changes
            hatManager.commit();
            
            TimberLogger.i(TAG, "Upload step 7: committed. Successfully uploaded encrypted data to DISK: cipher=%s, raw=%s", 
                    cipherDid, hat.getId());
            return diskItem;
            
        } catch (Exception e) {
            lastError = context.getString(R.string.dsm_upload_failed, e.getMessage());
            TimberLogger.e(TAG, "Upload exception: %s", e.getMessage());
            e.printStackTrace();
            return null;
        } finally {
            // Clean up temp file
            if (cipherTempFile != null && cipherTempFile.exists()) {
                cipherTempFile.delete();
            }
        }
    }
    
    /**
     * Uploads raw byte data to DISK with encryption using the two-HAT model.
     * Writes data to a temp file first, then delegates to the file-based method.
     *
     * @param data      The raw data to upload
     * @param hat       The raw HAT associated with this data
     * @param permanent Whether to carve (permanent) or put (temporary)
     * @return DiskItem with upload metadata, or null on failure
     */
    public DiskItem uploadData(byte[] data, Hat hat, boolean permanent) {
        return uploadData(data, hat, permanent, null);
    }
    
    /**
     * Uploads raw byte data to DISK with encryption.
     * Writes data to a temp file first, then delegates to the file-based method.
     *
     * @param data         The raw data to upload
     * @param hat          The raw HAT associated with this data
     * @param permanent    Whether to carve (permanent) or put (temporary)
     * @param dataLifeDays Days to keep data (only for non-permanent, null for default)
     * @return DiskItem with upload metadata, or null on failure
     */
    public DiskItem uploadData(byte[] data, Hat hat, boolean permanent, Long dataLifeDays) {
        if (data == null || data.length == 0) {
            lastError = context.getString(R.string.dsm_data_is_empty);
            return null;
        }
        
        File tempRawFile = null;
        try {
            // Write byte data to temp file
            tempRawFile = File.createTempFile("raw_", ".tmp", context.getCacheDir());
            try (FileOutputStream fos = new FileOutputStream(tempRawFile)) {
                fos.write(data);
            }
            
            return uploadData(tempRawFile, hat, permanent, dataLifeDays);
            
        } catch (Exception e) {
            lastError = context.getString(R.string.dsm_upload_failed, e.getMessage());
            return null;
        } finally {
            if (tempRawFile != null && tempRawFile.exists()) {
                tempRawFile.delete();
            }
        }
    }
    
    /**
     * Downloads public, content-addressed bytes (e.g. a FEIP24 Image) by DID: first from this
     * FID's current DISK, then from each DISK its {@code locas} name ({@code (sid)…} or
     * {@code fudp://…}). Kept only if the bytes hash back to {@code did} and fit {@code maxBytes}; a server
     * named in a public record is untrusted.
     *
     * @return true when {@code outputFile} holds the verified bytes
     */
    public boolean downloadVerified(String did, List<String> locas, File outputFile, long maxBytes) {
        return downloadVerified(did, locas, outputFile, maxBytes, null);
    }

    /**
     * A download's progress: bytes received so far, and, when a server reports it before
     * sending, the file's size. Passing one costs a small size query per server tried.
     */
    public interface TransferProgress extends LongConsumer {
        /** The file's size in bytes, known before its bytes arrive. */
        void onTotal(long totalBytes);
    }

    /** Asks {@code client} for {@code did}'s size and reports it, when progress wants it. */
    private static void reportTotal(FapiClient client, String did, LongConsumer progress) {
        if (!(progress instanceof TransferProgress)) return;
        try {
            DiskItem info = client.diskCheck(did);
            if (info != null && info.getSize() != null && info.getSize() > 0) {
                ((TransferProgress) progress).onTotal(info.getSize());
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "reportTotal: diskCheck(%s) failed: %s", did, e.getMessage());
        }
    }

    public boolean downloadVerified(String did, List<String> locas, File outputFile, long maxBytes,
                                    LongConsumer progress) {
        return downloadVerified(did, locas, null, outputFile, maxBytes, progress);
    }

    /**
     * As {@link #downloadVerified(String, List, File, long, LongConsumer)}, and when neither
     * this FID's DISK nor the record's {@code locas} hold it, the DISK named in
     * {@code publisher}'s home map: where the publisher keeps their files, even when the
     * record names no location.
     */
    public boolean downloadVerified(String did, List<String> locas, String publisher, File outputFile,
                                    long maxBytes, LongConsumer progress) {
        if (did == null || !did.matches("[0-9a-fA-F]{64}") || outputFile == null) return false;
        List<FapiClient> clients = new ArrayList<>();
        FapiClient defaultClient = getFapiClient();
        if (defaultClient != null) clients.add(defaultClient);
        if (locas != null) {
            for (String loca : locas) {
                if (loca == null) continue;
                if (!loca.startsWith(SID_LOCATION_PREFIX) && !loca.toLowerCase().startsWith(FUDP_LOCATION_PREFIX)) continue;
                try {
                    FapiClient c = getFapiClientForLoca(loca);
                    if (c != null && !clients.contains(c)) clients.add(c);
                } catch (Exception e) {
                    TimberLogger.w(TAG, "downloadVerified: no client for %s: %s", loca, e.getMessage());
                }
            }
        }
        for (FapiClient c : clients) {
            if (downloadFrom(c, did, outputFile, maxBytes, progress)) return true;
        }
        FapiClient publisherDisk = publisherDisk(publisher);
        if (publisherDisk != null && !clients.contains(publisherDisk)) {
            TimberLogger.i(TAG, "downloadVerified: %s trying publisher %s's DISK %s",
                    did, publisher, publisherDisk.getServerUrl());
            return downloadFrom(publisherDisk, did, outputFile, maxBytes, progress);
        }
        return false;
    }

    private boolean downloadFrom(FapiClient c, String did, File outputFile, long maxBytes, LongConsumer progress) {
        try {
            reportTotal(c, did, progress);
            // diskGet already checked the bytes against the DID (DiskRangeDownloader).
            if (c.diskGet(did, outputFile, progress, partFile(did)) == null) return false;
            if (outputFile.length() > maxBytes) {
                TimberLogger.w(TAG, "downloadVerified: %s from %s is too large", did, c.getServerUrl());
                outputFile.delete();
                return false;
            }
            return true;
        } catch (Exception e) {
            TimberLogger.w(TAG, "downloadVerified: %s failed: %s", did, e.getMessage());
            outputFile.delete();
            return false;
        }
    }

    /** The DISK {@code fid}'s on-chain home map names, or null. */
    private FapiClient publisherDisk(String fid) {
        if (fid == null || fid.isEmpty()) return null;
        try {
            Object base = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
            if (!(base instanceof FapiClient chain)) return null;
            com.fc.fc_ajdk.data.fchData.Freer freer = chain.getFreer(fid);
            if (freer == null || freer.getHome() == null || freer.getHome().isEmpty()) return null;
            String url = chain.getHomeServiceResolver().resolveFromHome(freer.getHome(), com.fc.fc_ajdk.constants.Constants.DISK_NO1_NRC7, chain);
            if (url == null || url.isEmpty()) return null;
            if (!url.toLowerCase().startsWith(FUDP_LOCATION_PREFIX)) url = FUDP_LOCATION_PREFIX + url;
            return getFapiClientForLoca(url);
        } catch (Exception e) {
            TimberLogger.w(TAG, "publisherDisk(%s): %s", fid, e.getMessage());
            return null;
        }
    }

    /**
     * Downloads and decrypts data from DISK using the two-HAT model.
     * <p>
     * Steps:
     * 1. Try raw HAT's locas first (direct/unencrypted locations)
     * 2. If no direct locations work, iterate cipherIds
     * 3. For each cipherId, get the cipher HAT, download, verify, decrypt
     *
     * @param hat       The raw HAT with location/cipher info
     * @param prikey    The private key for decryption (as byte array)
     * @param outputFile The file to write the decrypted data to
     * @return true if download and decryption succeeded, false otherwise
     */
    public boolean downloadData(Hat hat, byte[] prikey, File outputFile) {
        return downloadData(hat, prikey, outputFile, null);
    }

    public boolean downloadData(Hat hat, byte[] prikey, File outputFile, LongConsumer progressCallback) {
        if (outputFile == null) return downloadDataGuarded(hat, prikey, null, progressCallback);
        // One download into a file at a time: a second request for it (two taps) waits here,
        // shown the running download's progress, then finds its verified file instead of
        // downloading and decrypting into the same file again.
        return SharedDownload.run("download-data:" + outputFile.getAbsolutePath(), progressCallback,
                progressCallback instanceof TransferProgress, shared -> {
            if (hat != null && isVerifiedCopy(outputFile, hat.getId())) {
                TimberLogger.i(TAG, "downloadData: %s already downloaded (%d bytes)",
                        briefId(hat.getId()), outputFile.length());
                return true;
            }
            return downloadDataGuarded(hat, prikey, outputFile, shared);
        });
    }

    /** A file already at {@code file} whose content hashes to {@code did}. Hashes only an existing file. */
    private static boolean isVerifiedCopy(File file, String did) {
        if (did == null || !file.exists() || file.length() == 0) return false;
        try {
            return did.equalsIgnoreCase(Hex.toHex(Hash.sha256x2Bytes(file)));
        } catch (Exception e) {
            return false;
        }
    }

    private boolean downloadDataGuarded(Hat hat, byte[] prikey, File outputFile, LongConsumer progressCallback) {
        try {
            return downloadDataInner(hat, prikey, outputFile, progressCallback);
        } catch (OutOfMemoryError e) {
            // A huge transfer on a bad network can exhaust the heap; fail this
            // download instead of letting the Error kill the app.
            TimberLogger.e(TAG, "downloadData: out of memory for hatId=%s", hat != null ? hat.getId() : null);
            if (outputFile != null && outputFile.exists()) outputFile.delete();
            lastError = context.getString(R.string.dsm_out_of_memory);
            return false;
        }
    }

    private boolean downloadDataInner(Hat hat, byte[] prikey, File outputFile, LongConsumer progressCallback) {
        if (hat == null) {
            lastError = context.getString(R.string.dsm_hat_is_null);
            return false;
        }
        FapiClient fapiClient = getFapiClient();
        if (fapiClient == null) {
            lastError = context.getString(R.string.dsm_fapi_client_unavailable);
            TimberLogger.w(TAG, "downloadData: FapiClient not available");
            return false;
        }
        // Step 1: Try raw HAT's locas first (direct download from fudp:// or (sid))
        List<String> remoteLocas = findRemoteLocas(hat);
        for (String loca : remoteLocas) {
            FapiClient clientForLoca = getFapiClientForLoca(loca);
            if (clientForLoca == null) continue;
            String did = hat.getId();
            try {
                reportTotal(clientForLoca, did, progressCallback);
                DiskItem downloadResult = clientForLoca.diskGet(did, outputFile, progressCallback, partFile(did));
                if (downloadResult != null) {
                    // Direct locations are untrusted (e.g. a public DISK server serving an
                    // unencrypted, content-addressed document such as a team consensus).
                    // Verify the downloaded bytes hash back to the raw HAT id (= the DID the
                    // caller asked for) before trusting them; a mismatch means the server
                    // returned the wrong/tampered content, so skip this loca.
                    byte[] outputHash = Hash.sha256x2Bytes(outputFile);
                    String outputDid = Hex.toHex(outputHash);
                    if (!did.equalsIgnoreCase(outputDid)) {
                        TimberLogger.e(TAG, "Direct download integrity check failed: expected %s, got %s",
                                did, outputDid);
                        outputFile.delete();
                        continue;
                    }
                    if (clientForLoca.getLastCharged() != null) lastCharged = clientForLoca.getLastCharged();
                    hat.setLast(System.currentTimeMillis());
                    hatManager.updateHat(hat);
                    hatManager.commit();
                    TimberLogger.i(TAG, "Downloaded data directly from raw HAT locations (integrity verified)");
                    return true;
                }
            } catch (Exception e) {
                TimberLogger.w(TAG, "Direct download from loca %s failed: %s", loca, e.getMessage());
            }
        }

        // Step 2: Try cipherIds
        List<String> cipherIds = hat.getCipherIds();
        if (cipherIds == null || cipherIds.isEmpty()) {
            lastError = context.getString(R.string.dsm_no_locations);
            return false;
        }

        // Accumulate per-attempt failure reasons so the final error is actionable.
        StringBuilder diag = new StringBuilder();
        if (remoteLocas.isEmpty()) diag.append("rawLocas=none; ");

        // Step 3: Iterate through cipherIds
        for (String cipherId : cipherIds) {
            Hat cipherHat = hatManager.getHatById(cipherId);
            String plainKeyHex = hat.getKey();

            // Plain-key path: try first when available so neither sender nor receiver needs prikey.
            // This works whether the cipher HAT is in local DB or not.
            if (plainKeyHex != null && !plainKeyHex.isEmpty()) {
                lastFailDetail = null;
                boolean success = downloadCipherWithPlainKey(hat, cipherId, plainKeyHex, outputFile, progressCallback);
                if (success) {
                    hat.setLast(System.currentTimeMillis());
                    hatManager.updateHat(hat);
                    hatManager.commit();
                    return true;
                }
                diag.append("plainKey[").append(briefId(cipherId)).append("]=")
                        .append(lastFailDetail != null ? lastFailDetail : "failed").append("; ");
            }

            // kCipher path: decrypt the encrypted symkey with the user's private key.
            // Only possible when the cipher HAT (which carries kCipher) is in the local DB
            // and the caller provided a private key.
            if (cipherHat != null && prikey != null) {
                lastFailDetail = null;
                boolean success = downloadViaCipherHat(hat, cipherId, prikey, outputFile, fapiClient, progressCallback);
                if (success) {
                    hat.setLast(System.currentTimeMillis());
                    hatManager.updateHat(hat);
                    hatManager.commit();
                    return true;
                }
                diag.append("kCipher[").append(briefId(cipherId)).append("]=")
                        .append(lastFailDetail != null ? lastFailDetail : "failed").append("; ");
            }

            if (cipherHat == null && (plainKeyHex == null || plainKeyHex.isEmpty())) {
                TimberLogger.w(TAG, "Cipher HAT %s not in local DB and no plaintext key in raw HAT", cipherId);
                diag.append("noKeyNoCipherHat[").append(briefId(cipherId)).append("]; ");
            }
        }

        String detail = diag.toString().trim();
        lastError = context.getString(R.string.dsm_download_all_failed)
                + (detail.isEmpty() ? "" : " (" + detail + ")");
        TimberLogger.w(TAG, "downloadData: all attempts failed for hatId=%s: %s", hat.getId(), detail);
        return false;
    }

    /** Short, log/toast-friendly form of a 64-hex DID. */
    private static String briefId(String id) {
        if (id == null) return "null";
        return id.length() > 8 ? id.substring(0, 8) : id;
    }
    
    /**
     * Downloads and decrypts data from DISK via a cipher HAT.
     *
     * @param rawHat     The raw HAT
     * @param cipherId   The cipher DID to try
     * @param prikey     The private key for decryption
     * @param outputFile The file to write decrypted data to
     * @param fapiClient The FAPI client
     * @return true if successful
     */
    private boolean downloadViaCipherHat(Hat rawHat, String cipherId, byte[] prikey, 
                                          File outputFile, FapiClient fapiClient, LongConsumer progressCallback) {
        File cipherTempFile = null;
        try {
            // Get the cipher HAT
            Hat cipherHat = hatManager.getHatById(cipherId);
            if (cipherHat == null) {
                TimberLogger.w(TAG, "Cipher HAT not found: %s", cipherId);
                lastFailDetail = "cipherHat-not-in-db";
                return false;
            }

            // Verify rawDid matches
            if (!rawHat.getId().equals(cipherHat.getRawDid())) {
                TimberLogger.w(TAG, "rawDid mismatch: expected %s, got %s",
                        rawHat.getId(), cipherHat.getRawDid());
                lastFailDetail = "rawDid-mismatch";
                return false;
            }
            
            String cipherDid = cipherHat.getId();
            cipherTempFile = File.createTempFile("dl_cipher_", ".tmp", context.getCacheDir());

            // Build an ordered list of candidate clients: the cipher HAT's own remote
            // locations first, then the currently-configured DISK client as a fallback.
            // The fallback recovers cipher HATs whose loca is missing or stale
            // (e.g. legacy "fudp://unknown" written before SID-based locations).
            List<FapiClient> candidates = new ArrayList<>();
            for (String loca : findRemoteLocas(cipherHat)) {
                FapiClient c = getFapiClientForLoca(loca);
                if (c != null && !candidates.contains(c)) candidates.add(c);
            }
            if (fapiClient != null && !candidates.contains(fapiClient)) candidates.add(fapiClient);
            if (candidates.isEmpty()) {
                TimberLogger.w(TAG, "No usable client for cipher HAT: %s", cipherId);
                lastFailDetail = "no-disk-client(locas=" + findRemoteLocas(cipherHat) + ")";
                return false;
            }

            DiskItem cipherDownloadResult = null;
            FapiClient usedClient = null;
            String lastDiskErr = null;
            for (FapiClient c : candidates) {
                cipherDownloadResult = c.diskGet(cipherDid, cipherTempFile, progressCallback, partFile(cipherDid));
                if (cipherDownloadResult != null) {
                    if (c.getLastCharged() != null) lastCharged = c.getLastCharged();
                    usedClient = c;
                    break;
                }
                lastDiskErr = String.valueOf(c.getLastError());
                TimberLogger.w(TAG, "downloadViaCipherHat: diskGet(%s) failed via %s: %s",
                        cipherDid, c.getServerUrl(), c.getLastError());
            }
            if (cipherDownloadResult == null) {
                TimberLogger.w(TAG, "Failed to download cipher file: %s", cipherDid);
                lastFailDetail = "diskGet-failed:" + lastDiskErr;
                return false;
            }
            TimberLogger.i(TAG, "Downloaded cipher file: %s, size=%d bytes", cipherDid, cipherTempFile.length());

            // If the stored loca was unusable and we recovered via another client,
            // repair the cipher HAT's loca to a stable (sid) so future downloads resolve directly.
            repairCipherLocaIfNeeded(cipherHat, usedClient);
            
            // Decrypt kCipher to get symmetric key
            String kCipherJson = cipherHat.getkCipher();
            if (kCipherJson == null || kCipherJson.isEmpty()) {
                TimberLogger.w(TAG, "No kCipher in cipher HAT: %s", cipherId);
                lastFailDetail = "no-kCipher";
                return false;
            }
            
            CryptoDataByte kCipherData = CryptoDataByte.fromJson(kCipherJson);
            
            // Diagnostic logging for kCipher contents
            TimberLogger.i(TAG, "kCipher diagnostics: alg=%s, type=%s, ivLen=%d, cipherLen=%d, pubkeyALen=%d",
                    kCipherData.getAlg(),
                    kCipherData.getType(),
                    kCipherData.getIv() != null ? kCipherData.getIv().length : -1,
                    kCipherData.getCipher() != null ? kCipherData.getCipher().length : -1,
                    kCipherData.getPubkeyA() != null ? kCipherData.getPubkeyA().length : -1);
            TimberLogger.i(TAG, "prikey length for decryption: %d", prikey != null ? prikey.length : -1);
            
            kCipherData.setPrikeyA(prikey);
            
            Decryptor decryptor = new Decryptor();
            decryptor.decryptByAsyKey(kCipherData);
            CryptoDataByte kDecryptResult = kCipherData;
            
            TimberLogger.i(TAG, "kCipher decryption result: code=%s, message=%s, dataLen=%d",
                    kDecryptResult.getCode(),
                    kDecryptResult.getMessage(),
                    kDecryptResult.getData() != null ? kDecryptResult.getData().length : -1);
            
            if (kDecryptResult.getCode() != null && kDecryptResult.getCode() != 0) {
                TimberLogger.w(TAG, "Failed to decrypt kCipher: code=%d, message=%s",
                        kDecryptResult.getCode(), kDecryptResult.getMessage());
                lastFailDetail = "kCipher-decrypt:code=" + kDecryptResult.getCode()
                        + ",msg=" + kDecryptResult.getMessage();
                return false;
            }

            byte[] symkey = kDecryptResult.getData();
            if (symkey == null) {
                TimberLogger.w(TAG, "Decrypted symkey is null");
                lastFailDetail = "symkey-null";
                return false;
            }

            if (symkey.length != 32) {
                TimberLogger.w(TAG, "Decrypted symkey has wrong length: %d (expected 32). " +
                        "kCipher alg=%s, type=%s. This indicates kCipher decryption produced invalid data.",
                        symkey.length, kCipherData.getAlg(), kCipherData.getType());
                lastFailDetail = "symkey-len=" + symkey.length;
                return false;
            }
            
            TimberLogger.i(TAG, "Successfully decrypted kCipher, symkey length=%d", symkey.length);
            
            // Stream-decrypt cipher file to output file
            Decryptor fileDecryptor = new Decryptor();
            CryptoDataByte decryptResult = fileDecryptor.decryptFileBySymkey(
                    cipherTempFile.getAbsolutePath(), outputFile.getAbsolutePath(), symkey);
            
            if (decryptResult.getCode() != null && decryptResult.getCode() != 0) {
                TimberLogger.w(TAG, "File decryption failed: code=%d, message=%s, alg=%s",
                        decryptResult.getCode(), decryptResult.getMessage(), decryptResult.getAlg());
                lastFailDetail = "file-decrypt:code=" + decryptResult.getCode()
                        + ",msg=" + decryptResult.getMessage() + ",alg=" + decryptResult.getAlg();
                return false;
            }

            // Stream-hash output file to verify DID matches raw HAT ID
            byte[] outputHash = Hash.sha256x2Bytes(outputFile);
            String outputDid = Hex.toHex(outputHash);

            if (!rawHat.getId().equalsIgnoreCase(outputDid)) {
                TimberLogger.e(TAG, "Data integrity check failed: expected %s, got %s",
                        rawHat.getId(), outputDid);
                lastFailDetail = "integrity-mismatch";
                // Delete the corrupted output
                outputFile.delete();
                return false;
            }

            TimberLogger.i(TAG, "Successfully downloaded and decrypted via cipher HAT: %s", cipherId);
            return true;

        } catch (Exception e) {
            TimberLogger.e(TAG, "Error downloading via cipher HAT %s: %s", cipherId, e.getMessage());
            lastFailDetail = "exception:" + e.getClass().getSimpleName() + ":" + e.getMessage();
            return false;
        } finally {
            if (cipherTempFile != null && cipherTempFile.exists()) {
                cipherTempFile.delete();
            }
        }
    }

    /**
     * Downloads cipher file and decrypts using a plaintext symmetric key.
     * Used when the cipher HAT is not in the local database (e.g. file received via IM)
     * but the raw HAT carries the plaintext key and DISK locations.
     */
    private boolean downloadCipherWithPlainKey(Hat rawHat, String cipherDid, String plainKeyHex,
                                               File outputFile, LongConsumer progressCallback) {
        File cipherTempFile = null;
        try {
            byte[] symkey = Hex.fromHex(plainKeyHex);
            if (symkey == null || symkey.length != SYM_KEY_SIZE) {
                TimberLogger.w(TAG, "Invalid plaintext key length: %d", symkey != null ? symkey.length : -1);
                lastFailDetail = "bad-key-len=" + (symkey != null ? symkey.length : -1);
                return false;
            }

            // Use raw HAT's remote locas to find the DISK server
            List<String> remoteLocas = findRemoteLocas(rawHat);
            if (remoteLocas.isEmpty()) {
                TimberLogger.w(TAG, "No remote locas in raw HAT for cipher download");
                lastFailDetail = "rawHat-no-remote-locas";
                return false;
            }

            cipherTempFile = File.createTempFile("dl_cipher_", ".tmp", context.getCacheDir());
            DiskItem downloadResult = null;
            String lastDiskErr = "no-client";
            for (String loca : remoteLocas) {
                FapiClient clientForLoca = getFapiClientForLoca(loca);
                if (clientForLoca == null) {
                    lastDiskErr = "no-client-for-loca:" + loca;
                    continue;
                }
                downloadResult = clientForLoca.diskGet(cipherDid, cipherTempFile, progressCallback, partFile(cipherDid));
                if (downloadResult != null) {
                    if (clientForLoca.getLastCharged() != null) lastCharged = clientForLoca.getLastCharged();
                    break;
                }
                lastDiskErr = String.valueOf(clientForLoca.getLastError());
            }
            if (downloadResult == null) {
                TimberLogger.w(TAG, "Failed to download cipher file %s from any loca", cipherDid);
                lastFailDetail = "diskGet-failed:" + lastDiskErr;
                return false;
            }
            TimberLogger.i(TAG, "Downloaded cipher file via plain key: %s, size=%d bytes", cipherDid, cipherTempFile.length());

            // Decrypt cipher file with the plaintext symkey
            Decryptor fileDecryptor = new Decryptor();
            CryptoDataByte decryptResult = fileDecryptor.decryptFileBySymkey(
                    cipherTempFile.getAbsolutePath(), outputFile.getAbsolutePath(), symkey);

            if (decryptResult.getCode() != null && decryptResult.getCode() != 0) {
                TimberLogger.w(TAG, "Decryption with plain key failed: code=%d, message=%s",
                        decryptResult.getCode(), decryptResult.getMessage());
                lastFailDetail = "file-decrypt:code=" + decryptResult.getCode()
                        + ",msg=" + decryptResult.getMessage() + ",alg=" + decryptResult.getAlg();
                return false;
            }

            // Verify integrity
            byte[] outputHash = Hash.sha256x2Bytes(outputFile);
            String outputDid = Hex.toHex(outputHash);

            if (!rawHat.getId().equalsIgnoreCase(outputDid)) {
                TimberLogger.e(TAG, "Integrity check failed: expected %s, got %s", rawHat.getId(), outputDid);
                lastFailDetail = "integrity-mismatch";
                outputFile.delete();
                return false;
            }

            TimberLogger.i(TAG, "Successfully downloaded and decrypted with plain key: cipher=%s, raw=%s",
                    cipherDid, rawHat.getId());
            return true;

        } catch (Exception e) {
            TimberLogger.e(TAG, "Error downloading with plain key: %s", e.getMessage());
            lastFailDetail = "exception:" + e.getClass().getSimpleName() + ":" + e.getMessage();
            return false;
        } finally {
            if (cipherTempFile != null && cipherTempFile.exists()) {
                cipherTempFile.delete();
            }
        }
    }
    
    /**
     * Downloads and decrypts data from DISK, returning as byte array.
     * This is a convenience wrapper around the file-based downloadData().
     *
     * @param hat    The HAT with location and cipher info
     * @param prikey The private key for decryption (as byte array)
     * @return Decrypted data, or null on failure
     */
    public byte[] downloadData(Hat hat, byte[] prikey) {
        File tempOutputFile = null;
        try {
            tempOutputFile = File.createTempFile("dl_output_", ".tmp", context.getCacheDir());
            boolean success = downloadData(hat, prikey, tempOutputFile);
            if (!success) {
                return null;
            }
            
            // Read the output file
            byte[] result = new byte[(int) tempOutputFile.length()];
            try (FileInputStream fis = new FileInputStream(tempOutputFile)) {
                int totalRead = 0;
                while (totalRead < result.length) {
                    int read = fis.read(result, totalRead, result.length - totalRead);
                    if (read == -1) break;
                    totalRead += read;
                }
            }
            return result;
            
        } catch (Exception e) {
            lastError = context.getString(R.string.dsm_download_failed, e.getMessage());
            return null;
        } finally {
            if (tempOutputFile != null && tempOutputFile.exists()) {
                tempOutputFile.delete();
            }
        }
    }
    
    /**
     * Downloads a public, content-addressed document identified by its DID and creates
     * (or reuses) a raw HAT that references it. Intended for the DID field of any FcEntity:
     * a detail page can call this to fetch the document behind a DID, then open the returned
     * HAT in {@link com.fc.freer.data.HatDetailActivity} to view/play the file.
     * <p>
     * The document is fetched via {@code diskGet} from the default DISK service and its bytes
     * are verified to hash back to {@code did} (see {@link #downloadData}). The saved file is
     * placed under {@code filesDir/data/<did>} and recorded as a {@code local://} location on
     * the HAT so it can be opened locally afterwards.
     *
     * @param did  The document DID (64-hex content hash)
     * @param name Optional name for the created HAT (e.g. the source object's name)
     * @param desc Optional description for the created HAT (e.g. the source object type/id)
     * @return the raw HAT (committed) on success, or null on failure (see {@link #getLastError()})
     */
    public Hat downloadByDid(String did, String name, String desc) {
        return downloadByDid(did, name, desc, null);
    }

    public Hat downloadByDid(String did, String name, String desc, LongConsumer progress) {
        if (did == null || did.isEmpty()) {
            lastError = context.getString(R.string.dsm_hat_is_null);
            return null;
        }

        Hat hat = hatForDid(did, name, desc);

        // Put the current DISK first so downloadData() tries it before any other location.
        // Prefer a stable (sid) location; fall back to the fudp:// endpoint.
        String diskLoca;
        String diskSid = getDefaultDiskServiceSid();
        if (diskSid != null && !diskSid.isEmpty()) {
            diskLoca = SID_LOCATION_PREFIX + diskSid;
        } else {
            diskLoca = getDefaultDiskEndpointUrl();
        }
        if (diskLoca != null) {
            List<String> locas = hat.getLocas();
            if (locas == null) locas = new ArrayList<>();
            else locas = new ArrayList<>(locas);
            locas.remove(diskLoca);
            locas.add(0, diskLoca);
            hat.setLocas(locas);
        }
        hatManager.updateHat(hat);
        hatManager.commit();

        File outputFile = new File(context.getFilesDir(), "data/" + did);
        if (outputFile.getParentFile() != null) {
            outputFile.getParentFile().mkdirs();
        }

        // Public documents are unencrypted and content-addressed, so no private key is needed;
        // downloadData() verifies the downloaded bytes hash back to the DID.
        boolean success = downloadData(hat, null, outputFile, progress);
        if (!success) {
            if (outputFile.exists()) outputFile.delete();
            return null;
        }

        // Record the local location so HatDetailActivity can open/play the file.
        hat.setSize(outputFile.length());
        hatManager.updateHat(hat);
        hatManager.addHatLocation(hat.getId(), "local://" + outputFile.getAbsolutePath());
        hatManager.commit();
        return hat;
    }

    /**
     * The HAT for a DID: an existing one (named now if it had no name of its own), or a new
     * raw HAT that references the source object's details. Not committed.
     */
    private Hat hatForDid(String did, String name, String desc) {
        Hat hat = hatManager.getHatById(did);
        if (hat == null) {
            hat = new Hat();
            hat.setId(did);
            hat.setBorn(System.currentTimeMillis());
            hat.setLast(System.currentTimeMillis());
            hat.setState(Hat.DataState.ACTIVE);
            hat.setName(name);
            hat.setDesc(desc);
            hatManager.addHat(hat);
        } else if ((hat.getName() == null || hat.getName().isEmpty() || hat.getName().equalsIgnoreCase(did))
                && name != null && !name.isEmpty()) {
            // An unnamed HAT would be saved and shared under its DID; give it the name.
            hat.setName(name);
        }
        return hat;
    }

    /**
     * Downloads a public document from an http(s) link, for when no DISK has it, and keeps it
     * like {@link #downloadByDid} does: only when its bytes hash back to {@code did}, since
     * the link comes from an untrusted record.
     *
     * @return the raw HAT (committed) on success, or null on failure (see {@link #getLastError()})
     */
    public Hat downloadByLink(String did, String link, String name, String desc, LongConsumer progress) {
        if (did == null || !did.matches("[0-9a-fA-F]{64}")) {
            lastError = context.getString(R.string.dsm_hat_is_null);
            return null;
        }
        String lower = link == null ? "" : link.trim().toLowerCase(java.util.Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            lastError = "not an http(s) link";
            return null;
        }
        did = did.toLowerCase(java.util.Locale.ROOT);
        File outputFile = new File(context.getFilesDir(), "data/" + did);
        if (outputFile.getParentFile() != null) outputFile.getParentFile().mkdirs();
        File partFile = new File(outputFile.getPath() + ".part");
        java.net.HttpURLConnection conn = null;
        try {
            java.net.URL url = new java.net.URL(link.trim());
            // Follow redirects by hand: HttpURLConnection will not cross http → https.
            for (int hops = 0; ; hops++) {
                conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(60_000);
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400 && hops < 5) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null) throw new java.io.IOException("redirect without Location");
                    url = new java.net.URL(url, location);
                    String scheme = url.getProtocol();
                    if (!"https".equals(scheme) && !"http".equals(scheme)) {
                        throw new java.io.IOException("redirect to " + scheme);
                    }
                    continue;
                }
                if (code != java.net.HttpURLConnection.HTTP_OK) throw new java.io.IOException("HTTP " + code);
                break;
            }
            long length = conn.getContentLengthLong();
            if (length > 0 && progress instanceof TransferProgress) ((TransferProgress) progress).onTotal(length);
            try (java.io.InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partFile)) {
                byte[] buffer = new byte[64 * 1024];
                long received = 0;
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    received += n;
                    if (progress != null) progress.accept(received);
                }
            }
            if (!did.equalsIgnoreCase(Hex.toHex(Hash.sha256x2Bytes(partFile)))) {
                TimberLogger.w(TAG, "downloadByLink: %s from %s is other bytes", did, link);
                lastError = context.getString(R.string.app_download_link_mismatch);
                return null;
            }
            if (outputFile.exists()) outputFile.delete();
            if (!partFile.renameTo(outputFile)) throw new java.io.IOException("cannot keep the file");
        } catch (Exception e) {
            TimberLogger.w(TAG, "downloadByLink: %s failed: %s", link, e.getMessage());
            lastError = e.getMessage();
            return null;
        } finally {
            if (conn != null) conn.disconnect();
            if (partFile.exists()) partFile.delete();
        }

        Hat hat = hatForDid(did, name, desc);
        hat.setSize(outputFile.length());
        hat.setLast(System.currentTimeMillis());
        hatManager.updateHat(hat);
        hatManager.addHatLocation(hat.getId(), "local://" + outputFile.getAbsolutePath());
        hatManager.commit();
        return hat;
    }

    /**
     * Checks if data exists on DISK.
     *
     * @param hat The HAT to check
     * @return DiskItem with metadata if exists, null otherwise
     */
    public DiskItem checkDataOnDisk(Hat hat) {
        if (hat == null) return null;
        String did = hat.getId();
        for (String loca : findRemoteLocas(hat)) {
            FapiClient client = getFapiClientForLoca(loca);
            if (client != null) {
                DiskItem item = client.diskCheck(did);
                if (item != null) return item;
            }
        }
        List<String> cipherIds = hat.getCipherIds();
        if (cipherIds != null) {
            for (String cipherId : cipherIds) {
                Hat cipherHat = hatManager.getHatById(cipherId);
                if (cipherHat != null) {
                    String cipherDid = cipherHat.getId();
                    for (String loca : findRemoteLocas(cipherHat)) {
                        FapiClient client = getFapiClientForLoca(loca);
                        if (client != null) {
                            DiskItem item = client.diskCheck(cipherDid);
                            if (item != null) return item;
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * Batch check which DIDs exist on the default DISK server. Returns map of DID to DiskItem.
     */
    public Map<String, DiskItem> batchCheckOnDisk(List<Hat> hats) {
        Map<String, DiskItem> result = new HashMap<>();
        if (hats == null || hats.isEmpty()) return result;
        List<String> didsToCheck = new ArrayList<>();
        for (Hat hat : hats) {
            String did = hat.getId();
            if (!didsToCheck.contains(did)) didsToCheck.add(did);
            List<String> cipherIds = hat.getCipherIds();
            if (cipherIds != null) {
                for (String cid : cipherIds) {
                    Hat ch = hatManager.getHatById(cid);
                    if (ch != null && !didsToCheck.contains(ch.getId())) {
                        didsToCheck.add(ch.getId());
                    }
                }
            }
        }
        FapiClient defaultClient = getFapiClient();
        if (defaultClient == null) {
            TimberLogger.w(TAG, "batchCheckOnDisk: FapiClient not available, skipping DISK check for %d DIDs", didsToCheck.size());
            return result;
        }
        TimberLogger.i(TAG, "batchCheckOnDisk: checking %d DIDs on DISK", didsToCheck.size());
        for (int i = 0; i < didsToCheck.size(); i += 200) {
            int end = Math.min(i + 200, didsToCheck.size());
            List<String> batch = didsToCheck.subList(i, end);
            Map<String, DiskItem> batchResult = defaultClient.diskCheck(batch);
            if (batchResult != null) {
                for (Map.Entry<String, DiskItem> e : batchResult.entrySet()) {
                    if (e.getValue() != null) result.put(e.getKey(), e.getValue());
                }
            }
        }
        return result;
    }
    
    /**
     * Uploads a raw file without encryption.
     *
     * @param file      The file to upload
     * @param hat       The HAT associated with this data
     * @param permanent Whether to carve (permanent) or put (temporary)
     * @return DiskItem with upload metadata, or null on failure
     */
    public DiskItem uploadRawData(File file, Hat hat, boolean permanent) {
        return uploadRawData(file, hat, permanent, null);
    }

    /**
     * Uploads a raw file without encryption to a specific DISK service.
     * <p>
     * The resulting raw HAT carries a stable {@code (sid)<serviceId>} location so downloads
     * resolve the DISK via {@code serviceById} regardless of the live server URL. Used for
     * public, content-addressed documents (e.g. a team consensus) that any peer must be able
     * to fetch by resolving the DISK SID from an on-chain home map.
     *
     * @param file          The file to upload
     * @param hat           The HAT associated with this data (must already be in HatManager)
     * @param permanent     Whether to carve (permanent) or put (temporary)
     * @param targetDiskSid The DISK service SID to upload to; null falls back to the default DISK client
     * @return DiskItem with upload metadata, or null on failure
     */
    public DiskItem uploadRawData(File file, Hat hat, boolean permanent, String targetDiskSid) {
        return uploadRawData(file, hat, permanent, targetDiskSid, null);
    }

    public DiskItem uploadRawData(File file, Hat hat, boolean permanent, String targetDiskSid,
                                  LongConsumer progressCallback) {
        if (file == null || !file.exists()) {
            lastError = context.getString(R.string.dsm_file_does_not_exist);
            return null;
        }

        FapiClient fapiClient;
        String diskSid;
        if (targetDiskSid != null && !targetDiskSid.isEmpty()) {
            fapiClient = getFapiClientForLoca(SID_LOCATION_PREFIX + targetDiskSid);
            diskSid = targetDiskSid;
        } else {
            fapiClient = getFapiClient();
            diskSid = getDefaultDiskServiceSid();
        }
        if (fapiClient == null) {
            lastError = context.getString(R.string.dsm_fapi_client_unavailable);
            return null;
        }

        try {
            DiskItem diskItem;
            if (permanent) {
                diskItem = fapiClient.diskCarve(file, progressCallback);
            } else {
                diskItem = fapiClient.diskPut(file, null, progressCallback);
            }
            if (diskItem != null && fapiClient.getLastCharged() != null) {
                lastCharged = fapiClient.getLastCharged();
            }

            if (diskItem == null) {
                lastError = context.getString(R.string.dsm_upload_to_disk_failed_simple);
                return null;
            }

            // Prefer a stable (sid) location; fall back to the fudp:// endpoint only when
            // the SID is unavailable.
            String location;
            if (diskSid != null && !diskSid.isEmpty()) {
                location = SID_LOCATION_PREFIX + diskSid;
            } else {
                location = getDefaultDiskEndpointUrl();
                if (location == null) location = FUDP_LOCATION_PREFIX + "unknown";
            }
            List<String> locas = hat.getLocas();
            if (locas == null) {
                locas = new ArrayList<>();
            }
            if (!locas.contains(location)) {
                locas.add(location);
            }
            hat.setLocas(locas);
            hat.setLast(System.currentTimeMillis());
            
            hatManager.updateHat(hat);
            hatManager.commit();
            
            return diskItem;
            
        } catch (Exception e) {
            lastError = context.getString(R.string.dsm_upload_failed, e.getMessage());
            return null;
        }
    }
    
    /**
     * Rewrites a cipher HAT's location to a stable {@code (sid)<serviceSid>} when the existing
     * location was unusable and the download was recovered through {@code usedClient}.
     * No-op if the loca is already a {@code (sid)} entry or the client SID is unknown.
     */
    private void repairCipherLocaIfNeeded(Hat cipherHat, FapiClient usedClient) {
        if (cipherHat == null || usedClient == null) return;
        String sid = usedClient.getServiceSid();
        if (sid == null && usedClient.getApiAccount() != null) {
            sid = usedClient.getApiAccount().getProviderId();
        }
        if (sid == null || sid.isEmpty()) return;

        String correctLoca = SID_LOCATION_PREFIX + sid;
        List<String> locas = cipherHat.getLocas();
        if (locas != null && locas.contains(correctLoca)) return;

        List<String> newLocas = new ArrayList<>();
        newLocas.add(correctLoca);
        cipherHat.setLocas(newLocas);
        hatManager.updateHat(cipherHat);
        hatManager.commit();
        TimberLogger.i(TAG, "Repaired cipher HAT %s loca -> %s", cipherHat.getId(), correctLoca);
    }

    /**
     * Finds remote locations (fudp://host:port or (sid)serviceId) in a HAT.
     */
    private List<String> findRemoteLocas(Hat hat) {
        List<String> out = new ArrayList<>();
        List<String> locas = hat.getLocas();
        if (locas == null) return out;
        for (String loca : locas) {
            if (loca != null && (loca.startsWith(FUDP_LOCATION_PREFIX) || loca.startsWith(SID_LOCATION_PREFIX))) {
                out.add(loca);
            }
        }
        return out;
    }
    
    /**
     * True for a location that names a file on this device.
     */
    public static boolean isLocalLoca(String loca) {
        return loca != null && loca.startsWith(LOCAL_LOCATION_PREFIX);
    }

    /**
     * Removes every {@code local://} location from a HAT, in place.
     * Used on HATs arriving from a peer: their absolute paths belong to the sender's device
     * and must never be mistaken for a local copy here.
     */
    public static void stripLocalLocas(Hat hat) {
        if (hat == null) return;
        List<String> locas = hat.getLocas();
        if (locas == null || locas.isEmpty()) return;
        List<String> kept = new ArrayList<>(locas.size());
        for (String loca : locas) {
            if (!isLocalLoca(loca)) kept.add(loca);
        }
        if (kept.size() != locas.size()) hat.setLocas(kept);
    }

    /**
     * Returns a copy of {@code hat} that is safe to put on the wire.
     * <p>Two reasons this must be a copy rather than the stored HAT:
     * <ul>
     *   <li>{@code local://} locations are absolute paths on this device -- useless to a
     *       recipient and a needless disclosure of the sender's filesystem layout.</li>
     *   <li>Callers add sharing credentials (the plaintext symkey) to the outgoing HAT;
     *       those must not be written back into the local HAT database.</li>
     * </ul>
     *
     * @return a detached HAT without local locations, or null if {@code hat} is null
     */
    public static Hat toWireHat(Hat hat) {
        if (hat == null) return null;
        Hat copy = Hat.fromJson(hat.toJson(), Hat.class);
        if (copy == null) return null;
        stripLocalLocas(copy);
        return copy;
    }

    // ── Reusing an encrypted copy already on DISK ─────────────────────────

    /**
     * How long a copy already on DISK must still have to live for a new share to
     * reuse it rather than upload again: the new recipients need time to fetch it.
     */
    public static final long REUSE_MIN_REMAINING_MS = 7L * 24 * 60 * 60 * 1000;

    /** An encrypted copy of a file already on DISK, and the key that opens it. */
    public static final class ReusableCipher {
        public final Hat cipherHat;
        /** The file's symkey. The caller hands it on and then wipes it. */
        public final byte[] symkey;
        /** Where the copy is: its cipher HAT's remote locations. */
        public final List<String> locas;

        ReusableCipher(Hat cipherHat, byte[] symkey, List<String> locas) {
            this.cipherHat = cipherHat;
            this.symkey = symkey;
            this.locas = locas;
        }
    }

    /**
     * An encrypted copy of {@code rawHat}'s file that this identity uploaded before and
     * that is still on DISK for at least {@link #REUSE_MIN_REMAINING_MS}, or null when
     * there is none and the file has to be uploaded.
     *
     * <p>Sharing the copy's existing key with a new audience reveals nothing a fresh
     * upload would not: the key opens only this file, which they are being given. The key
     * is recovered from the cipher HAT's {@code kCipher} (sealed to our own pubkey); it
     * is never stored in the clear here. Must be called off the main thread (it asks DISK).
     */
    public ReusableCipher findReusableCipher(Hat rawHat, byte[] prikey) {
        if (rawHat == null || rawHat.getId() == null || prikey == null) return null;
        List<String> cipherIds = rawHat.getCipherIds();
        if (cipherIds == null || cipherIds.isEmpty()) return null;

        // Newest upload first: it is the likeliest to still be there.
        for (int i = cipherIds.size() - 1; i >= 0; i--) {
            String cipherId = cipherIds.get(i);
            Hat cipherHat = cipherId != null ? hatManager.getHatById(cipherId) : null;
            if (cipherHat == null || !rawHat.getId().equals(cipherHat.getRawDid())) continue;
            List<String> locas = findRemoteLocas(cipherHat);
            if (locas.isEmpty()) continue;

            byte[] symkey = openKCipher(cipherHat.getkCipher(), prikey);
            if (symkey == null) continue;

            if (isOnDiskLongEnough(cipherId, locas)) {
                TimberLogger.i(TAG, "Reusing cipher %s on DISK for %s", briefId(cipherId), briefId(rawHat.getId()));
                return new ReusableCipher(cipherHat, symkey, locas);
            }
            java.util.Arrays.fill(symkey, (byte) 0);
        }
        return null;
    }

    /** The symkey sealed in a cipher HAT's kCipher, or null when it does not open. */
    private static byte[] openKCipher(String kCipherJson, byte[] prikey) {
        if (kCipherJson == null || kCipherJson.isEmpty()) return null;
        try {
            CryptoDataByte k = CryptoDataByte.fromJson(kCipherJson);
            if (k == null) return null;
            k.setPrikeyA(prikey);
            new Decryptor().decryptByAsyKey(k);
            if (k.getCode() != null && k.getCode() != 0) return null;
            byte[] symkey = k.getData();
            return symkey != null && symkey.length == SYM_KEY_SIZE ? symkey : null;
        } catch (Exception e) {
            TimberLogger.w(TAG, "kCipher did not open: %s", e.getMessage());
            return null;
        }
    }

    /** Whether DISK still holds {@code cipherId} at one of {@code locas}, and for long enough. */
    private boolean isOnDiskLongEnough(String cipherId, List<String> locas) {
        long now = System.currentTimeMillis();
        for (String loca : locas) {
            try {
                FapiClient client = getFapiClientForLoca(loca);
                if (client == null) continue;
                DiskItem item = client.diskCheck(cipherId);
                if (item == null) continue;
                // No expiry: carved, kept for good.
                if (item.getExpire() == null || item.getExpire() - now >= REUSE_MIN_REMAINING_MS) return true;
            } catch (Exception e) {
                TimberLogger.w(TAG, "disk.check of %s at %s failed: %s", briefId(cipherId), loca, e.getMessage());
            }
        }
        return false;
    }

    /**
     * Gets the last error message.
     */
    public String getLastError() {
        return lastError;
    }

    /**
     * Gets the last charged amount (in satoshis) from the most recent upload/download.
     */
    public long getLastCharged() {
        return lastCharged;
    }

    /**
     * Gets the plaintext symmetric key used in the most recent upload.
     * Callers should copy/consume this immediately; it is overwritten on the next upload.
     */
    public byte[] getLastSymkey() {
        return lastSymkey;
    }
}

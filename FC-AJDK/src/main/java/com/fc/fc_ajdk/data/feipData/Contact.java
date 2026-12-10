package com.fc.fc_ajdk.data.feipData;

import static com.fc.fc_ajdk.constants.FieldNames.CID;
import static com.fc.fc_ajdk.constants.FieldNames.FID;
import static com.fc.fc_ajdk.constants.FieldNames.MEMO;
import static com.fc.fc_ajdk.constants.FieldNames.NOTICE_FEE;
import static com.fc.fc_ajdk.constants.FieldNames.FOLLOW;
import static com.fc.fc_ajdk.constants.FieldNames.TITLES;
import static com.fc.fc_ajdk.constants.FieldNames.UPDATE_HEIGHT;
import static com.fc.fc_ajdk.constants.FieldNames.UPDATE_TIME;

import com.fc.fc_ajdk.core.crypto.Hash;

import com.fc.fc_ajdk.data.fcData.FreerInfo;
import com.fc.fc_ajdk.data.fchData.Freer;
import com.fc.fc_ajdk.core.crypto.Decryptor;
import com.fc.fc_ajdk.core.crypto.CryptoDataByte;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.Hex;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

public class Contact extends FreerInfo {

    /**
     * The kinds a contact can be followed for (FEIP12 {@code follow} / {@code followMute}), named
     * by their chain index. A kind not listed here is never followed; a name in
     * {@code followMute} that is not listed here is kept but ignored.
     */
    public static final String FOLLOW_STATEMENT = "statement";
    public static final String FOLLOW_TEXT = "text";
    public static final String FOLLOW_IMAGE = "image";
    public static final String FOLLOW_VIDEO = "video";
    public static final String FOLLOW_SOUND = "sound";
    public static final String FOLLOW_APP = "app";
    public static final String FOLLOW_SERVICE = "service";
    public static final String FOLLOW_PROTOCOL = "protocol";
    public static final String FOLLOW_CODE = "code";
    public static final List<String> FOLLOW_KINDS = Collections.unmodifiableList(Arrays.asList(
            FOLLOW_STATEMENT, FOLLOW_TEXT, FOLLOW_IMAGE, FOLLOW_VIDEO, FOLLOW_SOUND,
            FOLLOW_APP, FOLLOW_SERVICE, FOLLOW_PROTOCOL, FOLLOW_CODE));

    private String alg;
    private String cipher;

    private String owner;
    private Long birthTime;
    private Boolean active;

    private String name;


    // Detail fields
    private String fid;
    private List<String> titles;
    private String memo;
    /** Follow this contact's records — every kind in {@link #FOLLOW_KINDS} but {@link #followMute}. */
    private Boolean follow;
    /** Kinds left out while {@link #follow} is on. Null or empty: none. */
    private List<String> followMute;
    /**
     * FEIP12 before {@code follow}: read from older records, never written. See
     * {@link #normalizeFollow()}.
     */
    @Deprecated
    private Boolean seeStatement;
    @Deprecated
    private Boolean seeWritings;

    private Boolean onChain;
    /** When the carve that has not confirmed yet was broadcast (ms); null once confirmed. Local only. */
    private Long carveTime;
    private Boolean decrypted;


	public static LinkedHashMap<String,Integer>getFieldWidthMap(){
		LinkedHashMap<String,Integer> map = new LinkedHashMap<>();
        map.put(CID,ID_DEFAULT_SHOW_SIZE);
        map.put(FID,ID_DEFAULT_SHOW_SIZE);
        map.put(TITLES,TEXT_DEFAULT_SHOW_SIZE);
        map.put(MEMO,TEXT_DEFAULT_SHOW_SIZE);
        map.put(NOTICE_FEE,AMOUNT_DEFAULT_SHOW_SIZE);
        map.put(UPDATE_HEIGHT,TIME_DEFAULT_SHOW_SIZE);
		return map;
	}
	public static List<String> getTimestampFieldList(){
		return new ArrayList<>();
	}

	public static List<String> getSatoshiFieldList(){
		return new ArrayList<>();
	}
	public static Map<String, String> getHeightToTimeFieldMap() {
		Map<String, String> map = new HashMap<>();
		map.put(UPDATE_HEIGHT, UPDATE_TIME);
		return map;
	}

    public String checkIdWithCreate(){
        if(this.id==null || this.id.isEmpty())
            id = Hex.toHex(Hash.sha256x2(this.toBytes()));
        return id;
    }

    /**
     * Returns a LinkedHashMap with field names in their declaration order and their display names in multiple languages
     * @return LinkedHashMap<fieldName, Map<language, displayName>>
     */
    public static LinkedHashMap<String, Map<String, String>> getFieldNameMap() {
        LinkedHashMap<String, Map<String, String>> fieldMap = new LinkedHashMap<>();

        // Add Contact fields
        addFieldToMap(fieldMap, "fid", "FID", "FID");
        addFieldToMap(fieldMap, "titles", "Titles", "标题");
        addFieldToMap(fieldMap, "memo", "Memo", "备注");
        addFieldToMap(fieldMap, "follow", "Follow", "关注");
        addFieldToMap(fieldMap, "followMute", "Not Followed", "不关注");
        addFieldToMap(fieldMap, "updateHeight", "Update Height", "更新高度");
        addFieldToMap(fieldMap, "noticeFeeSat", "Notice Fee (Sat)", "通知费用(聪)");

        addFieldToMap(fieldMap, "pubkey", "Pubkey", "公钥");
        addFieldToMap(fieldMap, "lastHeight", "Last Height", "最新高度");
        addFieldToMap(fieldMap, "birtTime", "Birth Time", "出生时间");
        addFieldToMap(fieldMap, "onChain", "On Chain", "链上");
        addFieldToMap(fieldMap, "cipher", "Cipher On Chain", "链上密文");

        return fieldMap;
    }

    public static void addFieldToMap(LinkedHashMap<String, Map<String, String>> fieldMap, String fieldName, String englishName, String chineseName) {
        Map<String, String> languageMap = new HashMap<>();
        languageMap.put("en", englishName);
        languageMap.put("zh", chineseName);
        fieldMap.put(fieldName, languageMap);
    }

    public static LinkedHashMap<String, Object> getInputFieldDefaultValueMap() {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put(FID, "");
        map.put(TITLES, new ArrayList<>().add(""));
        map.put(MEMO, "");
        map.put(FOLLOW, true);
        return map;
    }

    public byte[] toBytes(){
        return JsonUtils.toJson(this).getBytes();
    }

    public static Contact fromBytes(byte[] bytes){
        return JsonUtils.fromJson(new String(bytes), Contact.class);
    }

    public boolean parseDetail(byte[] priKey) {

        if (getCipher() != null && !getCipher().isEmpty()) {
            String cipher = getCipher();

            CryptoDataByte cryptoDataByte = Decryptor.decryptTry(cipher, priKey, null, null);

            if (cryptoDataByte.getCode() == 0) {
                // Successfully decrypted
                String decryptedContent = new String(cryptoDataByte.getData());
                Contact decryptedDetail = JsonUtils.fromJson(decryptedContent, Contact.class);

                if (decryptedDetail != null) {
                    setName(null);
                    setFid(decryptedDetail.getFid());
                    setTitles(decryptedDetail.getTitles());
                    setMemo(decryptedDetail.getMemo());
                    decryptedDetail.normalizeFollow();
                    setFollow(decryptedDetail.getFollow());
                    setFollowMute(decryptedDetail.getFollowMute());
                    seeStatement = null;
                    seeWritings = null;
                    setDecrypted(true);
                    setCipher(null);

                    return true;
                }
            }
        }
        return false;
    }

    public static Contact fromCid(Freer guideFreer) {
        Contact contact = new Contact();
        contact.setFid(guideFreer.getId());
        contact.setCid(guideFreer.getCid());
        contact.setPubkey(guideFreer.getPubkey());
        contact.setNoticeFee(guideFreer.getNoticeFee());
        contact.setHome(guideFreer.getHome());
        contact.setMultisign(guideFreer.getMultisign());
        contact.makeId();
        return contact;
    }

    public String getFid() {
        return fid;
    }

    public void setFid(String fid) {
        this.fid = fid;
        if(this.name ==null && this.cid==null)
            this.name=fid;
    }

    @Override
    public void setCid(String cid) {
        this.cid = cid;
        if(cid!=null)
            if(this.name ==null || this.name.equals(this.fid))
                this.name=cid;
    }

    public void setName(String name) {
        this.name=name;
    }

    public void freshName() {
        if(this.cid!=null){
            this.name = this.cid;
        }else this.name = this.fid;
    }

    public String getName() {
        return name;
    }

    public List<String> getTitles() {
        return titles;
    }

    public void setTitles(List<String> titles) {
        this.titles = titles;
    }

    public String getMemo() {
        return memo;
    }

    public void setMemo(String memo) {
        this.memo = memo;
    }

    public Boolean getFollow() {
        return follow;
    }

    public void setFollow(Boolean follow) {
        this.follow = follow;
    }

    public List<String> getFollowMute() {
        return followMute;
    }

    public void setFollowMute(List<String> followMute) {
        this.followMute = followMute == null || followMute.isEmpty() ? null : new ArrayList<>(followMute);
    }

    /**
     * Whether this contact's records of {@code kind} (one of {@link #FOLLOW_KINDS}) are followed:
     * not deleted, {@code follow} on and {@code kind} not muted. Reads a record that still has
     * only the older {@code seeStatement} / {@code seeWritings} as {@link #normalizeFollow()} would.
     */
    public boolean isFollowed(String kind) {
        if (kind == null || !FOLLOW_KINDS.contains(kind)) return false;
        if (Boolean.FALSE.equals(getActive())) return false;
        if (follow == null && (seeStatement != null || seeWritings != null)) {
            return FOLLOW_STATEMENT.equals(kind) ? Boolean.TRUE.equals(seeStatement) : Boolean.TRUE.equals(seeWritings);
        }
        return Boolean.TRUE.equals(follow) && (followMute == null || !followMute.contains(kind));
    }

    /** Whether any kind is followed. */
    public boolean followsAny() {
        for (String kind : FOLLOW_KINDS) if (isFollowed(kind)) return true;
        return false;
    }

    /**
     * Moves an older record's {@code seeStatement} / {@code seeWritings} into {@code follow} /
     * {@code followMute} and clears them, so they are not written again: follow is on when either
     * was; statements are muted when only writings were on, everything else when only statements
     * were. A record with {@code follow} set keeps it and just loses the older pair.
     */
    public void normalizeFollow() {
        if (follow == null && (seeStatement != null || seeWritings != null)) {
            boolean statement = Boolean.TRUE.equals(seeStatement);
            boolean writings = Boolean.TRUE.equals(seeWritings);
            follow = statement || writings;
            List<String> mute = new ArrayList<>();
            if (follow) {
                for (String kind : FOLLOW_KINDS) {
                    boolean on = FOLLOW_STATEMENT.equals(kind) ? statement : writings;
                    if (!on) mute.add(kind);
                }
            }
            setFollowMute(mute);
        }
        seeStatement = null;
        seeWritings = null;
    }

    public String getAlg() {
        return alg;
    }
    public void setAlg(String alg) {
        this.alg = alg;
    }
    public String getCipher() {
        return cipher;
    }
    public void setCipher(String cipher) {
        this.cipher = cipher;
    }
    public String getOwner() {
        return owner;
    }
    public void setOwner(String owner) {
        this.owner = owner;
    }
    public Long getBirthTime() {
        return birthTime;
    }
    public void setBirthTime(Long birthTime) {
        this.birthTime = birthTime;
    }
    public Boolean getActive() {
        return active;
    }
    public void setActive(Boolean active) {
        this.active = active;
    }

    public Boolean getOnChain() {
        return onChain;
    }

    public void setOnChain(Boolean onChain) {
        this.onChain = onChain;
    }

    public Long getCarveTime() {
        return carveTime;
    }

    public void setCarveTime(Long carveTime) {
        this.carveTime = carveTime;
    }

    /** A carve was just broadcast: pending (onChain null) until a sync confirms it. */
    public void markCarvePending() {
        this.onChain = null;
        this.carveTime = System.currentTimeMillis();
    }

    public Boolean getDecrypted() {
        return decrypted;
    }

    public void setDecrypted(Boolean decrypted) {
        this.decrypted = decrypted;
    }
}

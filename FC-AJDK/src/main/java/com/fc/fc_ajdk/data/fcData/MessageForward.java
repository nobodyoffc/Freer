package com.fc.fc_ajdk.data.fcData;

import java.util.ArrayList;
import java.util.List;

/**
 * Forwarding messages to another chat: the rules, independent of any transport,
 * store or UI.
 *
 * <h3>Wire (v1)</h3>
 * A forward is a fresh message of the ORIGINAL's own type (TEXT, HAT, VOICE or
 * STREAM), written and signed by the forwarder, with a new id and no link to the
 * original. Every client that can show the original type shows the copy, old
 * ones included. {@link ContentType#FORWARD} is not used yet: a copy that names
 * its author would need both platforms to render it, and the name could not be
 * proven anyway (the author's signature covered the original thread, not this one).
 *
 * <h3>Files</h3>
 * A HAT message carries its file's symkey and remote locations, so forwarding it
 * hands the file over without uploading it again. {@code local://} locations are
 * paths on this device and are dropped from the copy.
 *
 * <p>A file is never forwarded to a Square: Square messages are not encrypted, so
 * the file's symkey would be published to the DOCK and to anyone reading the
 * Square. See {@link #canReceiveFile}.
 */
public final class MessageForward {

    /** The most messages one forward may carry. */
    public static final int MAX_MESSAGES = 100;

    private static final String LOCAL_LOCATION_PREFIX = "local://";

    private MessageForward() {}

    /**
     * Whether a forwarded file may go to a thread of {@code type}. Only to one whose
     * messages are encrypted: a HAT carries its file's symkey in the clear.
     */
    public static boolean canReceiveFile(ImType type) {
        return type == ImType.P2P || type == ImType.TEAM || type == ImType.ROOM;
    }

    /** The content types a person can forward. */
    public static boolean isForwardableType(ContentType ct) {
        return ct == ContentType.TEXT || ct == ContentType.HAT
                || ct == ContentType.VOICE || ct == ContentType.STREAM;
    }

    /**
     * Whether {@code m} can be forwarded as it stands on this device. A caller
     * also refuses rows it knows to be sealed placeholders or from a nobody,
     * which this class cannot tell.
     */
    public static boolean isForwardable(ImMessage m) {
        if (m == null || !isForwardableType(m.getContentType())) return false;
        if (m.isWithdrawn()) return false;
        if (m.getStatus() == MessageStatus.QUARANTINED) return false;
        switch (m.getContentType()) {
            case TEXT:
                return m.getContent() != null && !m.getContent().trim().isEmpty();
            case HAT:
                // A file of ours still uploading, or whose upload failed, has no
                // finished HAT (no key, no remote location) to pass on yet.
                if (m.getStatus() == MessageStatus.PENDING || m.getStatus() == MessageStatus.FAILED) {
                    return false;
                }
                return wireHat(m.getContent()) != null;
            case VOICE:
            case STREAM:
                return m.getData() != null && m.getData().length > 0;
            default:
                return false;
        }
    }

    /**
     * A new, unsent copy of {@code src} for the thread {@code type}/{@code targetId},
     * or null when {@code src} cannot be forwarded. Sender and id are left for the
     * sending layer to fill in, as for any message being sent.
     */
    public static ImMessage copyFor(ImMessage src, ImType type, String senderId, String targetId) {
        if (!isForwardable(src)) return null;
        if (src.getContentType() == ContentType.HAT && !canReceiveFile(type)) return null;
        switch (src.getContentType()) {
            case TEXT:
                return ImMessage.createText(type, senderId, targetId, src.getContent());
            case HAT:
                return ImMessage.createHat(type, senderId, targetId, wireHat(src.getContent()));
            case VOICE:
                return ImMessage.createVoice(type, senderId, targetId, src.getContent(), src.getData().clone());
            case STREAM:
                return ImMessage.createStream(type, senderId, targetId, src.getContent(), src.getData().clone());
            default:
                return null;
        }
    }

    /**
     * Copies of {@code sources}, in order, for one thread. The copies get rising
     * timestamps from {@code now}, so a batch keeps its order where it is sorted
     * by time. Sources that cannot be forwarded are skipped.
     */
    public static List<ImMessage> copiesFor(List<ImMessage> sources, ImType type, String senderId,
                                            String targetId, long now) {
        List<ImMessage> out = new ArrayList<>();
        if (sources == null) return out;
        for (ImMessage src : sources) {
            ImMessage copy = copyFor(src, type, senderId, targetId);
            if (copy == null) continue;
            copy.setTimestamp(now + out.size());
            out.add(copy);
        }
        return out;
    }

    /**
     * The HAT of a file message, ready to send on: parsed, with this device's
     * {@code local://} locations removed. Null when it does not parse, or is
     * encrypted with no key to pass on (an upload that never finished).
     */
    static Hat wireHat(String hatJson) {
        if (hatJson == null || hatJson.isEmpty()) return null;
        Hat hat;
        try {
            hat = Hat.fromJson(hatJson, Hat.class);
        } catch (Exception e) {
            return null;
        }
        if (hat == null) return null;
        if (hat.getLocas() != null) {
            List<String> locas = new ArrayList<>();
            for (String loca : hat.getLocas()) {
                if (loca != null && !loca.startsWith(LOCAL_LOCATION_PREFIX)) locas.add(loca);
            }
            hat.setLocas(locas.isEmpty() ? null : locas);
        }
        boolean encrypted = hat.getCipherIds() != null && !hat.getCipherIds().isEmpty();
        if (encrypted && (hat.getKey() == null || hat.getKey().isEmpty())) return null;
        return hat;
    }
}

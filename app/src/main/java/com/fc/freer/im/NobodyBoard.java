package com.fc.freer.im;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImMessageBody;
import com.fc.fc_ajdk.utils.BytesUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.nobody.NobodyRegistry;

import java.util.Collections;
import java.util.Map;

/**
 * The "first FCH" request board built on the well-known default nobody freer.
 *
 * A nobody FID is one whose private key is publicly disclosed, so it can be
 * neither owned nor trusted: anyone can decrypt its DOCK inbox and anyone can
 * speak as it. The default nobody below is preinstalled as a public request
 * board where newcomers with zero balance post FIRST_FCH_REQUEST messages and
 * existing freers answer by sending FCH on-chain from their own FID.
 *
 * Content authored by a nobody FID must never be rendered as actionable
 * (no tappable cards, links, or payment requests) — anyone on earth can have
 * written it.
 */
public final class NobodyBoard {

    private static final String TAG = "NobodyBoard";

    /** Well-known default nobody freer. Its private key is public by design. */
    public static final String DEFAULT_NOBODY_FID = "FHG8DW2eHQ5wNAJQnLNKzYUSo2YKt7ffff";
    public static final String DEFAULT_NOBODY_PRIKEY = "d710ff828229c8fd9923407a5ebfb4a27a42504a1d69ae7ec95b9cc2c7073226";

    /**
     * SID of the DOCK the board lives on. FEIP0 rule 10 ignores every op a
     * nobody signs, so the board can never declare a home on chain — and must
     * not: anyone holds its key and could point it at their own server. The
     * board's DOCK is therefore fixed here beside its FID and key; its URL still
     * comes from the service's own chain record.
     */
    public static final String BOARD_DOCK_SID = "65c475ac49f3e69587da1bac4ba196c0aa7be99a8684a790505b92169beec9b3";

    /** The board's home: only its DOCK. Never read the board's home from chain. */
    public static Map<String, String> boardHome() {
        return Collections.singletonMap(Constants.DOCK_NO1_NRC7, BOARD_DOCK_SID);
    }

    /** Wire prefix of a templated first-FCH request: FIRST_FCH_REQUEST|fid|note */
    public static final String FIRST_FCH_REQUEST_PREFIX = "FIRST_FCH_REQUEST|";
    public static final int REQUEST_NOTE_MAX_CHARS = 100;

    /** Lazily decoded {@link #DEFAULT_NOBODY_PRIKEY}. */
    private static byte[] nobodyPrikeyBytes;

    private NobodyBoard() {}

    public static boolean isDefaultNobody(String fid) {
        return DEFAULT_NOBODY_FID.equals(fid);
    }

    /**
     * Whether the FID is known to be a nobody. Never touches the network: every
     * freer or nobody lookup already records what it learns in
     * {@link NobodyRegistry}.
     */
    public static boolean isKnownNobody(String fid) {
        return NobodyRegistry.get().isNobody(fid);
    }

    /**
     * Open a board post and return its message with a readable body.
     *
     * A post reaches the board as an ordinary P2P message, so the sender seals
     * the body to the board's pubkey before handing it to a DOCK server (see
     * P2pHandler.sealedEnvelope — nothing that passes through a third party
     * travels in the clear). Every reader can open it, because the board's
     * private key is public, but a reader has to actually do it: decoding the
     * wire bytes alone yields a sealed envelope whose content is null, and the
     * whole board then looks empty.
     *
     * @return the message with its body opened, or null when it can't be read
     */
    public static ImMessage openBoardMessage(byte[] wireBytes) {
        if (wireBytes == null || wireBytes.length == 0) return null;
        try {
            ImMessage message = ImMessage.fromWireBytes(wireBytes);
            if (message == null) return null;
            if (message.isSealed()
                    && !ImMessageBody.openWithPrikey(message, defaultNobodyPrikey())) {
                return null;
            }
            return message;
        } catch (Exception e) {
            TimberLogger.w(TAG, "Unreadable board item: %s", e.getMessage());
            return null;
        }
    }

    /** The board's private key. Published by design — this is a nobody. */
    private static synchronized byte[] defaultNobodyPrikey() {
        if (nobodyPrikeyBytes == null) {
            nobodyPrikeyBytes = BytesUtils.hexToByteArray(DEFAULT_NOBODY_PRIKEY);
        }
        return nobodyPrikeyBytes;
    }

    /** Build the templated request content sent to the board. */
    public static String buildFirstFchRequest(String requesterFid, String note) {
        String cleanNote = note == null ? "" : note.trim().replace('\n', ' ');
        if (cleanNote.length() > REQUEST_NOTE_MAX_CHARS) {
            cleanNote = cleanNote.substring(0, REQUEST_NOTE_MAX_CHARS);
        }
        return FIRST_FCH_REQUEST_PREFIX + requesterFid + "|" + cleanNote;
    }

    /** A parsed FIRST_FCH_REQUEST board item. */
    public static class Request {
        public final String requesterFid;
        public final String note;
        public final long timestamp;

        public Request(String requesterFid, String note, long timestamp) {
            this.requesterFid = requesterFid;
            this.note = note;
            this.timestamp = timestamp;
        }
    }

    /** Parse a board message; returns null when it doesn't match the template. */
    public static Request parseFirstFchRequest(String content, Long timestamp) {
        if (content == null || !content.startsWith(FIRST_FCH_REQUEST_PREFIX)) return null;
        String rest = content.substring(FIRST_FCH_REQUEST_PREFIX.length());
        int sep = rest.indexOf('|');
        String fid = sep >= 0 ? rest.substring(0, sep) : rest;
        String note = sep >= 0 ? rest.substring(sep + 1) : "";
        if (fid.isEmpty() || fid.length() > 40 || note.length() > REQUEST_NOTE_MAX_CHARS) return null;
        return new Request(fid, note, timestamp != null ? timestamp : 0L);
    }
}

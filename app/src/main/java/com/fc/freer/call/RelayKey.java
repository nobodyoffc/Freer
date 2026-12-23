package com.fc.freer.call;

import com.fc.fc_ajdk.core.crypto.KeyTools;
import com.fc.fc_ajdk.data.feipData.Service;

/**
 * Which key a CALL relay must hold. Discovery's answer is plaintext, so anyone
 * on the path can give it, and the service id a relay announces is its own
 * claim. What can be trusted is the key the INVITE or card named, or else the
 * dealer in the service's on-chain record, whose key a FAPI server runs under.
 */
final class RelayKey {

    /** Looks up a service's on-chain record by its id; null if it cannot be read. Blocking. */
    interface Records {
        Service get(String sid);
    }

    private RelayKey() {}

    /** The FID of the only key to accept, or null if nothing says which it is. */
    static String expectedFid(String namedPubkeyHex, String sid, Records records) {
        String named = fidOf(namedPubkeyHex);
        if (named != null) return named;
        Service record = sid == null || records == null ? null : records.get(sid);
        if (record == null) return null;
        String dealerKey = fidOf(record.getDealerPubkey());
        if (dealerKey != null) return dealerKey;
        String dealer = record.getDealer();
        return dealer == null || dealer.trim().isEmpty() ? null : dealer.trim();
    }

    /** Whether the relay whose key hashes to {@code relayFid} may be taken. */
    static boolean accepts(String expectedFid, String relayFid) {
        return expectedFid == null || expectedFid.equals(relayFid);
    }

    /** The FID of a public key in hex, or null if it is not one. */
    static String fidOf(String pubkeyHex) {
        if (pubkeyHex == null || !pubkeyHex.trim().matches("0[23][0-9a-fA-F]{64}")) return null;
        return KeyTools.pubkeyToFchAddr(pubkeyHex.trim());
    }
}

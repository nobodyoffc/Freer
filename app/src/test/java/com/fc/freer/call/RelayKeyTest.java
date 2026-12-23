package com.fc.freer.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fc.fc_ajdk.core.crypto.KeyTools;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.utils.Hex;

import org.junit.Test;

/** Which key a relay must hold, by what is known of it. */
public class RelayKeyTest {

    private static final byte[] RELAY = KeyTools.prikeyToPubkey(CallRelayLinkLiveTest.key());
    private static final byte[] OTHER = KeyTools.prikeyToPubkey(CallRelayLinkLiveTest.key());
    private static final String RELAY_FID = KeyTools.pubkeyToFchAddr(RELAY);
    private static final String OTHER_FID = KeyTools.pubkeyToFchAddr(OTHER);

    private static Service record(String dealerPubkey, String dealer) {
        Service s = new Service();
        s.setDealerPubkey(dealerPubkey);
        s.setDealer(dealer);
        return s;
    }

    @Test
    public void theNamedKeyWinsAndNeedsNoLookup() {
        assertEquals(RELAY_FID, RelayKey.expectedFid(Hex.toHex(RELAY), "sid", sid -> {
            throw new AssertionError("looked up");
        }));
    }

    @Test
    public void otherwiseTheRecordsDealer() {
        assertEquals(RELAY_FID, RelayKey.expectedFid(null, "sid", sid -> record(Hex.toHex(RELAY).toUpperCase(), OTHER_FID)));
        assertEquals(RELAY_FID, RelayKey.expectedFid(null, "sid", sid -> record(null, RELAY_FID)));
        assertEquals(RELAY_FID, RelayKey.expectedFid("not a key", "sid", sid -> record("", RELAY_FID)));
    }

    @Test
    public void nothingKnownNothingRefused() {
        assertNull(RelayKey.expectedFid(null, null, sid -> record(null, RELAY_FID)));
        assertNull(RelayKey.expectedFid(null, "sid", sid -> null));
        assertNull(RelayKey.expectedFid(null, "sid", sid -> record(null, null)));
        assertNull(RelayKey.expectedFid(null, "sid", null));
        assertTrue(RelayKey.accepts(null, OTHER_FID));
    }

    @Test
    public void onlyTheExpectedKeyIsTaken() {
        assertTrue(RelayKey.accepts(RELAY_FID, RELAY_FID));
        assertFalse(RelayKey.accepts(RELAY_FID, OTHER_FID));
        assertFalse(RelayKey.accepts(RELAY_FID, null));
    }
}

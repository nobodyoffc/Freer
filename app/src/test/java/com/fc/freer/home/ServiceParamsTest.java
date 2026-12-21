package com.fc.freer.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.data.feipData.ServiceOpData;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

/**
 * A FEIP Service update replaces the record, so an update must resend
 * params (a swap's whole setup) and dealerPubkey, or they are wiped.
 */
public class ServiceParamsTest {

    private static final String SWAP_PARAMS =
            "{\"gTick\":\"fch\",\"mTick\":\"doge\",\"swapFee\":\"0.008\",\"gConfirm\":\"1\"}";

    @Test
    public void paramsReadFromTheIndexerAreResentOnUpdate() {
        Service service = new Gson().fromJson(
                "{\"id\":\"s1\",\"dealerPubkey\":\"02ab\",\"params\":" + SWAP_PARAMS + "}", Service.class);

        String shown = UpdateServiceActivity.formatParams(service.getParams());
        JsonObject params = UpdateServiceActivity.parseParams(shown);

        ServiceOpData op = ServiceOpData.makeUpdate("s1", "CashSwap", null, null, null, null,
                null, null, null, null, null, null, params);
        op.setDealerPubkey(service.getDealerPubkey());
        JsonObject wire = JsonParser.parseString(new Gson().toJson(op)).getAsJsonObject();

        assertTrue("params must be a JSON object", wire.get("params").isJsonObject());
        assertEquals(JsonParser.parseString(SWAP_PARAMS), wire.get("params"));
        assertEquals("02ab", wire.get("dealerPubkey").getAsString());
    }

    @Test
    public void blankOrEmptyParamsAreNotSent() {
        assertNull(UpdateServiceActivity.parseParams("  "));
        assertNull(UpdateServiceActivity.parseParams("{}"));
        assertEquals("", UpdateServiceActivity.formatParams(null));
    }

    @Test
    public void paramsThatAreNotAnObjectAreRefused() {
        for (String bad : new String[]{"[1,2]", "\"text\"", "{not json", "42"}) {
            assertThrows(bad, IllegalArgumentException.class, () -> UpdateServiceActivity.parseParams(bad));
        }
    }
}

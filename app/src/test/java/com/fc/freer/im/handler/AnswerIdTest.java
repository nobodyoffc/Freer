package com.fc.freer.im.handler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.fc.fc_ajdk.data.fcData.ImMessage;

import org.junit.Test;

/**
 * Which id a key answer echoes. FIMP4V3 §5 says the request's id, which is what the Mac records
 * when it asks; this app records the nonce it put in requestId. An answer has to match whichever
 * the asker recorded, or a non-owner's key is dropped as unsolicited with nothing to say why.
 */
public class AnswerIdTest {

    @Test
    public void aRequestIdPresentIsEchoed() {
        ImMessage request = new ImMessage();
        request.setId("8795057db4d90022");
        request.setRequestId("bf2a44808dfd438d");
        assertEquals("bf2a44808dfd438d", BaseHandler.answerIdOf(request));
    }

    /** The Mac's shape before it began copying its id into requestId: the id alone. */
    @Test
    public void withoutARequestIdTheIdIsEchoed() {
        ImMessage request = new ImMessage();
        request.setId("6cb76848cf29dd3e");
        assertEquals("6cb76848cf29dd3e", BaseHandler.answerIdOf(request));

        request.setRequestId("");
        assertEquals("6cb76848cf29dd3e", BaseHandler.answerIdOf(request));
    }

    @Test
    public void nothingToEchoIsNull() {
        assertNull(BaseHandler.answerIdOf(new ImMessage()));
        assertNull(BaseHandler.answerIdOf(null));
    }
}

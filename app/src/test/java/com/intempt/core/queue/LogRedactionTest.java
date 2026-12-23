package com.intempt.core.queue;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Referrers, click ids and links never reach the log, also with SDK logging on. */
public class LogRedactionTest {
    @Test
    public void redactsEachAttributionValue() {
        final String[] keys = {
            "install_referrer", "meta_install_referrer", "gclid", "gbraid", "wbraid", "fbclid", "url"
        };
        for (final String key : keys) {
            final String logged = LogRedaction.redact("{\"" + key + "\":\"se\\\"cr\\/et\",\"eventId\":\"e1\"}");

            assertEquals("{\"" + key + "\":\"<redacted>\",\"eventId\":\"e1\"}", logged);
        }
    }

    @Test
    public void leavesOtherFieldsAlone() {
        final String body = "{\"name\":\"Sign up\",\"data\":{\"plan\":\"pro\"}}";

        assertEquals(body, LogRedaction.redact(body));
    }

    @Test
    public void handlesAVeryLongValue() {
        final StringBuilder value = new StringBuilder();
        for (int i = 0; i < 100_000; i++) {
            value.append("a\\/");
        }

        final String logged = LogRedaction.redact("{\"meta_install_referrer\":\"" + value + "\"}");

        assertTrue(logged.contains("<redacted>"));
        assertFalse(logged.contains("a\\/"));
    }
}

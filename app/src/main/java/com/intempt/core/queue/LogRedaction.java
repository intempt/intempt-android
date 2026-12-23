package com.intempt.core.queue;

import java.util.regex.Pattern;

/** Removes install referrers, click ids and links from an event body before it is logged. */
final class LogRedaction {
    // Possessive and unrolled: a long encrypted referrer must not overflow the regex stack.
    private static final Pattern VALUES = Pattern.compile(
            "(\"(?:install_referrer|meta_install_referrer|gclid|gbraid|wbraid|fbclid|url)\":)"
                    + "\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\"");

    private LogRedaction() {
    }

    static String redact(String body) {
        return VALUES.matcher(body).replaceAll("$1\"<redacted>\"");
    }
}

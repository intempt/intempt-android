package com.intempt.core.types

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C-7.2b: 24 lowercase Crockford base32 characters, no dots, no prefix. */
class ShortSourceTokenTest {
    @Test
    fun `24 lowercase crockford base32 characters are a short token`() {
        assertTrue(isShortSourceToken("k3j4h5g6f7d8s9a0q1w2e3r4"))
        assertTrue(isShortSourceToken("0123456789abcdefghjkmnpq"))
        assertTrue(isShortSourceToken("rstvwxyz0123456789abcdef"))
    }

    @Test
    fun `an api key, a long signed token, blanks and the wrong length are refused`() {
        listOf(
            "id.secret",
            "a.b.c",
            "keyid00000000000000000000000.secret0000000000000000000000",
            "",
            " ",
            "k3j4h5g6f7d8s9a0q1w2e3r",
            "k3j4h5g6f7d8s9a0q1w2e3r45",
            " k3j4h5g6f7d8s9a0q1w2e3r4",
        ).forEach { assertFalse("\"$it\" must be refused", isShortSourceToken(it)) }
    }

    @Test
    fun `the characters crockford leaves out, and upper case, are refused`() {
        listOf('i', 'l', 'o', 'u', 'I', 'L', 'O', 'U', 'K', '-', '_').forEach { c ->
            assertFalse("'$c' must be refused", isShortSourceToken("k3j4h5g6f7d8s9a0q1w2e3r".plus(c)))
        }
    }
}

package com.intempt.core.types

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C-7.2b: the short token is opaque and has no dots; the long one is `<header>.<payload>.<signature>`. */
class BareSourceTokenTest {
    @Test
    fun `an opaque token with no dot is bare`() {
        assertTrue(isBareSourceToken("k3j4h5g6f7d8s9a0q1w2e3r4"))
        assertTrue(isBareSourceToken("  k3j4h5g6f7d8s9a0q1w2e3r4 "))
    }

    @Test
    fun `a dotted, blank or empty token is not bare`() {
        assertFalse(isBareSourceToken("a.b.c"))
        assertFalse(isBareSourceToken(" "))
        assertFalse(isBareSourceToken(""))
    }
}

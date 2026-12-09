package com.intempt.core.types

import org.junit.Assert.assertEquals
import org.junit.Test

/** The header is spelled in one production function; tests read it from there (CLAUDE.md §7). */
class SourceAuthorizationTest {
    @Test
    fun `the authorization value is the Source scheme and the token`() {
        assertEquals("Source abcdefghjkmnpqrstvwxyz01", sourceAuthorization("abcdefghjkmnpqrstvwxyz01"))
    }

    @Test
    fun `no token is the bare scheme, never the word null`() {
        assertEquals("Source ", sourceAuthorization(null))
    }
}

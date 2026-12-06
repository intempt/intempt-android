@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.types

import android.util.Base64
import com.intempt.core.services.ConfigManagerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class SourceTokenTest {
    private fun b64(json: String) = Base64.encodeToString(json.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun token(payload: String = """{"org":"org-1","project":"proj-1","source":"123456789012345678"}""") =
        "${b64(
            """{"alg":"ES256"}""",
        )}.${b64(payload)}.c2ln"

    private fun config(credentials: IntemptCredentials) = ConfigManagerService(RuntimeEnvironment.getApplication(), credentials)

    @Test
    fun `claims are read from the payload and source stays a string`() {
        val claims = SourceToken.parse(token())

        assertEquals(SourceTokenClaims("org-1", "proj-1", "123456789012345678"), claims)
    }

    @Test
    fun `a numeric source claim keeps its exact digits`() {
        val claims = SourceToken.parse(token("""{"org":"o","project":"p","source":9007199254740993}"""))

        assertEquals("9007199254740993", claims.source)
    }

    @Test
    fun `the signature segment is not verified`() {
        val forged = "${b64("{}")}.${b64("""{"org":"o","project":"p","source":"s"}""")}.not-a-real-signature"

        assertEquals("s", SourceToken.parse(forged).source)
    }

    @Test
    fun `malformed tokens are rejected`() {
        val payload = b64("""{"org":"o","project":"p","source":"s"}""")
        val malformed =
            listOf(
                "",
                "   ",
                "only-one-segment",
                "a.b",
                "a.$payload.c.d",
                "a..c",
                "a.$payload.",
                "a.!!!not-base64!!!.c",
                "a.${b64("not json")}.c",
                "a.${b64("[1,2]")}.c",
                "a.${b64("""{"project":"p","source":"s"}""")}.c",
                "a.${b64("""{"org":"o","source":"s"}""")}.c",
                "a.${b64("""{"org":"o","project":"p"}""")}.c",
                "a.${b64("""{"org":"","project":"p","source":"s"}""")}.c",
                "a.${b64("""{"org":"o","project":"p","source":null}""")}.c",
                "a.${b64("""{"org":{"x":1},"project":"p","source":"s"}""")}.c",
            )

        malformed.forEach { bad ->
            try {
                SourceToken.parse(bad)
                throw AssertionError("accepted: $bad")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().isNotBlank())
            }
        }
    }

    @Test
    fun `fromToken fills ids from the claims and is valid`() {
        val credentials = IntemptCredentials.fromToken(token())

        assertEquals("org-1", credentials.organizationId)
        assertEquals("proj-1", credentials.projectId)
        assertEquals("123456789012345678", credentials.sourceId)
        assertTrue(credentials.problems().isEmpty())
    }

    @Test
    fun `fromToken on a malformed token reports a problem instead of throwing`() {
        val credentials = IntemptCredentials.fromToken("garbage.only")

        assertFalse(credentials.isValid)
        assertTrue(credentials.problems().single().startsWith("token is malformed"))
    }

    @Test
    fun `token and apiKey together are an error`() {
        val both = IntemptCredentials("id.secret", "o", "p", "s", token = token())

        assertTrue(both.problems().any { it.contains("not both") })
    }

    @Test
    fun `toString never prints the token`() {
        val text = IntemptCredentials.fromToken(token()).toString()

        assertFalse(text.contains(token()))
        assertTrue(text.contains("token=***"))
    }

    @Test
    fun `a token sends Authorization Source and the app id header`() {
        val raw = token()
        val config = config(IntemptCredentials.fromToken(raw))

        assertEquals("Source $raw", config.authorization())
        assertEquals(
            mapOf(
                "Authorization" to "Source $raw",
                "X-Intempt-App-Id" to RuntimeEnvironment.getApplication().packageName,
            ),
            config.authHeaders(),
        )
        assertEquals("org-1", config.organization)
        assertTrue(config.isConfigured)
    }

    @Test
    fun `a token derives the track url from its claims`() {
        val config = config(IntemptCredentials.fromToken(token()))

        assertTrue(config.eventsUrl.contains("/v1/org-1/projects/proj-1/sources/123456789012345678/track"))
    }

    @Test
    fun `the apiKey path is unchanged`() {
        val config = config(IntemptCredentials("id.secret", "org-1", "proj-1", "src-1"))

        val expected = "Basic ${Base64.encodeToString("id:secret".toByteArray(), Base64.NO_WRAP)}"
        assertEquals(expected, config.authorization())
        assertEquals(setOf("Authorization"), config.authHeaders().keys)
        assertTrue(config.appIdHeaders.isEmpty())
        assertNull(IntemptCredentials("id.secret", "o", "p", "s").token)
    }
}

package com.intempt.core

import com.intempt.core.types.AttestationProvider
import com.intempt.core.types.AttestationResolver
import com.intempt.core.types.HandshakeAttestation
import com.intempt.core.types.HandshakeRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttestationTest {
    private val request =
        HandshakeRequest(
            identification = HandshakeRequest.Identification(sourceId = "s", profileId = "p"),
            sessionId = "sess",
            device = mapOf("os" to "android"),
        )

    @Test
    fun `proof is sent as platform and token`() =
        runTest {
            val proof = AttestationResolver.resolve(AttestationProvider { "tok" })
            assertEquals(HandshakeAttestation("android", "tok"), proof)
            val json = Json.encodeToString(request.copy(attestation = proof))
            assertTrue(json.contains("\"attestation\":{\"platform\":\"android\",\"token\":\"tok\"}"))
        }

    @Test
    fun `no provider means the field is omitted, not null`() =
        runTest {
            assertNull(AttestationResolver.resolve(null))
            assertFalse(Json.encodeToString(request).contains("attestation"))
        }

    @Test
    fun `a throwing provider still lets the handshake go out without proof`() =
        runTest {
            val proof = AttestationResolver.resolve(AttestationProvider { error("play services missing") })
            assertNull(proof)
        }

    @Test
    fun `a provider that hangs is cut off at the timeout`() =
        runTest {
            val proof =
                AttestationResolver.resolve(
                    AttestationProvider {
                        delay(60_000)
                        "late"
                    },
                    timeoutMs = 100,
                )
            assertNull(proof)
        }

    @Test
    fun `a blank token counts as no proof`() =
        runTest {
            assertNull(AttestationResolver.resolve(AttestationProvider { "  " }))
        }
}

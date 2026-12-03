package com.intempt.core.types

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * Supplies the Play Integrity token for the session handshake (contracts C-5.2, OQ-11). The SDK
 * takes it as an interface so the app, not the SDK, owns the Play Integrity dependency and its
 * cloud project number.
 */
fun interface AttestationProvider {
    /** Returns a fresh Play Integrity token. May throw; the SDK treats any failure as "no proof". */
    suspend fun attest(): String
}

/** `attestation` field of the handshake request. */
@Serializable
internal data class HandshakeAttestation(val platform: String, val token: String) {
    override fun toString() = "HandshakeAttestation(platform=$platform, token=<redacted>)"

    companion object {
        const val ANDROID = "android"
    }
}

/** C-5.2 request body. A null `attestation` is omitted from the JSON, not sent as null. */
@Serializable
internal data class HandshakeRequest(
    val identification: Identification,
    val sessionId: String,
    val device: Map<String, String>,
    val attestation: HandshakeAttestation? = null,
) {
    @Serializable
    data class Identification(
        val sourceId: String,
        val profileId: String,
        val userId: String? = null,
    )
}

/**
 * Resolves the proof for one handshake. Every failure (throw, timeout, blank token) returns null
 * so the handshake is still sent without proof: only the server's enforce mode may turn a missing
 * proof into a 403, and a client that refused to send would break mode off and monitor.
 */
internal object AttestationResolver {
    const val TIMEOUT_MS = 5_000L

    // The provider is app-supplied code (Play Integrity, a test double): any throw must degrade to
    // "no proof", never reach the handshake. Same boundary shape as PushBridge.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    suspend fun resolve(
        provider: AttestationProvider?,
        timeoutMs: Long = TIMEOUT_MS,
    ): HandshakeAttestation? {
        if (provider == null) return null
        return try {
            val token = withTimeoutOrNull(timeoutMs) { provider.attest() }
            if (token.isNullOrBlank()) null else HandshakeAttestation(HandshakeAttestation.ANDROID, token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}

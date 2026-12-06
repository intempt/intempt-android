package com.intempt.core.types

/**
 * Supplies the Play Integrity proof (contracts C-5.2, OQ-11). The SDK takes it as an interface so
 * the app, not the SDK, owns the Play Integrity dependency and its cloud project number. Nothing
 * in the SDK calls it yet: attestation at init is a later task (plan.md Decisions 6 Dec item 21).
 */
fun interface AttestationProvider {
    /** Returns a fresh Play Integrity token. May throw; the SDK treats any failure as "no proof". */
    suspend fun attest(): String
}

package com.intempt.core.types

import android.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class SourceTokenClaims(
    val org: String,
    val project: String,
    val source: String,
)

/**
 * Reads org/project/source from a per-source token (contracts.md C-7.2): a signed JWT-like
 * `<header>.<payload>.<signature>`. Only the payload is decoded. The signature is not checked: the
 * server verifies it on every request, and an SDK holding no key could not anyway.
 *
 * Messages never include the token, so a failure is safe to log.
 */
internal object SourceToken {
    private const val SEGMENTS = 3
    private const val PAYLOAD = 1

    fun parse(token: String): SourceTokenClaims {
        val trimmed = token.trim()
        require(trimmed.isNotEmpty()) { "token is blank" }
        val segments = trimmed.split(".")
        require(segments.size == SEGMENTS && segments.none { it.isEmpty() }) {
            "token must be \"<header>.<payload>.<signature>\""
        }

        val payload =
            try {
                val bytes = Base64.decode(segments[PAYLOAD], Base64.URL_SAFE)
                Json.parseToJsonElement(String(bytes, Charsets.UTF_8))
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("token payload is not base64url JSON", e)
            } catch (e: SerializationException) {
                throw IllegalArgumentException("token payload is not base64url JSON", e)
            }
        require(payload is JsonObject) { "token payload is not a JSON object" }

        return SourceTokenClaims(
            org = claim(payload, "org"),
            project = claim(payload, "project"),
            source = claim(payload, "source"),
        )
    }

    // content, never toLong(): a source id is a 64-bit value and must survive as the exact digits.
    private fun claim(
        payload: JsonObject,
        name: String,
    ): String {
        val value = payload[name]
        require(value is JsonPrimitive && value !is JsonNull && value.content.isNotBlank()) {
            "token claim \"$name\" is missing"
        }
        return value.content
    }
}

/** The short source token (contracts.md C-7.2b) is opaque with no dots; the long one has three dotted parts. */
internal fun isBareSourceToken(token: String): Boolean = token.trim().let { it.isNotEmpty() && '.' !in it }

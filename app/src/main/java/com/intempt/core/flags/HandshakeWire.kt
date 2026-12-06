package com.intempt.core.flags

import com.intempt.core.types.SDK_DEVICE
import com.intempt.core.types.identificationOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * Pure half of the mobile preload (contracts.md C-5.2, C-5.7): the handshake request and answer.
 * No android.* import, so `:mutation` compiles it. The source id is never sent: the gateway sets it
 * from the short token (X-Intempt-Source-Id).
 */

/** Gateway routes of the short-token design (contracts.md C-7.2b). */
internal object MobileRoute {
    const val HANDSHAKE = "/v1/handshake"
    const val STREAM = "/v1/stream"
    const val EXPOSE = "/v1/expose"
}

internal fun handshakeBody(identity: FlagIdentity): JsonObject =
    buildJsonObject {
        put("identification", identificationJson(identity))
        put("device", SDK_DEVICE)
        identity.sessionId?.takeIf { it.isNotBlank() }?.let { put("sessionId", it) }
    }

/** The visitor only: the gateway sets the source from the short token. */
internal fun identificationJson(identity: FlagIdentity): JsonObject =
    JsonObject(identificationOf(null, identity.profileId, identity.userId).mapValues { JsonPrimitive(it.value as String) })

/** One experience assignment of the visitor; [name] is the experience key when the server sends it. */
internal class Assignment(
    val experienceId: String,
    val name: String?,
    val variantId: String?,
    val variantKey: String?,
    val control: Boolean,
    val stored: Boolean,
)

internal class Handshake(
    val token: String,
    val segments: List<String>,
    val assignments: List<Assignment>,
    val flags: Map<String, RawFlag>,
)

internal fun parseHandshake(body: String?): Handshake? {
    val obj = parseJsonObject(body) ?: return null
    val token = (obj["token"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return Handshake(token, segmentsOf(obj["segments"]), assignmentsOf(obj["assignments"]), flagsOf(obj["flags"]))
}

internal fun parseJsonObject(text: String?): JsonObject? =
    text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject

internal fun segmentsOf(element: JsonElement?): List<String> =
    (element as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()

internal fun assignmentsOf(element: JsonElement?): List<Assignment> =
    (element as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::assignmentOf) } ?: emptyList()

private fun assignmentOf(obj: JsonObject): Assignment? {
    val id = obj.text("experienceId") ?: return null
    return Assignment(
        id,
        obj.text("name"),
        obj.text("variantId"),
        obj.text("variantKey"),
        (obj["control"] as? JsonPrimitive)?.booleanOrNull ?: false,
        (obj["stored"] as? JsonPrimitive)?.booleanOrNull ?: false,
    )
}

/** The served flag set; a value with no `key` field takes its map key. */
internal fun flagsOf(element: JsonElement?): Map<String, RawFlag> {
    val obj = element as? JsonObject ?: return emptyMap()
    return obj.entries
        .mapNotNull { (key, value) -> (value as? JsonObject)?.let { key to rawFlagOf(it, key) } }
        .toMap()
}

private fun JsonObject.text(field: String): String? = (this[field] as? JsonPrimitive)?.takeIf { it.isString }?.content

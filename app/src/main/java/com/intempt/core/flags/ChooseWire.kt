package com.intempt.core.flags

import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagErrorKind
import com.intempt.core.types.identificationOf
import com.intempt.core.types.transportErrorOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Pure half of the choose-based flag read (contracts.md "Per-call short paths", plan.md Decisions
 * 6 Dec item 30): the `flags` object of a `/v1/choose` answer, and the visitor identification of an
 * exposure body. No android.* import, so `:mutation` compiles it. The source id is never sent: the
 * gateway sets it from the short token.
 */

/** The visitor only: the gateway sets the source from the short token. */
internal fun identificationJson(identity: FlagIdentity): JsonObject =
    JsonObject(identificationOf(identity.profileId, identity.userId).mapValues { JsonPrimitive(it.value as String) })

internal fun parseJsonObject(text: String?): JsonObject? =
    text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject

/** The served flag set; a value with no `key` field takes its map key. */
internal fun flagsOf(element: JsonElement?): Map<String, RawFlag> {
    val obj = element as? JsonObject ?: return emptyMap()
    return obj.entries
        .mapNotNull { (key, value) -> (value as? JsonObject)?.let { key to rawFlagOf(it, key) } }
        .toMap()
}

internal class FlagsOutcome(val flags: Map<String, RawFlag>, val error: FlagError?)

/**
 * The flags of one `/v1/choose` call. An answer without a `flags` object (a gateway that does not
 * serve flags yet) is an empty set, not an error: a read of any key then reports FLAG_NOT_FOUND.
 * [errorKey] is the one key a read asked for, null for `allFlags`.
 */
internal fun flagsOutcomeOf(
    errorKey: String?,
    response: FlagHttpResponse,
): FlagsOutcome {
    val failure = transportErrorOf(errorKey, response.status, response.timedOut)
    val obj = if (failure == null) parseJsonObject(response.body) else null
    return when {
        failure != null -> FlagsOutcome(emptyMap(), failure)
        obj == null -> FlagsOutcome(emptyMap(), FlagError(errorKey, FlagErrorKind.PARSE, response.status))
        else -> FlagsOutcome(flagsOf(obj["flags"]), null)
    }
}

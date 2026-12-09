package com.intempt.core.flags

import com.intempt.core.types.FlagDetail
import com.intempt.core.types.FlagErrorCode
import com.intempt.core.types.FlagReason
import com.intempt.core.types.unwrapFlagValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/*
 * The pure half of the flag module: answer parsing and the typed-read rule. No android.* import,
 * so `:mutation` compiles it. The flag shape is audience-service `FlagValue`, now carried in the
 * `flags` object of a `/v1/choose` answer.
 */

/** One flag call: [status] 0 when no response arrived, [timedOut] when that was a timeout. */
internal class FlagHttpResponse(val status: Int, val body: String?, val timedOut: Boolean)

/**
 * Who a read is for, resolved: the caller's [com.intempt.core.types.FlagContext] over the SDK's own
 * profile id, plus the current session.
 */
internal class FlagIdentity(
    val profileId: String?,
    val userId: String?,
    val sessionId: String?,
) {
    /** The server answers 400 without a visitor: a user id or the device's profile id. */
    fun isAnswerable(): Boolean = !userId.isNullOrBlank() || !profileId.isNullOrBlank()

    /** Both ids, JSON-encoded so no key/id pair can collide with another: a cached answer is never another person's. */
    fun cacheKey(key: String): String = JsonArray(listOf(key, profileId, userId).map { JsonPrimitive(it) }).toString()
}

/** audience-service `FlagValue`, read field by field: an older or partial answer must not crash. */
internal class RawFlag(internal val obj: JsonObject, private val fallbackKey: String? = null) {
    val key: String? get() = obj.string("key") ?: fallbackKey
    val value: JsonElement? get() = obj["value"]
    val variationId: Long? get() = obj.number("variationId")?.longOrNull
    val valueType: String? get() = obj.string("valueType")
    val reason: String? get() = obj.string("reason")?.takeIf { it.isNotEmpty() }
    val rule: Int? get() = obj.number("rule")?.intOrNull
    val variant: String? get() = obj.string("variant")
    val hasValue: Boolean get() = value.let { it != null && it != JsonNull }
}

private fun JsonObject.string(field: String): String? = (this[field] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.number(field: String): JsonPrimitive? = (this[field] as? JsonPrimitive)?.takeIf { !it.isString }

internal fun rawFlagOf(
    obj: JsonObject,
    fallbackKey: String? = null,
): RawFlag = RawFlag(obj, fallbackKey)

/** The flag's declared `valueType` tokens. */
internal enum class FlagValueType(val wire: String) {
    BOOLEAN("boolean"),
    STRING("string"),
    NUMBER("number"),
    JSON("json"),
}

/**
 * The type a read expects, from its default (F30 #2). A null default names no type: it is the caller
 * saying "absent", so any served value is returned. A [JsonElement] default is typed by its JSON
 * kind, as Node's `expectedType` types by `typeof` (Beso ruling 2026-11-27): a scalar names its own
 * type and [JsonNull] names none, so `jsonVariation` is checked like the other typed reads.
 */
internal fun expectedTypeOf(defaultValue: Any?): FlagValueType? =
    when (defaultValue) {
        null, JsonNull -> null
        is Boolean -> FlagValueType.BOOLEAN
        is String -> FlagValueType.STRING
        is Number -> FlagValueType.NUMBER
        is JsonPrimitive ->
            when {
                defaultValue.isString -> FlagValueType.STRING
                defaultValue.booleanOrNull != null -> FlagValueType.BOOLEAN
                else -> FlagValueType.NUMBER
            }
        else -> FlagValueType.JSON
    }

/**
 * The declared `valueType` decides when sent (F30 #3); the JSON type is checked as well, so a
 * malformed answer cannot pass as its declared type. Any JSON value is a json value (F30 #4).
 */
internal fun matchesType(
    expected: FlagValueType,
    value: JsonElement,
    valueType: String?,
): Boolean {
    if (valueType != null && valueType != expected.wire) return false
    val primitive = value as? JsonPrimitive
    return when (expected) {
        FlagValueType.JSON -> true
        FlagValueType.STRING -> primitive?.isString == true
        FlagValueType.BOOLEAN -> primitive != null && !primitive.isString && primitive.booleanOrNull != null
        FlagValueType.NUMBER -> primitive != null && !primitive.isString && primitive.doubleOrNull?.isFinite() == true
    }
}

/**
 * The detail for an answered (or cached) flag. A read with a [JsonElement] default gets the raw element
 * back; every other read gets [unwrapFlagValue]'s value (an object or array is still a [JsonElement]).
 * A value of the wrong type is TYPE_MISMATCH with the default, never a coercion: `"false"` is truthy
 * almost everywhere.
 */
internal fun typedDetail(
    flag: RawFlag,
    defaultValue: Any?,
    reason: FlagReason? = null,
): FlagDetail {
    val answered = reason ?: FlagReason.fromWire(flag.reason)
    val value = flag.value
    val expected = expectedTypeOf(defaultValue)
    return when {
        value == null || value == JsonNull -> detailOf(flag, defaultValue, answered, null)
        expected != null && !matchesType(expected, value, flag.valueType) ->
            detailOf(flag, defaultValue, FlagReason.ERROR, FlagErrorCode.TYPE_MISMATCH)
        defaultValue is JsonElement -> detailOf(flag, value, answered, null)
        else -> detailOf(flag, unwrapFlagValue(value), answered, null)
    }
}

private fun detailOf(
    flag: RawFlag,
    value: Any?,
    reason: FlagReason,
    errorCode: FlagErrorCode?,
): FlagDetail = FlagDetail(value, reason, null, errorCode, flag.variationId, flag.valueType, flag.rule, flag.variant)

/**
 * One warning per id. Bounded so a stream of distinct bad keys cannot grow memory: when full it
 * starts over, and a key seen long ago may warn once more rather than never.
 */
internal class WarnOnce(
    private val warn: (String) -> Unit,
    private val max: Int = WARNED_MAX,
) {
    private val seen = HashSet<String>()

    fun warn(
        id: String,
        message: String,
    ) {
        val first =
            synchronized(seen) {
                if (id in seen) {
                    false
                } else {
                    if (seen.size >= max) seen.clear()
                    seen.add(id)
                }
            }
        if (first) warn(message)
    }

    private companion object {
        const val WARNED_MAX = 1_000
    }
}

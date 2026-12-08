package com.intempt.core.flags

import com.intempt.core.types.FLAG_KEY_PATTERN
import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagDetail
import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagErrorCode
import com.intempt.core.types.FlagErrorKind
import com.intempt.core.types.FlagErrorReporter
import com.intempt.core.types.FlagMap
import com.intempt.core.types.FlagReason
import com.intempt.core.types.isValidFlagKey
import com.intempt.core.types.unwrapFlagValue
import java.util.concurrent.ConcurrentHashMap

private const val HTTP_NOT_FOUND = 404

/**
 * Failures the reader may recover from with the last-known value. Not a 400/404 (the request or the
 * flag is wrong, and a deleted flag must stop serving) and not a 401/403 (a misconfigured token is
 * not an outage).
 */
private val FALLBACK_KINDS =
    setOf(FlagErrorKind.TIMEOUT, FlagErrorKind.NETWORK, FlagErrorKind.SERVER, FlagErrorKind.PARSE)

/**
 * The flag read of a per-call SDK: every read asks `POST /v1/choose` and takes the flag from the
 * `flags` object of the answer (plan.md Decisions 6 Dec items 17, 30). No call here throws. An
 * exposure is queued when the caller reads a served value, not when it is fetched, so
 * `disableExposure` reads queue none. Everything Android is injected so this runs on the plain JVM.
 */
internal class ChooseFlagReader(
    /** Never throws: a failure is a [FlagHttpResponse] with status 0. */
    private val choose: suspend (FlagIdentity) -> FlagHttpResponse,
    private val identity: (FlagContext) -> FlagIdentity,
    private val exposures: ExposeQueue,
    val reporter: FlagErrorReporter,
    warn: (String) -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) {
    private val cache = FlagCache(clock)
    private val warnings = WarnOnce(warn)

    /** Drops every cached answer: the person on this device changed. */
    fun forget() {
        cache.clear()
        exposures.forget()
    }

    suspend fun detail(
        key: String,
        context: FlagContext,
        defaultValue: Any?,
        disableExposure: Boolean = false,
    ): FlagDetail {
        val who = identity(context)
        refusal(key, who, defaultValue)?.let { return it }

        val id = who.cacheKey(key)
        val outcome = flagsOutcomeOf(key, choose(who))
        val error = outcome.error
        val flag = outcome.flags[key]
        return when {
            error != null -> {
                reporter.report(error)
                failed(id, error, defaultValue)
            }
            flag == null -> {
                cache.forget(id)
                FlagDetail(defaultValue, FlagReason.ERROR, errorCode = FlagErrorCode.FLAG_NOT_FOUND)
            }
            else -> served(key, who, flag, defaultValue, disableExposure)
        }
    }

    private fun served(
        key: String,
        who: FlagIdentity,
        flag: RawFlag,
        defaultValue: Any?,
        disableExposure: Boolean,
    ): FlagDetail {
        val id = who.cacheKey(key)
        // Off, killed or not targeted is forgotten, so an outage cannot serve the old value again.
        if (flag.hasValue) cache.remember(id, flag) else cache.forget(id)
        val detail = typedDetail(flag, defaultValue)
        if (!disableExposure && flag.hasValue && detail.errorCode == null) {
            flag.variationId?.let { exposures.flag(who, key, it) }
        }
        return detail
    }

    /** A caller mistake returns the default, never throws; one warning per key keeps it visible. */
    private fun refusal(
        key: String,
        who: FlagIdentity,
        defaultValue: Any?,
    ): FlagDetail? =
        when {
            !isValidFlagKey(key) -> {
                warnings.warn(
                    "key:$key",
                    "flag key \"$key\" is empty or does not match ${FLAG_KEY_PATTERN.pattern} " +
                        "(the platform's own pattern); returning the default",
                )
                FlagDetail(defaultValue, FlagReason.ERROR, errorCode = FlagErrorCode.FLAG_NOT_FOUND)
            }
            !answerable(who, key) ->
                FlagDetail(defaultValue, FlagReason.ERROR, errorCode = FlagErrorCode.TARGETING_KEY_MISSING)
            else -> null
        }

    private fun failed(
        id: String,
        error: FlagError,
        defaultValue: Any?,
    ): FlagDetail {
        val cached = if (error.kind in FALLBACK_KINDS) cache.recall(id) else null
        if (cached != null) return typedDetail(cached, defaultValue, FlagReason.CACHED)
        val code = if (error.status == HTTP_NOT_FOUND) FlagErrorCode.FLAG_NOT_FOUND else FlagErrorCode.GENERAL
        // A deleted flag must not come back from the cache during a later outage.
        if (code == FlagErrorCode.FLAG_NOT_FOUND) cache.forget(id)
        return FlagDetail(defaultValue, FlagReason.ERROR, error, code)
    }

    /**
     * Every flag served to this person. The map reports the exposure itself: the first read of each
     * served key queues it once for this map. See [FlagMap] for which reads count.
     */
    suspend fun all(context: FlagContext): FlagMap {
        val who = identity(context)
        if (!answerable(who, null)) return emptyFlagMap()

        val outcome = flagsOutcomeOf(null, choose(who))
        outcome.error?.let(reporter::report)
        return answerMap(who, outcome.flags.values)
    }

    private fun answerMap(
        who: FlagIdentity,
        flags: Collection<RawFlag>,
    ): FlagMap {
        val values = LinkedHashMap<String, Any?>()
        val served = ConcurrentHashMap<String, Long>()
        for (flag in flags) {
            val key = flag.key?.takeIf { it.isNotEmpty() } ?: continue
            val value = flag.value
            values[key] = if (value == null || !flag.hasValue) null else unwrapFlagValue(value)
            val variationId = flag.variationId
            if (flag.hasValue && variationId != null) served[key] = variationId
        }
        // Always a FlagMap, even with nothing to expose: a bridge reaches peek/snapshot through the type.
        return ExposingFlagMap(values) { key ->
            served.remove(key)?.let { exposures.flag(who, key, it, oncePerMap = true) }
        }
    }

    private fun answerable(
        who: FlagIdentity,
        key: String?,
    ): Boolean {
        if (who.isAnswerable()) return true
        warnings.warn(
            "identity:$key",
            "flag \"${key ?: "(allFlags)"}\": context needs either userId or profileId; returning the default",
        )
        return false
    }
}

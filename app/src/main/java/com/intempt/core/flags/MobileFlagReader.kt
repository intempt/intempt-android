package com.intempt.core.flags

import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagDetail
import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagErrorCode
import com.intempt.core.types.FlagErrorKind
import com.intempt.core.types.FlagErrorReporter
import com.intempt.core.types.FlagMap
import com.intempt.core.types.FlagReason
import com.intempt.core.types.transportErrorOf
import com.intempt.core.types.unwrapFlagValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val FLUSH_DELAY_MS = 2_000L
private const val HTTP_OK = 200

/**
 * The read path of a mobile source with a short token (C-5.7): one handshake fills [MobileStore]
 * with every assignment and flag of the visitor, the stream keeps it current, and a read answers
 * from memory, a miss being the default and never a fetch. Exposures leave in batches through
 * `POST /v1/expose`. Everything Android is injected so this runs on the plain JVM.
 */
@Suppress("LongParameterList") // each collaborator is injected so this class runs on the plain JVM
internal class MobileFlagReader(
    /** [route] is a [MobileRoute]; [body] is JSON. Never throws: a failure is status 0. */
    private val post: suspend (route: String, body: String) -> FlagHttpResponse,
    private val identity: (FlagContext) -> FlagIdentity,
    private val openStream: (sessionToken: String, StreamHandlers) -> StreamHandle,
    private val schedule: (Long, () -> Unit) -> Cancellable,
    private val launch: (suspend () -> Unit) -> Unit,
    private val reporter: FlagErrorReporter,
    private val store: MobileStore = MobileStore(),
    private val batcher: ExposeBatcher = ExposeBatcher(),
) {
    private val handshakeLock = Mutex()
    private val flushLock = Any()

    @Volatile
    private var sessionToken: String = ""

    @Volatile
    private var lastContext = FlagContext()

    private var flushTimer: Cancellable? = null

    private val stream =
        FlagStream(
            open = { handlers -> openStream(sessionToken, handlers) },
            schedule = schedule,
            onChange = {},
            onState = { connected -> if (!connected) launch { handshake(lastContext) } },
            onEvent = store::apply,
        )

    fun pause() = stream.stop()

    fun close() = stream.close()

    fun forget() = store.clear()

    suspend fun detail(
        key: String,
        context: FlagContext,
        defaultValue: Any?,
        disableExposure: Boolean = false,
    ): FlagDetail {
        val who = identity(context)
        if (!answerable(who)) {
            return FlagDetail(defaultValue, FlagReason.ERROR, errorCode = FlagErrorCode.TARGETING_KEY_MISSING)
        }
        if (!ensureLoaded(context, who)) {
            return FlagDetail(defaultValue, FlagReason.ERROR, errorCode = FlagErrorCode.GENERAL)
        }
        val flag = store.flag(key)
            ?: return FlagDetail(defaultValue, FlagReason.ERROR, errorCode = FlagErrorCode.FLAG_NOT_FOUND)
        if (!disableExposure && flag.hasValue) flag.variationId?.let { queue { batcher.addFlag(key, it) } }
        return typedDetail(flag, defaultValue)
    }

    suspend fun all(context: FlagContext): FlagMap {
        val who = identity(context)
        if (!answerable(who) || !ensureLoaded(context, who)) return emptyFlagMap()
        val values = LinkedHashMap<String, Any?>()
        val served = HashMap<String, Long>()
        for ((key, flag) in flagsSnapshot()) {
            values[key] = if (flag.hasValue) flag.value?.let(::unwrapFlagValue) else null
            val id = flag.variationId
            if (flag.hasValue && id != null) served[key] = id
        }
        return ExposingFlagMap(values) { key -> served.remove(key)?.let { id -> queue { batcher.addFlag(key, id) } } }
    }

    /** The visitor's assignment for an experience, by name or id, from memory. */
    suspend fun experience(
        key: String,
        context: FlagContext,
    ): Assignment? {
        val who = identity(context)
        if (!answerable(who) || !ensureLoaded(context, who)) return null
        return store.assignment(key)
    }

    /** Queues the exposure of [key]'s arm; false when the experience is not in the store. */
    suspend fun exposeExperience(
        key: String,
        context: FlagContext,
    ): Boolean {
        val a = experience(key, context) ?: return false
        queue { batcher.addExperience(a.experienceId, a.variantId, a.variantKey) }
        return true
    }

    private fun flagsSnapshot(): Map<String, RawFlag> = store.flags()

    private fun answerable(who: FlagIdentity): Boolean = !who.userId.isNullOrBlank() || !who.profileId.isNullOrBlank()

    private suspend fun ensureLoaded(
        context: FlagContext,
        who: FlagIdentity,
    ): Boolean {
        lastContext = context
        if (store.isLoaded) return true
        return handshake(context, who)
    }

    private suspend fun handshake(
        context: FlagContext,
        known: FlagIdentity? = null,
    ): Boolean =
        handshakeLock.withLock {
            val who = known ?: identity(context)
            val response = post(MobileRoute.HANDSHAKE, handshakeBody(who).toString())
            val failure = transportErrorOf(null, response.status, response.timedOut)
            val answer = if (failure == null) parseHandshake(response.body) else null
            if (answer == null) {
                reporter.report(failure ?: FlagError(null, FlagErrorKind.PARSE, response.status))
                false
            } else {
                sessionToken = answer.token
                store.load(answer)
                stream.start()
                true
            }
        }

    private fun queue(add: () -> Boolean) {
        if (!add()) return
        synchronized(flushLock) {
            if (flushTimer != null) return
            flushTimer = schedule(FLUSH_DELAY_MS) { launch { flush() } }
        }
    }

    private suspend fun flush() {
        synchronized(flushLock) { flushTimer = null }
        val items = batcher.drain()
        if (items.isEmpty()) return
        val who = identity(lastContext)
        val response = post(MobileRoute.EXPOSE, exposeBatchBody(who, items).toString())
        if (response.status != HTTP_OK) batcher.requeue(items)
        if (batcher.size > 0) queue { true }
    }
}

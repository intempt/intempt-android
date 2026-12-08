package com.intempt.core.flags

private const val FLUSH_DELAY_MS = 2_000L
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500

internal fun interface Cancellable {
    fun cancel()
}

/**
 * Sends the exposures the app earned by reading a flag or a choice, batched, through
 * `POST /v1/expose` (plan.md Decisions 6 Dec items 18, 24). A read adds an item; the first item
 * starts a [FLUSH_DELAY_MS] timer and one request carries everything queued by then. An answer that
 * could not have been counted (no response, 429, 5xx) is queued again; any other failure drops the
 * batch, so a permanently refused exposure cannot be retried every two seconds for the life of the
 * process. Everything Android is injected so this runs on the plain JVM.
 */
internal class ExposeQueue(
    /** [body] is the JSON of one batch. Never throws: a failure is status 0. */
    private val post: suspend (body: String) -> FlagHttpResponse,
    private val schedule: (Long, () -> Unit) -> Cancellable,
    private val launch: (suspend () -> Unit) -> Unit,
    private val newBatcher: () -> ExposeBatcher = { ExposeBatcher() },
) {
    /**
     * One batcher per visitor: a batch is posted under the identity that earned its exposures, and
     * a rotated identity (logOut/reset) is not blocked by the previous one's dedupe set.
     */
    private class Lane(
        val who: FlagIdentity,
        val batcher: ExposeBatcher,
    )

    private val flushLock = Any()
    private var flushTimer: Cancellable? = null
    private val lanes = LinkedHashMap<String, Lane>()

    fun flag(
        who: FlagIdentity,
        key: String,
        variationId: Long,
        oncePerMap: Boolean = false,
    ) = queue(who) { it.addFlag(key, variationId, oncePerMap) }

    fun experience(
        who: FlagIdentity,
        experienceId: String,
        variantId: String?,
        variantKey: String?,
    ) = queue(who) { it.addExperience(experienceId, variantId, variantKey) }

    private fun queue(
        who: FlagIdentity,
        add: (ExposeBatcher) -> Boolean,
    ) {
        if (!add(laneFor(who).batcher)) return
        startTimer()
    }

    private fun laneFor(who: FlagIdentity): Lane =
        synchronized(lanes) {
            lanes.getOrPut(who.cacheKey("")) { Lane(who, newBatcher()) }
        }

    /** logOut()/reset(): the dedupe sets of every lane are emptied; queued items still go out. */
    fun forget() {
        synchronized(lanes) { lanes.values.forEach { it.batcher.forgetSent() } }
    }

    private fun startTimer() {
        synchronized(flushLock) {
            if (flushTimer != null) return
            flushTimer = schedule(FLUSH_DELAY_MS) { launch { flush() } }
        }
    }

    private suspend fun flush() {
        synchronized(flushLock) { flushTimer = null }
        val all = synchronized(lanes) { lanes.values.toList() }
        for (lane in all) {
            val items = lane.batcher.drain()
            if (items.isEmpty()) continue
            val response = post(exposeBatchBody(lane.who, items).toString())
            if (response.status !in HTTP_OK_MIN..HTTP_OK_MAX && retryable(response.status)) lane.batcher.requeue(items)
        }
        if (all.any { it.batcher.size > 0 }) startTimer()
    }

    private fun retryable(status: Int) = status == 0 || status == HTTP_TOO_MANY_REQUESTS || status >= HTTP_SERVER_ERROR
}

/** Reports the choices the app was handed; names, once, the ones that cannot be reported. */
internal class ChoiceExposer(
    private val queue: ExposeQueue,
    private val warn: (String) -> Unit,
) {
    @Volatile private var warned = false

    fun expose(
        who: FlagIdentity,
        choices: List<com.intempt.core.types.Choice>,
    ) {
        for (choice in choices) {
            val experienceId = choice.experienceId
            if (experienceId == null) {
                if (!warned) {
                    warned = true
                    warn(
                        "choice \"${choice.name}\" came without an experienceId, so its exposure cannot be reported " +
                            "through /v1/expose",
                    )
                }
                continue
            }
            queue.experience(who, experienceId.toString(), choice.variantId?.toString(), null)
        }
    }
}

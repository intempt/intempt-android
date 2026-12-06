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
    private val batcher: ExposeBatcher = ExposeBatcher(),
) {
    private val flushLock = Any()
    private var flushTimer: Cancellable? = null

    @Volatile
    private var lastIdentity: FlagIdentity? = null

    fun flag(
        who: FlagIdentity,
        key: String,
        variationId: Long,
    ) = queue(who) { batcher.addFlag(key, variationId) }

    fun experience(
        who: FlagIdentity,
        experienceId: String,
        variantId: String?,
        variantKey: String?,
    ) = queue(who) { batcher.addExperience(experienceId, variantId, variantKey) }

    private fun queue(
        who: FlagIdentity,
        add: () -> Boolean,
    ) {
        lastIdentity = who
        if (!add()) return
        startTimer()
    }

    private fun startTimer() {
        synchronized(flushLock) {
            if (flushTimer != null) return
            flushTimer = schedule(FLUSH_DELAY_MS) { launch { flush() } }
        }
    }

    private suspend fun flush() {
        synchronized(flushLock) { flushTimer = null }
        val items = batcher.drain()
        if (items.isEmpty()) return
        val who = lastIdentity ?: return
        val response = post(exposeBatchBody(who, items).toString())
        if (response.status !in HTTP_OK_MIN..HTTP_OK_MAX && retryable(response.status)) batcher.requeue(items)
        if (batcher.size > 0) startTimer()
    }

    private fun retryable(status: Int) = status == 0 || status == HTTP_TOO_MANY_REQUESTS || status >= HTTP_SERVER_ERROR
}

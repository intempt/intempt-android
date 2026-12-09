package com.intempt.core.flags

import com.intempt.core.types.SDK_DEVICE
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One queued exposure of `POST /v1/expose` (C-5.7): an experience arm, or a flag when [key] is set. */
internal class ExposeItem(
    val experienceId: String?,
    val variantId: String?,
    val variantKey: String?,
    val key: String?,
    val variationId: Long?,
) {
    internal val dedupeKey: String = if (key != null) "f:$key:$variationId" else "e:$experienceId"
}

/**
 * Queues exposures for the batched call: the server takes 1..100 items, so [drain] stops at
 * [MAX_BATCH]. A queued or sent exposure is not queued again in this process; the server dedupes
 * across processes. Pure: no android.* import.
 */
internal class ExposeBatcher {
    private val lock = Any()
    private val queue = ArrayDeque<ExposeItem>()
    private val seen = LinkedHashSet<String>()

    val size: Int get() = synchronized(lock) { queue.size }

    fun addExperience(
        experienceId: String,
        variantId: String?,
        variantKey: String?,
    ): Boolean = enqueue(ExposeItem(experienceId, variantId, variantKey, null, null))

    /**
     * [oncePerMap] is for an exposure the caller already limits to once per FlagMap: it is skipped
     * only while an identical one is still queued, so a new map exposes what an earlier map sent.
     */
    fun addFlag(
        key: String,
        variationId: Long,
        oncePerMap: Boolean = false,
    ): Boolean = enqueue(ExposeItem(null, null, null, key, variationId), oncePerMap)

    private fun enqueue(
        item: ExposeItem,
        oncePerMap: Boolean = false,
    ): Boolean =
        synchronized(lock) {
            val added =
                if (oncePerMap) queue.none { it.dedupeKey == item.dedupeKey } else !seen.contains(item.dedupeKey)
            if (added) queue.addLast(item)
            if (added || oncePerMap) remember(item.dedupeKey)
            added
        }

    private fun remember(dedupeKey: String) {
        seen.remove(dedupeKey)
        seen.add(dedupeKey)
        // Oldest first: a session that touches endless keys must not grow this set for the process life.
        while (seen.size > MAX_SEEN) seen.remove(seen.first())
    }

    /** Forgets what was already sent so the next visitor is exposed; what is still queued stays deduped. */
    fun forgetSent() =
        synchronized(lock) {
            val pending = queue.mapTo(HashSet()) { it.dedupeKey }
            seen.retainAll(pending)
        }

    fun drain(): List<ExposeItem> =
        synchronized(lock) {
            val batch = ArrayList<ExposeItem>(minOf(queue.size, MAX_BATCH))
            while (batch.size < MAX_BATCH && queue.isNotEmpty()) batch.add(queue.removeFirst())
            batch
        }

    fun requeue(items: List<ExposeItem>) = synchronized(lock) { items.asReversed().forEach { queue.addFirst(it) } }

    companion object {
        const val MAX_BATCH = 100
        const val MAX_SEEN = 1_000
    }
}

internal fun exposeBatchBody(
    identity: FlagIdentity,
    items: List<ExposeItem>,
): JsonObject =
    buildJsonObject {
        put("identification", identificationJson(identity))
        put("device", SDK_DEVICE)
        identity.sessionId?.takeIf { it.isNotBlank() }?.let { put("sessionId", it) }
        put(
            "exposures",
            JsonArray(
                items.map { item ->
                    buildJsonObject {
                        if (item.key != null) {
                            put("key", item.key)
                            put("variationId", item.variationId)
                        } else {
                            put("experienceId", item.experienceId)
                            item.variantId?.let { put("variantId", it) }
                            item.variantKey?.let { put("variantKey", it) }
                        }
                    }
                },
            ),
        )
    }

internal class ExposeResult(val index: Int, val status: String, val reason: String?, val armKey: String?)

internal fun parseExposeResults(body: String?): List<ExposeResult> {
    val results = parseJsonObject(body)?.get("results") as? JsonArray ?: return emptyList()
    return results.mapNotNull { element ->
        val o = (element as? JsonObject) ?: return@mapNotNull null
        val index = o["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapNotNull null
        val status = o["status"]?.jsonPrimitive?.content ?: return@mapNotNull null
        ExposeResult(
            index,
            status,
            o["reason"]?.jsonPrimitive?.content,
            (o["arm"] as? JsonObject)?.get("variantKey")?.jsonPrimitive?.content,
        )
    }
}

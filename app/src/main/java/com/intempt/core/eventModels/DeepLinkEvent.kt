package com.intempt.core.eventModels

import com.intempt.core.types.IntemptEventProvider

/** `Deep link opened`. [data] holds click ids, so it is not part of [toString]. */
internal class DeepLinkEvent(
    private val eventId: String,
    private val sessionId: String,
    private val pageId: String,
    private val profileId: String,
    private val data: Map<String, String>,
    private val timestamp: Long = System.currentTimeMillis(),
) : IntemptEventProvider {
    override fun getEventTime(): Long = timestamp

    override fun toFormated(): Map<String, Any> =
        mapOf(
            "sessionId" to sessionId,
            "eventId" to eventId,
            "pageId" to pageId,
            "profileId" to profileId,
            "timestamp" to timestamp,
            "data" to data,
        )

    override fun toString(): String = "DeepLinkEvent(eventId=$eventId)"
}

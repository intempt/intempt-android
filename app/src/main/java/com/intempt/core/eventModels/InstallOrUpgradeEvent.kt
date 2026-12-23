@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.eventModels

import com.intempt.core.autocapture.installUpgradeTracker.InstallReferrer
import com.intempt.core.types.AppVisibilityState
import com.intempt.core.types.IntemptEventProvider

// See ScreenViewEvent.kt: `data class` exempted this from LongParameterList; dropping `data` for
// the method-count trim lost that exemption without growing the parameter list.
@Suppress("LongParameterList")
internal class InstallOrUpgradeEvent(
    override val eventId: String,
    override val sessionId: String,
    override val pageId: String,
    override val profileId: String,
    override val timestamp: Long = System.currentTimeMillis(),
    private val currentVersionCode: Long,
    private val previousVersionCode: Long,
    private val previousBuildType: String,
    private val currentBuildType: String,
    private val appVisibilityState: AppVisibilityState,
    private val isUpgrade: Boolean,
    private val token: String?,
    /**
     * Why the event was sent, when it is not an install or upgrade: `"logout"` or `"reset"` on the
     * push-token release (INT-5964). Absent from `data` otherwise, so ordinary install/upgrade
     * events keep their shape and journeys triggered on this event can exclude the release.
     */
    private val reason: String? = null,
    /** Raw install referrer fields; never part of [toString]. */
    private val referrer: InstallReferrer? = null,
) : IntemptEventProvider {
    override fun getEventTime(): Long {
        return timestamp
    }

    override fun toFormated(): Map<String, Any> {
        return mapOf(
            "sessionId" to sessionId,
            "eventId" to eventId,
            "pageId" to pageId,
            "profileId" to profileId,
            "timestamp" to timestamp,
            "data" to
                mapOf(
                    "currentVersionCode" to currentVersionCode,
                    "previousVersionCode" to previousVersionCode,
                    "previousBuildType" to previousBuildType,
                    "currentBuildType" to currentBuildType,
                    "appVisibilityState" to appVisibilityState,
                    "isUpgrade" to isUpgrade,
                ) + reason?.let { mapOf("reason" to it) }.orEmpty() + referrer?.toData().orEmpty(),
        ) + token?.let { mapOf("userAttributes" to mapOf("fcm_token" to it)) }.orEmpty()
    }

    override fun toString(): String {
        val output = """
            {
                sessionId: $sessionId,
                eventId: $eventId,
                pageId: $pageId,
                profileId: $profileId,
                timestamp: $timestamp,
                data: {
                    currentVersionCode: $currentVersionCode,
                    previousVersionCode: $previousVersionCode,
                    previousBuildType: $previousBuildType,
                    currentBuildType: $currentBuildType,
                    currentBuildType: $appVisibilityState,
                    currentBuildType: $appVisibilityState,
                    reason: $reason,
                },
                userAttributes: {
                    fcm_token: $token
                }
            }
        """
        return output.trimIndent()
    }

    // See SessionEvent.kt: complexity is one branch per field, the shape a `data class` would
    // have generated unlinted.
    @Suppress("CyclomaticComplexMethod")
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InstallOrUpgradeEvent) return false
        return eventId == other.eventId &&
            sessionId == other.sessionId &&
            pageId == other.pageId &&
            profileId == other.profileId &&
            timestamp == other.timestamp &&
            currentVersionCode == other.currentVersionCode &&
            previousVersionCode == other.previousVersionCode &&
            previousBuildType == other.previousBuildType &&
            currentBuildType == other.currentBuildType &&
            appVisibilityState == other.appVisibilityState &&
            isUpgrade == other.isUpgrade &&
            token == other.token &&
            reason == other.reason &&
            referrer == other.referrer
    }

    override fun hashCode(): Int {
        var result = eventId.hashCode()
        result = 31 * result + sessionId.hashCode()
        result = 31 * result + pageId.hashCode()
        result = 31 * result + profileId.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + currentVersionCode.hashCode()
        result = 31 * result + previousVersionCode.hashCode()
        result = 31 * result + previousBuildType.hashCode()
        result = 31 * result + currentBuildType.hashCode()
        result = 31 * result + appVisibilityState.hashCode()
        result = 31 * result + isUpgrade.hashCode()
        result = 31 * result + token.hashCode()
        result = 31 * result + reason.hashCode()
        result = 31 * result + referrer.hashCode()
        return result
    }
}

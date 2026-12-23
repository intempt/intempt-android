@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.autocapture.deepLink

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.IntemptEventManagerService
import com.intempt.core.services.UtilsService
import com.intempt.core.services.eventPool.EventPoolManagerService
import com.intempt.core.types.DispatchEventProps
import com.intempt.core.types.EventType
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends `Deep link opened` for a link that carries an ad click id or UTM value. Nothing but the
 * scheme, host, path and the listed parameters leaves the device.
 */
@Singleton
internal class DeepLinkTracker
    @Inject
    constructor(
        private val context: Context,
        private val eventPool: EventPoolManagerService,
        private val intemptEvent: IntemptEventManagerService,
        private val config: ConfigManagerService,
        private val utils: UtilsService,
    ) : Application.ActivityLifecycleCallbacks {
        // The host may call handleDeepLink for the same intent the automatic capture saw.
        private var lastIntent = WeakReference<Intent>(null)
        private var lastLink: Uri? = null

        /** True when this link queued an event, now or on an earlier call for the same intent. */
        @Synchronized
        fun handle(intent: Intent?): Boolean =
            utils.withTryCatch("Error handling a deep link") {
                val link = intent?.data
                if (!config.isUserOptIn || intent?.action != Intent.ACTION_VIEW || link == null) {
                    false
                } else if (intent === lastIntent.get() && link == lastLink) {
                    true
                } else {
                    parse(link)?.let { send(it) }?.also { sent ->
                        if (sent) {
                            lastIntent = WeakReference(intent)
                            lastLink = link
                        }
                    } ?: false
                }
            } ?: false

        private fun send(data: Map<String, String>): Boolean =
            eventPool.dispatchEvent(
                DispatchEventProps(
                    eventName = EVENT_NAME,
                    entityName = EventType.Track.value,
                    event = intemptEvent.generateDeepLinkPayload(data),
                    type = EventType.Track.value,
                    context = context,
                ),
                "DeepLinkTracker",
            )

        override fun onActivityCreated(
            activity: Activity,
            savedInstanceState: Bundle?,
        ) {
            val intent = activity.intent ?: return
            // A restored activity, or one relaunched from Recents, did not open the link again.
            if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                handle(intent)
            }
        }

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(
            activity: Activity,
            outState: Bundle,
        ) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit

        companion object {
            private const val EVENT_NAME = "Deep link opened"
            private const val MAX_LENGTH = 512
            private val PARAMETERS =
                listOf(
                    "gclid",
                    "gbraid",
                    "wbraid",
                    "fbclid",
                    "utm_source",
                    "utm_medium",
                    "utm_campaign",
                    "utm_content",
                )

            /** The event's `data`, or null when the link carries none of the listed parameters. */
            fun parse(link: Uri): Map<String, String>? {
                val names = if (link.scheme == null || link.isOpaque) emptyList() else PARAMETERS
                // An over-long value is dropped, never cut: a cut click id is a wrong one.
                val found =
                    names.mapNotNull { name ->
                        link.getQueryParameter(name)
                            ?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }
                            ?.let { name to it }
                    }
                if (found.isEmpty()) return null
                val url = "${link.scheme}://${link.host.orEmpty()}${link.encodedPath.orEmpty()}"
                return mapOf("url" to url.take(MAX_LENGTH)) + found
            }
        }
    }

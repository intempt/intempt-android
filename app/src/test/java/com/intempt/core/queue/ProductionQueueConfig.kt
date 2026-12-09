@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.queue

import android.content.Context
import com.intempt.core.intemptCore.IntemptCoreModule
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.LoggerManagerService

/** The QueueConfig the SDK itself builds in `IntemptCoreModule.provideQueueConfig`, for a runtime token. */
internal fun productionQueueConfig(
    context: Context,
    token: String,
): QueueConfig {
    val config = ConfigManagerService(context, token)
    return IntemptCoreModule(context, token).provideQueueConfig(config, LoggerManagerService(config))
}

@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core

import com.intempt.core.flags.FlagsService
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.HttpManagerService
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.services.StorageManagerService
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * A [FlagsService] on the real ktor transport against [apiRoot], with the two gateway routes the
 * production [com.intempt.core.services.ConfigManagerService] serves, so a stub server sees the
 * real path, headers and body.
 */
internal fun flagsServiceAt(
    apiRoot: String,
    logger: LoggerManagerService = mock(LoggerManagerService::class.java),
): FlagsService {
    val config = mock(ConfigManagerService::class.java)
    `when`(config.authHeaders()).thenReturn(
        mapOf("Authorization" to "Source $FAKE_SOURCE_TOKEN", "X-Intempt-App-Id" to "com.example.app"),
    )
    `when`(config.certificatePins).thenReturn(emptyList())
    `when`(config.chooseUrl).thenReturn("$apiRoot/v1/choose")
    `when`(config.exposeUrl).thenReturn("$apiRoot/v1/expose")
    val storage = mock(StorageManagerService::class.java)
    `when`(storage.getProfileId()).thenReturn("prof-1")
    `when`(storage.getSessionId()).thenReturn("sess-1")
    return FlagsService(config, HttpManagerService(config, logger), storage, logger)
}

@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.flags

import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.HttpManagerService
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.services.StorageManagerService
import com.intempt.core.types.Choice
import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagDetail
import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagErrorReporter
import com.intempt.core.types.FlagMap
import com.intempt.core.types.buildChooseBody
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The flag module's Android side (F33): wires [ChooseFlagReader] and [ExposeQueue] to the shared
 * transport and the stored identity. Imports only core services, never tracking; see
 * `FlagsModuleBoundaryTest`.
 */
@Singleton
internal class FlagsService
    @Inject
    constructor(
        private val config: ConfigManagerService,
        private val http: HttpManagerService,
        private val storage: StorageManagerService,
        private val logger: LoggerManagerService,
    ) {
        // The handler keeps a failure in a background exposure job from reaching the host app's
        // default handler, which on Android kills the process.
        private val scope =
            CoroutineScope(
                SupervisorJob() + Dispatchers.IO +
                    CoroutineExceptionHandler { _, e -> logger.debug("flags: background job failed: ${e.message}") },
            )

        private suspend fun post(
            url: String,
            body: JSONObject,
        ): FlagHttpResponse {
            val response = http.postChoose(url, body, HttpManagerService.CHOOSE_TIMEOUT_MS)
            return FlagHttpResponse(response.status, response.body, response.timedOut)
        }

        private fun identityOf(context: FlagContext) =
            FlagIdentity(
                profileId = context.profileId ?: storage.getProfileId(),
                userId = context.userId,
                sessionId = storage.getSessionId(),
            )

        private val exposures =
            ExposeQueue(
                post = { body -> post(config.exposeUrl, JSONObject(body)) },
                schedule = { delayMs, action ->
                    val job =
                        scope.launch {
                            delay(delayMs)
                            action()
                        }
                    Cancellable { job.cancel() }
                },
                launch = { block -> scope.launch { block() } },
            )

        private val reader =
            ChooseFlagReader(
                choose = { who ->
                    post(config.chooseUrl, JSONObject(buildChooseBody(who.profileId, who.userId, null, who.sessionId)))
                },
                identity = ::identityOf,
                exposures = exposures,
                reporter = FlagErrorReporter({ logger.error(it) }, { logger.debug(it) }),
                warn = { logger.warn(it) },
            )

        var onFlagError: ((FlagError) -> Unit)?
            get() = reader.reporter.hook
            set(value) {
                reader.reporter.hook = value
            }

        suspend fun detail(
            key: String,
            context: FlagContext,
            defaultValue: Any?,
            disableExposure: Boolean = false,
        ): FlagDetail = reader.detail(key, context, defaultValue, disableExposure)

        suspend fun all(context: FlagContext): FlagMap = reader.all(context)

        /** Reports the exposure of each choice handed to the app; a choice without an experience id counts nothing. */
        fun exposeChoices(
            context: FlagContext,
            choices: List<Choice>,
        ) {
            val who = identityOf(context)
            for (choice in choices) {
                val experienceId = choice.experienceId ?: continue
                exposures.experience(who, experienceId.toString(), choice.variantId?.toString(), null)
            }
        }

        fun forget() = reader.forget()
    }

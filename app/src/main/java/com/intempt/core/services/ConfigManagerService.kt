@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.services

import android.content.Context
import android.util.Base64
import android.util.Log
import com.intempt.core.autocapture.BaseComponent
import com.intempt.core.internal.InternalIntemptApi
import com.intempt.core.types.AutocaptureOptions
import com.intempt.core.types.AutomaticEventsOptions
import com.intempt.core.types.ConfigKeys
import com.intempt.core.types.isBareSourceToken
import com.intempt.core.types.ConfigResult
import com.intempt.core.types.DefaultConfigs
import com.intempt.core.types.IntemptConfigs
import com.intempt.core.types.IntemptCredentials
import com.intempt.core.types.IntemptOptions
import com.intempt.core.types.IntemptRuntimeOptions
import com.intempt.core.types.SourceToken
import org.json.JSONObject
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

internal const val APP_ID_HEADER = "X-Intempt-App-Id"

@Singleton
@InternalIntemptApi
class ConfigManagerService
    @Inject
    constructor(
        private val context: Context,
        /**
         * Credentials supplied to `Intempt.initialize(...)` at runtime, or null to read
         * `assets/intempt-config.json` as before.
         *
         * Runtime wins when present. The asset path is retained rather than replaced: it is the
         * documented setup for a plain Android app, and removing it would break every existing
         * integration for the benefit of the bridges alone.
         */
        private val runtimeCredentials: IntemptCredentials? = null,
        /**
         * Options supplied to `Intempt.initialize(...)` at runtime, or null to read
         * `assets/intempt-config.json` as before.
         *
         * Per field, like [runtimeCredentials]: an option set here wins, an option left null falls
         * through to the asset file and then to the default. The asset file stays the documented
         * setup for a plain Android app; this exists for bridges that have no asset file to edit.
         */
        private val runtimeOptions: IntemptRuntimeOptions? = null,
    ) : BaseComponent() {
        // Leading underscores: backing fields for the public read-only accessors below. Suppressed
        // at the declaration rather than left to the ktlint baseline, which pins violations by line
        // number and so breaks on any edit above them — that is exactly what happened here.
        @Suppress("ktlint:standard:property-naming")
        private val _useIpAddressForGeolocation: Boolean

        @Suppress("ktlint:standard:property-naming")
        private val _apiKey: String

        @Suppress("ktlint:standard:property-naming")
        private val _sourceToken: String?

        @Suppress("ktlint:standard:property-naming")
        private val _sourceId: String

        @Suppress("ktlint:standard:property-naming")
        private val _organizationId: String

        @Suppress("ktlint:standard:property-naming")
        private val _projectId: String

        var isLoggingEnabled: Boolean
        var isUserOptIn: Boolean
        var isQueueEnabled: Boolean
        val itemsInQueue: Int
        val timeBuffer: Long

        /** A short token (C-7.2b) carries no ids: the gateway resolves them, and the SDK calls the gateway routes of C-7.2b. */
        val isBareToken: Boolean

        val sourceId: String get() = _sourceId
        val organization: String get() = _organizationId
        val project: String get() = _projectId

        /**
         * UI instrumentation options, settable at runtime.
         *
         * These were `val`s read once from `assets/intempt-config.json` with no setter of any kind,
         * not even an internal one. That is the same conformance gap credentials had: a React
         * Native app enabling screen tracking from JavaScript would get it on exactly one platform.
         * The asset file is still where a plain Android app sets its defaults; this is what a
         * bridge — or `Intempt.autocapture.configure(...)` — writes.
         *
         * Volatile because the writer is the caller's thread and the readers are the lifecycle
         * callbacks running on the main thread and the capture services on their own.
         */
        @Volatile
        var autocaptureOptions: AutocaptureOptions

        /** @see autocaptureOptions — same reasoning, different switch. */
        @Volatile
        var automaticEventsOptions: AutomaticEventsOptions

        val isTextCaptureEnabled: Boolean get() = autocaptureOptions.captureText

        /**
         * Whether the platform may geolocate from the request's source IP. Default true, matching
         * Mixpanel's `UseIpAddressForGeolocation`. A privacy-conscious host app sets it false and no
         * geolocation happens at either end.
         */
        val useIpAddressForGeolocation: Boolean get() = _useIpAddressForGeolocation
        val isTouchEnabled: Boolean get() = autocaptureOptions.controlInteractions

        /**
         * What the asset file asked for, read once at construction.
         *
         * **Not** whether autocapture is running — [com.intempt.core.Intempt.autocapture] owns
         * that, and nothing starts until `start()` is called. This is only the default the host
         * app configured, used to decide whether `initialize()` should call `start()` on its
         * behalf so a plain Android app keeps working the way its config file says.
         */
        val autocaptureEnabledByConfig: Boolean

        /**
         * The ingestion host. Defaults to production; overridable with `apiUrl` in
         * assets/intempt-config.json or in [IntemptRuntimeOptions] (which wins) so the SDK can be
         * aimed at staging or at a local stub. Validated by [ApiUrl].
         * Previously this was Constants.API_URL, a compile-time constant, which meant the
         * delivery leg could not be exercised without a real project and a real key.
         */
        val apiUrl: String

        /**
         * Optional, opt-in TLS certificate pins ("sha256/BASE64" SPKI hashes, OkHttp
         * CertificatePinner format) for the ingestion endpoint. Empty by default, meaning no
         * pinning and unchanged platform-default TLS trust validation. Set via
         * `certificatePins` in intempt-config.json; consumed by
         * [com.intempt.core.services.CertificatePinning] to build the [javax.net.ssl.SSLSocketFactory]
         * wired into [com.intempt.core.queue.QueueConfig] for delivery requests and into the
         * [HttpManagerService] Ktor client for every other request.
         */
        val certificatePins: List<String>

        val consentUrl: String
            get() = "$apiUrl/v1/${_organizationId}/projects/${_projectId}/consents/data"

        /**
         * The ingestion endpoint, carrying the geolocation flag.
         *
         * `?ip=1` asks the platform to derive geo from the source IP of the request it already
         * receives; `?ip=0` asks it not to. Copied from mixpanel-android, where
         * `MPConfig.getEndPointWithIpTrackingParam` is the entire mechanism — one query parameter,
         * no client-side IP handling and no third party.
         *
         * The SDK previously called ipapi.co per session, read back the device's IP and geo, and put
         * all four in the payload — outside consent gating, with no consumer switch and no
         * sub-processor disclosure. This replaces that.
         *
         * Defaults to on, as Mixpanel's does, so geo keeps working for customers who want it.
         * Turned off with `"useIpAddressForGeolocation": false` in intempt-config.json, or with
         * `IntemptRuntimeOptions(useIpAddressForGeolocation = false)` passed to `Intempt.initialize`.
         * The runtime value wins when both are present.
         */
        val eventsUrl: String
            get() =
                (if (isBareToken) "$apiUrl/v1/track" else "$apiUrl/v1/${_organizationId}/projects/${_projectId}/sources/${_sourceId}/track") +
                    "?ip=" + if (useIpAddressForGeolocation) "1" else "0"

        /** A gateway route of the short-token design, [MobileRoute]. */
        fun mobileUrl(route: String): String = apiUrl + route

        val optimizationUrl: String
            get() = "$apiUrl/v1/${_organizationId}/projects/${_projectId}/optimization/choose-api"

        /** `/flags/evaluate`, `/all`, `/expose` and `/stream` (audience-service `OptimizationChooserRoutes`). */
        fun flagsUrl(route: String): String = flagsRouteUrl(apiUrl, _organizationId, _projectId, route)

        val pushNotificationWebhookUrl: String
            get() = "$apiUrl/webhooks/events/push-notification"

        fun recommendationUrl(id: String): String {
            return "$apiUrl/v1/${_organizationId}/projects/${_projectId}/feeds/$id/data"
        }

        init {
            val (configs, options) = getConfigs()

            // Runtime values take precedence over the asset file, per field rather than wholesale,
            // so a caller that sets one field keeps every other value the asset file supplies.
            //
            // Options used to be asset-file-only, on the reasoning that a bridge supplying
            // credentials should not also have to supply the options. That held until the platform
            // began deriving geolocation server-side: a React Native app has no asset file to edit,
            // so useIpAddressForGeolocation was unreachable from the only place an RN developer
            // configures anything. An option a caller cannot set is not an option.
            // A token's claims decide org/project/source outright; an unparseable one is already
            // refused by IntemptCredentials.problems() before this service is built.
            val tokenClaims = runtimeCredentials?.token?.let { runCatching { SourceToken.parse(it) }.getOrNull() }
            val bareToken = runtimeCredentials?.token?.takeIf { isBareSourceToken(it) }?.trim()
            isBareToken = bareToken != null
            _sourceToken = bareToken ?: tokenClaims?.let { runtimeCredentials?.token?.trim() }
            _apiKey = runtimeCredentials?.apiKey ?: configs?.apiKey ?: ""
            _sourceId = tokenClaims?.source ?: runtimeCredentials?.sourceId ?: configs?.sourceId ?: ""
            _organizationId = tokenClaims?.org ?: runtimeCredentials?.organizationId ?: configs?.organizationId ?: ""
            _projectId = tokenClaims?.project ?: runtimeCredentials?.projectId ?: configs?.projectId ?: ""

            autocaptureOptions =
                AutocaptureOptions(
                    screenViews = options?.isAutoCaptureEnabled ?: AutocaptureOptions().screenViews,
                    controlInteractions = options?.isTouchEnabled ?: DefaultConfigs.IsTouchEnabled.value,
                    captureText = options?.isTextCaptureEnabled ?: DefaultConfigs.IsTextCaptureEnabled.value,
                )

            // Contract defaults, not the asset file's: sessions on, the other two off. The asset
            // file has never had keys for these — the SDK emitted all three unconditionally — so
            // there is nothing to read and nothing to migrate.
            automaticEventsOptions = AutomaticEventsOptions()

            autocaptureEnabledByConfig = options?.isAutoCaptureEnabled ?: DefaultConfigs.IsAutoCaptureEnabled.value
            _useIpAddressForGeolocation =
                runtimeOptions?.useIpAddressForGeolocation
                    ?: options?.useIpAddressForGeolocation
                    ?: DefaultConfigs.UseIpAddressForGeolocation.value

            itemsInQueue = options?.itemsInQueue ?: DefaultConfigs.ItemsInQueue.value
            timeBuffer = options?.timeBuffer ?: DefaultConfigs.TimeBuffer.value
            isUserOptIn = DefaultConfigs.IsUserOptIn.value
            isLoggingEnabled = options?.isLoggingEnabled ?: DefaultConfigs.IsLoggingEnabled.value
            isQueueEnabled = options?.isQueueEnabled ?: DefaultConfigs.IsQueueEnabled.value
            // INT-5178: runtime over asset over production, then validated. An unsafe value throws
            // IllegalArgumentException here, which initialize turns into a disabled SDK.
            apiUrl = ApiUrl.resolve(runtime = runtimeOptions?.apiUrl, asset = options?.apiUrl)
            certificatePins = options?.certificatePins ?: DefaultConfigs.CertificatePins.value
        }

        /**
         * True when all four credentials were found in intempt-config.json.
         *
         * A missing or unparseable asset leaves every one of them an empty string — the SDK then
         * runs, queues events, and posts them with no Authorization header, so everything 401s and
         * is dropped. Nothing fails at startup, which is what made a missing config asset look
         * like a healthy SDK. [com.intempt.core.Intempt.initialize] checks this and reports false.
         */
        val isConfigured: Boolean
            get() =
                (_apiKey.isNotBlank() || _sourceToken != null) &&
                    (
                        isBareToken ||
                            (_sourceId.isNotBlank() && _organizationId.isNotBlank() && _projectId.isNotBlank())
                    )

        /** Names the credentials that are missing, for a log line a customer can act on. */
        internal fun missingCredentials(): List<String> =
            buildList {
                if (_apiKey.isBlank() && _sourceToken == null) add("apiKey")
                if (!isBareToken && _sourceId.isBlank()) add("sourceId")
                if (!isBareToken && _organizationId.isBlank()) add("organizationId")
                if (!isBareToken && _projectId.isBlank()) add("projectId")
            }

        /**
         * The app-identity header sent with a token, so the server can tell which mobile app a
         * source token is used from (contracts.md C-7.2, PROPOSED). Empty on the apiKey path.
         */
        val appIdHeaders: Map<String, String>
            get() = if (_sourceToken != null) mapOf(APP_ID_HEADER to context.packageName) else emptyMap()

        /** `Source <token>` when a token is configured, otherwise the legacy `Basic` value. */
        fun authorization(): String = _sourceToken?.let { "Source $it" } ?: "Basic ${token()}"

        fun authHeaders(): Map<String, String> = mapOf("Authorization" to authorization()) + appIdHeaders

        fun token(): String {
            if (_apiKey.isEmpty()) return ""

            // An API key is "<username>.<password>". A key without a dot used to reach the
            // destructuring below, where split(".") yields one element and the assignment to
            // `password` throws IndexOutOfBoundsException — from inside the auth path, on a
            // typo'd key. Checked rather than caught, so the log line says what is wrong.
            val parts = _apiKey.split(".")
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                Log.e(
                    "Intempt",
                    "The apiKey in intempt-config.json is malformed: it must be \"<id>.<secret>\". " +
                        "No Authorization header can be built, so every event will be rejected.",
                )
                return ""
            }
            val (username, password) = parts
            // android.util.Base64 (API 1), not java.util.Base64 (API 26). This is the auth
            // path — on API 21-25 the java.util version throws and every request fails.
            // NO_WRAP is required: the default inserts newlines, which corrupts an HTTP header.
            return Base64.encodeToString("$username:$password".toByteArray(), Base64.NO_WRAP)
        }

        private fun getConfigs(): ConfigResult {
            return try {
                val inputStream: InputStream = context.assets.open("intempt-config.json")
                val size = inputStream.available()
                val buffer = ByteArray(size)
                inputStream.read(buffer)
                inputStream.close()

                val json = String(buffer, Charsets.UTF_8)

                val jsonObject = JSONObject(json)
                val authObject = jsonObject.getJSONObject(ConfigKeys.Auth.key)
                val optionsObject = jsonObject.getJSONObject(ConfigKeys.Options.key)

                val configs =
                    IntemptConfigs(
                        apiKey = authObject.getString(ConfigKeys.ApiKey.key),
                        sourceId = authObject.getString(ConfigKeys.SourceId.key),
                        organizationId = authObject.getString(ConfigKeys.OrganizationId.key),
                        projectId = authObject.getString(ConfigKeys.ProjectId.key),
                    )

                val options =
                    IntemptOptions(
                        isLoggingEnabled = optionsObject.optBoolean(ConfigKeys.IsLoggingEnabledOpt.key, false),
                        isTouchEnabled = optionsObject.optBoolean(ConfigKeys.IsTouchEnabledOpt.key, true),
                        isTextCaptureEnabled = optionsObject.optBoolean(ConfigKeys.IsTextCaptureEnabled.key, true),
                        isQueueEnabled = optionsObject.optBoolean(ConfigKeys.IsQueueEnabled.key, true),
                        isAutoCaptureEnabled =
                            if (optionsObject.has(ConfigKeys.IsAutoCaptureEnabled.key)) {
                                optionsObject.optBoolean(ConfigKeys.IsAutoCaptureEnabled.key)
                            } else {
                                null
                            },
                        useIpAddressForGeolocation =
                            optionsObject.optBoolean(
                                ConfigKeys.UseIpAddressForGeolocation.key,
                                DefaultConfigs.UseIpAddressForGeolocation.value,
                            ),
                        itemsInQueue = optionsObject.optInt(ConfigKeys.ItemsInQueue.key, 5),
                        timeBuffer = optionsObject.optLong(ConfigKeys.TimeBuffer.key, 5000),
                        apiUrl = optionsObject.optString(ConfigKeys.ApiUrl.key).takeIf { it.isNotBlank() },
                        certificatePins =
                            optionsObject.optJSONArray(ConfigKeys.CertificatePins.key)?.let { pins ->
                                (0 until pins.length()).mapNotNull { index -> pins.optString(index, null) }
                            } ?: emptyList(),
                    )

                ConfigResult(configs, options)
            } catch (e: Exception) {
                ConfigResult(configs = null, options = null)
            }
        }
    }

internal fun flagsRouteUrl(
    apiUrl: String,
    organizationId: String,
    projectId: String,
    route: String,
): String = "$apiUrl/v1/$organizationId/projects/$projectId/flags/$route"

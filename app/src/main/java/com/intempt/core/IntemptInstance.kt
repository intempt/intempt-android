@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core

import android.content.Intent
import android.view.View
import com.intempt.core.intemptCore.IntemptCoreService
import com.intempt.core.internal.InternalIntemptApi
import com.intempt.core.types.AutocaptureOptions
import com.intempt.core.types.AutomaticEventsOptions
import com.intempt.core.types.Choice
import com.intempt.core.types.ConsentAction
import com.intempt.core.types.FeedFields
import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagDetail
import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagMap
import com.intempt.core.types.FlagReason
import com.intempt.core.types.IntemptError
import com.intempt.core.types.IntemptValue
import com.intempt.core.types.Product
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * One running SDK instance, bound to one set of credentials.
 *
 * The SDK was a singleton, which the cross-SDK contract explicitly rejects: it makes two Intempt
 * projects in one app impossible, and it makes tests share state with each other. Get one from
 * [Intempt.initialize], [Intempt.mainInstance] or [Intempt.instance].
 *
 * Instances are isolated on disk as well as in memory — separate `SharedPreferences`, separate
 * event queue, separate consent audit log — so a second instance cannot inherit the first's
 * `profileId` or send its events under the wrong credentials.
 *
 * Every method here is also available as a static on [Intempt], where it addresses the `"default"`
 * instance. A single-project app never needs to touch this type.
 */
@Suppress("TooManyFunctions")
class IntemptInstance internal constructor(
    /** The name this instance was initialised under. `"default"` unless one was given. */
    val name: String,
    internal val core: IntemptCoreService,
) {
    // ------------------------------------------------------------------------ capture

    /** Records a custom event named [eventTitle] with the given [data] properties. */
    @JvmOverloads
    fun track(
        eventTitle: String,
        data: Map<String, IntemptValue> = emptyMap(),
    ): Boolean = core.capture.track(eventTitle, data)

    /** Associates the current session with [userId]. */
    @JvmOverloads
    fun identify(
        userId: String,
        eventTitle: String? = null,
        userAttributes: Map<String, IntemptValue>? = null,
        data: Map<String, IntemptValue>? = null,
    ): Boolean = core.capture.identify(userId, eventTitle, userAttributes, data)

    /** Associates the current session with an account/organization [accountId]. */
    @JvmOverloads
    fun group(
        accountId: String,
        eventTitle: String? = null,
        accountAttributes: Map<String, IntemptValue>? = null,
    ): Boolean = core.capture.group(accountId, eventTitle, accountAttributes)

    /** Records [eventTitle] attributed to [userId]/[accountId]. Argument order is contract-frozen. */
    @Suppress("LongParameterList") // frozen by the contract; see Intempt.record
    @JvmOverloads
    fun record(
        eventTitle: String,
        userId: String? = null,
        accountId: String? = null,
        data: Map<String, IntemptValue>? = null,
        userAttributes: Map<String, IntemptValue>? = null,
        accountAttributes: Map<String, IntemptValue>? = null,
    ): Boolean = core.capture.record(eventTitle, userId, accountId, data, userAttributes, accountAttributes)

    /** Records that [quantity] units of [productId] were added to the cart. */
    fun productAdd(
        productId: String,
        quantity: Int,
    ): Boolean = core.capture.productAdd(productId, quantity)

    /** Records that [productId] was viewed. */
    fun productView(productId: String): Boolean = core.capture.productView(productId)

    /** Records a completed order. */
    fun productOrdered(products: List<Product>): Boolean = core.capture.productOrdered(products)

    /** Records a consent decision. Transmits even when opted out; `REJECT` opts out, `ACCEPT` opts in. */
    @JvmOverloads
    fun consent(
        action: ConsentAction,
        validUntil: Long,
        email: String? = null,
        message: String? = null,
        category: String? = null,
        userId: String? = null,
    ): Boolean = core.capture.consent(action, validUntil, email, message, category, userId)

    // ------------------------------------------------------------- identity and lifecycle

    /** The device-minted anonymous profile id. */
    fun getProfileId(): String = core.capture.getProfileId()

    /** The current session id, or "" when no session has started. */
    fun getSessionId(): String = core.capture.getSessionId()

    /** Rotates the anonymous identity, **keeping** whatever is queued. */
    fun logOut() {
        core.capture.logOut()
        core.flags.forget()
        reRegisterPushToken()
    }

    /** Rotates the anonymous identity **and discards** queued events. */
    fun reset() {
        core.capture.reset()
        core.flags.forget()
        reRegisterPushToken()
    }

    /**
     * Announces the device's FCM token for the profile the rotation just minted (INT-5964).
     *
     * The rotation wipes AppPrefs, and with it the "already registered" token, but nothing sent the
     * token again: it waited for the next cold start or the next FCM rotation. Until then the new
     * profile, and whoever is identified onto it, had no `fcm_token`, so push to that
     * user went nowhere. Called after the rotation so the event carries the new profileId; a no-op
     * when `:push` is absent or Firebase has no token. The event carries `data.reason` = `"token"`,
     * so journeys that exclude events with a reason skip it: no install or upgrade happened.
     */
    private fun reRegisterPushToken() = core.autoCapture.reRegisterPushToken()

    // ------------------------------------------------------------------------ deep links

    /** @see Intempt.handleDeepLink */
    fun handleDeepLink(intent: Intent): Boolean = core.autoCapture.handleDeepLink(intent)

    // ----------------------------------------------------------------------- opt in / out

    /**
     * Resumes event capture after [optOut], and announces the FCM token (INT-5964): a token is not
     * announced while opted out, so without this push could not reach the device until the next
     * cold start. A no-op when the token is already announced.
     */
    fun optIn() {
        core.capture.optIn()
        reRegisterPushToken()
        core.autoCapture.readPendingReferrer()
    }

    /** Stops event capture **and discards what is already queued.** Consent records survive. */
    fun optOut() = core.capture.optOut()

    /** True when the user has opted out. */
    fun hasOptedOut(): Boolean = core.capture.hasOptedOut()

    /** The inverse of [hasOptedOut]. */
    fun isOptedIn(): Boolean = core.capture.isOptedIn()

    // --------------------------------------------------------------------------- delivery

    /** Sends whatever is queued now. [completion] receives the count the server accepted. */
    @JvmOverloads
    fun flush(completion: ((Int) -> Unit)? = null) = core.capture.flush(completion)

    /** Seconds between automatic flushes; 0 disables the timer. */
    var flushInterval: Int
        get() = core.capture.flushInterval
        set(value) {
            core.capture.flushInterval = value
        }

    // ------------------------------------------------------------------ errors and options

    /**
     * Called with an [IntemptError] whenever the SDK refuses or fails something.
     *
     * The `Boolean` a capture method returns says *whether*; this says *why*. Runs on the thread
     * the failure happened on — the caller's for a refused `track()`, the delivery worker's for a
     * transport failure — so post to the main thread yourself if it touches UI. Pass null to clear.
     */
    fun setErrorListener(listener: ((IntemptError) -> Unit)?) = core.errors.setListener(listener)

    /** @see Intempt.registerPushToken */
    @InternalIntemptApi
    fun registerPushToken() = core.autoCapture.registerPushToken()

    /**
     * Lifecycle facts the SDK emits without instrumentation. Settable, and read at the next event.
     *
     * Defaults are sessions on, version changes off, app-state changes off. The SDK used to emit
     * all three unconditionally; an SDK that silently emits events nobody asked for is how an
     * event-volume bill surprises someone.
     */
    var automaticEvents: AutomaticEventsOptions
        get() = core.config.automaticEventsOptions
        set(value) {
            core.config.automaticEventsOptions = value
        }

    /** UI instrumentation. Inert until [Autocapture.start] — see the type's own note. */
    val autocapture: Autocapture = Autocapture(core)

    /**
     * The view-layer hooks.
     *
     * **Nothing is installed until [start].** That is contractual rather than stylistic: an SDK may
     * not instrument a host app's UI as a side effect of being initialised. `initialize()` calls
     * [start] for you only when `assets/intempt-config.json` sets `isAutoCaptureEnabled` — an
     * explicit request written by the host app, not a default the SDK assumed.
     */
    class Autocapture internal constructor(private val core: IntemptCoreService) {
        /** Sets options without starting. Safe to call before or after [start]. */
        fun configure(options: AutocaptureOptions) {
            core.config.autocaptureOptions = options
        }

        /** Current options. */
        val options: AutocaptureOptions get() = core.config.autocaptureOptions

        /** Installs the hooks. Idempotent — returns false when they were already on. */
        @JvmOverloads
        fun start(options: AutocaptureOptions? = null): Boolean = core.autoCapture.startAutocapture(options)

        /** Uninstalls the hooks. Idempotent — returns false when they were already off. */
        fun stop(): Boolean = core.autoCapture.stopAutocapture()

        /** Whether the hooks are currently installed. */
        val isRunning: Boolean get() = core.autoCapture.isAutocaptureRunning
    }

    // ------------------------------------------------------------------------- everything else

    /**
     * Up to [count] product recommendations from feed [feedId], returning only [fields].
     *
     * Named `products` rather than `recommendation` as of 3.0. The capability is unchanged — the
     * same `/feeds/{feedId}/data` call — and the contract picked one name for it across every SDK,
     * because a bridge cannot be thin while the same request is spelled two ways.
     *
     * Never widen [fields] by omission. [FeedFields.DEFAULT] exists because an unfielded request
     * returns every catalog column including raw ML embedding vectors: 222,919 bytes against 503
     * for the same 10 products.
     *
     * Returns null when the request fails. The feed answers only for a profile the platform has
     * already ingested, and it returns the same "USER … is not found" for a wrong feed id and a
     * wrong profile — so a null here means one of the two, not "the feed is broken".
     */
    @JvmOverloads
    suspend fun products(
        feedId: String,
        count: Int = 10,
        fields: List<String> = FeedFields.DEFAULT,
        productId: String? = null,
        userId: String? = null,
    ): JsonObject? = core.capture.products(feedId, count, fields, productId, userId)

    /**
     * The flag value for [key], or [defaultValue]. Reads `/flags/evaluate`, which records the
     * exposure; experiments and personalizations are read with [choose], never here (D20).
     *
     * Never throws (S11): a key outside `^[a-zA-Z0-9_-]+$`, a failed call, a value of another type
     * than [defaultValue] or an unknown flag all return [defaultValue]; [variationDetail] says which.
     * A null [defaultValue] accepts a value of any type. A served JSON `null`
     * returns [defaultValue]; `null` comes back only when [defaultValue] is `null`.
     */
    @JvmOverloads
    suspend fun variation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Any?,
    ): Any? = core.flags.detail(key, context, defaultValue).value

    /**
     * As above; `disableExposure = true` evaluates without recording an exposure, through
     * `/flags/all` with this one key, for a pre-render or prefetch read the person may never see.
     */
    @JvmOverloads
    suspend fun variation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Any?,
        disableExposure: Boolean,
    ): Any? = core.flags.detail(key, context, defaultValue, disableExposure).value

    /**
     * [variation] with the server's answer: reason, variationId, valueType, matched rule and variant,
     * or [FlagReason.ERROR] with an [FlagDetail.errorCode] (and a [FlagDetail.error] when the call
     * failed). [FlagReason.CACHED] is the last known value, served because the call failed.
     */
    @JvmOverloads
    suspend fun variationDetail(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Any?,
    ): FlagDetail = core.flags.detail(key, context, defaultValue)

    /** [variationDetail]; `disableExposure = true` evaluates without recording an exposure. */
    @JvmOverloads
    suspend fun variationDetail(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Any?,
        disableExposure: Boolean,
    ): FlagDetail = core.flags.detail(key, context, defaultValue, disableExposure)

    /**
     * Called with a [FlagError] each time a flag read returns its default because the call failed,
     * on the thread that made the read. A hook that throws is caught and logged. Null clears it.
     */
    var onFlagError: ((FlagError) -> Unit)?
        get() = core.flags.onFlagError
        set(value) {
            core.flags.onFlagError = value
        }

    /**
     * Every flag served to this person (`/flags/all`, which records nothing). Reading a served key's
     * value from the map records its exposure once per returned map (`/flags/expose`); `keys`,
     * `containsKey` and `size` record nothing, iterating `values` or `entries` records every key.
     * [FlagMap.peek] and [FlagMap.snapshot] read without recording; a caller using them must call
     * [FlagMap.expose] for each key it uses.
     */
    @JvmOverloads
    suspend fun allFlags(context: FlagContext = FlagContext()): FlagMap = core.flags.all(context)

    /** A boolean flag. A served value of another type is TYPE_MISMATCH and returns [defaultValue]. */
    @JvmOverloads
    suspend fun boolVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Boolean,
    ): Boolean = variation(key, context, defaultValue) as? Boolean ?: defaultValue

    /** [boolVariation]; `disableExposure = true` evaluates without recording an exposure. */
    @JvmOverloads
    suspend fun boolVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Boolean,
        disableExposure: Boolean,
    ): Boolean = variation(key, context, defaultValue, disableExposure) as? Boolean ?: defaultValue

    @JvmOverloads
    suspend fun stringVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: String,
    ): String = variation(key, context, defaultValue) as? String ?: defaultValue

    /** [stringVariation]; `disableExposure = true` evaluates without recording an exposure. */
    @JvmOverloads
    suspend fun stringVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: String,
        disableExposure: Boolean,
    ): String = variation(key, context, defaultValue, disableExposure) as? String ?: defaultValue

    /** A numeric flag. A Boolean is not a Number in Kotlin, so `true` cannot arrive as 1. */
    @JvmOverloads
    suspend fun numberVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Double,
    ): Double = (variation(key, context, defaultValue) as? Number)?.toDouble() ?: defaultValue

    /** [numberVariation]; `disableExposure = true` evaluates without recording an exposure. */
    @JvmOverloads
    suspend fun numberVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: Double,
        disableExposure: Boolean,
    ): Double = (variation(key, context, defaultValue, disableExposure) as? Number)?.toDouble() ?: defaultValue

    /**
     * A flag read as parsed JSON, typed by [defaultValue]'s JSON kind as the other SDKs type theirs:
     * an object or array default takes any JSON value (F30 #4), a boolean, string or number default
     * takes only that kind, and [JsonNull] takes anything. Otherwise [defaultValue], TYPE_MISMATCH.
     */
    @JvmOverloads
    suspend fun jsonVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: JsonElement,
    ): JsonElement = variation(key, context, defaultValue) as? JsonElement ?: defaultValue

    /** [jsonVariation]; `disableExposure = true` evaluates without recording an exposure. */
    @JvmOverloads
    suspend fun jsonVariation(
        key: String,
        context: FlagContext = FlagContext(),
        defaultValue: JsonElement,
        disableExposure: Boolean,
    ): JsonElement = variation(key, context, defaultValue, disableExposure) as? JsonElement ?: defaultValue

    /**
     * Experiments and personalizations (`POST /v1/choose`): the served [Choice]s for
     * [names] and/or [groups]. Every runtime failure (network, timeout after 2 s, a non-2xx, a reply
     * without `choices`) returns an empty list; a malformed name or group throws.
     *
     * Each returned choice is reported as an exposure (batched, `POST /v1/expose`), so leaving out
     * both [names] and [groups] exposes every API-channel experience this person is eligible for.
     * Pass `disableExposure = true` to read without reporting.
     */
    @JvmOverloads
    suspend fun choose(
        names: List<String>? = null,
        groups: List<String>? = null,
        context: FlagContext = FlagContext(),
        disableExposure: Boolean = false,
    ): List<Choice> =
        core.capture.choose(context, names, groups).also { served ->
            if (!disableExposure) core.flags.exposeChoices(context, served)
        }

    /** Excludes [view] from autocapture so its text is never recorded. Android-only. */
    fun doNotCaptureText(view: View) = core.capture.doNotCaptureText(view)

    /** Enables the SDK's diagnostic log output. Separate from event capture. */
    fun startLogging() = core.capture.enableLogging()

    /** Disables the SDK's diagnostic log output. */
    fun stopLogging() = core.capture.disableLogging()

    /** Whether diagnostic logging is on. */
    fun isLoggingEnabled(): Boolean = core.capture.isLoggingEnabled()

    override fun toString(): String = "IntemptInstance(name=$name)"
}

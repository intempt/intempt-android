@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.autocapture
import android.app.Application
import android.content.Context
import android.content.Intent
import com.intempt.core.autocapture.deepLink.DeepLinkTracker
import com.intempt.core.autocapture.installUpgradeTracker.InstallUpgradeTrackerComponent
import com.intempt.core.autocapture.lifecycleCallbacksTracker.LifecycleCallBacksComponent
import com.intempt.core.autocapture.sessionTracker.SessionTrackerComponent
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.services.StorageManagerService
import com.intempt.core.types.AutocaptureOptions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Two things that were one thing, now separated because the contract insists on it.
 *
 * **Automatic events** are lifecycle facts the SDK knows without instrumentation — a session
 * started, the app was updated, it went to the background. **Autocapture** hooks the host app's
 * view layer and emits an event per interaction.
 *
 * They used to start together, behind one `isAutoCaptureEnabled` flag, from `initialize()`. That
 * conflated two very different costs — a handful of events a day against one per tap — and it
 * meant an SDK instrumented a host app's UI because someone had merely initialised it.
 *
 * Now:
 *
 * - [startAutomaticEvents] runs at `initialize()`, honouring [AutomaticEventsOptions] whose
 *   defaults are sessions on, version changes off, app-state changes off.
 * - [startAutocapture] installs the view-layer hooks and is never called implicitly. It is
 *   idempotent, [stopAutocapture] uninstalls, and [isAutocaptureRunning] answers honestly.
 *
 * `ensureProfileId` stays on the automatic-events path rather than the autocapture path: the
 * profile id is needed by every event the SDK sends, so gating it behind UI instrumentation would
 * mean an app that only calls `track()` never mints one.
 */
// Constructor injection: one parameter per collaborator.
@Suppress("LongParameterList")
@Singleton
internal class AutoCaptureComponent
    @Inject
    constructor(
        val logger: LoggerManagerService,
        private val context: Context,
        private val storage: StorageManagerService,
        private val config: ConfigManagerService,
        private val session: SessionTrackerComponent,
        private val installUpgrade: InstallUpgradeTrackerComponent,
        private val lifecycleCallBacks: LifecycleCallBacksComponent,
        private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
        private val deepLinkTracker: DeepLinkTracker? = null,
    ) : BaseComponent(logger) {
        private val coroutineScope = CoroutineScope(SupervisorJob() + dispatcher)

        // Atomic rather than a plain Boolean: start() and stop() are public API and can be called
        // from any thread, and a double-register would install two sets of lifecycle callbacks and
        // emit every screen view twice. compareAndSet makes the register-once decision the same
        // operation as the flag write.
        private val autocaptureRunning = AtomicBoolean(false)

        val isAutocaptureRunning: Boolean get() = autocaptureRunning.get()

        /** Lifecycle facts, per [ConfigManagerService.automaticEventsOptions]. */
        fun startAutomaticEvents() {
            // Unconditional, and SYNCHRONOUS: every event the SDK sends carries a profileId, so
            // this cannot be gated behind any of the options below — and it cannot ride the
            // coroutine either, because initialize() returns as soon as this method does, and
            // the public contract is that getProfileId() answers from that moment. The session id
            // follows the same rule, and is minted even with sessions off: the switch only
            // suppresses the Session start event (INT-7446, CONTRACT-R2 S5). The hook goes in
            // before the mint so the Session start for this launch is enqueued ahead of any event.
            storage.ensureProfileId()
            val options = config.automaticEventsOptions
            if (options.sessions) {
                session.start()
            } else {
                logger.log("Automatic session events are off")
            }
            storage.ensureSession()

            // Synchronous, so it is in place before the launch activity is created, and separate
            // from autocapture: stopAutocapture() does not switch it off.
            if (config.deepLinks) {
                deepLinkTracker?.let {
                    (context.applicationContext as Application).registerActivityLifecycleCallbacks(it)
                }
            }

            coroutineScope.launch {
                // Unconditional. `versionChanges` still decides the version-change event inside,
                // but the same call registers the FCM device token, and push cannot depend on an
                // event-volume switch a host app turned off for billing reasons.
                installUpgrade.start(
                    versionChanges = options.versionChanges,
                    appStateChanges = options.appStateChanges,
                    installAttribution = config.installAttribution,
                    facebookAppId = config.facebookAppId,
                )
            }
        }

        /** An install referrer that waited for opt-in. */
        fun readPendingReferrer() {
            if (!config.installAttribution) return
            coroutineScope.launch { installUpgrade.readPendingReferrer(config.facebookAppId) }
        }

        fun handleDeepLink(intent: Intent?): Boolean = deepLinkTracker?.handle(intent) ?: false

        /**
         * FCM rotated the device token; re-register it. Called by `:push` through [com.intempt.core.Intempt].
         */
        fun registerPushToken() {
            coroutineScope.launch { installUpgrade.registerPushToken() }
        }

        /** The token again after logOut()/reset()/optIn(), marked `reason: "token"` (INT-5964). */
        fun reRegisterPushToken() {
            coroutineScope.launch { installUpgrade.reRegisterPushToken() }
        }

        /**
         * Installs the view-layer hooks. Idempotent; returns false when they were already on.
         *
         * Never called from `initialize()`. That is the contractual half of this change: an SDK
         * may not instrument a host app's UI as a side effect of being initialised.
         */
        fun startAutocapture(options: AutocaptureOptions? = null): Boolean {
            options?.let { config.autocaptureOptions = it }

            if (!autocaptureRunning.compareAndSet(false, true)) {
                logger.log("Autocapture is already running; ignoring this start()")
                return false
            }

            registerGlobalActivityLifecycleCallbacks()
            logger.log("Autocapture started with ${config.autocaptureOptions}")
            return true
        }

        /** Uninstalls the view-layer hooks. Idempotent; returns false when they were already off. */
        fun stopAutocapture(): Boolean {
            if (!autocaptureRunning.compareAndSet(true, false)) {
                logger.log("Autocapture is not running; ignoring this stop()")
                return false
            }

            (context.applicationContext as Application)
                .unregisterActivityLifecycleCallbacks(lifecycleCallBacks)
            logger.log("Autocapture stopped")
            return true
        }

        private fun registerGlobalActivityLifecycleCallbacks() {
            val application = context.applicationContext as Application
            application.registerActivityLifecycleCallbacks(lifecycleCallBacks)
        }
    }

@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.autocapture.installUpgradeTracker

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.intempt.core.autocapture.BaseComponent
import com.intempt.core.internal.PushBridge
import com.intempt.core.types.AppVisibilityState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class InstallUpgradeTrackerComponent
    @Inject
    constructor(
        private val srv: InstallUpgradeTrackerService,
        private val dispatcher: CoroutineDispatcher = Dispatchers.Main,
        private val reader: InstallReferrerReader? = null,
    ) : BaseComponent(srv.logger) {
        // Startup and optIn() can both want the pending referrer; it is sent once.
        private val referrerLock = Mutex()

        /**
         * Each half behind its own switch.
         *
         * These were one `start()` that always did both, so an app that wanted install/upgrade
         * events also got an Application Opened and an Application Backgrounded on every single
         * transition — the highest-volume automatic event the SDK has, emitted by a call that
         * never mentioned it. The contract separates them and defaults both to off.
         *
         * **[registerInstallUpgradeTracking] is not one of those halves and is no longer gated.**
         * It carries two unrelated things: the version-change *event*, which [versionChanges]
         * still decides, and the FCM device token, which nothing may decide. The token reaches
         * the platform through this path and no other, so gating it behind an event-volume switch
         * meant a host app that followed the README obtained a token from Firebase and never
         * registered it — no error, no log, and push silently never arrived.
         */
        suspend fun start(
            versionChanges: Boolean,
            appStateChanges: Boolean,
            installAttribution: Boolean = false,
            facebookAppId: String? = null,
        ) {
            if (appStateChanges) registerVisibilityTracking()
            registerInstallUpgradeTracking(versionChanges, installAttribution, facebookAppId)
        }

        /**
         * Sends an install referrer that was not read at first launch (opted out then), marked
         * `reason: "referrer"`. A no-op when nothing is pending.
         */
        suspend fun readPendingReferrer(facebookAppId: String?) =
            withContext(dispatcher) {
                referrerLock.withLock {
                    val read = readReferrer(facebookAppId)
                    val referrer = read?.referrer?.takeUnless { it.isEmpty }
                    val accepted =
                        referrer != null && srv.logAndDispatch("Install referrer", REASON_REFERRER, referrer)
                    settleReferrer(read, accepted)
                }
            }

        /**
         * FCM rotated the device token; announce the new one without waiting for a version change.
         *
         * Called by `:push` through `Intempt.registerPushToken()`. The previous rotation handler
         * emitted `track("App install/upgrade", {deviceToken})`, which is not a shape the platform
         * reads: a push destination resolves its token from the profile attribute
         * `fcm_token`, and only the install/upgrade event writes that attribute.
         */
        suspend fun registerPushToken() = announcePushToken(installReason = null)

        /**
         * Announces the FCM token again after logOut()/reset() rotated the profile, or after
         * optIn(), with `data.reason` = `"token"` (INT-5964).
         *
         * It is the "App install/upgrade" event, the only one that writes `fcm_token`,
         * but no install or upgrade happened. Without a reason it was indistinguishable from one,
         * so a journey that followed the documented filter (exclude events where `reason` is set)
         * still fired on every logout, for the new anonymous profile.
         */
        suspend fun reRegisterPushToken() = announcePushToken(installReason = REASON_TOKEN)

        private suspend fun announcePushToken(installReason: String?) =
            withContext(dispatcher) {
                val token = newPushToken()
                if (token != null) {
                    dispatchCarrying(token, "Push token registration", installReason)
                } else {
                    srv.logger.log("No push token to register, or it is already registered")
                }
            }

        private suspend fun registerVisibilityTracking() =
            withContext(dispatcher) {
                val lifecycleObserver =
                    object : DefaultLifecycleObserver {
                        override fun onStart(owner: LifecycleOwner) {
                            super.onStart(owner)
                            srv.handleVisibilityState(AppVisibilityState.Foreground)
                        }

                        override fun onStop(owner: LifecycleOwner) {
                            super.onStop(owner)
                            srv.handleVisibilityState(AppVisibilityState.Background)
                        }
                    }

                ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
            }

        private suspend fun registerInstallUpgradeTracking(
            versionChanges: Boolean,
            installAttribution: Boolean,
            facebookAppId: String?,
        ) = withContext(dispatcher) {
            referrerLock.withLock {
                val currentVersionCode = srv.getConsumerAppVersionCode()
                val storedVersionCode = srv.getStoredVersionCode()
                val invalidCode = -1L

                // Before the version code is stored below: it is part of the first-install test.
                val firstLaunch = installAttribution && markInstall(storedVersionCode == invalidCode)
                val read = if (installAttribution) readReferrer(facebookAppId) else null
                val referrer = read?.referrer?.takeUnless { it.isEmpty }

                // Read before the version branch, and never gated: this event is the only thing
                // that puts `fcm_token` on the wire.
                val newToken = newPushToken()

                val versionReason =
                    if (versionChanges) versionReason(storedVersionCode, currentVersionCode) else null

                // One event, not two. The install/upgrade event already carries the token and the
                // referrer, so when several reasons hold at once a second dispatch adds nothing.
                val reason =
                    versionReason
                        ?: "Push token registration".takeIf { newToken != null }
                        ?: "Install referrer".takeIf { firstLaunch || referrer != null }

                var accepted = false
                if (reason != null) {
                    // A referrer that arrives after the first launch is not an install.
                    val isLate = referrer != null && !firstLaunch && versionReason == null
                    val installReason = REASON_REFERRER.takeIf { isLate }
                    accepted = dispatchCarrying(newToken, reason, installReason, referrer)
                } else {
                    srv.logger.log("No Install/Upgrade event. Current version: $currentVersionCode")
                }

                settleReferrer(read, accepted)

                // Only when the version-change half actually ran. With [versionChanges] off the
                // stored code stays -1, so turning the flag on later still reports the install
                // rather than finding it silently consumed by a launch that never emitted it.
                if (versionChanges) srv.storeVersionCode(currentVersionCode)
            }
        }

        /** Why the version-change half sends an event, or null when the version did not change. */
        private fun versionReason(
            stored: Long,
            current: Long,
        ): String? =
            when {
                stored == -1L -> "App Install detected"
                stored < current -> "App Upgrade detected from version $stored to $current"
                else -> null
            }

        /**
         * Closes the pending state once Play has answered and any referrer was accepted. While Play
         * has not, an accepted Meta referrer is noted so that only Play is asked again.
         */
        private fun settleReferrer(
            read: InstallReferrerResult?,
            accepted: Boolean,
        ) {
            if (read == null) return
            if (read.complete && (read.referrer.isEmpty || accepted)) {
                srv.storeReferrerState(REFERRER_DONE)
            } else if (accepted && read.referrer.hasMeta) {
                srv.storeReferrerState(REFERRER_META_SENT)
            }
        }

        /**
         * Decides once per install whether it has a referrer to read. True on the launch that
         * found a fresh install. Local state only, so it runs while opted out too.
         */
        private fun markInstall(noStoredVersion: Boolean): Boolean {
            if (srv.getReferrerState() != null) return false
            val fresh = noStoredVersion && srv.isFreshInstall()
            srv.storeReferrerState(if (fresh) REFERRER_PENDING else REFERRER_DONE)
            return fresh
        }

        /** Null when nothing is pending or the user is opted out. */
        private suspend fun readReferrer(facebookAppId: String?): InstallReferrerResult? {
            val state = srv.getReferrerState()
            val pending = state == REFERRER_PENDING || state == REFERRER_META_SENT
            if (!pending || !srv.isOptedIn()) return null
            return reader?.read(facebookAppId.takeIf { state == REFERRER_PENDING })
        }

        /**
         * The current FCM token when it has not been announced yet; null when `:push` is absent,
         * Firebase is unconfigured, or this exact token was already announced.
         */
        private suspend fun newPushToken(): String? {
            val token = PushBridge.registerTokenIfPresent()
            if (token.isNullOrBlank() || token == srv.getStoredPushToken()) return null
            return token
        }

        /**
         * Dispatches the install/upgrade event and, when it carries a new [token], records that
         * token as announced, but only if the event was accepted (INT-5964).
         *
         * It used to be recorded before the dispatch regardless, and the dispatch drops everything
         * while the user is opted out. The token counted as announced although it never left, so
         * after opting back in it was skipped as a duplicate until FCM happened to rotate it, and
         * push could not reach the device. Recording right after the synchronous accept, still
         * ahead of the async build, keeps what the old order bought: no duplicate registration on
         * the next launch while the handler has yet to run. A token lost between here and the
         * durable queue still waits for the next rotation.
         */
        private fun dispatchCarrying(
            token: String?,
            reason: String,
            installReason: String? = null,
            referrer: InstallReferrer? = null,
        ): Boolean {
            val accepted =
                if (referrer == null) {
                    srv.logAndDispatch(reason, installReason)
                } else {
                    srv.logAndDispatch(reason, installReason, referrer)
                }
            if (accepted && token != null) srv.storePushToken(token)
            return accepted
        }
    }

/** `data.reason` on a token re-registration that is not an install or upgrade. */
private const val REASON_TOKEN = "token"

/** `data.reason` on an install referrer that could not be sent at first launch. */
private const val REASON_REFERRER = "referrer"

private const val REFERRER_PENDING = "pending"
private const val REFERRER_DONE = "done"
private const val REFERRER_META_SENT = "meta-sent"

@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.autocapture.installUpgradeTracker

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.services.StorageManagerService
import com.intempt.core.services.UtilsService
import com.intempt.core.services.eventPool.EventPoolManagerService
import com.intempt.core.types.AppVisibilityState
import com.intempt.core.types.Constants
import com.intempt.core.types.DispatchEventProps
import com.intempt.core.types.StorageKeys
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class InstallUpgradeTrackerService
    @Inject
    constructor(
        private val context: Context,
        private val eventSrv: EventPoolManagerService,
        private val storage: StorageManagerService,
        val logger: LoggerManagerService,
        private val utils: UtilsService,
    ) {
        fun handleVisibilityState(state: AppVisibilityState) {
            storage.setStorageItem(
                prefs = StorageKeys.AppPrefs.key,
                key = StorageKeys.AppVisibilityState.key,
                value = state.key,
            ) { key, value ->
                putString(key, value)
            }
        }

        fun getStoredVersionCode(): Long {
            val fallbackVersion = -1L
            val versionCode =
                storage.getStorageItem(
                    prefs = StorageKeys.AppPrefs.key,
                    key = StorageKeys.PreviousVersionCode.key,
                ) { key, fallBack ->
                    getLong(key, fallBack ?: fallbackVersion)
                } ?: fallbackVersion

            logger.log("InstallUpgradeTrackerService | Received version code: $versionCode")
            return versionCode
        }

        fun storeVersionCode(versionCode: Long) {
            logger.log("InstallUpgradeTrackerService | Store version code: $versionCode")

            storage.setStorageItem(
                prefs = StorageKeys.AppPrefs.key,
                key = StorageKeys.PreviousVersionCode.key,
                value = versionCode,
            ) { key, value ->
                putLong(key, value)
            }
        }

        /** Null until install attribution first looked at this install. */
        fun getReferrerState(): String? =
            storage.getStorageItem(
                prefs = StorageKeys.AppPrefs.key,
                key = StorageKeys.InstallReferrerState.key,
            ) { key, fallBack ->
                getString(key, fallBack)
            }

        fun storeReferrerState(state: String) {
            storage.setStorageItem(
                prefs = StorageKeys.AppPrefs.key,
                key = StorageKeys.InstallReferrerState.key,
                value = state,
            ) { key, value ->
                putString(key, value)
            }
        }

        /** Installed and never updated, so the SDK did not arrive in an app update. */
        fun isFreshInstall(): Boolean =
            runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                info.firstInstallTime == info.lastUpdateTime
            }.getOrDefault(false)

        fun isOptedIn(): Boolean = eventSrv.isOptedIn

        /** The FCM token this install last announced, or null when it never has. */
        fun getStoredPushToken(): String? =
            storage.getStorageItem(
                prefs = StorageKeys.AppPrefs.key,
                key = StorageKeys.LastRegisteredPushToken.key,
            ) { key, fallBack ->
                getString(key, fallBack)
            }

        fun storePushToken(token: String) {
            logger.log("InstallUpgradeTrackerService | Store push token")

            storage.setStorageItem(
                prefs = StorageKeys.AppPrefs.key,
                key = StorageKeys.LastRegisteredPushToken.key,
                value = token,
            ) { key, value ->
                putString(key, value)
            }
        }

        fun getConsumerAppVersionCode(): Long {
            return try {
                val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                // PackageInfoCompat, not packageInfo.longVersionCode: the latter is API 28 and
                // lint caught it. The compat helper returns the same Long and falls back to the
                // deprecated Int versionCode below 28.
                val code = PackageInfoCompat.getLongVersionCode(packageInfo)
                logger.log("InstallUpgradeTrackerService | Consumer App packageInfo code: $code")
                return code
            } catch (e: Exception) {
                logger.error("InstallUpgradeTrackerService | Error getting consumer app version code: ${e.message}")
                -1
            }
        }

        /**
         * Returns whether the event was accepted; false when opted out or the dispatch threw.
         * [installReason] becomes `data.reason`; null for a real install, upgrade or FCM rotation.
         */
        fun logAndDispatch(
            logMessage: String,
            installReason: String?,
        ): Boolean = logAndDispatch(logMessage, installReason, null)

        fun logAndDispatch(
            logMessage: String,
            installReason: String?,
            referrer: InstallReferrer?,
        ): Boolean {
            val errorMessage = "AutoCapture | InstallUpgradeTracker Error handling"
            return utils.withTryCatch(errorMessage) {
                logger.log("InstallUpgradeTrackerComponent | $logMessage")
                eventSrv.dispatchEvent(
                    DispatchEventProps(
                        eventName = Constants.InstallUpgrade.EVENT_NAME,
                        entityName = Constants.InstallUpgrade.ENTITY_NAME,
                        type = Constants.InstallUpgrade.EVENT_TYPE,
                        context = context,
                        installReason = installReason,
                        installReferrer = referrer,
                    ),
                    "InstallUpgradeTrackerService",
                )
            } ?: false
        }
    }

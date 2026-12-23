@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.services

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.telephony.TelephonyManager
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.DatePicker
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RatingBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.TimePicker
import android.widget.ToggleButton
import androidx.core.content.pm.PackageInfoCompat
import com.intempt.core.R
import com.intempt.core.autocapture.installUpgradeTracker.InstallReferrer
import com.intempt.core.eventModels.BaseIntemptEvent
import com.intempt.core.eventModels.ConsentEvent
import com.intempt.core.eventModels.DeepLinkEvent
import com.intempt.core.eventModels.FragmentTransitionEvent
import com.intempt.core.eventModels.GroupEvent
import com.intempt.core.eventModels.IdentifyEvent
import com.intempt.core.eventModels.InstallOrUpgradeEvent
import com.intempt.core.eventModels.ProductEvent
import com.intempt.core.eventModels.RecordEvent
import com.intempt.core.eventModels.ScreenViewEvent
import com.intempt.core.eventModels.SessionEvent
import com.intempt.core.eventModels.SessionUserAttributes
import com.intempt.core.eventModels.TrackEvent
import com.intempt.core.eventModels.UiElementEvent
import com.intempt.core.types.AppVisibilityState
import com.intempt.core.types.FlagContext
import com.intempt.core.types.IdTypeKeys
import com.intempt.core.types.IntemptEventProvider
import com.intempt.core.types.IntemptValue
import com.intempt.core.types.Product
import com.intempt.core.types.StorageKeys
import com.intempt.core.types.buildChooseBody
import com.intempt.core.types.withGroups
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal open class IntemptEventManagerService
    @Inject
    constructor(
        private val context: Context,
        private val storage: StorageManagerService,
        private val utils: UtilsService,
        private val config: ConfigManagerService,
    ) {
        fun generateSessionEventPayload(sessionStartEventName: String): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
            val appName = context.applicationInfo?.loadLabel(context.packageManager).toString()
            val appVersion = context.packageManager?.getPackageInfo(context.packageName, 0)?.versionName.toString()
            val appIdentifier = context.packageName

            return arrayOf(
                SessionEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    sessionStartEventName = sessionStartEventName,
                    deviceName = deviceName,
                    appName = appName,
                    appVersion = appVersion,
                    appIdentifier = appIdentifier,
                    userAttributes =
                        SessionUserAttributes(
                            deviceType = getDeviceType(),
                            carrier = getDeviceCarrier(),
                            platform = getDevicePlatform(),
                        ),
                ),
            )
        }

        fun generateProductEventPayload(products: List<Product>): Array<IntemptEventProvider> {
            return products.map { product ->
                val eventProps = getBaseEventProps()
                ProductEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    productId = product.productId,
                    quantity = product.quantity,
                )
            }.toTypedArray()
        }

        fun generateFragmentTransitionEventPayload(): Array<IntemptEventProvider>? {
            return utils.withTryCatch("Error during generating Fragment Transition payload") {
                val eventProps = getBaseEventProps()

                val visibleFragment = storage.getFragmentName("visibleFragment") ?: ""
                val addedFragment = storage.getFragmentName("addedFragment") ?: ""
                val removedFragment = storage.getFragmentName("removedFragment") ?: ""

                arrayOf(
                    FragmentTransitionEvent(
                        eventId = eventProps.eventId,
                        sessionId = eventProps.sessionId,
                        pageId = eventProps.pageId,
                        profileId = eventProps.profileId,
                        visibleFragment = visibleFragment,
                        addedFragment = addedFragment,
                        removedFragment = removedFragment,
                    ),
                )
            }
        }

        fun generateScreenViewEventPayload(
            activity: Activity,
            entityName: String,
        ): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            val activityName = activity.localClassName
            val fullActivity = activity.javaClass.name ?: ""
            val screenName = activity.javaClass.name ?: ""
            var timeOnScreen: Long? = null

            if (entityName == "screenLeave") {
                timeOnScreen = (System.currentTimeMillis() - storage.getPageTime()) / 1000
            }
            return arrayOf(
                ScreenViewEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    activity = activityName,
                    fullActivity = fullActivity,
                    screenName = screenName,
                    timeOnScreen = timeOnScreen,
                ),
            )
        }

        /**
         * @param targetIdOverride a `targetId` resolved somewhere the View tree cannot see — today
         * the Compose `testTag` under the touch point, resolved by `TouchTrackerService` because
         * `AndroidComposeView` is one opaque View with `NO_ID` and this method would otherwise
         * report `"unknown"` for every tap in a Compose screen. Only `targetId` changes; every
         * other field, `fullTargetId` included, is still derived from the View. Blank is ignored.
         */
        open fun generateUiElementEventPayload(
            view: View?,
            targetIdOverride: String? = null,
        ): Array<IntemptEventProvider>? {
            return utils.withTryCatch("Error during generating UI payload") {
                val eventProps = getBaseEventProps()
                val targetElement = view?.javaClass?.simpleName ?: ""
                val hierarchy = getViewHierarchy(view)
                val targetText = getViewTextValue(view)
                val targetValue = getViewValue(view)
                val targetClass = view?.javaClass?.name ?: ""
                val override = targetIdOverride?.takeIf { it.isNotBlank() }
                val targetId =
                    if (override != null) {
                        override
                    } else if (view?.id != View.NO_ID) {
                        try {
                            view?.resources?.getResourceEntryName(view.id)
                                ?: ""
                        } catch (e: Resources.NotFoundException) {
                            "unknown"
                        }
                    } else {
                        "unknown"
                    }

                val fullTargetId =
                    if (view?.id != View.NO_ID) {
                        try {
                            view?.resources?.getResourceName(view.id)
                                ?: ""
                        } catch (e: Resources.NotFoundException) {
                            "unknown"
                        }
                    } else {
                        "unknown"
                    }

                arrayOf(
                    UiElementEvent(
                        eventId = eventProps.eventId,
                        sessionId = eventProps.sessionId,
                        pageId = eventProps.pageId,
                        profileId = eventProps.profileId,
                        targetElement = targetElement,
                        hierarchy = hierarchy ?: "",
                        targetText = targetText ?: "",
                        targetValue = targetValue ?: "",
                        targetClass = targetClass,
                        targetId = targetId,
                        fullTargetId = fullTargetId,
                    ),
                )
            }
        }

        fun generateInstallUpgradeEventPayload(token: String): Array<IntemptEventProvider> =
            generateInstallUpgradeEventPayload(token = token, reason = null, snapshot = snapshotInstallUpgradeState())

        /**
         * Everything the install/upgrade event reads from storage, taken at one instant: the
         * profileId it is stamped with, the session and page, and the stored version, build type
         * and visibility. Cheap (cached storage reads), so it is safe on the caller's thread.
         *
         * Split from the payload build for the push-token release on logOut()/reset() (INT-5964):
         * the rotation that follows wipes or replaces every one of these, so they must be read
         * before it, while the PackageManager and `BuildConfig` lookups can run later on a
         * background thread.
         */
        fun snapshotInstallUpgradeState(): InstallUpgradeSnapshot =
            InstallUpgradeSnapshot(
                base = getBaseEventProps(),
                previousVersionCode = storage.getStoredVersionCode(),
                previousBuildType = storage.getStoredBuildType(),
                appVisibilityState = storage.getAppVisibilityState(),
            )

        /**
         * Builds the event from [snapshot] plus the app's current version code and build type,
         * which take a PackageManager call and a reflective `BuildConfig` lookup: keep this off the
         * main thread.
         *
         * @param reason set only when the event is not an install or upgrade (`logout`/`reset` on
         * the push-token release, `token` on the re-registration after it); goes into
         * `data.reason`, absent when null.
         */
        fun generateInstallUpgradeEventPayload(
            token: String,
            reason: String?,
            snapshot: InstallUpgradeSnapshot,
        ): Array<IntemptEventProvider> = generateInstallUpgradeEventPayload(token, reason, snapshot, null)

        fun generateInstallUpgradeEventPayload(
            token: String,
            reason: String?,
            snapshot: InstallUpgradeSnapshot,
            referrer: InstallReferrer?,
        ): Array<IntemptEventProvider> {
            // A late referrer event must not clear a registered token with "": send that one, or none.
            val sentToken =
                if (token.isEmpty() && reason == "referrer") {
                    storage.getStorageItem(
                        prefs = StorageKeys.AppPrefs.key,
                        key = StorageKeys.LastRegisteredPushToken.key,
                    ) { key, fallBack -> getString(key, fallBack) }
                } else {
                    token
                }
            val eventProps = snapshot.base

            val currentVersionCode: Long = getCurrentVersionCode()
            val previousVersionCode: Long = snapshot.previousVersionCode
            val previousBuildType: String = snapshot.previousBuildType
            val currentBuildType: String = getConsumerAppBuildType() ?: ""
            val appVisibilityState: AppVisibilityState = snapshot.appVisibilityState
            val isUpgrade = currentVersionCode != previousVersionCode || currentBuildType != previousBuildType

            return arrayOf(
                InstallOrUpgradeEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    currentVersionCode = currentVersionCode,
                    previousVersionCode = previousVersionCode,
                    previousBuildType = previousBuildType,
                    currentBuildType = currentBuildType,
                    appVisibilityState = appVisibilityState,
                    isUpgrade = isUpgrade,
                    token = sentToken,
                    reason = reason,
                    referrer = referrer,
                ),
            )
        }

        /** [data] is already reduced to the allow-listed fields by the deep link tracker. */
        fun generateDeepLinkPayload(data: Map<String, String>): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            return arrayOf(
                DeepLinkEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    data = data,
                ),
            )
        }

        fun generateIdentifyEventPayload(
            userId: String,
            userAttributes: Map<String, IntemptValue>? = null,
            data: Map<String, IntemptValue>? = null,
        ): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            return arrayOf(
                IdentifyEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    userId = userId,
                    userAttributes = userAttributes,
                    data = data,
                ),
            )
        }

        fun generateGroupEventPayload(
            accountId: String,
            accountAttributes: Map<String, IntemptValue>? = null,
        ): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            return arrayOf(
                GroupEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    accountId = accountId,
                    accountAttributes = accountAttributes,
                ),
            )
        }

        /**
         * The choose-api request body.
         *
         * The shape decisions live in [buildChooseBody] in `types/Flags.kt`, which has no Android
         * dependency and is therefore inside the `:mutation` gate. This method's only job is
         * gathering the values: the profile id the SDK already holds unless the caller supplied
         * one, and the user id if there is one.
         *
         * On [FlagContext.userId], see the warning on that property: supplying it changes the
         * identifier the service derives assignment on. It is passed through because the shared
         * request body carries it, not because it is safe to toggle.
         *
         * The session id is the one every tracked event already carries (`getBaseEventProps`),
         * so a choose call and the events around it agree on which session they belong to.
         */
        fun generateChooseBody(
            context: FlagContext,
            names: List<String>?,
            groups: List<String>? = null,
        ): Map<String, Any?> =
            withGroups(
                buildChooseBody(
                    profileId = context.profileId ?: storage.getProfileId(),
                    userId = context.userId,
                    names = names,
                    sessionId = storage.getSessionId(),
                ),
                groups,
            )

        fun generateRecommendationBody(
            quantity: Int,
            fields: List<String>,
            productId: String?,
            userId: String?,
        ): Map<String, Any?> {
            val map = mutableMapOf<String, Any>()

            if (userId.isNullOrBlank()) {
                map["id"] = storage.getProfileId()
                map["type"] = "profile"
            } else {
                map["id"] = userId
                map["type"] = "user"
            }
            map["limit"] = quantity
            map["fields"] = fields
            productId?.let {
                map["productId"] = it
            }

            return map
        }

        fun generateTrackEventPayload(data: Map<String, IntemptValue>): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            return arrayOf(
                TrackEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    data = data,
                ),
            )
        }

        fun generateRecordEventPayload(
            accountId: String? = null,
            userId: String? = null,
            accountAttributes: Map<String, IntemptValue>? = null,
            userAttributes: Map<String, IntemptValue>? = null,
            data: Map<String, IntemptValue>? = null,
        ): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()

            return arrayOf(
                RecordEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    accountId = accountId,
                    userId = userId,
                    accountAttributes = accountAttributes,
                    userAttributes = userAttributes,
                    data = data,
                ),
            )
        }

        fun generateConsentEventPayload(
            action: String,
            email: String? = null,
            message: String? = null,
            category: String? = null,
            validUntil: Long,
            userId: String? = null,
        ): Array<IntemptEventProvider> {
            val eventProps = getBaseEventProps()
            return arrayOf(
                ConsentEvent(
                    eventId = eventProps.eventId,
                    sessionId = eventProps.sessionId,
                    pageId = eventProps.pageId,
                    profileId = eventProps.profileId,
                    action = action,
                    email = email,
                    message = message,
                    category = category,
                    validUntil = validUntil,
                    userId = userId,
                ),
            )
        }

        private fun getDeviceType(): String {
            return when (context.resources.configuration.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK) {
                Configuration.SCREENLAYOUT_SIZE_SMALL, Configuration.SCREENLAYOUT_SIZE_NORMAL -> "Phone"
                Configuration.SCREENLAYOUT_SIZE_LARGE, Configuration.SCREENLAYOUT_SIZE_XLARGE -> "Tablet"
                else -> "Unknown"
            }
        }

        private fun getDeviceCarrier(): String {
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            return telephonyManager.networkOperatorName?.toString() ?: ""
        }

        private fun getDevicePlatform(): String {
            return "Android ${android.os.Build.VERSION.RELEASE}"
        }

        private fun getBaseEventProps(): BaseIntemptEvent {
            storage.ensureSession()
            return BaseIntemptEvent(
                eventId = utils.generateId(IdTypeKeys.EventId.key),
                sessionId = storage.getSessionId(),
                pageId = storage.getPageId(),
                profileId = storage.getProfileId(),
            )
        }

        private fun getViewHierarchy(view: View?): String? {
            if (view == null) return ""

            return utils.withTryCatch("Error getting view hierarchy") {
                val hierarchyList = mutableListOf<String>()
                var currentView: View? = view
                while (currentView != null) {
                    hierarchyList.add(currentView.javaClass.simpleName)
                    currentView = currentView.parent as? View
                }
                hierarchyList.reversed().joinToString(" -> ")
            }
        }

        /**
         * True for password inputs, whose contents must never leave the device.
         *
         * Mirrors ChangeTrackerService.isSensitiveInput. Both sites need it: ChangeTracker
         * decides what to compare for change detection, this decides what to send.
         */
        private fun isSensitiveInput(view: View): Boolean {
            val edit = view as? EditText ?: return false
            val variation = edit.inputType and InputType.TYPE_MASK_VARIATION
            val cls = edit.inputType and InputType.TYPE_MASK_CLASS
            return when {
                cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_PASSWORD -> true
                cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> true
                cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> true
                cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD -> true
                else -> false
            }
        }

        private fun getViewTextValue(view: View?): String? {
            if (view == null) return ""
            return utils.withTryCatch("Error getting text from view") {
                val text = (view as? TextView)?.text?.toString()
                val disabledText = "*****"
                val isTextCaptureDisabled = view.getTag(R.id.intemptDoNotCapture) as? Boolean == true

                // A password field is masked unconditionally — not merely when the host app
                // remembered to tag it, and not merely when text capture is switched off.
                // This is the site that builds the event payload, so without the check here a
                // credential still reaches the wire even with ChangeTracker masking in place.
                val masked = isTextCaptureDisabled || !config.isTextCaptureEnabled || isSensitiveInput(view)
                if (masked || view is EditText) {
                    disabledText
                } else {
                    text ?: ""
                }
            }
        }

        private fun getViewValue(view: View?): String? {
            if (view == null) return ""
            val disabledText = "*****"
            val isTextCaptureDisabled = view.getTag(R.id.intemptDoNotCapture) as? Boolean == true

            // isSensitiveInput belongs here too, and its absence was a live credential leak.
            // getViewText (above) feeds `targetText` and getViewValue feeds `targetValue`;
            // both land in the same UiElementEvent. Masking only the first produced an event
            // reading targetText "*****" next to targetValue "hunter2SECRET" — the masking
            // looked correct in the payload while the password sat beside it in clear text.
            //
            // Caught on an API 24 emulator by typing into the sample app's password field
            // and reading the row back out of the on-device queue. No unit test saw it,
            // because none of them render a real EditText.
            val masked = isTextCaptureDisabled || !config.isTextCaptureEnabled || isSensitiveInput(view)
            return if (masked || view is EditText) {
                disabledText
            } else {
                utils.withTryCatch("Error getting value from view") {
                    when (view) {
                        is CheckBox,
                        is RadioButton,
                        is ToggleButton,
                        is CompoundButton,
                        -> (view as CompoundButton).isChecked.toString()
                        is SeekBar -> view.progress.toString()
                        is Spinner -> view.selectedItem?.toString() ?: ""
                        is EditText -> view.text.toString()
                        is DatePicker -> "${view.month}-${view.dayOfMonth}-${view.year}"
                        is RatingBar -> view.rating.toString()
                        // getHour/getMinute are API 23, which is now minSdk, so no guard is needed.
                        is TimePicker -> String.format(Locale.US, "%02d:%02d", view.hour, view.minute)
                        is ListView -> view.selectedItem?.toString() ?: ""
                        else -> ""
                    }
                }
            }
        }

        private fun getCurrentVersionCode(): Long {
            // PackageInfoCompat, not .longVersionCode: the latter is API 28.
            return PackageInfoCompat.getLongVersionCode(
                context.packageManager.getPackageInfo(context.packageName, 0),
            )
        }

        private fun getConsumerAppBuildType(): String? {
            return try {
                val buildConfigClass = Class.forName("${context.packageName}.BuildConfig")
                val buildTypeField = buildConfigClass.getField("BUILD_TYPE")
                buildTypeField.get(null) as String
            } catch (e: Exception) {
                null
            }
        }
    }

/** See [IntemptEventManagerService.snapshotInstallUpgradeState]. */
internal class InstallUpgradeSnapshot(
    val base: BaseIntemptEvent,
    val previousVersionCode: Long,
    val previousBuildType: String,
    val appVisibilityState: AppVisibilityState,
)

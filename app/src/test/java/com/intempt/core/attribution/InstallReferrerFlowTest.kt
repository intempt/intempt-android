@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.attribution

import android.content.Context
import com.intempt.core.autocapture.installUpgradeTracker.InstallReferrer
import com.intempt.core.autocapture.installUpgradeTracker.InstallReferrerReader
import com.intempt.core.autocapture.installUpgradeTracker.InstallReferrerResult
import com.intempt.core.autocapture.installUpgradeTracker.InstallUpgradeTrackerComponent
import com.intempt.core.autocapture.installUpgradeTracker.InstallUpgradeTrackerService
import com.intempt.core.queue.DeliveryMessages
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.HttpManagerService
import com.intempt.core.services.IntemptEventManagerService
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.services.StorageManagerService
import com.intempt.core.services.UtilsService
import com.intempt.core.services.eventPool.EventPoolManagerService
import com.intempt.push.PushModuleEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Install referrer: read once per install, sent raw on the install event. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class InstallReferrerFlowTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var config: ConfigManagerService
    private lateinit var storage: StorageManagerService
    private lateinit var delivery: DeliveryMessages
    private lateinit var srv: InstallUpgradeTrackerService
    private val reader = FakeReader()

    private class FakeReader : InstallReferrerReader {
        var reads = 0
        var result = InstallReferrerResult(InstallReferrer(playReferrer = REFERRER, clickSeconds = 10L), true)

        var appId: String? = null

        override suspend fun read(facebookAppId: String?): InstallReferrerResult {
            appId = facebookAppId
            reads++
            return result
        }
    }

    private companion object {
        const val REFERRER = "gclid=abcdefghij123"
        const val WAIT_MS = 5_000L
        const val SETTLE_MS = 200L
    }

    @Before
    fun setUp() {
        PushModuleEntryPoint.token = ""
        installedAt(first = 1_000L, updated = 1_000L)
        config = ConfigManagerService(context)
        val logger = LoggerManagerService(config)
        val utils = UtilsService(logger)
        storage = StorageManagerService(context, utils, Dispatchers.Unconfined)
        storage.ensureProfileId()
        delivery = mock()
        val eventPool =
            EventPoolManagerService(
                config,
                logger,
                HttpManagerService(config, logger),
                IntemptEventManagerService(context, storage, utils, config),
                delivery,
                dispatcher = Dispatchers.Unconfined,
            )
        srv = InstallUpgradeTrackerService(context, eventPool, storage, logger, utils)
    }

    private fun installedAt(
        first: Long,
        updated: Long,
    ) {
        val info = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName)
        info.firstInstallTime = first
        info.lastUpdateTime = updated
    }

    /** A new component per call: one process launch. */
    private fun component(): InstallUpgradeTrackerComponent {
        return InstallUpgradeTrackerComponent(srv = srv, dispatcher = UnconfinedTestDispatcher(), reader = reader)
    }

    private suspend fun launchApp(attribution: Boolean = true) {
        component().start(
            versionChanges = false,
            appStateChanges = false,
            installAttribution = attribution,
        )
    }

    private fun sent(count: Int): List<JSONObject> {
        val captor = argumentCaptor<JSONObject>()
        verify(delivery, timeout(WAIT_MS).atLeast(count)).enqueueEvent(captor.capture())
        return captor.allValues
    }

    private fun nothingSent() {
        Thread.sleep(SETTLE_MS)
        verify(delivery, never()).enqueueEvent(any())
    }

    private fun JSONObject.payload(): JSONObject = getJSONArray("payload").getJSONObject(0)

    private fun JSONObject.data(): JSONObject = payload().getJSONObject("data")

    @Test
    fun `first install sends the referrer once, with versionChanges off`() =
        runTest {
            launchApp()
            launchApp()

            val data = sent(1).single().data()
            assertEquals(REFERRER, data.getString("install_referrer"))
            assertEquals(10L, data.getLong("referrer_click_timestamp"))
            assertFalse(data.has("reason"))
            assertFalse(data.has("install_begin_timestamp"))
            assertFalse(data.has("meta_install_referrer"))
            assertEquals(1, reader.reads)
        }

    @Test
    fun `an app that added the SDK in an update reads nothing`() =
        runTest {
            installedAt(first = 1_000L, updated = 2_000L)

            launchApp()

            assertEquals(0, reader.reads)
            nothingSent()
        }

    @Test
    fun `option off reads nothing`() =
        runTest {
            launchApp(attribution = false)

            assertEquals(0, reader.reads)
            nothingSent()
        }

    @Test
    fun `logout does not cause a second read`() =
        runTest {
            launchApp()
            storage.clearAllStorage()
            storage.ensureProfileId()

            launchApp()

            assertEquals(1, reader.reads)
        }

    @Test
    fun `an unavailable service is retried and the late event carries a reason`() =
        runTest {
            reader.result = InstallReferrerResult(InstallReferrer(), false)
            launchApp()
            sent(1)
            reader.result = InstallReferrerResult(InstallReferrer(playReferrer = REFERRER), true)

            launchApp()
            launchApp()

            val late = sent(2)[1]
            assertEquals("referrer", late.data().getString("reason"))
            assertEquals(REFERRER, late.data().getString("install_referrer"))
            assertEquals(2, reader.reads)
            assertFalse("no token must not clear a stored one", late.payload().has("userAttributes"))
        }

    @Test
    fun `a Meta referrer already sent is not read again while Play is unavailable`() =
        runTest {
            reader.result = InstallReferrerResult(InstallReferrer(metaReferrer = "meta"), false)
            component().readAtLaunch()
            assertEquals("123", reader.appId)
            sent(1)

            component().readAtLaunch()

            assertEquals(2, reader.reads)
            assertEquals(null, reader.appId)
        }

    private suspend fun InstallUpgradeTrackerComponent.readAtLaunch() {
        start(versionChanges = false, appStateChanges = false, installAttribution = true, facebookAppId = "123")
    }

    @Test
    fun `token and referrer give one event`() =
        runTest {
            PushModuleEntryPoint.token = "fcm-token-aaa"

            launchApp()

            val event = sent(1).single()
            assertEquals(REFERRER, event.data().getString("install_referrer"))
            assertEquals("fcm-token-aaa", event.payload().getJSONObject("userAttributes").getString("fcm_token"))
        }

    @Test
    fun `opted out reads nothing and optIn reads it`() =
        runTest {
            config.isUserOptIn = false
            launchApp()
            assertEquals(0, reader.reads)
            nothingSent()

            config.isUserOptIn = true
            component().readPendingReferrer(null)

            assertEquals("referrer", sent(1).single().data().getString("reason"))
            assertEquals(1, reader.reads)
        }

    @Test
    fun `the referrer is not in the log form`() {
        val referrer = InstallReferrer(playReferrer = REFERRER, metaReferrer = "secret")

        assertFalse(referrer.toString().contains(REFERRER))
        assertFalse(referrer.toString().contains("secret"))
        assertTrue(referrer.toData().containsKey("meta_install_referrer"))
    }
}

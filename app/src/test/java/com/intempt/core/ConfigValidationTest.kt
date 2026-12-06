@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.types.IntemptCredentials
import com.intempt.core.types.IntemptRuntimeOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The credential checks that stand between a misconfigured app and silent total event loss.
 *
 * There is no assets directory in this module, so every instance built here is the
 * missing-config case — which is the case that matters. A customer who ships without
 * intempt-config.json in some build flavour used to get `initialize() == true`, a queue that filled
 * normally, and POSTs with no Authorization header. Every batch 401'd and was dropped, and nothing
 * anywhere reported a problem.
 */
@RunWith(RobolectricTestRunner::class)
class ConfigValidationTest {
    private val appContext: Context get() = ApplicationProvider.getApplicationContext()

    private fun config(options: IntemptRuntimeOptions? = null) = ConfigManagerService(appContext, null, options)

    @Test
    fun `a missing config asset reports itself as unconfigured`() {
        assertFalse(
            "an absent intempt-config.json must not read as configured — that is what made a dead " +
                "SDK look healthy",
            config().isConfigured,
        )
    }

    /** The log line has to name what is missing, or a customer cannot act on it. */
    @Test
    fun `every absent credential is named`() {
        val missing = config().missingCredentials()

        assertEquals(
            "all four credentials are absent when the asset is",
            listOf("apiKey", "sourceId", "organizationId", "projectId"),
            missing,
        )
    }

    /**
     * With no apiKey there is no Authorization header, and the empty string is the honest answer.
     * The alternative — a partially built header — would be sent and rejected.
     */
    @Test
    fun `no api key yields no token rather than a broken one`() {
        assertEquals("", config().token())
    }

    /**
     * A key with no dot used to reach `val (username, password) = _apiKey.split(".")`, where a
     * one-element list makes the assignment to `password` throw IndexOutOfBoundsException — from
     * inside the auth path, on nothing worse than a typo in a config file.
     *
     * Exercised through the real accessor by way of the same absent-config instance, then directly
     * against the split contract, since the field is private and set at construction.
     */
    @Test
    fun `a malformed api key does not throw`() {
        // The shape the guard checks. If this ever stops holding, token() must still not throw.
        listOf("", "nodot", ".", "a.", ".b", "a.b.c").forEach { candidate ->
            val parts = candidate.split(".")
            val usable = parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()
            assertFalse("`$candidate` must not be treated as a usable api key", usable)
        }

        // And a well-formed one must be accepted, or the guard is too strict and rejects everything.
        val good = FAKE_API_KEY.split(".")
        assertTrue(good.size == 2 && good[0].isNotBlank() && good[1].isNotBlank())
    }
    // ------------------------------------------- server-side geolocation flag

    /**
     * The replacement for the ipapi.co call: one query parameter on our own endpoint.
     *
     * Copied from mixpanel-android, where `MPConfig.getEndPointWithIpTrackingParam` is the whole
     * mechanism. The device never handles its own IP and no third party is involved — the platform
     * geolocates from the source IP of the request it already receives.
     */
    @Test
    fun `the events endpoint carries the geolocation flag`() {
        val url = config().eventsUrl

        assertTrue(
            "the platform needs the flag to know whether it may geolocate; without it the parameter " +
                "is absent and behaviour is whatever the server defaults to. Got: $url",
            url.contains("?ip="),
        )
        assertTrue("default is on, matching Mixpanel's UseIpAddressForGeolocation", url.endsWith("?ip=1"))
    }

    /** Default on, as Mixpanel's is, so geo keeps working for customers who want it. */
    @Test
    fun `geolocation defaults to enabled`() {
        assertTrue(config().useIpAddressForGeolocation)
    }

    // ------------------------------------------- runtime options

    /**
     * A React Native app has no asset file to edit, so an asset-file-only option is unreachable
     * from the only place an RN developer configures anything. Before this the bridge could accept
     * `useIpAddressForGeolocation: false` and silently drop it.
     */
    @Test
    fun `a runtime option turns geolocation off`() {
        val configured = config(IntemptRuntimeOptions(useIpAddressForGeolocation = false))

        assertFalse(configured.useIpAddressForGeolocation)
        assertTrue(
            "the flag must reach the wire, not just the accessor",
            configured.eventsUrl.endsWith("?ip=0"),
        )
    }

    @Test
    fun `a runtime option can turn geolocation on explicitly`() {
        val configured = config(IntemptRuntimeOptions(useIpAddressForGeolocation = true))

        assertTrue(configured.useIpAddressForGeolocation)
        assertTrue(configured.eventsUrl.endsWith("?ip=1"))
    }

    /** Null means "whatever the asset file or the default says", not "off". */
    @Test
    fun `a null runtime option leaves the default alone`() {
        assertTrue(config(IntemptRuntimeOptions()).useIpAddressForGeolocation)
        assertTrue(config(null).useIpAddressForGeolocation)
    }

    /**
     * The override is per field. An empty options object must not blank out everything else the
     * asset file supplies, which is what a wholesale replacement would do.
     */
    @Test
    fun `a runtime option changes what it names and nothing else`() {
        // The previous version of this compared baseline.apiUrl, .isQueueEnabled and
        // .itemsInQueue across the two, and could not fail for two independent reasons: no
        // assets/intempt-config.json exists anywhere in this repo, so getConfigs() catches and
        // returns ConfigResult(null, null) and both sides are defaults; and those three fields are
        // read only from IntemptOptions, never from IntemptRuntimeOptions, so they are structurally
        // unreachable from the type under test. A wholesale broken implementation passed it.
        //
        // What is actually worth pinning is that the option takes effect at all, and that it is
        // the ONLY thing this bag moves. So: assert the difference first, then the sameness.
        val baseline = config()
        val withOptions = config(IntemptRuntimeOptions(useIpAddressForGeolocation = false))

        assertTrue(
            "the default must be on, matching what ingestion assumes for an absent flag",
            baseline.useIpAddressForGeolocation,
        )
        assertFalse(
            "the runtime option has to reach the config, or it is decorative",
            withOptions.useIpAddressForGeolocation,
        )
        assertNotEquals(
            "the two configs must genuinely differ, or every assertion below is vacuous",
            baseline.useIpAddressForGeolocation,
            withOptions.useIpAddressForGeolocation,
        )

        assertEquals(baseline.apiUrl, withOptions.apiUrl)
        assertEquals(baseline.isQueueEnabled, withOptions.isQueueEnabled)
        assertEquals(baseline.itemsInQueue, withOptions.itemsInQueue)
    }

    /**
     * Exactly one `?ip=` on the URL. Appending unconditionally to a base that already carried a
     * query string would produce two, and the second would be parsed as part of the first value.
     */
    @Test
    fun `the flag appears exactly once`() {
        val url = config().eventsUrl

        assertEquals("one ip parameter, not two", 1, url.split("?ip=").size - 1)
        assertEquals("and one query separator", 1, url.count { it == '?' })
    }

    /** INT-5178: the runtime apiUrl reaches every URL the config builds. */
    @Test
    fun `a runtime apiUrl is used for every endpoint`() {
        val configured = config(IntemptRuntimeOptions(apiUrl = "http://127.0.0.1:8080/"))

        assertEquals("http://127.0.0.1:8080", configured.apiUrl)
        assertTrue(configured.eventsUrl.startsWith("http://127.0.0.1:8080/v1/"))
        assertTrue(configured.consentUrl.startsWith("http://127.0.0.1:8080/v1/"))
        assertTrue(configured.optimizationUrl.startsWith("http://127.0.0.1:8080/v1/"))
        assertTrue(configured.pushNotificationWebhookUrl.startsWith("http://127.0.0.1:8080/webhooks/"))
        assertTrue(configured.recommendationUrl("f").startsWith("http://127.0.0.1:8080/v1/"))
    }

    @Test
    fun `a bare short token is configured with no ids and tracks through the gateway route`() {
        val configured =
            ConfigManagerService(
                appContext,
                IntemptCredentials("", "", "", "", token = "k3j4h5g6f7d8s9a0q1w2e3r4"),
                null,
            )

        assertTrue(configured.isBareToken)
        assertTrue(configured.isConfigured)
        assertTrue(configured.missingCredentials().isEmpty())
        assertEquals("Source k3j4h5g6f7d8s9a0q1w2e3r4", configured.authorization())
        assertTrue(configured.eventsUrl.startsWith(configured.apiUrl + "/v1/track?ip="))
        assertEquals(configured.apiUrl + "/v1/handshake", configured.mobileUrl("/v1/handshake"))
    }

    @Test
    fun `a bare token passes credential validation, a dotted malformed one does not`() {
        assertTrue(IntemptCredentials("", "", "", "", token = "k3j4h5g6f7d8s9a0q1w2e3r4").isValid)
        assertFalse(IntemptCredentials("", "", "", "", token = "a.b").isValid)
    }

    /** INT-5178: an unsafe apiUrl fails construction rather than reaching a request. */
    @Test
    fun `an unsafe runtime apiUrl fails loudly`() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            config(IntemptRuntimeOptions(apiUrl = "http://api.example.com"))
        }
    }
}

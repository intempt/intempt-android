@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.types.FlagContext
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The short source token (C-7.2b) is the only credential, and every call goes to a short gateway
 * path (contracts.md "Per-call short paths", plan.md Decisions 6 Dec items 17-24, 30-32).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShortTokenRoutesTest {
    private var server: StubChooseServer? = null

    @After
    fun tearDown() {
        server?.close()
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun config() = ConfigManagerService(context, SHORT_TOKEN)

    @Test
    fun `every call goes to its short gateway path`() {
        val config = config()

        assertEquals("https://api.intempt.com/v1/track?ip=1", config.eventsUrl)
        assertEquals("https://api.intempt.com/v1/consents/data", config.consentUrl)
        assertEquals("https://api.intempt.com/v1/choose", config.chooseUrl)
        assertEquals("https://api.intempt.com/v1/feeds/f-1/data", config.recommendationUrl("f-1"))
        assertEquals("https://api.intempt.com/v1/expose", config.exposeUrl)
    }

    @Test
    fun `every request carries Source authorization and the app id`() {
        val headers = config().authHeaders()

        assertEquals("Source $SHORT_TOKEN", headers["Authorization"])
        assertEquals(context.packageName, headers["X-Intempt-App-Id"])
    }

    @Test
    fun `initialize accepts only a short token`() {
        assertTrue(Intempt.initialize(context, SHORT_TOKEN))
        resetInstances()
        val refused =
            listOf("not-a-short-token", "a.b.c", "key-id.key-secret", "", SHORT_TOKEN.uppercase(), SHORT_TOKEN + "0")
        refused.forEach {
            assertFalse("\"$it\" must be refused", Intempt.initialize(context, it))
        }
    }

    @Test
    fun `a flag read asks v1 choose, takes the flag from its answer and sends no sourceId`() =
        runBlocking<Unit> {
            val stub = StubChooseServer(200 to FLAG_ANSWER).also { server = it }

            val detail = flagsServiceAt(stub.apiRoot).detail("k", FlagContext(), "off")

            assertEquals("on", detail.value)
            assertEquals(3L, detail.variationId)
            assertEquals(listOf("/v1/choose"), stub.paths.filter { !it.endsWith("/stream") })
            val body = JSONObject(stub.bodies.single())
            assertFalse(body.getJSONObject("identification").has("sourceId"))
            assertEquals(false, body.get("exposure"))
        }

    @Test
    fun `reading a flag queues one batched v1 expose, without sourceId`() =
        runBlocking<Unit> {
            val stub = StubChooseServer(200 to FLAG_ANSWER, 200 to "{}").also { server = it }
            val flags = flagsServiceAt(stub.apiRoot)

            flags.detail("k", FlagContext(), "off")
            flags.detail("k", FlagContext(), "off")
            val deadline = System.currentTimeMillis() + 6_000
            while (stub.paths.none { it == "/v1/expose" } && System.currentTimeMillis() < deadline) Thread.sleep(20)

            assertEquals(1, stub.paths.count { it == "/v1/expose" })
            val expose = JSONObject(stub.bodies.last())
            assertFalse(expose.getJSONObject("identification").has("sourceId"))
            val item = expose.getJSONArray("exposures").getJSONObject(0)
            assertEquals("k", item.getString("key"))
            assertEquals(3L, item.getLong("variationId"))
        }

    @Test
    fun `a disableExposure read queues no exposure`() =
        runBlocking<Unit> {
            val stub = StubChooseServer(200 to FLAG_ANSWER).also { server = it }

            flagsServiceAt(stub.apiRoot).detail("k", FlagContext(), "off", disableExposure = true)
            Thread.sleep(2_600)

            assertTrue(stub.paths.none { it == "/v1/expose" })
        }

    private fun resetInstances() {
        val field = Intempt::class.java.getDeclaredField("instances")
        field.isAccessible = true
        (field.get(Intempt) as MutableMap<*, *>).clear()
    }

    private companion object {
        const val SHORT_TOKEN = "0123456789abcdefghjkmnpq"
        const val FLAG_ANSWER =
            """{"choices":[],"flags":{"k":{"value":"on","valueType":"string","variationId":3,"variant":"a"}}}"""
    }
}

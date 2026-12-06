@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core

import android.os.Build
import com.intempt.core.flags.FlagsService
import com.intempt.core.types.FlagContext
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Exposure on read through the real transport: every flag read asks `/v1/choose` (which records
 * nothing), and a served value the app reads queues one batched `/v1/expose`. A `disableExposure`
 * read queues none, and the first value read from an `allFlags` map queues its key once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlagExposureTest {
    private var server: StubChooseServer? = null

    @After
    fun tearDown() {
        server?.close()
    }

    private fun serving(vararg answers: Pair<Int, String>): FlagsService {
        val stub = StubChooseServer(*answers).also { server = it }
        return flagsServiceAt(stub.apiRoot)
    }

    private fun paths(): List<String> = server!!.paths.toList()

    private fun sent(index: Int = 0): JSONObject = JSONObject(server!!.bodies[index])

    private fun awaitPaths(count: Int) {
        val deadline = System.currentTimeMillis() + 6_000
        while (paths().size < count && System.currentTimeMillis() < deadline) Thread.sleep(20)
    }

    @Test
    fun `a read posts to v1 choose with identity, device and session, records nothing and sends no sourceId`() =
        runBlocking<Unit> {
            val flags = serving(200 to """{"flags":{"k":{"value":"on","variationId":3,"reason":"targeted"}}}""")

            assertEquals("on", flags.detail("k", FlagContext(), "off", disableExposure = true).value)

            assertEquals(listOf("/v1/choose"), paths())
            val body = sent()
            assertEquals("mobile", body.getString("device"))
            assertEquals("sess-1", body.getString("sessionId"))
            assertEquals("prof-1", body.getJSONObject("identification").getString("profileId"))
            assertFalse(body.getJSONObject("identification").has("sourceId"))
            assertEquals(false, body.get("exposure"))
            assertFalse(body.has("names"))
        }

    @Test
    fun `a read of a served value queues one expose for its variation`() =
        runBlocking<Unit> {
            val flags =
                serving(
                    200 to """{"flags":{"k":{"value":"on","variationId":3}}}""",
                    200 to """{"flags":{"k":{"value":"on","variationId":3}}}""",
                    200 to "{}",
                )

            assertEquals("on", flags.detail("k", FlagContext(), "off").value)
            assertEquals("on", flags.detail("k", FlagContext(), "off").value)
            awaitPaths(3)

            assertEquals(listOf("/v1/choose", "/v1/choose", "/v1/expose"), paths())
            val item = sent(2).getJSONArray("exposures").getJSONObject(0)
            assertEquals("k", item.getString("key"))
            assertEquals(3L, item.getLong("variationId"))
            assertEquals(1, sent(2).getJSONArray("exposures").length())
            Thread.sleep(200)
            assertEquals(3, paths().size)
        }

    @Test
    fun `a disableExposure read and a value of the wrong type queue no exposure`() =
        runBlocking<Unit> {
            val flags = serving(200 to """{"flags":{"k":{"value":"on","variationId":3,"valueType":"string"}}}""")

            flags.detail("k", FlagContext(), "off", disableExposure = true)
            flags.detail("k", FlagContext(), 1.0)
            Thread.sleep(2_600)

            assertEquals(listOf("/v1/choose", "/v1/choose"), paths())
        }

    @Test
    fun `allFlags records nothing until a value is read, then exposes that key once`() =
        runBlocking<Unit> {
            val flags =
                serving(
                    200 to
                        """{"flags":{"a":{"value":1,"variationId":11},"b":{"value":2,"variationId":12}}}""",
                    202 to "",
                )

            val all = flags.all(FlagContext())
            assertEquals(setOf("a", "b"), all.keys)
            assertEquals(listOf("/v1/choose"), paths())

            assertEquals(1L, all["a"])
            assertEquals(1L, all["a"])
            awaitPaths(2)

            assertEquals(listOf("/v1/choose", "/v1/expose"), paths())
            val items = sent(1).getJSONArray("exposures")
            assertEquals(1, items.length())
            assertEquals("a", items.getJSONObject(0).getString("key"))
            assertEquals(11L, items.getJSONObject(0).getLong("variationId"))
            assertEquals("sess-1", sent(1).getString("sessionId"))
            Thread.sleep(200)
            assertEquals(2, paths().size)
        }

    @Test
    fun `getOrDefault on an allFlags map exposes like get and keeps a served null`() =
        runBlocking<Unit> {
            // Map.getOrDefault is API 24 and lint checks tests at minSdk 23: an app needs this check too.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) error("needs API 24, runs at ${Build.VERSION.SDK_INT}")
            val flags =
                serving(
                    200 to """{"flags":{"a":{"value":1,"variationId":11},"n":{"value":null}}}""",
                    202 to "",
                )

            val all = flags.all(FlagContext())
            assertEquals(1L, all.getOrDefault("a", 0L))
            assertEquals(1L, all.getOrDefault("a", 0L))
            assertNull(all.getOrDefault("n", 9L))
            assertEquals(9L, all.getOrDefault("zzz", 9L))
            awaitPaths(2)

            assertEquals(listOf("/v1/choose", "/v1/expose"), paths())
            assertEquals("a", sent(1).getJSONArray("exposures").getJSONObject(0).getString("key"))
            Thread.sleep(200)
            assertEquals(2, paths().size)
        }

    @Test
    fun `a refused exposure is dropped, not retried for ever`() =
        runBlocking<Unit> {
            val flags = serving(200 to """{"flags":{"k":{"value":"on","variationId":3}}}""", 403 to "{}")

            flags.detail("k", FlagContext(), "off")
            awaitPaths(2)
            Thread.sleep(2_600)

            assertEquals(listOf("/v1/choose", "/v1/expose"), paths())
        }
}

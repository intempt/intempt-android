package com.intempt.core.flags

import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagErrorCode
import com.intempt.core.types.FlagErrorReporter
import com.intempt.core.types.FlagReason
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mobile read path of C-5.7: handshake once, read by key from memory, batched expose. */
class MobileFlagReaderTest {
    private val calls = mutableListOf<Pair<String, String>>()
    private var handshakeStatus = 200
    private var exposeStatus = 200
    private val timers = mutableListOf<() -> Unit>()
    private val opened = mutableListOf<Pair<String, StreamHandlers>>()
    private val answer =
        """{"token":"sess","segments":["s1"],
        "assignments":[{"experienceId":"e1","name":"hero","variantId":"v1","variantKey":"B","control":false}],
        "flags":{"dark":{"value":true,"variationId":7,"valueType":"boolean","reason":"targeted"}}}"""

    private val reader =
        MobileFlagReader(
            post = { route, body ->
                calls += route to body
                when (route) {
                    MobileRoute.HANDSHAKE -> FlagHttpResponse(handshakeStatus, if (handshakeStatus == 200) answer else null, false)
                    else -> FlagHttpResponse(exposeStatus, """{"results":[]}""", false)
                }
            },
            identity = { c -> FlagIdentity(null, c.profileId ?: "prof-1", c.userId, "sess-1") },
            openStream = { token, h -> opened += token to h; StreamHandle { } },
            schedule = { _, action -> timers += action; Cancellable { } },
            launch = { block -> runBlocking { block() } },
            reporter = FlagErrorReporter({ "" }, { }, { }),
        )

    private val ctx = FlagContext()

    private fun exposeCalls() = calls.filter { it.first == MobileRoute.EXPOSE }

    @Test
    fun `the first read does one handshake, later reads make no request`() =
        runBlocking {
            assertEquals(true, reader.detail("dark", ctx, false).value)
            reader.detail("dark", ctx, false)
            reader.detail("missing", ctx, false)
            assertEquals(1, calls.count { it.first == MobileRoute.HANDSHAKE })
        }

    @Test
    fun `a miss is the default with FLAG_NOT_FOUND and no fetch`() =
        runBlocking {
            val d = reader.detail("missing", ctx, "dflt")
            assertEquals("dflt", d.value)
            assertEquals(FlagErrorCode.FLAG_NOT_FOUND, d.errorCode)
            assertEquals(FlagReason.ERROR, d.reason)
        }

    @Test
    fun `a failed handshake answers the default and the next read tries again`() =
        runBlocking {
            handshakeStatus = 503
            assertEquals("dflt", reader.detail("dark", ctx, "dflt").value)
            handshakeStatus = 200
            assertEquals(true, reader.detail("dark", ctx, false).value)
            assertEquals(2, calls.count { it.first == MobileRoute.HANDSHAKE })
        }

    @Test
    fun `no visitor id answers the default without a call`() =
        runBlocking {
            val blank = MobileFlagReader(
                post = { r, b -> calls += r to b; FlagHttpResponse(200, answer, false) },
                identity = { FlagIdentity(null, null, null, null) },
                openStream = { _, _ -> StreamHandle { } },
                schedule = { _, _ -> Cancellable { } },
                launch = { block -> runBlocking { block() } },
                reporter = FlagErrorReporter({ "" }, { }, { }),
            )
            val d = blank.detail("dark", ctx, "dflt")
            assertEquals(FlagErrorCode.TARGETING_KEY_MISSING, d.errorCode)
            assertTrue(calls.isEmpty())
        }

    @Test
    fun `a read queues one flag exposure, flushed as one batched call`() =
        runBlocking {
            reader.detail("dark", ctx, false)
            reader.detail("dark", ctx, false)
            timers.removeAt(0)()
            val body = Json.parseToJsonElement(exposeCalls().single().second) as JsonObject
            val items = body["exposures"] as JsonArray
            assertEquals(1, items.size)
            assertEquals("dark", (items[0] as JsonObject)["key"]!!.jsonPrimitive.content)
        }

    @Test
    fun `disableExposure reads without queueing`() =
        runBlocking {
            reader.detail("dark", ctx, false, disableExposure = true)
            assertTrue(timers.isEmpty())
            assertTrue(exposeCalls().isEmpty())
        }

    @Test
    fun `a failed expose is sent again on the next flush`() =
        runBlocking {
            reader.detail("dark", ctx, false)
            exposeStatus = 500
            timers.removeAt(0)()
            exposeStatus = 200
            reader.detail("other", ctx, false)
            reader.exposeExperience("hero", ctx)
            timers.removeAt(0)()
            val last = Json.parseToJsonElement(exposeCalls().last().second) as JsonObject
            assertEquals(2, (last["exposures"] as JsonArray).size)
        }

    @Test
    fun `an experience is read by name from memory and exposed with its arm`() =
        runBlocking {
            assertEquals("B", reader.experience("hero", ctx)?.variantKey)
            assertNull(reader.experience("nope", ctx))
            assertTrue(reader.exposeExperience("hero", ctx))
            assertFalse(reader.exposeExperience("nope", ctx))
            timers.removeAt(0)()
            val body = Json.parseToJsonElement(exposeCalls().single().second) as JsonObject
            assertEquals("v1", ((body["exposures"] as JsonArray)[0] as JsonObject)["variantId"]!!.jsonPrimitive.content)
        }

    @Test
    fun `the stream opens with the session token and its events update the store`() =
        runBlocking {
            reader.detail("dark", ctx, false)
            assertEquals("sess", opened.single().first)
            opened.single().second.onOpen()
            opened.single().second.onMessage("flags", """{"dark":{"value":false,"variationId":8,"valueType":"boolean"}}""")
            assertEquals(false, reader.detail("dark", ctx, true).value)
        }

    @Test
    fun `forget empties the store so the next read handshakes again`() =
        runBlocking {
            reader.detail("dark", ctx, false)
            reader.forget()
            reader.detail("dark", ctx, false)
            assertEquals(2, calls.count { it.first == MobileRoute.HANDSHAKE })
        }
}

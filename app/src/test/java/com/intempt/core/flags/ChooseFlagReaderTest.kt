package com.intempt.core.flags

import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagErrorCode
import com.intempt.core.types.FlagErrorKind
import com.intempt.core.types.FlagErrorReporter
import com.intempt.core.types.FlagReason
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-call flag reader against a fake `/v1/choose` and a hand-driven exposure timer: every
 * read asks, the flag comes from the answer's `flags` object, and the exposure is queued on read.
 */
class ChooseFlagReaderTest {
    private val answers = ArrayDeque<FlagHttpResponse>()
    private var chooseCalls = 0
    private val exposeBodies = mutableListOf<String>()
    private val warnings = mutableListOf<String>()
    private val hooked = mutableListOf<FlagError>()
    private val errorLogs = mutableListOf<String>()
    private val timers = mutableListOf<() -> Unit>()
    private val jobs = mutableListOf<suspend () -> Unit>()
    private var userProfile: String? = "prof-1"
    private var now = 5_000_000L

    private val exposures =
        ExposeQueue(
            post = { body ->
                exposeBodies += body
                FlagHttpResponse(202, "{}", false)
            },
            schedule = { _, action ->
                timers += action
                Cancellable {}
            },
            launch = { jobs += it },
        )

    private val reader =
        ChooseFlagReader(
            choose = {
                chooseCalls++
                answers.removeFirstOrNull() ?: FlagHttpResponse(0, null, false)
            },
            identity = { ctx -> FlagIdentity(ctx.profileId ?: userProfile, ctx.userId, "sess-1") },
            exposures = exposures,
            reporter = FlagErrorReporter({ errorLogs += it }, {}).also { r -> r.hook = { hooked += it } },
            warn = { warnings += it },
            clock = { now },
        )

    private val ctx = FlagContext()

    private fun answer(
        status: Int,
        body: String?,
    ) = answers.addLast(FlagHttpResponse(status, body, false))

    private fun flagAnswer(
        key: String,
        value: String,
        extra: String = "",
    ) = """{"choices":[],"flags":{"$key":{"value":$value,"variationId":7,"reason":"targeted"$extra}}}"""

    private fun runExposes(): List<String> =
        runBlocking {
            val due = timers.toList()
            timers.clear()
            due.forEach { it() }
            val pending = jobs.toList()
            jobs.clear()
            pending.forEach { it() }
            exposeBodies.toList()
        }

    @Test
    fun `a read returns the served value with its fields`() =
        runBlocking {
            answer(200, flagAnswer("k", "\"blue\"", ""","valueType":"string","rule":2,"variant":"v2""""))

            val d = reader.detail("k", ctx, "red")

            assertEquals("blue", d.value)
            assertEquals(FlagReason.TARGETED, d.reason)
            assertEquals(7L, d.variationId)
            assertEquals("string", d.valueType)
            assertEquals(2, d.rule)
            assertEquals("v2", d.variant)
            assertNull(d.errorCode)
            assertEquals(1, chooseCalls)
        }

    @Test
    fun `every read asks the server again`() =
        runBlocking {
            repeat(3) { answer(200, flagAnswer("k", "1")) }

            repeat(3) { reader.detail("k", ctx, 0.0) }

            assertEquals(3, chooseCalls)
        }

    @Test
    fun `a key the answer does not serve is FLAG_NOT_FOUND with the default`() =
        runBlocking {
            answer(200, flagAnswer("other", "1"))

            val d = reader.detail("k", ctx, "dflt")

            assertEquals("dflt", d.value)
            assertEquals(FlagReason.ERROR, d.reason)
            assertEquals(FlagErrorCode.FLAG_NOT_FOUND, d.errorCode)
            assertTrue(hooked.isEmpty())
        }

    @Test
    fun `an answer with no flags object serves no flag and is not an error`() =
        runBlocking {
            answer(200, """{"choices":[]}""")

            val d = reader.detail("k", ctx, "dflt")

            assertEquals(FlagErrorCode.FLAG_NOT_FOUND, d.errorCode)
            assertTrue(hooked.isEmpty())
        }

    @Test
    fun `nothing served returns the default with the server reason`() =
        runBlocking {
            answer(200, """{"flags":{"k":{"value":null,"reason":"not_targeted"}}}""")

            val d = reader.detail("k", ctx, "dflt")

            assertEquals("dflt", d.value)
            assertEquals(FlagReason.NOT_TARGETED, d.reason)
            assertNull(d.errorCode)
            assertTrue(runExposes().isEmpty())
        }

    @Test
    fun `a 404 is FLAG_NOT_FOUND and a 500 is GENERAL, both reported to the hook`() =
        runBlocking {
            answer(404, "{}")
            answer(500, "{}")

            assertEquals(FlagErrorCode.FLAG_NOT_FOUND, reader.detail("k", ctx, "d").errorCode)
            assertEquals(FlagErrorCode.GENERAL, reader.detail("k", ctx, "d").errorCode)
            assertEquals(listOf(FlagErrorKind.BAD_REQUEST, FlagErrorKind.SERVER), hooked.map { it.kind })
        }

    @Test
    fun `a 401 is logged at error once without the token, then quietly`() =
        runBlocking {
            answer(401, "{}")
            answer(403, "{}")

            reader.detail("k", ctx, "d")
            reader.detail("k", ctx, "d")

            assertEquals(2, hooked.size)
            assertEquals(1, errorLogs.size)
            assertTrue(errorLogs.single().contains("source token was rejected"))
        }

    @Test
    fun `an unparseable answer is a parse error`() =
        runBlocking {
            answer(200, "not json")

            val d = reader.detail("k", ctx, "d")

            assertEquals(FlagErrorKind.PARSE, d.error?.kind)
            assertEquals(FlagErrorCode.GENERAL, d.errorCode)
        }

    @Test
    fun `a wrong-typed value is TYPE_MISMATCH, never coerced, and queues no exposure`() =
        runBlocking {
            answer(200, flagAnswer("k", "\"true\"", ""","valueType":"string""""))

            val d = reader.detail("k", ctx, false)

            assertEquals(false, d.value)
            assertEquals(FlagErrorCode.TYPE_MISMATCH, d.errorCode)
            assertTrue(runExposes().isEmpty())
        }

    @Test
    fun `a json default gets any JSON value back whole`() =
        runBlocking {
            answer(200, flagAnswer("k", """{"a":1}"""))

            val d = reader.detail("k", ctx, JsonObject(emptyMap()))

            assertEquals(JsonObject(mapOf("a" to JsonPrimitive(1))), d.value)
        }

    @Test
    fun `an invalid key returns the default as FLAG_NOT_FOUND, asks nothing and warns once per key`() =
        runBlocking {
            repeat(2) { assertEquals(FlagErrorCode.FLAG_NOT_FOUND, reader.detail("a b", ctx, "d").errorCode) }
            reader.detail("", ctx, "d")

            assertEquals(0, chooseCalls)
            assertEquals(2, warnings.size)
        }

    @Test
    fun `no usable identity is TARGETING_KEY_MISSING and asks nothing`() =
        runBlocking {
            userProfile = null

            val d = reader.detail("k", ctx, "d")

            assertEquals(FlagErrorCode.TARGETING_KEY_MISSING, d.errorCode)
            assertEquals(0, chooseCalls)
            assertEquals(1, warnings.size)
            assertEquals(emptyMap<String, Any?>(), reader.all(ctx))
        }

    @Test
    fun `a userId alone is enough`() =
        runBlocking {
            userProfile = null
            answer(200, flagAnswer("k", "\"on\""))

            assertEquals("on", reader.detail("k", FlagContext(userId = "u1"), "d").value)
        }

    @Test
    fun `a read queues one exposure for its variation, unless disableExposure`() =
        runBlocking {
            answer(200, flagAnswer("k", "1"))
            answer(200, flagAnswer("k", "1"))

            reader.detail("k", ctx, 0.0, disableExposure = true)
            assertTrue(runExposes().isEmpty())
            reader.detail("k", ctx, 0.0)
            reader.detail("k", ctx, 0.0)

            val bodies = runExposes()
            assertEquals(1, bodies.size)
            assertTrue(bodies.single().contains("\"key\":\"k\""))
            assertTrue(bodies.single().contains("\"variationId\":7"))
            assertFalse(bodies.single().contains("sourceId"))
        }

    @Test
    fun `a failure falls back to the last value as CACHED`() =
        runBlocking {
            answer(200, flagAnswer("k", "\"blue\""))
            answer(500, "{}")

            reader.detail("k", ctx, "red")
            val d = reader.detail("k", ctx, "red")

            assertEquals("blue", d.value)
            assertEquals(FlagReason.CACHED, d.reason)
        }

    @Test
    fun `an auth failure, a 404 or a served null never falls back to the cache`() =
        runBlocking {
            answer(200, flagAnswer("k", "\"blue\""))
            answer(401, "{}")
            assertEquals("blue", reader.detail("k", ctx, "red").value)
            assertEquals("red", reader.detail("k", ctx, "red").value)

            answer(200, flagAnswer("k", "\"blue\""))
            answer(404, "{}")
            answer(500, "{}")
            reader.detail("k", ctx, "red")
            assertEquals("red", reader.detail("k", ctx, "red").value)
            assertEquals("red", reader.detail("k", ctx, "red").value)

            answer(200, flagAnswer("k", "\"blue\""))
            answer(200, """{"flags":{"k":{"value":null}}}""")
            answer(500, "{}")
            reader.detail("k", ctx, "red")
            reader.detail("k", ctx, "red")
            assertEquals("red", reader.detail("k", ctx, "red").value)
        }

    @Test
    fun `the cache ends after 24 hours and forget clears it`() =
        runBlocking {
            answer(200, flagAnswer("k", "\"blue\""))
            answer(500, "{}")
            reader.detail("k", ctx, "red")
            now += CACHE_TTL_MS + 1
            assertEquals("red", reader.detail("k", ctx, "red").value)

            answer(200, flagAnswer("k", "\"blue\""))
            answer(500, "{}")
            reader.detail("k", ctx, "red")
            reader.forget()
            assertEquals("red", reader.detail("k", ctx, "red").value)
        }

    @Test
    fun `allFlags maps every keyed entry, nothing served to null, and queues nothing until read`() =
        runBlocking {
            answer(200, """{"flags":{"a":{"value":1,"variationId":7},"b":{"value":null},"c":{"value":"x"}}}""")

            val all = reader.all(ctx)

            assertEquals(mapOf("a" to 1L, "b" to null, "c" to "x"), all.snapshot())
            assertTrue(runExposes().isEmpty())
            all["a"]
            all["c"]
            val bodies = runExposes()
            assertEquals(1, bodies.size)
            assertTrue(bodies.single().contains("\"key\":\"a\""))
            assertFalse("c names no variation, so there is nothing to count", bodies.single().contains("\"c\""))
        }

    @Test
    fun `an allFlags failure is empty and reported with no key`() =
        runBlocking {
            answer(503, "{}")

            val all = reader.all(ctx)

            assertTrue(all.isEmpty())
            assertNull(hooked.single().key)
            assertEquals(FlagErrorKind.SERVER, hooked.single().kind)
        }

    @Test
    fun `forget clears the exposure dedupe so the next person is exposed`() =
        runBlocking<Unit> {
            answer(200, flagAnswer("k", "\"on\""))
            answer(200, flagAnswer("k", "\"on\""))
            reader.detail("k", ctx, "off")
            runExposes()
            val first = exposeBodies.size

            reader.forget()
            reader.detail("k", ctx, "off")
            runExposes()

            assertEquals(first + 1, exposeBodies.size)
        }
}

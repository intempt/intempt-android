package com.intempt.core.flags

import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagErrorReporter
import com.intempt.core.types.FlagMap
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `allFlags` reads a bridge needs (PLAN §7 item 5, Beso option A): `peek`/`snapshot` record
 * nothing, `expose` queues once per map and shares that once with `get`. `getOrDefault` is API 24,
 * so it is covered under Robolectric in `FlagExposureTest`.
 */
class FlagMapTest {
    private val answers = ArrayDeque<FlagHttpResponse>()
    private val exposeBodies = mutableListOf<JsonObject>()
    private val timers = mutableListOf<() -> Unit>()
    private val jobs = mutableListOf<suspend () -> Unit>()

    private val exposures =
        ExposeQueue(
            post = { body ->
                exposeBodies += Json.parseToJsonElement(body) as JsonObject
                FlagHttpResponse(202, "{}", false)
            },
            schedule = { _, action ->
                timers += action
                Cancellable {}
            },
            launch = { jobs += it },
        )

    private val flags =
        ChooseFlagReader(
            choose = { answers.removeFirstOrNull() ?: FlagHttpResponse(0, null, false) },
            identity = { _ -> FlagIdentity("prof-1", null, "sess-1") },
            exposures = exposures,
            reporter = FlagErrorReporter({}, {}),
            warn = {},
            clock = { 0L },
        )

    private val ctx = FlagContext()

    private fun answer(body: String) {
        answers.addLast(FlagHttpResponse(200, body, false))
    }

    private fun served(
        key: String,
        value: String,
    ) = """"$key":{"value":$value,"variationId":7,"reason":"targeted"}"""

    private fun exposed(): List<String?> =
        runBlocking {
            val due = timers.toList()
            timers.clear()
            due.forEach { it() }
            val pending = jobs.toList()
            jobs.clear()
            pending.forEach { it() }
            val items =
                exposeBodies.flatMap {
                    (it["exposures"] as JsonArray).map { e -> (e as JsonObject)["key"]?.jsonPrimitive?.content }
                }
            exposeBodies.clear()
            items
        }

    @Test
    fun `peek, snapshot and the diagnostic reads record nothing`() =
        runBlocking {
            answer("""{"flags":{${served("a", "1")},${served("b", "2")}}}""")
            val all: FlagMap = flags.all(ctx)
            assertEquals(1L, all.peek("a"))
            assertNull(all.peek("zzz"))
            val snapshot = all.snapshot()
            assertEquals(mapOf("a" to 1L, "b" to 2L), snapshot)
            assertEquals(listOf(1L, 2L), snapshot.values.toList())
            assertEquals(2, snapshot.entries.size)
            assertEquals(2L, snapshot["b"])
            assertFalse(snapshot is FlagMap)
            assertEquals(all, mapOf("a" to 1L, "b" to 2L))
            all.hashCode()
            all.toString()
            assertTrue(exposed().isEmpty())
        }

    @Test
    fun `a snapshot is a fresh copy each time`() =
        runBlocking {
            answer("""{"flags":{${served("a", "1")}}}""")
            val all = flags.all(ctx)
            val snapshot = all.snapshot()
            assertNotSame(snapshot, all.snapshot())
            assertEquals(all.snapshot(), snapshot)
        }

    @Test
    fun `expose records a served key once per map, shared with get, and nothing for an unserved key`() =
        runBlocking {
            answer(
                """{"flags":{${served("a", "1")},${served("b", "2")},"c":{"value":3},"d":{"value":null}}}""",
            )
            val all = flags.all(ctx)
            all.expose("a")
            all.expose("a")
            all["a"]
            all["b"]
            all.expose("b")
            all.expose("c")
            all.expose("d")
            all.expose("zzz")
            assertEquals(listOf("a", "b"), exposed())
        }

    @Test
    fun `a new map leaves an exposure already queued in this process queued once`() =
        runBlocking {
            answer("""{"flags":{${served("a", "1")}}}""")
            answer("""{"flags":{${served("a", "1")}}}""")
            flags.all(ctx).expose("a")
            flags.all(ctx).expose("a")
            assertEquals(listOf("a"), exposed())
        }

    @Test
    fun `an answer with nothing to expose still offers peek, snapshot and a no-op expose`() =
        runBlocking {
            answer("""{"flags":{"c":{"value":3}}}""")
            val all = flags.all(ctx)
            assertEquals(3L, all.peek("c"))
            assertEquals(mapOf("c" to 3L), all.snapshot())
            all.expose("c")
            assertTrue(exposed().isEmpty())
        }

    @Test
    fun `the empty map reads as empty and exposes nothing`() {
        val empty = emptyFlagMap()
        assertTrue(empty.isEmpty())
        assertTrue(empty.snapshot().isEmpty())
        assertNull(empty.peek("a"))
        empty.expose("a")
        assertEquals(emptyMap<String, Any?>(), empty)
    }

    @Test
    fun `expose hands the key to the map's recorder`() {
        val seen = mutableListOf<String>()
        val map = ExposingFlagMap(mapOf("a" to 1)) { seen += it }
        map.expose("a")
        map.peek("a")
        map.snapshot()
        assertEquals(listOf("a"), seen)
        assertSame(1, map.peek("a"))
    }
}

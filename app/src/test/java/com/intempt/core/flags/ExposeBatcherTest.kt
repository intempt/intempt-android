package com.intempt.core.flags

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The batched `POST /v1/expose` of C-5.7: 1..100 items, experiences and flags in one call. */
class ExposeBatcherTest {
    private val identity = FlagIdentity("prof-1", null, "sess-1")

    @Test
    fun `the same experience is queued once`() {
        val b = ExposeBatcher()
        assertTrue(b.addExperience("e1", "v1", "B"))
        assertFalse(b.addExperience("e1", "v1", "B"))
        assertEquals(1, b.size)
    }

    @Test
    fun `the same flag and variation is queued once, a new variation again`() {
        val b = ExposeBatcher()
        assertTrue(b.addFlag("dark", 7))
        assertFalse(b.addFlag("dark", 7))
        assertTrue(b.addFlag("dark", 8))
        assertEquals(2, b.size)
    }

    @Test
    fun `a drain returns at most 100 and keeps the rest`() {
        val b = ExposeBatcher()
        repeat(150) { b.addExperience("e$it", null, null) }
        assertEquals(100, b.drain().size)
        assertEquals(50, b.size)
        assertEquals(50, b.drain().size)
        assertTrue(b.drain().isEmpty())
    }

    @Test
    fun `an exposure that was drained is not queued again`() {
        val b = ExposeBatcher()
        b.addExperience("e1", null, null)
        b.drain()
        assertFalse(b.addExperience("e1", null, null))
    }

    @Test
    fun `the sent history is bounded so a long session cannot grow it without limit`() {
        val b = ExposeBatcher()
        repeat(ExposeBatcher.MAX_SEEN + 50) {
            b.addExperience("e$it", null, null)
            b.drain()
        }
        assertTrue("the oldest sent exposure was evicted", b.addExperience("e0", null, null))
        assertFalse("a recent one is still deduped", b.addExperience("e${ExposeBatcher.MAX_SEEN + 49}", null, null))
    }

    @Test
    fun `a map exposure ignores what an earlier map sent but not what is still queued`() {
        val b = ExposeBatcher()
        b.addFlag("dark", 7)
        assertFalse("still queued", b.addFlag("dark", 7, oncePerMap = true))
        b.drain()
        assertTrue("sent by an earlier map", b.addFlag("dark", 7, oncePerMap = true))
        assertFalse("a plain read still dedupes against the process history", b.addFlag("dark", 7))
    }

    @Test
    fun `a failed send puts the items back`() {
        val b = ExposeBatcher()
        b.addExperience("e1", null, null)
        b.requeue(b.drain())
        assertEquals(1, b.size)
    }

    @Test
    fun `the body has the visitor, the session and one item per exposure`() {
        val b = ExposeBatcher()
        b.addExperience("e1", "v1", "B")
        b.addFlag("dark", 7)
        val body = Json.parseToJsonElement(exposeBatchBody(identity, b.drain()).toString()) as JsonObject
        assertEquals("sess-1", body["sessionId"]!!.jsonPrimitive.content)
        val items = body["exposures"] as JsonArray
        assertEquals(2, items.size)
        val first = items[0] as JsonObject
        assertEquals("e1", first["experienceId"]!!.jsonPrimitive.content)
        assertEquals("B", first["variantKey"]!!.jsonPrimitive.content)
        val second = items[1] as JsonObject
        assertEquals("dark", second["key"]!!.jsonPrimitive.content)
        assertEquals("7", second["variationId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `results are read per index, a deduped one carries the stored arm`() {
        val r =
            parseExposeResults(
                """{"results":[{"index":0,"status":"recorded"},
                {"index":1,"status":"deduped","arm":{"variantId":"v2","variantKey":"C"}},
                {"index":2,"status":"rejected","reason":"not found"}]}""",
            )
        assertEquals(listOf("recorded", "deduped", "rejected"), r.map { it.status })
        assertEquals("C", r[1].armKey)
        assertEquals("not found", r[2].reason)
    }

    @Test
    fun `a malformed answer has no results`() {
        assertTrue(parseExposeResults("x").isEmpty())
        assertTrue(parseExposeResults(null).isEmpty())
    }
}

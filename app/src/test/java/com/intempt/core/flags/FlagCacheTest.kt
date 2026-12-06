package com.intempt.core.flags

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 24 h last-known fallback, 10,000 entries, oldest dropped. */
class FlagCacheTest {
    private var now = 1_000_000L
    private val cache = FlagCache({ now }, max = 3)

    private fun f(key: String): RawFlag {
        val obj = Json.parseToJsonElement("""{"key":"$key","value":1}""") as JsonObject
        return rawFlagOf(obj)
    }

    @Test
    fun `the constants are the contract's`() {
        assertEquals(24 * 60 * 60 * 1000L, CACHE_TTL_MS)
        assertEquals(10_000, CACHE_MAX)
    }

    @Test
    fun `recall serves for 24 h and then forgets`() {
        val flag = f("a")
        cache.remember("id", flag)
        now += CACHE_TTL_MS
        assertSame(flag, cache.recall("id"))
        now += 1
        assertNull(cache.recall("id"))
        assertEquals(0, cache.size)
    }

    @Test
    fun `a rewrite refreshes the age and the oldest entry goes at the limit`() {
        cache.remember("a", f("a"))
        cache.remember("b", f("b"))
        cache.remember("c", f("c"))
        cache.remember("a", f("a2"))
        cache.remember("d", f("d"))

        assertNull(cache.recall("b"))
        assertEquals("a2", cache.recall("a")!!.key)
        assertEquals(3, cache.size)
    }

    @Test
    fun `forget removes one entry and clear removes all`() {
        cache.remember("a", f("a"))
        cache.remember("b", f("b"))
        cache.forget("a")
        assertNull(cache.recall("a"))
        assertEquals("b", cache.recall("b")!!.key)
        cache.clear()
        assertEquals(0, cache.size)
    }
}

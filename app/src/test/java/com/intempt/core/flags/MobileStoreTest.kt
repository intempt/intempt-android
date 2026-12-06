package com.intempt.core.flags

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The in-memory store a mobile source reads by key: no request on a miss (C-5.7). */
class MobileStoreTest {
    private fun hs(body: String) = parseHandshake(body)!!

    private val loaded =
        MobileStore().apply {
            load(
                hs(
                    """{"token":"t","segments":["s1"],
                    "assignments":[{"experienceId":"e1","name":"hero","variantId":"v1","variantKey":"B","control":false}],
                    "flags":{"dark":{"value":true,"variationId":7,"valueType":"boolean"}}}""",
                ),
            )
        }

    @Test
    fun `an experience is read by name or by id, a miss is null`() {
        assertEquals("B", loaded.assignment("hero")?.variantKey)
        assertEquals("B", loaded.assignment("e1")?.variantKey)
        assertNull(loaded.assignment("other"))
    }

    @Test
    fun `a flag is read by key, a miss is null`() {
        assertEquals(7L, loaded.flag("dark")?.variationId)
        assertNull(loaded.flag("light"))
    }

    @Test
    fun `an empty store is not loaded, a loaded one is`() {
        assertFalse(MobileStore().isLoaded)
        assertTrue(loaded.isLoaded)
    }

    @Test
    fun `an assignments event replaces the whole set`() {
        loaded.apply(
            "assignments",
            """[{"experienceId":"e9","name":"nav","variantKey":"A","variantId":"v9","control":false}]""",
        )
        assertNull(loaded.assignment("hero"))
        assertEquals("A", loaded.assignment("nav")?.variantKey)
    }

    @Test
    fun `a flags event replaces the whole served set`() {
        loaded.apply("flags", """{"light":{"value":"x","variationId":1,"valueType":"string"}}""")
        assertNull(loaded.flag("dark"))
        assertEquals(1L, loaded.flag("light")?.variationId)
    }

    @Test
    fun `a segments event replaces the segments`() {
        loaded.apply("segments", """["s2","s3"]""")
        assertEquals(listOf("s2", "s3"), loaded.segments())
    }

    @Test
    fun `a malformed event changes nothing`() {
        loaded.apply("assignments", "garbage")
        loaded.apply("flags", "[1]")
        loaded.apply("segments", "{}")
        assertEquals("B", loaded.assignment("hero")?.variantKey)
        assertEquals(7L, loaded.flag("dark")?.variationId)
        assertEquals(listOf("s1"), loaded.segments())
    }

    @Test
    fun `an unknown event is ignored`() {
        loaded.apply("keepalive", "{}")
        assertEquals("B", loaded.assignment("hero")?.variantKey)
    }

    @Test
    fun `the persisted form restores the same store`() {
        val copy = MobileStore().apply { restore(loaded.persist()) }
        assertEquals("B", copy.assignment("hero")?.variantKey)
        assertEquals(7L, copy.flag("dark")?.variationId)
        assertEquals(listOf("s1"), copy.segments())
        assertTrue(copy.isLoaded)
    }

    @Test
    fun `a corrupt persisted form leaves the store empty`() {
        val s = MobileStore().apply { restore("{not json") }
        assertFalse(s.isLoaded)
    }

    @Test
    fun `clear empties the store`() {
        loaded.clear()
        assertFalse(loaded.isLoaded)
        assertNull(loaded.assignment("hero"))
    }
}

package com.intempt.core.flags

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C-5.2 handshake body and answer as C-5.7 serves them to a bound mobile source. */
class HandshakeWireTest {
    private val identity = FlagIdentity(null, "prof-1", null, "sess-1")

    @Test
    fun `the body carries the visitor, the session and the device, and no source id`() {
        val body = handshakeBody(identity)
        assertEquals("sess-1", body["sessionId"]!!.jsonPrimitive.content)
        assertEquals("""{"profileId":"prof-1"}""", body["identification"].toString())
        assertTrue(body.containsKey("device"))
    }

    @Test
    fun `a full answer yields token, segments, assignments and flags`() {
        val answer =
            parseHandshake(
                """{"token":"t","expiresAt":"2026-12-05T00:00:00Z","segments":["s1","s2"],
                "assignments":[{"experienceId":"e1","name":"hero","variantId":"v1","variantKey":"B","control":false,"stored":true},
                {"experienceId":"e2","variantId":null,"variantKey":null,"control":true,"stored":false}],
                "flags":{"dark":{"value":true,"variationId":7,"valueType":"boolean"}}}""",
            )!!
        assertEquals("t", answer.token)
        assertEquals(listOf("s1", "s2"), answer.segments)
        assertEquals(2, answer.assignments.size)
        assertEquals("hero", answer.assignments[0].name)
        assertEquals("B", answer.assignments[0].variantKey)
        assertTrue(answer.assignments[1].control)
        assertNull(answer.assignments[1].variantKey)
        assertEquals(7L, answer.flags.getValue("dark").variationId)
        assertEquals("dark", answer.flags.getValue("dark").key)
    }

    @Test
    fun `missing arrays are empty, a non-object answer is null`() {
        val answer = parseHandshake("""{"token":"t"}""")!!
        assertTrue(answer.assignments.isEmpty())
        assertTrue(answer.flags.isEmpty())
        assertTrue(answer.segments.isEmpty())
        assertNull(parseHandshake("nope"))
        assertNull(parseHandshake(null))
        assertNull(parseHandshake("""{"assignments":[]}"""))
    }

    @Test
    fun `an assignment with no experience id is dropped`() {
        val answer = parseHandshake("""{"token":"t","assignments":[{"variantKey":"A"},{"experienceId":"e1"}]}""")!!
        assertEquals(listOf("e1"), answer.assignments.map { it.experienceId })
    }
}

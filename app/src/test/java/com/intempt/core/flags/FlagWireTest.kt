package com.intempt.core.flags

import com.intempt.core.types.FlagErrorCode
import com.intempt.core.types.FlagErrorKind
import com.intempt.core.types.FlagReason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The flag module's pure wire decisions: the `flags` object of a `/v1/choose` answer and the typed read. */
class FlagWireTest {
    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

    private fun flag(json: String): RawFlag = rawFlagOf(obj(json))

    // ---- identity ----------------------------------------------------------------------------

    @Test
    fun `a context is answerable with a userId or a profileId`() {
        assertTrue(FlagIdentity(null, "u", null).isAnswerable())
        assertTrue(FlagIdentity("p", null, null).isAnswerable())
        assertTrue(FlagIdentity(" ", "u", null).isAnswerable())
        assertFalse(FlagIdentity(" ", " ", null).isAnswerable())
        assertFalse(FlagIdentity(null, null, "sess").isAnswerable())
    }

    @Test
    fun `an identity keeps what it was given`() {
        val who = FlagIdentity("p", "u", "x")
        assertEquals("p", who.profileId)
        assertEquals("u", who.userId)
        assertEquals("x", who.sessionId)
    }

    @Test
    fun `the exposure identification names the visitor and never a source`() {
        assertEquals(
            """{"profileId":"prof-1","userId":"user-1"}""",
            identificationJson(FlagIdentity("prof-1", "user-1", "sess-1")).toString(),
        )
        assertEquals("""{"profileId":"prof-1"}""", identificationJson(FlagIdentity("prof-1", " ", null)).toString())
    }

    @Test
    fun `the cache key covers the key and both ids, and cannot collide`() {
        val base = FlagIdentity("p", "u1", null).cacheKey("k")
        assertNotEquals(base, FlagIdentity("p", "u2", null).cacheKey("k"))
        assertNotEquals(base, FlagIdentity("p2", "u1", null).cacheKey("k"))
        assertNotEquals(base, FlagIdentity("p", "u1", null).cacheKey("k2"))
        assertEquals(base, FlagIdentity("p", "u1", "other-session").cacheKey("k"))
        assertNotEquals(
            FlagIdentity(null, "a\",\"b", null).cacheKey("k"),
            FlagIdentity(null, "a", null).cacheKey("k\",\"b"),
        )
    }

    // ---- FlagValue parsing ------------------------------------------------------------------

    @Test
    fun `a served FlagValue keeps every field`() {
        val f =
            flag(
                """{"key":"k","value":true,"variationId":12,"valueType":"boolean",
                |"reason":"targeted","rule":2,"variant":"on"}
                """.trimMargin(),
            )
        assertEquals("k", f.key)
        assertEquals(JsonPrimitive(true), f.value)
        assertTrue(f.hasValue)
        assertEquals(12L, f.variationId)
        assertEquals("boolean", f.valueType)
        assertEquals("targeted", f.reason)
        assertEquals(2, f.rule)
        assertEquals("on", f.variant)
    }

    @Test
    fun `fields of the wrong type are dropped, never thrown`() {
        val f =
            flag(
                """{"key":5,"variationId":"12","valueType":1,"reason":{},"rule":"2","variant":[],
                |"value":null}
                """.trimMargin(),
            )
        assertNull(f.key)
        assertNull(f.variationId)
        assertNull(f.valueType)
        assertNull(f.reason)
        assertNull(f.rule)
        assertNull(f.variant)
        assertFalse(f.hasValue)
        assertFalse(flag("""{"key":"k"}""").hasValue)
        assertNull(flag("""{"key":"k","variationId":true,"rule":false}""").variationId)
        assertNull(flag("""{"key":"k","rule":false}""").rule)
    }

    @Test
    fun `an empty reason reads as none`() {
        assertNull(flag("""{"key":"k","reason":""}""").reason)
    }

    // ---- outcomes ---------------------------------------------------------------------------

    @Test
    fun `a choose call classifies transport failures with the key`() {
        val timeout = flagsOutcomeOf("k", FlagHttpResponse(0, null, true)).error!!
        assertEquals(FlagErrorKind.TIMEOUT, timeout.kind)
        assertNull(timeout.status)
        assertEquals("k", timeout.key)
        assertEquals(FlagErrorKind.NETWORK, flagsOutcomeOf("k", FlagHttpResponse(0, null, false)).error!!.kind)
        val notFound = flagsOutcomeOf("k", FlagHttpResponse(404, "{}", false))
        assertTrue(notFound.flags.isEmpty())
        assertEquals(404, notFound.error!!.status)
        assertEquals(FlagErrorKind.BAD_REQUEST, notFound.error!!.kind)
        assertEquals(FlagErrorKind.AUTH, flagsOutcomeOf("k", FlagHttpResponse(401, "", false)).error!!.kind)
    }

    @Test
    fun `a choose answer is an object, anything else is a parse error`() {
        val ok = flagsOutcomeOf("k", FlagHttpResponse(200, """{"choices":[],"flags":{"k":{"value":1}}}""", false))
        assertNull(ok.error)
        assertEquals("k", ok.flags["k"]!!.key)
        for (body in listOf("[]", "nope", null, "1")) {
            val bad = flagsOutcomeOf("k", FlagHttpResponse(200, body, false))
            assertTrue(bad.flags.isEmpty())
            assertEquals(FlagErrorKind.PARSE, bad.error!!.kind)
            assertEquals(200, bad.error!!.status)
        }
        assertNull(flagsOutcomeOf("k", FlagHttpResponse(299, "{}", false)).error)
        assertEquals(FlagErrorKind.BAD_REQUEST, flagsOutcomeOf("k", FlagHttpResponse(300, "{}", false)).error!!.kind)
        assertEquals(FlagErrorKind.BAD_REQUEST, flagsOutcomeOf("k", FlagHttpResponse(199, "{}", false)).error!!.kind)
    }

    @Test
    fun `the flags object keeps its object entries, a value with no key field takes its map key`() {
        val ok =
            flagsOutcomeOf(
                null,
                FlagHttpResponse(
                    200,
                    """{"flags":{"a":{"value":1},"x":1,"n":null,"b":{"key":"bb","value":2}}}""",
                    false,
                ),
            )
        assertNull(ok.error)
        assertEquals(setOf("a", "b"), ok.flags.keys)
        assertEquals("a", ok.flags["a"]!!.key)
        assertEquals("bb", ok.flags["b"]!!.key)
        for (body in listOf("""{"flags":[]}""", """{"flags":"x"}""", """{"choices":[]}""")) {
            val none = flagsOutcomeOf(null, FlagHttpResponse(200, body, false))
            assertTrue(none.flags.isEmpty())
            assertNull(none.error)
        }
        val failed = flagsOutcomeOf(null, FlagHttpResponse(503, """{"flags":{"a":{}}}""", false))
        assertTrue(failed.flags.isEmpty())
        assertEquals(FlagErrorKind.SERVER, failed.error!!.kind)
        assertNull(failed.error!!.key)
    }

    // ---- typed reads (F30) ------------------------------------------------------------------

    @Test
    fun `the default names the expected type`() {
        assertEquals(FlagValueType.BOOLEAN, expectedTypeOf(false))
        assertEquals(FlagValueType.STRING, expectedTypeOf(""))
        assertEquals(FlagValueType.NUMBER, expectedTypeOf(1.0))
        assertEquals(FlagValueType.NUMBER, expectedTypeOf(1))
        assertEquals(FlagValueType.JSON, expectedTypeOf(JsonObject(emptyMap())))
        assertEquals(FlagValueType.JSON, expectedTypeOf(JsonArray(emptyList())))
        assertEquals(FlagValueType.JSON, expectedTypeOf(mapOf("a" to 1)))
        assertNull(expectedTypeOf(null))
        assertEquals(listOf("boolean", "string", "number", "json"), FlagValueType.entries.map { it.wire })
    }

    @Test
    fun `values match their JSON type and a declared valueType must agree`() {
        assertTrue(matchesType(FlagValueType.BOOLEAN, JsonPrimitive(true), null))
        assertFalse(matchesType(FlagValueType.BOOLEAN, JsonPrimitive("true"), null))
        assertFalse(matchesType(FlagValueType.BOOLEAN, JsonPrimitive(1), null))
        assertTrue(matchesType(FlagValueType.STRING, JsonPrimitive("x"), null))
        assertFalse(matchesType(FlagValueType.STRING, JsonPrimitive(1), null))
        assertFalse(matchesType(FlagValueType.STRING, JsonObject(emptyMap()), null))
        assertTrue(matchesType(FlagValueType.NUMBER, JsonPrimitive(1.5), null))
        assertFalse(matchesType(FlagValueType.NUMBER, JsonPrimitive("1"), null))
        assertFalse(matchesType(FlagValueType.NUMBER, JsonPrimitive(true), null))
        assertFalse(matchesType(FlagValueType.NUMBER, JsonArray(emptyList()), null))
        assertTrue(matchesType(FlagValueType.JSON, JsonPrimitive(3), null))
        assertTrue(matchesType(FlagValueType.JSON, JsonArray(emptyList()), "json"))
        assertFalse(matchesType(FlagValueType.JSON, JsonArray(emptyList()), "string"))
        assertFalse(matchesType(FlagValueType.BOOLEAN, JsonPrimitive(true), "string"))
        assertTrue(matchesType(FlagValueType.BOOLEAN, JsonPrimitive(true), "boolean"))
    }

    @Test
    fun `a served value of the expected type comes back with every answer field`() {
        val served =
            flag(
                """{"key":"k","value":"blue","variationId":3,"valueType":"string","reason":"targeted",
                |"rule":1,"variant":"v"}
                """.trimMargin(),
            )
        val d = typedDetail(served, "red")
        assertEquals("blue", d.value)
        assertEquals(FlagReason.TARGETED, d.reason)
        assertNull(d.errorCode)
        assertNull(d.error)
        assertEquals(3L, d.variationId)
        assertEquals("string", d.valueType)
        assertEquals(1, d.rule)
        assertEquals("v", d.variant)
    }

    @Test
    fun `a wrong type is TYPE_MISMATCH with the default, never a coercion`() {
        val d = typedDetail(flag("""{"key":"k","value":"false","valueType":"string","reason":"targeted"}"""), true)
        assertEquals(true, d.value)
        assertEquals(FlagReason.ERROR, d.reason)
        assertEquals(FlagErrorCode.TYPE_MISMATCH, d.errorCode)
        assertEquals("string", d.valueType)
        assertNull(d.error)
    }

    @Test
    fun `nothing served keeps the server reason and the default`() {
        val d = typedDetail(flag("""{"key":"k","value":null,"reason":"killed","valueType":"boolean"}"""), false)
        assertEquals(false, d.value)
        assertEquals(FlagReason.KILLED, d.reason)
        assertNull(d.errorCode)
        assertEquals(FlagReason.OFF, typedDetail(flag("""{"key":"k"}"""), 1.0).reason)
    }

    @Test
    fun `a null default accepts any type and a json default gets the raw element`() {
        assertEquals(5L, typedDetail(flag("""{"key":"k","value":5}"""), null).value)
        assertEquals(JsonPrimitive(5), typedDetail(flag("""{"key":"k","value":5}"""), JsonNull).value)
        val arr = typedDetail(flag("""{"key":"k","value":[1,2],"valueType":"json"}"""), JsonArray(emptyList()))
        assertEquals(Json.parseToJsonElement("[1,2]"), arr.value)
        assertEquals(1.5, typedDetail(flag("""{"key":"k","value":1.5}"""), 0.0).value)
    }

    @Test
    fun `a served JSON null returns the default, so null comes back only for a null default`() {
        assertEquals("d", typedDetail(flag("""{"key":"k","value":null}"""), "d").value)
        assertEquals(7.0, typedDetail(flag("""{"key":"k"}"""), 7.0).value)
        assertNull(typedDetail(flag("""{"key":"k","value":null}"""), null).value)
    }

    @Test
    fun `a Map or List default is typed json but unwraps a served scalar like any other non-JsonElement default`() {
        assertEquals("x", typedDetail(flag("""{"key":"k","value":"x","valueType":"json"}"""), mapOf("a" to 1)).value)
        assertEquals(5L, typedDetail(flag("""{"key":"k","value":5,"valueType":"json"}"""), listOf(1)).value)
        assertEquals(
            Json.parseToJsonElement("""{"a":1}"""),
            typedDetail(flag("""{"key":"k","value":{"a":1},"valueType":"json"}"""), mapOf("a" to 1)).value,
        )
    }

    // Beso ruling 2026-11-27: jsonVariation types by the default's JSON kind, as Node's expectedType.
    @Test
    fun `a json scalar default names its own type and a JsonNull default names none`() {
        assertEquals(FlagValueType.BOOLEAN, expectedTypeOf(JsonPrimitive(false)))
        assertEquals(FlagValueType.STRING, expectedTypeOf(JsonPrimitive("")))
        assertEquals(FlagValueType.STRING, expectedTypeOf(JsonPrimitive("true")))
        assertEquals(FlagValueType.NUMBER, expectedTypeOf(JsonPrimitive(0)))
        assertEquals(FlagValueType.NUMBER, expectedTypeOf(JsonPrimitive(1.5)))
        assertNull(expectedTypeOf(JsonNull))
    }

    @Test
    fun `a json scalar default gets a served value of its kind back as the raw element`() {
        assertEquals(JsonPrimitive(true), typedDetail(flag("""{"key":"k","value":true}"""), JsonPrimitive(false)).value)
        assertEquals(JsonPrimitive("b"), typedDetail(flag("""{"key":"k","value":"b"}"""), JsonPrimitive("a")).value)
        assertEquals(JsonPrimitive(5), typedDetail(flag("""{"key":"k","value":5}"""), JsonPrimitive(0)).value)
    }

    @Test
    fun `a json scalar default rejects any other kind as TYPE_MISMATCH with the default`() {
        val fallback = JsonPrimitive(false)
        listOf(
            """{"key":"k","value":"false"}""",
            """{"key":"k","value":0}""",
            """{"key":"k","value":{"a":1}}""",
            """{"key":"k","value":[true]}""",
            """{"key":"k","value":true,"valueType":"json"}""",
        ).forEach { json ->
            val d = typedDetail(flag(json), fallback)
            assertEquals(json, fallback, d.value)
            assertEquals(json, FlagReason.ERROR, d.reason)
            assertEquals(json, FlagErrorCode.TYPE_MISMATCH, d.errorCode)
        }
        assertEquals(JsonPrimitive(0), typedDetail(flag("""{"key":"k","value":"0"}"""), JsonPrimitive(0)).value)
        assertEquals(JsonPrimitive("a"), typedDetail(flag("""{"key":"k","value":1}"""), JsonPrimitive("a")).value)
    }

    @Test
    fun `a JsonNull default checks nothing and gets the raw element`() {
        val d = typedDetail(flag("""{"key":"k","value":"x","valueType":"string","reason":"targeted"}"""), JsonNull)
        assertEquals(JsonPrimitive("x"), d.value)
        assertEquals(FlagReason.TARGETED, d.reason)
        assertNull(d.errorCode)
        assertEquals(JsonNull, typedDetail(flag("""{"key":"k","value":null}"""), JsonNull).value)
    }

    @Test
    fun `a reason override marks a cached answer`() {
        val d = typedDetail(flag("""{"key":"k","value":true,"reason":"targeted"}"""), false, FlagReason.CACHED)
        assertEquals(true, d.value)
        assertEquals(FlagReason.CACHED, d.reason)
    }

    // ---- stream -----------------------------------------------------------------------------

    // ---- warnings ---------------------------------------------------------------------------

    @Test
    fun `a warning is logged once per id and the set is bounded`() {
        val seen = mutableListOf<String>()
        val w = WarnOnce({ seen += it }, max = 2)
        w.warn("a", "A")
        w.warn("a", "A again")
        w.warn("b", "B")
        assertEquals(listOf("A", "B"), seen)
        w.warn("c", "C")
        w.warn("a", "A after reset")
        assertEquals(listOf("A", "B", "C", "A after reset"), seen)
    }
}

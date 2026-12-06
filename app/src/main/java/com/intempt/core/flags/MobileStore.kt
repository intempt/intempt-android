package com.intempt.core.flags

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What a mobile source holds after the handshake (C-5.7): every assignment and flag of the visitor,
 * read by key with no request. An event of the stream replaces a whole set, so a malformed one
 * leaves the store as it was. Pure: no android.* import.
 */
internal class MobileStore {
    private val lock = Any()
    private var assignments: List<Assignment> = emptyList()
    private var flags: Map<String, RawFlag> = emptyMap()
    private var segments: List<String> = emptyList()
    private var loaded = false

    val isLoaded: Boolean get() = synchronized(lock) { loaded }

    fun load(handshake: Handshake) =
        synchronized(lock) {
            assignments = handshake.assignments
            flags = handshake.flags
            segments = handshake.segments
            loaded = true
        }

    /** By experience name, else by id. */
    fun assignment(key: String): Assignment? =
        synchronized(lock) { assignments.firstOrNull { it.name == key } ?: assignments.firstOrNull { it.experienceId == key } }

    fun flag(key: String): RawFlag? = synchronized(lock) { flags[key] }

    fun flags(): Map<String, RawFlag> = synchronized(lock) { flags }

    fun segments(): List<String> = synchronized(lock) { segments }

    fun apply(
        event: String,
        data: String,
    ) {
        val parsed = runCatching { Json.parseToJsonElement(data) }.getOrNull() ?: return
        synchronized(lock) {
            when (event) {
                "assignments" -> if (parsed is JsonArray) assignments = assignmentsOf(parsed)
                "flags" -> if (parsed is JsonObject) flags = flagsOf(parsed)
                "segments" -> if (parsed is JsonArray) segments = segmentsOf(parsed)
            }
        }
    }

    fun clear() =
        synchronized(lock) {
            assignments = emptyList()
            flags = emptyMap()
            segments = emptyList()
            loaded = false
        }

    fun persist(): String =
        synchronized(lock) {
            buildJsonObject {
                put("segments", JsonArray(segments.map { JsonPrimitive(it) }))
                put("assignments", buildJsonArray { assignments.forEach { add(assignmentJson(it)) } })
                put("flags", JsonObject(flags.mapValues { it.value.obj as JsonElement }))
            }.toString()
        }

    /** A corrupt string leaves the store empty and not loaded. */
    fun restore(text: String) {
        val obj = parseJsonObject(text) ?: return
        synchronized(lock) {
            assignments = assignmentsOf(obj["assignments"])
            flags = flagsOf(obj["flags"])
            segments = segmentsOf(obj["segments"])
            loaded = true
        }
    }

    private fun assignmentJson(a: Assignment): JsonObject =
        buildJsonObject {
            put("experienceId", a.experienceId)
            a.name?.let { put("name", it) }
            a.variantId?.let { put("variantId", it) }
            a.variantKey?.let { put("variantKey", it) }
            put("control", a.control)
            put("stored", a.stored)
        }
}

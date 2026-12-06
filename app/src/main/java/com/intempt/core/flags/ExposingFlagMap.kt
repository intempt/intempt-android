package com.intempt.core.flags

import com.intempt.core.types.FlagMap

/** [FlagMap] over [backing]; [onRead] records a key's exposure and owns the once-per-map dedup. */
internal class ExposingFlagMap(
    private val backing: Map<String, Any?>,
    private val onRead: (String) -> Unit,
) : FlagMap,
    Map<String, Any?> by backing {
    override fun get(key: String): Any? {
        onRead(key)
        return backing[key]
    }

    // Not backing.getOrDefault: Map.getOrDefault is API 24 and minSdk is 23.
    override fun getOrDefault(
        key: String,
        defaultValue: Any?,
    ): Any? {
        onRead(key)
        return if (backing.containsKey(key)) backing[key] else defaultValue
    }

    override val values: Collection<Any?>
        get() {
            backing.keys.forEach(onRead)
            return backing.values
        }

    override val entries: Set<Map.Entry<String, Any?>>
        get() {
            backing.keys.forEach(onRead)
            return backing.entries
        }

    override fun peek(key: String): Any? = backing[key]

    override fun snapshot(): Map<String, Any?> = LinkedHashMap(backing)

    override fun expose(key: String) = onRead(key)

    override fun equals(other: Any?): Boolean = backing == other

    override fun hashCode(): Int = backing.hashCode()

    override fun toString(): String = backing.toString()
}

internal fun emptyFlagMap(): FlagMap = ExposingFlagMap(emptyMap()) {}

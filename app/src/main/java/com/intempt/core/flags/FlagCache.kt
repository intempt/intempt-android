package com.intempt.core.flags

/**
 * The last-known answer per key, served for up to 24 h when a read fails with a timeout, a network,
 * a server or a parse error. Every successful read asks the server again; this is never a source of
 * fresh values. At most [CACHE_MAX] entries, oldest dropped.
 */
internal const val CACHE_TTL_MS = 24L * 60 * 60 * 1000
internal const val CACHE_MAX = 10_000

/** Reads arrive from any coroutine, so every access holds the one lock. Insertion order is age order. */
internal class FlagCache(
    private val clock: () -> Long,
    private val max: Int = CACHE_MAX,
) {
    private class Entry(val flag: RawFlag, val at: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    val size: Int get() = synchronized(lock) { entries.size }

    fun recall(id: String): RawFlag? =
        synchronized(lock) {
            val entry = entries[id] ?: return null
            if (clock() - entry.at > CACHE_TTL_MS) {
                entries.remove(id)
                return null
            }
            entry.flag
        }

    fun remember(
        id: String,
        flag: RawFlag,
    ) = synchronized(lock) {
        entries.remove(id)
        entries[id] = Entry(flag, clock())
        if (entries.size > max) entries.remove(entries.keys.first())
    }

    fun forget(id: String) {
        synchronized(lock) { entries.remove(id) }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }
}

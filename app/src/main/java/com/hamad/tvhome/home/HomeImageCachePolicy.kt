package com.hamad.tvhome.home

internal const val HOME_IMAGE_CACHE_RETENTION_MS = 60L * 24 * 60 * 60 * 1000
internal const val HOME_IMAGE_CACHE_MAX_INDEXED_ENTRIES = 2_048

internal data class CachedImageAccess(val key: String, val lastAccessMs: Long)

/** Returns expired and over-limit entries in least-recently-used order. */
internal object HomeImageCachePolicy {
    fun oldestKeysToEvict(
        entries: List<CachedImageAccess>,
        nowMs: Long,
        maxEntries: Int = HOME_IMAGE_CACHE_MAX_INDEXED_ENTRIES,
    ): List<String> {
        val oldestFirst = entries
            .groupBy { it.key }
            .map { (key, records) -> CachedImageAccess(key, records.maxOf { it.lastAccessMs }) }
            .sortedWith(compareBy<CachedImageAccess> { it.lastAccessMs }.thenBy { it.key })

        val cutoff = nowMs - HOME_IMAGE_CACHE_RETENTION_MS
        val expired = oldestFirst.filter { it.lastAccessMs <= cutoff }
        val recent = oldestFirst.filter { it.lastAccessMs > cutoff }
        val overflowCount = (recent.size - maxEntries.coerceAtLeast(0)).coerceAtLeast(0)
        return (expired + recent.take(overflowCount)).map { it.key }
    }
}

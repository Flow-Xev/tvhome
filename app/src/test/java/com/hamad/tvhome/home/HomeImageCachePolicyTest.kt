package com.hamad.tvhome.home

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeImageCachePolicyTest {
    @Test
    fun entriesExpireAtSixtyDaysAndAreReturnedOldestFirst() {
        val now = HOME_IMAGE_CACHE_RETENTION_MS * 3
        val entries = listOf(
            CachedImageAccess("oldest", now - HOME_IMAGE_CACHE_RETENTION_MS - 1),
            CachedImageAccess("boundary", now - HOME_IMAGE_CACHE_RETENTION_MS),
            CachedImageAccess("fresh", now - HOME_IMAGE_CACHE_RETENTION_MS + 1),
        )

        assertEquals(listOf("oldest", "boundary"), HomeImageCachePolicy.oldestKeysToEvict(entries, now))
    }

    @Test
    fun overLimitEntriesEvictLeastRecentlyUsedFirst() {
        val now = HOME_IMAGE_CACHE_RETENTION_MS * 3
        val entries = listOf(
            CachedImageAccess("most-recent", now - 1_000),
            CachedImageAccess("least-recent", now - 3_000),
            CachedImageAccess("middle", now - 2_000),
        )

        assertEquals(listOf("least-recent"), HomeImageCachePolicy.oldestKeysToEvict(entries, now, maxEntries = 2))
    }

    @Test
    fun repeatedKeysKeepTheirNewestAccessTime() {
        val now = HOME_IMAGE_CACHE_RETENTION_MS * 3
        val entries = listOf(
            CachedImageAccess("same-key", now - HOME_IMAGE_CACHE_RETENTION_MS - 1),
            CachedImageAccess("same-key", now - 100),
        )

        assertEquals(emptyList<String>(), HomeImageCachePolicy.oldestKeysToEvict(entries, now))
    }
}

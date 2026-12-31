package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SitePreviewCacheTest {
    @Test
    fun freshnessHonorsTtlWindow() {
        val ttl = SitePreviewCache.CACHE_TTL_MS
        assertTrue(SitePreviewCache.isFresh(fetchedAtMs = 10_000L, nowMs = 10_000L, ttlMs = ttl))
        assertTrue(SitePreviewCache.isFresh(fetchedAtMs = 10_000L, nowMs = 10_000L + ttl - 1L, ttlMs = ttl))
        assertFalse(SitePreviewCache.isFresh(fetchedAtMs = 10_000L, nowMs = 10_000L + ttl, ttlMs = ttl))
        assertFalse(SitePreviewCache.isFresh(fetchedAtMs = 10_000L, nowMs = 9_999L, ttlMs = ttl))
    }

    @Test
    fun expiredEntriesAreEvictedOnRead() {
        SitePreviewCache.clear()
        SitePreviewCache.putForTest(
            SitePreviewCache.Entry(
                siteName = "TestSite",
                items = emptyList(),
                lastPage = 1,
                hasNext = true,
                fetchedAtMs = 1_000L,
            )
        )
        assertNotNull(SitePreviewCache.getFresh("TestSite", nowMs = 2_000L))
        assertEquals(1, SitePreviewCache.getFresh("TestSite", nowMs = 2_000L)?.lastPage)
        assertNull(SitePreviewCache.getFresh("TestSite", nowMs = 1_000L + SitePreviewCache.CACHE_TTL_MS + 1L))
        SitePreviewCache.clear()
    }
}

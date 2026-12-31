package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@Suppress("DEPRECATION_ERROR", "DEPRECATION")
class DirectPlayGeneratorTest {

    @Before
    fun clearCache() {
        DirectPlayGenerator.needsLoadFirst.clear()
    }

    @Test
    fun warmableLinkAcceptsVideoM3u8AndDashOnly() {
        val video = ExtractorLink("s", "n", "https://example.com/v.mp4", "", Qualities.P720.value, ExtractorLinkType.VIDEO)
        val hls = ExtractorLink("s", "n", "https://example.com/v.m3u8", "", Qualities.P720.value, ExtractorLinkType.M3U8)
        val dash = ExtractorLink("s", "n", "https://example.com/v.mpd", "", Qualities.P720.value, ExtractorLinkType.DASH)
        val magnet = ExtractorLink("s", "n", "magnet:?xt=urn:btih:123", "", Qualities.P720.value, ExtractorLinkType.MAGNET)
        val blank = ExtractorLink("s", "n", "", "", Qualities.P720.value, ExtractorLinkType.VIDEO)

        assertTrue(DirectPlayGenerator.isDirectWarmableLink(video))
        assertTrue(DirectPlayGenerator.isDirectWarmableLink(hls))
        assertTrue(DirectPlayGenerator.isDirectWarmableLink(dash))
        assertFalse(DirectPlayGenerator.isDirectWarmableLink(magnet))
        assertFalse(DirectPlayGenerator.isDirectWarmableLink(blank))
    }

    @Test
    fun needsLoadFirstCacheStoresPerPluginHints() {
        DirectPlayGenerator.needsLoadFirst["DirectSite"] = false
        DirectPlayGenerator.needsLoadFirst["LoadFirstSite"] = true

        assertEquals(false, DirectPlayGenerator.needsLoadFirst["DirectSite"])
        assertEquals(true, DirectPlayGenerator.needsLoadFirst["LoadFirstSite"])
        assertEquals(null, DirectPlayGenerator.needsLoadFirst["UnknownSite"])
    }
}

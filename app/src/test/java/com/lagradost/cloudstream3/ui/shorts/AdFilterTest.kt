package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdFilterTest {
    @Test
    fun adLinks() {
        assertTrue(AdFilter.isAdLink("https://ads.example.com/1.mp4"))
        assertTrue(AdFilter.isAdLink("https://s.magsrv.com/v/1.mp4"))
        assertTrue(AdFilter.isAdLink("https://cdn.example.com/ads/game.mp4?x=1"))
        assertTrue(AdFilter.isAdLink("https://cdn.example.com/video/preroll_1.mp4"))
    }

    @Test
    fun normalLinks() {
        assertFalse(AdFilter.isAdLink("https://cdn.example.com/videos/1/720p.mp4"))
        assertFalse(AdFilter.isAdLink("https://uploads.example.com/heads/loads/1.mp4"))
        assertFalse(AdFilter.isAdLink("https://example.com/v.m3u8?ad=/ads/"))
    }

    @Test
    fun comparesTheLength() {
        assertTrue(AdFilter.isOtherVideo(600, true, 30))
        assertTrue(AdFilter.isOtherVideo(40, true, 15))
        assertFalse(AdFilter.isOtherVideo(40, true, 41))
        assertFalse(AdFilter.isOtherVideo(120, false, 95))
        assertFalse(AdFilter.isOtherVideo(null, false, 15))
    }
}

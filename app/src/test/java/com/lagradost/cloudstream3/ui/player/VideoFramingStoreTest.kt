package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VideoFramingStoreTest {
    @Before
    fun reset() {
        VideoFramingStore.clearMemory()
    }

    @Test
    fun saveAndRestore() {
        val framing = VideoFramingStore.Framing(1.8f, 0.12f, -0.05f)
        VideoFramingStore.put("https://example.com/video.mp4", framing)
        assertEquals(framing, VideoFramingStore.get("https://example.com/video.mp4"))
    }

    @Test
    fun resetAtOneXRemovesEntry() {
        VideoFramingStore.put("https://example.com/a", VideoFramingStore.Framing(2f, 0.1f, 0.1f))
        VideoFramingStore.put("https://example.com/a", VideoFramingStore.Framing(1.0f, 0f, 0f))
        assertNull(VideoFramingStore.get("https://example.com/a"))

        VideoFramingStore.put("https://example.com/b", VideoFramingStore.Framing(1.5f, 0.2f, 0f))
        VideoFramingStore.remove("https://example.com/b")
        assertNull(VideoFramingStore.get("https://example.com/b"))
    }

    @Test
    fun lruEvictsOldestBeyond500() {
        for (i in 0 until VideoFramingStore.MAX_ENTRIES) {
            VideoFramingStore.put("https://example.com/v$i", VideoFramingStore.Framing(1.4f, 0.1f, 0f))
        }
        // Touch the oldest so it is no longer the eviction candidate.
        VideoFramingStore.get("https://example.com/v0")
        VideoFramingStore.put("https://example.com/new", VideoFramingStore.Framing(1.6f, 0.05f, 0.05f))
        assertEquals(VideoFramingStore.MAX_ENTRIES, VideoFramingStore.snapshot().size)
        assertTrue(VideoFramingStore.get("https://example.com/v0") != null)
        assertNull(VideoFramingStore.get("https://example.com/v1"))
        assertTrue(VideoFramingStore.get("https://example.com/new") != null)
    }

    @Test
    fun normalizationIgnoresWhitespaceAndFragment() {
        VideoFramingStore.put("  https://example.com/watch?v=1#t=30  ", VideoFramingStore.Framing(2.2f, -0.1f, 0.04f))
        val restored = VideoFramingStore.get("https://example.com/watch?v=1")
        assertEquals(2.2f, restored!!.scale, 0.0001f)
        assertEquals("https://example.com/watch?v=1", VideoFramingStore.normalizeKey(" https://example.com/watch?v=1#frag "))
    }

    @Test
    fun serializeRoundTripKeepsFraming() {
        val map = linkedMapOf(
            "https://example.com/one" to VideoFramingStore.Framing(1.3f, 0.2f, -0.3f),
        )
        val restored = VideoFramingStore.deserialize(VideoFramingStore.serialize(map))
        assertEquals(map["https://example.com/one"], restored["https://example.com/one"])
    }
}

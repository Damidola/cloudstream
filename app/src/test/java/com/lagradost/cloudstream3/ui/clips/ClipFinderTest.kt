package com.lagradost.cloudstream3.ui.clips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipFinderTest {
    private val page = "https://www.example.com/search?q=a"

    private fun find(html: String) = ClipFinder.find(html, page)

    @Test
    fun findsClipInsideOfLink() {
        val found = find(
            """<a class="x" href="/video/1/first/"><img src="https://cdn.example.net/1.jpg?x=1"
                data-preview="//cdn.example.net/1.mp4?a=1&amp;b=2"></a>
               <a href="/video/2/"><img src="/2.jpg"></a>"""
        ).single()
        assertEquals("https://cdn.example.net/1.mp4?a=1&b=2", found.url)
        assertEquals(listOf("example.com/video/1/first", "example.net/1.jpg"), found.keys)
        // Plugins may use another subdomain
        assertEquals(found.keys[0], ClipFinder.pageKey("https://m.example.com/video/1/first"))
        assertEquals(found.keys[1], ClipFinder.posterKey("https://cdn.example.net/1.jpg?x=2"))
    }

    @Test
    fun findsClipAroundAndOnLink() {
        val around = find(
            """<div data-video-preview="/get_file/1/1_preview.mp4/"><a href="/v/1">
                <img data-original="/t/1.jpg"></a></div><a href="/v/2">"""
        ).single()
        assertEquals("https://www.example.com/get_file/1/1_preview.mp4/", around.url)
        assertEquals(listOf("example.com/v/1", "example.com/t/1.jpg"), around.keys)

        val on = find("""<a href="/v/3" data-webm="https://cdn.example.net/3.webm">3</a>""").single()
        assertEquals(listOf("example.com/v/3"), on.keys)
    }

    @Test
    fun ignoresNormalPictures() {
        assertTrue(find("""<a href="/v/1"><img data-src="/a.webp" data-lazy="/b.gif"></a>""").isEmpty())
    }

    @Test
    fun onlyKnownNumberedPicturesAreFrames() {
        val frames = ClipFinder.framesOf(
            "https://a.com/contents/videos_screenshots/1000/1234/320x180/5.jpg"
        )
        assertEquals("https://a.com/contents/videos_screenshots/1000/1234/320x180/1.jpg", frames[0])
        assertEquals("https://a.com/contents/videos_screenshots/1000/1234/320x180/10.jpg", frames[9])
        assertTrue(ClipFinder.framesOf("https://a.com/posters/300x450/12.jpg").isEmpty())
    }
}

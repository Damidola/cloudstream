package com.lagradost.cloudstream3.ui.clips

import org.junit.Assert.assertEquals
import org.junit.Test

class LengthFinderTest {
    private fun find(html: String) = LengthFinder.find(html, "https://www.example.com/search")

    private val both = mapOf("example.com/v/1" to 754, "example.com/v/2" to 3661)

    @Test
    fun insideOfTheLink() = assertEquals(
        both, find(
            """<li><a href="/v/1"><img src="1.jpg"><span class="time">12:34</span></a></li>
               <li><a href="/v/2"><img src="2.jpg"><span class="time">HD 1:01:01</span></a></li>"""
        )
    )

    @Test
    fun afterTheLink() = assertEquals(
        both, find(
            """<li><div><a href="/v/1"><img></a></div><div><span>12:34</span></div></li>
               <li><div><a href="/v/2"><img></a></div><div><span>1:01:01</span></div></li>"""
        )
    )

    @Test
    fun beforeTheLink() = assertEquals(
        both, find(
            """<li><span>12:34</span><a href="/v/1"><img></a></li>
               <li><span>1:01:01</span><a href="/v/2"><img></a></li>"""
        )
    )

    @Test
    fun nothingWithoutLinks() = assertEquals(emptyMap<String, Int>(), find("<p>12:34</p><p>5</p>"))
}

package com.lagradost.cloudstream3.ui.home

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryParserTest {
    private fun page(html: String, url: String = "https://www.example.com/categories/") =
        Jsoup.parse(html, url)

    @Test
    fun findsThePageWithCategories() {
        val found = CategoryParser.listPages(
            page("""<a href="/tags/">T</a><a href="/categories/">C</a><a href="/categories">C</a>
                <a href="/categories/one/">1</a><a href="https://other.net/categories/">O</a>""")
        )
        assertEquals(listOf("https://www.example.com/categories/", "https://www.example.com/tags/"), found)
    }

    @Test
    fun readsNameCountAndImage() {
        val names = listOf("one", "two", "three", "four", "five-six")
        val links = names.joinToString("") {
            """<div><a href="/categories/$it/"><img data-src="/i/$it.jpg" src="data:x"><b>$it</b></a>
                <span>1 234 videos</span></div>"""
        }
        val videos = (1..20).joinToString("") { """<a href="/video/$it/some-video-$it/">V</a>""" }
        val found = CategoryParser.parse(page("$links<a href='/categories/2/'>2</a>$videos"))
        assertEquals(names, found.map { it.name })
        assertEquals(
            SiteCategory(
                "one", "https://www.example.com/categories/one/", 1234,
                "https://www.example.com/i/one.jpg"
            ), found[0]
        )
    }

    @Test
    fun readsPlainLinks() {
        val found = CategoryParser.parse(
            page((1..6).joinToString("") { """<li><a href="/c?cat=x$it">Name $it (12,34$it)</a></li>""" })
        )
        assertEquals(6, found.size)
        assertEquals("Name 1", found[0].name)
        assertEquals(12341, found[0].count)
    }

    @Test
    fun counts() {
        assertEquals(12345, CategoryParser.count("12 345 videos"))
        assertEquals(12345, CategoryParser.count("(12,345)"))
        assertEquals(12300, CategoryParser.count("12.3K"))
        assertNull(CategoryParser.count("18 years"))
    }

    @Test
    fun lastPage() {
        val url = "https://www.example.com/categories/one/"
        assertEquals(
            315, CategoryParser.lastPage(
                page("""<a href="/categories/one/2/">2</a><a href="/categories/one/3/">3</a>
                    <a href="/categories/one/315/">Last</a><a href="/video/7/">900</a>""", url)
            )
        )
        assertNull(CategoryParser.lastPage(page("<a href='/video/7/'>V</a>", url)))
    }

    @Test
    fun requestIsMadeLikeTheKnownOnes() {
        val old = SiteCategory("One", "https://www.example.com/categories/one/")
        val new = SiteCategory("Two", "https://www.example.com/categories/two/")
        fun data(vararg known: String) =
            CategoryParser.requestData(known.toList(), listOf(new, old), new)

        assertEquals(
            "https://example.com/categories/two/?page=",
            data("https://example.com/new/", "https://example.com/categories/one/?page=")
        )
        assertEquals("two", data("latest", "one"))
        assertEquals("https://www.example.com/categories/two/", data("https://example.com/new/"))
        assertNull(data("latest", "stone"))
        assertTrue(CategoryParser.requestData(emptyList(), listOf(new), new) == null)
    }

    @Test
    fun othersAreThoseThePluginDoesNotHave() {
        fun category(name: String, path: String) = SiteCategory(name, "https://example.com/$path")
        val all = listOf(
            category("Two", "categories/two/"), category("New name", "categories/one/"),
            category("Known", "categories/other/"), category("alpha", "tags/alpha/")
        )
        val found = CategoryParser.others(
            listOf("https://www.example.com/categories/one/"), listOf("known"), all
        )
        assertEquals(listOf("alpha", "Two"), found.map { it.name })
    }

    @Test
    fun menusAreNoCategories() {
        val names = listOf("one", "two", "three", "four", "five", "login", "contact", "2")
        val found = CategoryParser.parse(
            page(names.joinToString("") { "<a href='/categories/$it/'>Name $it</a>" }),
            shapes = CategoryParser.shapesOf(List(3) { "https://example.com/categories/cat$it/" })
        )
        assertEquals(names.take(5).map { "Name $it" }, found.map { it.name })
    }

    @Test
    fun removedOnesAreSaved() {
        val all = mapOf("Site" to listOf("A", "B"))
        val saved = RemovedCategories.toJson(all + ("Empty" to emptyList()))
        assertEquals(all, RemovedCategories.fromJson(saved))
    }
}

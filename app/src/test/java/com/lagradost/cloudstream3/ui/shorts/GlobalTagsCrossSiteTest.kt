package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalTagsCrossSiteTest {
    @Test
    fun curatedGlobalTagsAreManyAndUnique() {
        val tags = ShortsTagEngine.CURATED_GLOBAL_TAGS
        assertTrue("only " + tags.size, tags.size >= 140)
        val keys = tags.map { ShortsTagEngine.normalizeKey(it.first) }
        assertEquals(keys.size, keys.toSet().size)
        val labels = tags.map { it.second.lowercase() }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun overlappingCategoriesOfAnyPluginsBecomeGlobalTags() {
        val regularA = listOf("/genre/zombie-party" to "Zombie Party", "/genre/anal" to "Anal")
        val regularB = listOf("zombie-party" to "Zombie Party", "x" to "Only Here")
        val list = ShortsTagEngine.buildGlobalTagList(listOf(regularA, regularB))
        assertTrue(list.any { ShortsTagEngine.normalizeKey(it.second) == "zombieparty" })
        assertTrue(list.none { it.second == "Only Here" })
        // Curated tags are always there
        assertTrue(list.any { it.first == "milf" })
    }

    @Test
    fun synonymSpellingsAreNotDuplicated() {
        val a = listOf("big-boobs" to "Big Boobs")
        val b = listOf("bigboobs" to "Big Boobs")
        val list = ShortsTagEngine.buildGlobalTagList(listOf(a, b))
        assertEquals(0, list.count { ShortsTagEngine.normalizeKey(it.second) == "bigboobs" })
        assertTrue(list.any { it.first == "bigtits" })
    }

    @Test
    fun regularPluginCategoriesMapGlobalTags() {
        // A formerly regular plugin only has mainPage categories
        val own = listOf("/cat/lesbian" to "Lesbian", "/cat/milf" to "MILF", "/cat/news" to "News")
        val mapped = ShortsTagEngine.mapGenresForSite(own, listOf("lesbian"), setOf("milf"))
        assertEquals(listOf("/cat/lesbian", "/cat/milf"), mapped)
    }
}

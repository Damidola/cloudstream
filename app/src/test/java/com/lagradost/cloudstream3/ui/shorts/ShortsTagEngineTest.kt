package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsTagEngineTest {

    @Test
    fun normalizeAndSynonymMatching() {
        assertEquals("bigtits", ShortsTagEngine.normalizeKey("tag:big-tits"))
        assertEquals("bigtits", ShortsTagEngine.normalizeKey("#Big Tits"))
        assertTrue(ShortsTagEngine.tagsMatch("big-tits", "Busty"))
        assertTrue(ShortsTagEngine.tagsMatch("bondage", "tied-up"))
        assertTrue(ShortsTagEngine.tagsMatch("bondage", "BDSM"))
        assertTrue(ShortsTagEngine.tagsMatch("russian", "Русское"))
        assertTrue(ShortsTagEngine.textMatchesTag("Hot homemade Russian couple", "russian"))
        assertTrue(ShortsTagEngine.textMatchesTag("Real amateur POV clip", "pov"))
        // Short tag word-boundary guard: "bj" must not match "object"
        assertFalse(ShortsTagEngine.textMatchesTag("Random object video", "bj"))
        assertTrue(ShortsTagEngine.textMatchesTag("Amazing BJ scene", "bj"))
    }

    @Test
    fun curatedGlobalTagsExpandedAndDeduplicated() {
        val plugin1 = listOf("homemade" to "#homemade", "custom1" to "#Custom1", "big-tits" to "Big Tits")
        val plugin2 = listOf("homemade" to "Homemade", "custom1" to "Custom1")
        val list = ShortsTagEngine.buildGlobalTagList(listOf(plugin1, plugin2))
        val keys = list.map { it.first }
        // No duplicates
        assertEquals(keys.size, keys.toSet().size)
        // Contains rich curated tags + shared plugin tag
        assertTrue(list.size >= 60)
        assertTrue("homemade" in keys)
        assertTrue("russian" in keys)
        assertTrue("bdsm" in keys)
        assertTrue("custom1" in keys)
        // Clean label preferred over # prefix
        assertEquals("Homemade", list.first { it.first == "homemade" }.second)
        assertEquals("Custom1", list.first { it.first == "custom1" }.second)
    }

    @Test
    fun pinAndUnpinReindexesCleanly() {
        var pins = emptyList<String>()
        pins = ShortsTagEngine.togglePin(pins, "homemade")
        pins = ShortsTagEngine.togglePin(pins, "russian")
        pins = ShortsTagEngine.togglePin(pins, "pov")

        assertEquals(1, ShortsTagEngine.pinRankOf(pins, "homemade"))
        assertEquals(2, ShortsTagEngine.pinRankOf(pins, "russian"))
        assertEquals(3, ShortsTagEngine.pinRankOf(pins, "pov"))

        // Unpin #1 -> #2 shifts to #1, #3 shifts to #2
        pins = ShortsTagEngine.togglePin(pins, "homemade")
        assertEquals(0, ShortsTagEngine.pinRankOf(pins, "homemade"))
        assertEquals(1, ShortsTagEngine.pinRankOf(pins, "russian"))
        assertEquals(2, ShortsTagEngine.pinRankOf(pins, "pov"))

        // Unpin #2 -> only #1 remains
        pins = ShortsTagEngine.togglePin(pins, "pov")
        assertEquals(1, ShortsTagEngine.pinRankOf(pins, "russian"))
        assertEquals(0, ShortsTagEngine.pinRankOf(pins, "pov"))
    }

    @Test
    fun superPriorityScoringRespectsExactPinOrder() {
        val profile = ShortsTagEngine.TagProfile(
            globalPinned = listOf("homemade", "russian", "pov"),
            globalIncluded = setOf("homemade", "russian", "pov", "blonde"),
        )
        val sPin1 = ShortsTagEngine.scoreMatch("Cute homemade video", emptyList(), profile)
        val sPin2 = ShortsTagEngine.scoreMatch("Hot russian girl", emptyList(), profile)
        val sPin3 = ShortsTagEngine.scoreMatch("POV clip", emptyList(), profile)
        val sRegular = ShortsTagEngine.scoreMatch("Blonde dancer", emptyList(), profile)
        val sNeutral = ShortsTagEngine.scoreMatch("Unrelated clip", emptyList(), profile)
        val sPin1And2 = ShortsTagEngine.scoreMatch("Homemade russian couple", emptyList(), profile)

        assertTrue("Pin #1 ($sPin1) > Pin #2 ($sPin2)", sPin1 > sPin2)
        assertTrue("Pin #2 ($sPin2) > Pin #3 ($sPin3)", sPin2 > sPin3)
        assertTrue("Pin #3 ($sPin3) >> Regular ($sRegular)", sPin3 > sRegular * 2)
        assertTrue("Regular ($sRegular) > Neutral ($sNeutral)", sRegular > sNeutral)
        assertEquals(0, sNeutral)
        assertTrue("Multi-pin match ($sPin1And2) > Single pin #1 ($sPin1)", sPin1And2 > sPin1)
    }

    @Test
    fun perPluginPinOutranksGlobalPinOfSameRank() {
        val profile = ShortsTagEngine.TagProfile(
            pluginPinned = listOf("cosplay"),
            globalPinned = listOf("russian"),
            globalIncluded = setOf("russian"),
        )
        val pluginPinScore = ShortsTagEngine.scoreMatch("Anime cosplay", emptyList(), profile)
        val globalPinScore = ShortsTagEngine.scoreMatch("Russian dance", emptyList(), profile)
        assertTrue(pluginPinScore > globalPinScore)
    }

    @Test
    fun nonMatchingPluginsUnaffectedWhileMatchingPluginsStronglyBoosted() {
        val nonMatchingPlugin = listOf("dance" to "Dance", "music" to "Music")
        val matchingPlugin = listOf("amateur" to "Amateur", "rus" to "Russian")

        val multNonMatch = ShortsTagEngine.sitePriorityMultiplier(
            siteTagsAndCategories = nonMatchingPlugin,
            globalPinned = listOf("homemade"),
            globalIncluded = setOf("homemade", "russian"),
        )
        assertEquals(1.0, multNonMatch, 0.0001)

        val multMatch = ShortsTagEngine.sitePriorityMultiplier(
            siteTagsAndCategories = matchingPlugin,
            globalPinned = listOf("homemade"),
            globalIncluded = setOf("homemade", "russian"),
        )
        assertTrue("Matching plugin should be strongly boosted: $multMatch", multMatch >= 2.4)

        // mapGenresForSite returns empty safely for non-matching plugin (keeps default genre)
        val mappedNone = ShortsTagEngine.mapGenresForSite(
            ownGenres = nonMatchingPlugin,
            desiredPinned = listOf("homemade"),
            desiredIncluded = setOf("homemade"),
        )
        assertTrue(mappedNone.isEmpty())

        // mapGenresForSite preserves pin order (#1 before #2) and respects blocked
        val mappedOrder = ShortsTagEngine.mapGenresForSite(
            ownGenres = listOf("blonde" to "Blonde", "rus" to "Russian", "amateur" to "Amateur", "bdsm" to "BDSM"),
            desiredPinned = listOf("homemade", "russian"),
            desiredIncluded = setOf("homemade", "russian", "blonde", "bdsm"),
            blocked = setOf("bdsm"),
        )
        assertEquals(listOf("amateur", "rus", "blonde"), mappedOrder)
    }

    @Test
    fun chipDisplayOrderPutsPinnedFirstInExactOrder() {
        val labels = listOf("Zebra", "Alpha", "Russian", "Homemade", "BlockedTag", "PopularGray")
        // states: 0=gray, 1=green, 2=red
        val states = listOf(0, 1, 1, 1, 2, 0)
        // Pin Homemade (#1) then Russian (#2)
        val pinnedOrder = listOf(3, 2)
        val order = ShortsTagEngine.orderChipIndices(
            size = labels.size,
            labels = labels,
            states = states,
            pinnedOrder = pinnedOrder,
            neutralScore = { if (it == "PopularGray") 10 else 0 },
        )
        // Expected: Homemade (3), Russian (2), Alpha (1), BlockedTag (4), PopularGray (5), Zebra (0)
        assertEquals(listOf(3, 2, 1, 4, 5, 0), order)
    }

    @Test
    fun rankItemsAndThrottleAndBlocked() {
        val profile = ShortsTagEngine.TagProfile(
            globalPinned = listOf("homemade", "russian"),
            globalIncluded = setOf("homemade", "russian", "pov"),
            blocked = setOf("scat"),
        )
        assertTrue(ShortsTagEngine.isBlocked("bad scat clip", emptyList(), profile.blocked))
        assertFalse(ShortsTagEngine.isBlocked("nice homemade clip", emptyList(), profile.blocked))

        val titles = listOf("Neutral 1", "POV clip", "Russian clip", "Homemade clip", "Neutral 2")
        val ranked = ShortsTagEngine.rankItemsByTagScore(titles) {
            ShortsTagEngine.scoreMatch(it, emptyList(), profile)
        }
        assertEquals(
            listOf("Homemade clip", "Russian clip", "POV clip", "Neutral 1", "Neutral 2"),
            ranked,
        )

        // Throttle: pinned allows 1 in 12, regular allows 1 in 8
        assertFalse(ShortsTagEngine.shouldAllowNonMatching(8, hasPinned = true))
        assertTrue(ShortsTagEngine.shouldAllowNonMatching(12, hasPinned = true))
        assertTrue(ShortsTagEngine.shouldAllowNonMatching(8, hasPinned = false))
    }

    @Test
    fun blockedTagNormalizationMatchesUnderscoreDashSpaceAndUrl() {
        // URL slug checks are part of strict blocking (off by default)
        com.lagradost.cloudstream3.utils.PlusSettings.strictTagBlockingForTest = true
        try {
        val variants = listOf("Big Ass", "big-ass", "big_ass", "#Big_Ass", "tag:big-ass")
        for (blocked in variants) {
            val blockedSet = setOf(ShortsTagEngine.normalizeKey(blocked))
            // Matches #Big_Ass in tags (like BDSMX screenshot)
            assertTrue("Should block #Big_Ass via $blocked", ShortsTagEngine.isBlocked("Nice clip", listOf("#phone", "#Big_Ass", "#Stockings"), blockedSet))
            // Matches in title
            assertTrue("Should block title via $blocked", ShortsTagEngine.isBlocked("Hot Big_Ass Spanking", emptyList(), blockedSet))
            // Matches in URL path slug
            assertTrue(
                "Should block URL slug via $blocked",
                ShortsTagEngine.isBlocked("Untitled clip", emptyList(), blockedSet, "https://example.com/videos/hot-big_ass-clip-123")
            )
            // Does not false-match unrelated video
            assertFalse(
                "Should not block unrelated video via $blocked",
                ShortsTagEngine.isBlocked("Nice clip", listOf("#phone", "#Amateur"), blockedSet, "https://example.com/videos/amateur-123")
            )
        }
        } finally {
            com.lagradost.cloudstream3.utils.PlusSettings.strictTagBlockingForTest = null
        }
    }

    @Test
    fun blockedTagSynonymsAndUrlHostGuard() {
        // URL slug checks are part of strict blocking (off by default)
        com.lagradost.cloudstream3.utils.PlusSettings.strictTagBlockingForTest = true
        try {
        // Synonyms: anal -> Anal_Sex / anal-sex / assfuck
        val analBlocked = setOf(ShortsTagEngine.normalizeKey("anal"))
        assertTrue(ShortsTagEngine.isBlocked("Clip", listOf("#Anal_Sex"), analBlocked))
        assertTrue(ShortsTagEngine.isBlocked("Clip", emptyList(), analBlocked, "https://site.test/watch/anal-sex-hd"))
        assertTrue(ShortsTagEngine.isBlocked("Hot assfuck", emptyList(), analBlocked))

        // URL host is stripped so unrelated domain text does not false-trigger
        assertEquals("videos/amateur-123", ShortsTagEngine.urlPathForTagCheck("https://bigass.example.com/videos/amateur-123"))
        assertFalse(
            ShortsTagEngine.isBlocked("Amateur clip", listOf("#Amateur"), setOf("bigass"), "https://bigass.example.com/videos/amateur-123")
        )
        } finally {
            com.lagradost.cloudstream3.utils.PlusSettings.strictTagBlockingForTest = null
        }
    }

}
